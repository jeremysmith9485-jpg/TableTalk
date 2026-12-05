package com.tabletalk.app.audio

import com.tabletalk.app.model.CaptureSource
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.ProcessingMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Per-block DSP metrics returned without heap allocations.
 */
data class DspBlockMetrics(
    val inputDb: Float,
    val outputDb: Float,
    val gateAttenuationDb: Float,
    val noiseFloorDb: Float,
    val ancLockDb: Float = 0f,
    val compGainReductionDb: Float = 0f,
    val isClipping: Boolean,
    val feedbackGuardClamped: Boolean,
    val aecErleDb: Float = 0f,
    val aecDoubleTalk: Boolean = false,
)

/**
 * JVM-testable reference implementation mirroring C++ TableTalkDsp.cpp.
 */
class DspProcessor(maxBlockFrames: Int = 2048) {

    private val filterChain = TableToneFilterChain()
    private val suppressor = MultibandNoiseSuppressor()
    private val howlGuard = FeedbackHowlGuard()
    private val anc = AdaptiveAncCanceller()
    private val neuralMask = NeuralVoiceMask()
    private val beamformer = StereoBeamformer()
    private val aec = TableTalkAec()
    private val aecScratch = FloatArray(maxBlockFrames)
    val processedMono = FloatArray(maxBlockFrames)

    private var curInputGain = 1.0f
    private var inputGainInitialized = false
    private var curOutGain = 1.0f

    private var compEnv = 0.0f
    private var compSlowEnv = 0.0f
    private var deepCompEnv = 0.0f
    private var rightDeepCompEnv = 0.0f
    private var limEnv = 0.0f
    private var rightLimEnv = 0.0f
    private var clipHoldSamplesRemaining = 0
    private var pilotPhase = 0.0

    private var lastConfigKey: Int = 0
    private var lastSampleRate: Int = 0
    private var lastProcessingMode: ProcessingMode? = null

    fun reset() {
        filterChain.reset()
        suppressor.reset()
        howlGuard.reset()
        anc.reset()
        neuralMask.reset()
        beamformer.reset()
        aec.reset()
        curInputGain = 1.0f
        inputGainInitialized = false
        curOutGain = 1.0f
        compEnv = 0.0f
        compSlowEnv = 0.0f
        deepCompEnv = 0.0f
        rightDeepCompEnv = 0.0f
        limEnv = 0.0f
        rightLimEnv = 0.0f
        clipHoldSamplesRemaining = 0
        pilotPhase = 0.0
        lastProcessingMode = null
    }

    fun processStereoInputToMono(
        left: FloatArray,
        right: FloatArray,
        outMono: FloatArray,
        frameCount: Int,
        beamformingEnabled: Boolean,
    ) {
        beamformer.processBlock(left, right, outMono, frameCount, beamformingEnabled)
    }

    private fun configSignature(settings: DspSettings, sampleRate: Int, scoMode: Boolean): Int {
        var h = sampleRate
        h = 31 * h + settings.processingMode.ordinal
        h = 31 * h + settings.fidelityMode.ordinal
        h = 31 * h + settings.noiseReductionPercent
        h = 31 * h + if (scoMode) 1 else 0
        h = 31 * h + if (settings.perEarEqEnabled) 1 else 0
        for (g in settings.eqGains) {
            h = 31 * h + g.toBits()
        }
        if (settings.perEarEqEnabled) {
            for (g in settings.rightEqGains) {
                h = 31 * h + g.toBits()
            }
        }
        return h
    }

    fun processBlock(
        inputMono: FloatArray,
        frameCount: Int,
        outputStereoInterleaved: FloatArray,
        settings: DspSettings,
        captureSource: CaptureSource,
        headphonesConnected: Boolean,
        sampleRate: Int,
        scoMode: Boolean = false,
        voipFarEndMono: FloatArray? = null,
        voipNearEndTxOut: FloatArray? = null,
    ): DspBlockMetrics {
        val safeRate = max(8000, sampleRate)
        val count = min(frameCount, processedMono.size)
        val sig = configSignature(settings, safeRate, scoMode)
        if (sig != lastConfigKey || safeRate != lastSampleRate) {
            if (safeRate != lastSampleRate) {
                filterChain.reset()
            }
            if (lastProcessingMode != settings.processingMode) {
                suppressor.reset()
                neuralMask.reset()
                lastProcessingMode = settings.processingMode
            }
            filterChain.configure(settings, safeRate, scoMode)
            suppressor.configure(safeRate)
            howlGuard.configure(safeRate)
            neuralMask.configure(safeRate)
            lastConfigKey = sig
            lastSampleRate = safeRate
        }
        anc.configure(safeRate, settings.ancCutoffHz)
        anc.setSecondaryPath(settings.ancCalibrated, settings.ancSecondaryIr)

        val isUnprocessed = settings.processingMode == ProcessingMode.UNPROCESSED
        val isDeepNoise = settings.processingMode == ProcessingMode.DEEP_DENOISE
        val isKaraoke = settings.processingMode == ProcessingMode.KARAOKE
        val isNeuralFocus = settings.processingMode == ProcessingMode.NEURAL_FOCUS

        val rawMicDb = settings.micGainDb.coerceIn(-12f, 18f)
        val directMicScale = isKaraoke ||
            (captureSource == CaptureSource.PHONE_MIC && settings.micCaptureProfile.name == "TABLETOP_PURE")
        val baseMicDb = if (directMicScale) rawMicDb else (rawMicDb - 10f).coerceIn(-12f, 18f)
        val guardActive = captureSource == CaptureSource.PHONE_MIC &&
            !headphonesConnected &&
            !settings.feedbackGuardOverride
        val micGuardClamped = guardActive && (baseMicDb > 12f)
        val voiceGuardClamped = guardActive && (settings.voiceGainDb > 6.0f)
        val feedbackGuardClamped = micGuardClamped || voiceGuardClamped
        val effectiveMicGainDb = if (micGuardClamped) 12f else baseMicDb
        val targetInputGain = 10.0.pow(effectiveMicGainDb / 20.0).toFloat()

        var inSumSq = 0.0
        for (i in 0 until count) {
            val raw = if (inputMono[i].isFinite()) inputMono[i] else 0f
            val s = raw * targetInputGain
            inSumSq += (s * s).toDouble()
        }
        val inRms = sqrt(inSumSq / max(1, count)).toFloat()
        val rawInDb = (20f * log10(max(1e-5f, inRms))).coerceIn(-85f, 0f)

        val nrFraction = (settings.noiseReductionPercent / 100f).coerceIn(0f, 1f)
        val runSuppressor = !isUnprocessed && !isKaraoke && !isNeuralFocus && settings.noiseReductionPercent > 0

        val effectiveGainDb = if (voiceGuardClamped) 6.0f else settings.voiceGainDb.coerceIn(0f, 24f)
        val targetOutGain = 10.0.pow(effectiveGainDb / 20.0).toFloat()

        val srFloat = safeRate.toFloat()
        val outGainCoeff = 1f - exp(-1f / max(1f, 0.012f * srFloat))

        val compPct = settings.compressorPercent.coerceIn(0, 100)
        val runMultibandBlock = !isUnprocessed && (runSuppressor || compPct > 0 || settings.wdrcEnabled)
        val perEarActive = !isUnprocessed && settings.perEarEqEnabled
        val deepCompAtk = 1f - exp(-1f / max(1f, 0.003f * srFloat))
        val deepCompRel = 1f - exp(-1f / max(1f, 0.140f * srFloat))
        val deepCompThreshLin = 0.06309573f
        val limAttack = 1f - exp(-1f / max(1f, 0.001f * srFloat))
        val limRelease = 1f - exp(-1f / max(1f, 0.060f * srFloat))
        val limThreshLin = 0.7943282f
        val peakCeil = if (scoMode) 0.72f else 0.98f

        fun shapeChannel(x: Float, useRight: Boolean): Float {
            return when (settings.processingMode) {
                ProcessingMode.UNPROCESSED -> x.coerceIn(-peakCeil, peakCeil)
                ProcessingMode.LOW_LATENCY, ProcessingMode.NEURAL_FOCUS -> {
                    val absY = abs(x)
                    if (scoMode) {
                        val shaped = if (absY <= 0.45f) {
                            x
                        } else {
                            val excess = absY - 0.45f
                            sign(x) * (0.45f + 0.27f * tanh(excess / 0.27f))
                        }
                        shaped.coerceIn(-0.72f, 0.72f)
                    } else if (absY <= 0.55f) {
                        x
                    } else {
                        val excess = absY - 0.55f
                        sign(x) * (0.55f + 0.43f * tanh(excess / 0.43f))
                    }
                }
                ProcessingMode.DEEP_DENOISE -> {
                    val absY = abs(x)
                    var dEnv = if (useRight) rightDeepCompEnv else deepCompEnv
                    dEnv += (if (absY > dEnv) deepCompAtk else deepCompRel) * (absY - dEnv)
                    if (useRight) rightDeepCompEnv = dEnv else deepCompEnv = dEnv
                    val deepGain = if (dEnv > deepCompThreshLin) {
                        val overDb = 20f * log10(dEnv / deepCompThreshLin)
                        val reductionDb = overDb * (1f - 1f / 3.2f)
                        10.0.pow((-reductionDb / 20.0)).toFloat()
                    } else {
                        1f
                    }
                    val compressed = x * deepGain
                    val absC = abs(compressed)
                    var lEnv = if (useRight) rightLimEnv else limEnv
                    lEnv += (if (absC > lEnv) limAttack else limRelease) * (absC - lEnv)
                    if (useRight) rightLimEnv = lEnv else limEnv = lEnv
                    val limGain = if (lEnv > limThreshLin) {
                        val overLimDb = 20f * log10(lEnv / limThreshLin)
                        val redLimDb = overLimDb * (1f - 1f / 20f)
                        10.0.pow((-redLimDb / 20.0)).toFloat()
                    } else {
                        1f
                    }
                    (compressed * limGain).coerceIn(-peakCeil, peakCeil)
                }
                ProcessingMode.KARAOKE -> {
                    val absY = abs(x)
                    val knee = if (scoMode) 0.50f else 0.78f
                    val headroom = peakCeil - knee
                    val shaped = if (absY <= knee) {
                        x
                    } else {
                        val excess = absY - knee
                        sign(x) * (knee + headroom * tanh(excess / headroom))
                    }
                    shaped.coerceIn(-peakCeil, peakCeil)
                }
            }
        }

        val pilotFreq = min(19200.0, safeRate * 0.42)
        val pilotPhaseInc = 2.0 * PI * pilotFreq / safeRate

        val bal = (settings.stereoBalancePercent / 100f).coerceIn(-1f, 1f)
        val leftGain = if (bal > 0f) 1f - bal else 1f
        val rightGain = if (bal < 0f) 1f + bal else 1f

        val ancPct = settings.ancStrengthPercent.coerceIn(0, 100)
        val rawAncGain = when {
            ancPct <= 0 -> 0f
            ancPct <= 50 -> ancPct / 50f
            else -> 1f + 2f * ((ancPct - 50) / 50f)
        }
        val speakerphoneAec = settings.voipActive &&
            settings.voipAecMode.resolveSpeakerphoneAec(headphonesConnected)
        val aecActive = speakerphoneAec && voipFarEndMono != null
        val voipMixGainLin = 10.0.pow(settings.voipMixGainDb.coerceIn(-12f, 12f) / 20.0).toFloat()
        if (aecActive) {
            aec.processBlock(voipFarEndMono, inputMono, aecScratch, count, safeRate, enabled = true)
        } else {
            aec.processBlock(null, inputMono, aecScratch, min(count, 1), safeRate, enabled = false)
        }

        val ancActive = settings.ancEnabled && !guardActive && !speakerphoneAec && (ancPct > 0)
        val targetAncGain = if (ancActive) rawAncGain else 0f
        val ancPhiRad = (settings.ancPhaseDeg.coerceIn(-180f, 180f) * (PI / 180.0)).toFloat()
        val ancCosPhi = cos(ancPhiRad)
        val ancSinPhi = sin(ancPhiRad)

        if (!inputGainInitialized || !curInputGain.isFinite()) {
            curInputGain = targetInputGain
            inputGainInitialized = true
        }
        if (!curOutGain.isFinite()) curOutGain = 1f
        if (!compEnv.isFinite()) compEnv = 0f
        if (!compSlowEnv.isFinite()) compSlowEnv = 0f
        if (!deepCompEnv.isFinite()) deepCompEnv = 0f
        if (!rightDeepCompEnv.isFinite()) rightDeepCompEnv = 0f
        if (!limEnv.isFinite()) limEnv = 0f
        if (!rightLimEnv.isFinite()) rightLimEnv = 0f

        var outSumSq = 0.0
        var attenSum = 0.0
        var blockPeakAbs = 0f
        var maxCompRedDb = 0f

        for (i in 0 until count) {
            val rawSrc = if (aecActive) aecScratch[i] else inputMono[i]
            val safeRaw = if (rawSrc.isFinite()) rawSrc else 0f
            curInputGain += outGainCoeff * (targetInputGain - curInputGain)
            val preamped = safeRaw * curInputGain
            val antiNoise = anc.processSample(
                input = preamped,
                enabled = ancActive,
                mode = settings.ancMode.ordinal,
                targetGain = targetAncGain,
                delayMs = settings.ancDelayMs,
                cosPhi = ancCosPhi,
                sinPhi = ancSinPhi,
            )
            val preFiltered = filterChain.processPreFilters(preamped).let { if (it.isFinite()) it else 0f }
            val focused = if (isNeuralFocus) {
                neuralMask.processSample(preFiltered, nrFraction, settings.neuralVoiceLock)
            } else {
                preFiltered
            }

            val denoised = if (runMultibandBlock) {
                suppressor.processSample(
                    input = focused,
                    nrFrac = nrFraction,
                    isDeepNoise = isDeepNoise,
                    enableSuppression = runSuppressor,
                    compressorPercent = compPct,
                    wdrcEnabled = settings.wdrcEnabled,
                    preGainLin = targetOutGain,
                )
            } else {
                focused
            }
            if (runMultibandBlock && suppressor.lastMaxCompRedDb > maxCompRedDb) {
                maxCompRedDb = suppressor.lastMaxCompRedDb
            }
            attenSum += if (runSuppressor) {
                suppressor.lastSampleAttenLinear.toDouble()
            } else {
                1.0
            }

            val howlSafe = if (isUnprocessed || isKaraoke) denoised else howlGuard.processSample(denoised)
            val eqOutL = filterChain.processEq(howlSafe).let { if (it.isFinite()) it else 0f }
            val eqOutR = if (perEarActive) {
                filterChain.processRightEq(howlSafe).let { if (it.isFinite()) it else 0f }
            } else {
                eqOutL
            }

            curOutGain += outGainCoeff * (targetOutGain - curOutGain)
            var yL = shapeChannel(eqOutL * curOutGain, useRight = false)
            var yR = if (perEarActive) shapeChannel(eqOutR * curOutGain, useRight = true) else yL

            if (settings.btKeepAwakeCarrier && !scoMode) {
                val pilot = (0.000125 * sin(pilotPhase)).toFloat()
                yL = (yL + pilot).coerceIn(-peakCeil, peakCeil)
                yR = (yR + pilot).coerceIn(-peakCeil, peakCeil)
                pilotPhase += pilotPhaseInc
                if (pilotPhase >= 2.0 * PI) pilotPhase -= 2.0 * PI
            }

            if (!yL.isFinite()) yL = 0f
            if (!yR.isFinite()) yR = 0f
            val txMono = if (perEarActive) 0.5f * (yL + yR) else yL
            if (voipNearEndTxOut != null) {
                voipNearEndTxOut[i] = txMono.coerceIn(-peakCeil, peakCeil)
            }

            if (settings.ancEnabled && settings.ancMuteVoice) {
                yL = 0f
                yR = 0f
            }

            if (settings.voipActive) {
                val farSample = if (voipFarEndMono != null && voipFarEndMono[i].isFinite()) {
                    voipFarEndMono[i] * voipMixGainLin
                } else 0f
                if (speakerphoneAec) {
                    yL = farSample
                    yR = farSample
                } else {
                    val monL = if (settings.voipLocalMonitorEnabled) yL else 0f
                    val monR = if (settings.voipLocalMonitorEnabled) yR else 0f
                    yL = monL + farSample
                    yR = monR + farSample
                }
            }

            yL = (yL + antiNoise).coerceIn(-peakCeil, peakCeil)
            yR = (yR + antiNoise).coerceIn(-peakCeil, peakCeil)

            if (!yL.isFinite()) yL = 0f
            if (!yR.isFinite()) yR = 0f
            val y = if (perEarActive) 0.5f * (yL + yR) else yL

            processedMono[i] = y
            val absOut = max(abs(yL), abs(yR))
            if (absOut > blockPeakAbs) blockPeakAbs = absOut
            outSumSq += (y * y).toDouble()

            val stereoIdx = i * 2
            outputStereoInterleaved[stereoIdx] = yL * leftGain
            outputStereoInterleaved[stereoIdx + 1] = yR * rightGain
        }

        if (blockPeakAbs >= 0.965f) {
            clipHoldSamplesRemaining = (safeRate * 1.2f).toInt()
        } else if (clipHoldSamplesRemaining > 0) {
            clipHoldSamplesRemaining = max(0, clipHoldSamplesRemaining - count)
        }

        val avgAttenLin = (attenSum / max(1, count)).toFloat().coerceIn(1e-3f, 1f)
        val outRms = sqrt(outSumSq / max(1, count)).toFloat()
        val outDb = (20f * log10(max(1e-5f, outRms))).coerceIn(-85f, 0f)
        val gateAttenDb = (-20f * log10(avgAttenLin)).coerceAtLeast(0f)

        return DspBlockMetrics(
            inputDb = rawInDb,
            outputDb = outDb,
            gateAttenuationDb = gateAttenDb,
            noiseFloorDb = suppressor.getSpeechNoiseFloorDb(),
            ancLockDb = if (ancActive) anc.lockGainDb else 0f,
            compGainReductionDb = maxCompRedDb,
            isClipping = clipHoldSamplesRemaining > 0,
            feedbackGuardClamped = feedbackGuardClamped,
            aecErleDb = if (aecActive) aec.erleDb else 0f,
            aecDoubleTalk = if (aecActive) aec.isDoubleTalk else false,
        )
    }
}
