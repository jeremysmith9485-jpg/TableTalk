package com.tabletalk.app

import com.tabletalk.app.audio.DspProcessor
import com.tabletalk.app.audio.MultibandNoiseSuppressor
import com.tabletalk.app.audio.TableToneFilterChain
import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.CaptureSource
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.VocalProfile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

class CrowdNoiseCancellationTest {

    private val crowdFiles = listOf(
        "crowd_audio/restaurant_crowd.wav",
        "crowd_audio/bar_crowd.wav",
        "crowd_audio/large_crowd_murmur.wav",
        "crowd_audio/hall_crowd_chatter.wav",
    )

    private fun runProcessor(
        input: FloatArray,
        sampleRate: Int,
        settings: DspSettings,
        captureSource: CaptureSource,
    ): FloatArray {
        val block = 128
        val proc = DspProcessor(maxBlockFrames = block)
        val outStereo = FloatArray(block * 2)
        val outMono = FloatArray(input.size)
        val inChunk = FloatArray(block)

        var pos = 0
        while (pos < input.size) {
            val n = minOf(block, input.size - pos)
            System.arraycopy(input, pos, inChunk, 0, n)
            if (n < block) inChunk.fill(0f, n, block)
            proc.processBlock(
                inputMono = inChunk,
                frameCount = n,
                outputStereoInterleaved = outStereo,
                settings = settings,
                captureSource = captureSource,
                headphonesConnected = true,
                sampleRate = sampleRate,
            )
            System.arraycopy(proc.processedMono, 0, outMono, pos, n)
            for (i in 0 until n) {
                assertFalse("NaN at sample ${pos + i}", outMono[pos + i].isNaN())
            }
            pos += n
        }
        return outMono
    }

    /**
     * Passes clean speech through the exact pre-filter + crossover/STFT phase topology (at unity gain)
     * so phase dispersion matches [processed] when evaluating speech retention & SNR.
     */
    private fun runCleanPhaseMatchedRef(
        speech: FloatArray,
        sampleRate: Int,
        settings: DspSettings,
        captureSource: CaptureSource,
        includeCrossoverPhase: Boolean,
    ): FloatArray {
        val chain = TableToneFilterChain().apply { configure(settings, sampleRate, false) }
        val crossover = MultibandNoiseSuppressor().apply { configure(sampleRate) }
        val bands = FloatArray(MultibandNoiseSuppressor.NUM_BANDS)
        val preamp = if (captureSource == CaptureSource.PHONE_MIC) 3.9810718f else 1.2589254f

        val srFloat = sampleRate.toFloat()
        val compAttack = 1f - kotlin.math.exp(-1f / max(1f, 0.003f * srFloat))
        val compRelease = 1f - kotlin.math.exp(-1f / max(1f, 0.140f * srFloat))
        val limAttack = 1f - kotlin.math.exp(-1f / max(1f, 0.001f * srFloat))
        val limRelease = 1f - kotlin.math.exp(-1f / max(1f, 0.060f * srFloat))
        val compThreshLin = 0.06309573f
        val limThreshLin = 0.7943282f
        var compEnv = 0f
        var limEnv = 0f

        return FloatArray(speech.size) { i ->
            val pre = chain.processPreFilters(speech[i] * preamp)
            val xover = if (includeCrossoverPhase) {
                crossover.splitBands(pre, bands)
                bands[0] + bands[1] + bands[2] + bands[3] + bands[4]
            } else {
                pre
            }
            var y = chain.processEq(xover)
            if (settings.processingMode == ProcessingMode.DEEP_DENOISE) {
                val absY = abs(y)
                compEnv += (if (absY > compEnv) compAttack else compRelease) * (absY - compEnv)
                val compGain = if (compEnv > compThreshLin) {
                    val overDb = 20f * log10(compEnv / compThreshLin)
                    val redDb = overDb * (1f - 1f / 3.2f)
                    Math.pow(10.0, (-redDb / 20.0)).toFloat()
                } else 1f
                val compressed = y * compGain
                val absC = abs(compressed)
                limEnv += (if (absC > limEnv) limAttack else limRelease) * (absC - limEnv)
                val limGain = if (limEnv > limThreshLin) {
                    val overLimDb = 20f * log10(limEnv / limThreshLin)
                    val redLimDb = overLimDb * (1f - 1f / 20f)
                    Math.pow(10.0, (-redLimDb / 20.0)).toFloat()
                } else 1f
                y = (compressed * limGain).coerceIn(-0.98f, 0.98f)
            }
            y
        }
    }

    /**
     * Evaluates lag-aligned SI-SDR & speech retention AND active-vs-pause contrast SNR gain.
     */
    private fun evalMixtureMetrics(
        processed: FloatArray,
        noisyOff: FloatArray,
        cleanRef: FloatArray,
        isActive: BooleanArray,
        startSample: Int,
    ): Triple<Double, Double, Double> {
        val endSample = processed.size - 24
        var bestLag = 0
        var bestDot = Double.NEGATIVE_INFINITY
        for (lag in 0..16) {
            var d = 0.0
            for (i in startSample until endSample) {
                if (isActive[i]) {
                    d += processed[i + lag].toDouble() * cleanRef[i].toDouble()
                }
            }
            if (d > bestDot) {
                bestDot = d
                bestLag = lag
            }
        }

        var dotYS = 0.0
        var dotSS = 0.0
        var offActSq = 0.0; var offPauseSq = 0.0
        var onActSq = 0.0; var onPauseSq = 0.0
        var actCnt = 0; var pauseCnt = 0

        for (i in startSample until endSample) {
            if (isActive[i]) {
                val y = processed[i + bestLag].toDouble()
                val s = cleanRef[i].toDouble()
                dotYS += y * s
                dotSS += s * s
                onActSq += y * y
                offActSq += noisyOff[i].toDouble() * noisyOff[i].toDouble()
                actCnt++
            } else {
                val y = processed[i + bestLag].toDouble()
                onPauseSq += y * y
                offPauseSq += noisyOff[i].toDouble() * noisyOff[i].toDouble()
                pauseCnt++
            }
        }

        val alpha = if (dotSS > 1e-12) dotYS / dotSS else 1.0
        var sigSq = 0.0
        var errSq = 0.0
        for (i in startSample until endSample) {
            if (isActive[i]) {
                val target = alpha * cleanRef[i].toDouble()
                val err = processed[i + bestLag].toDouble() - target
                sigSq += target * target
                errSq += err * err
            }
        }
        val retentionDb = 20.0 * log10(max(1e-6, abs(alpha)))
        val siSdrDb = 10.0 * log10(max(1e-12, sigSq) / max(1e-12, errSq))

        val offContrastDb = 10.0 * log10(max(1e-12, offActSq / max(1, actCnt)) / max(1e-12, offPauseSq / max(1, pauseCnt)))
        val onContrastDb = 10.0 * log10(max(1e-12, onActSq / max(1, actCnt)) / max(1e-12, onPauseSq / max(1, pauseCnt)))
        val contrastGainDb = onContrastDb - offContrastDb

        return Triple(retentionDb, siSdrDb, contrastGainDb)
    }

    @Test
    fun benchmark_pureCrowdSuppression_moderateAndLoud() {
        val sr = 48000
        val settleSample = (2.2 * sr).toInt()
        val levels = listOf(-30f, -20f)
        val modes = listOf(ProcessingMode.LOW_LATENCY, ProcessingMode.DEEP_DENOISE)
        val sources = listOf(CaptureSource.PHONE_MIC, CaptureSource.TEST_ROOM_SIM)
        val failures = mutableListOf<String>()

        println("=== PURE CROWD NOISE BENCHMARK (FLAT EQ, NR=90%) ===")
        for (source in sources) {
            for (levelDb in levels) {
                for (mode in modes) {
                    val suppressions = mutableListOf<Float>()
                    for (path in crowdFiles) {
                        val wav = WavTestUtil.loadResourceWav(path, sr)
                        val scaled = WavTestUtil.scaleToTargetRmsDb(wav.monoSamples, levelDb)
                        val baseSettings = DspSettings(
                            captureSource = source,
                            processingMode = mode,
                            fidelityMode = AudioFidelityMode.HIFI_STEREO,
                            vocalProfile = VocalProfile.FLAT,
                            eqGains = VocalProfile.FLAT.gainsDb,
                            noiseReductionPercent = 0,
                            compressorPercent = 0,
                            voiceGainDb = 0f,
                            feedbackGuardOverride = true,
                        )
                        val outOff = runProcessor(scaled, sr, baseSettings, source)
                        val outOn = runProcessor(scaled, sr, baseSettings.copy(noiseReductionPercent = 90), source)
                        val offDb = WavTestUtil.rmsDb(outOff, settleSample)
                        val onDb = WavTestUtil.rmsDb(outOn, settleSample)
                        val attenDb = offDb - onDb
                        suppressions.add(attenDb)
                        println(
                            "  src=${source.name} in=${levelDb}dB mode=${mode.name} clip=${path.substringAfterLast('/')} " +
                                "off=${"%.1f".format(offDb)}dB on=${"%.1f".format(onDb)}dB cut=${"%.2f".format(attenDb)}dB",
                        )
                    }
                    val avg = suppressions.average()
                    println("  --> AVG CUT src=${source.name} in=${levelDb}dB mode=${mode.name}: ${"%.2f".format(avg)} dB")
                    val minExpected = when {
                        source == CaptureSource.TEST_ROOM_SIM && levelDb == -30f && mode == ProcessingMode.DEEP_DENOISE -> 12.5
                        source == CaptureSource.PHONE_MIC && levelDb == -30f && mode == ProcessingMode.DEEP_DENOISE -> 8.5
                        source == CaptureSource.PHONE_MIC && levelDb == -20f && mode == ProcessingMode.DEEP_DENOISE -> 5.0
                        source == CaptureSource.PHONE_MIC && levelDb == -20f && mode == ProcessingMode.LOW_LATENCY -> 6.5
                        else -> 7.5
                    }
                    if (avg < minExpected) {
                        failures.add("Expected >= $minExpected dB average crowd cut for $source $levelDb $mode, got $avg dB")
                    }
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun benchmark_foregroundSpeechPlusRealCrowdMixtures() {
        val sr = 48000
        val snrsDb = listOf(3f, 6f, 10f)
        val modes = listOf(ProcessingMode.LOW_LATENCY, ProcessingMode.DEEP_DENOISE)
        val crowdNoiseLevelDb = -28f
        val failures = mutableListOf<String>()

        println("=== SPEECH + REAL CROWD MIXTURE BENCHMARK (PHONE_MIC +12dB preamp, FLAT EQ, NR=90%) ===")
        val pauseCutsByKey = mutableMapOf<Pair<Float, ProcessingMode>, MutableList<Float>>()
        val contrastByKey = mutableMapOf<Pair<Float, ProcessingMode>, MutableList<Double>>()
        for (path in crowdFiles) {
            val wav = WavTestUtil.loadResourceWav(path, sr)
            val crowd = WavTestUtil.scaleToTargetRmsDb(wav.monoSamples, crowdNoiseLevelDb)

            for (snrDb in snrsDb) {
                val (speech, isActive) = WavTestUtil.generateForegroundSpeechWithPauses(
                    totalSamples = crowd.size,
                    sampleRate = sr,
                    targetActiveRmsDb = crowdNoiseLevelDb + snrDb,
                )
                val mix = FloatArray(crowd.size) { i -> (crowd[i] + speech[i]).coerceIn(-0.98f, 0.98f) }
                val startEval = (2.0 * sr).toInt()

                fun pauseRmsDb(buf: FloatArray): Float {
                    var sq = 0.0
                    var cnt = 0
                    for (i in startEval until buf.size) {
                        if (!isActive[i]) {
                            sq += buf[i].toDouble() * buf[i].toDouble()
                            cnt++
                        }
                    }
                    return (20.0 * log10(max(1e-6, sqrt(sq / max(1, cnt))))).toFloat()
                }

                for (mode in modes) {
                    val baseSettings = DspSettings(
                        captureSource = CaptureSource.PHONE_MIC,
                        processingMode = mode,
                        fidelityMode = AudioFidelityMode.HIFI_STEREO,
                        vocalProfile = VocalProfile.FLAT,
                        eqGains = VocalProfile.FLAT.gainsDb,
                        noiseReductionPercent = 0,
                        compressorPercent = 0,
                        voiceGainDb = 0f,
                        feedbackGuardOverride = true,
                    )
                    val onSettings = baseSettings.copy(noiseReductionPercent = 90)
                    val cleanOffRef = runCleanPhaseMatchedRef(speech, sr, baseSettings, CaptureSource.PHONE_MIC, false)
                    val cleanOnRef = runCleanPhaseMatchedRef(
                        speech,
                        sr,
                        onSettings,
                        CaptureSource.PHONE_MIC,
                        includeCrossoverPhase = true,
                    )
                    val noisyOff = runProcessor(mix, sr, baseSettings, CaptureSource.PHONE_MIC)
                    val outOn = runProcessor(mix, sr, onSettings, CaptureSource.PHONE_MIC)

                    val pauseOffDb = pauseRmsDb(noisyOff)
                    val pauseOnDb = pauseRmsDb(outOn)
                    val pauseCutDb = pauseOffDb - pauseOnDb
                    val (_, baseSiSdr, _) = evalMixtureMetrics(noisyOff, noisyOff, cleanOffRef, isActive, startEval)
                    val (retentionDb, onSiSdr, contrastGainDb) = evalMixtureMetrics(outOn, noisyOff, cleanOnRef, isActive, startEval)
                    val deltaSiSdr = onSiSdr - baseSiSdr
                    println(
                        "  clip=${path.substringAfterLast('/')} snr=+${snrDb.toInt()}dB mode=${mode.name} " +
                            "pauseCut=${"%.2f".format(pauseCutDb)}dB contrastGain=${"%.2f".format(contrastGainDb)}dB " +
                            "deltaSI-SDR=${"%.2f".format(deltaSiSdr)}dB speechRet=${"%.2f".format(retentionDb)}dB",
                    )
                    pauseCutsByKey.getOrPut(snrDb to mode) { mutableListOf() }.add(pauseCutDb)
                    contrastByKey.getOrPut(snrDb to mode) { mutableListOf() }.add(contrastGainDb)
                    if (pauseCutDb < 3.8f) {
                        failures.add("Expected pause cut >= 3.8 dB for $path +$snrDb $mode, got $pauseCutDb")
                    }
                    if (contrastGainDb < 1.4) {
                        failures.add("Expected active-vs-pause contrast gain >= 1.4 dB for $path +$snrDb $mode, got $contrastGainDb")
                    }
                    val minRetentionDb = if (snrDb <= 3f) -6.0 else -3.5
                    if (retentionDb < minRetentionDb) {
                        failures.add("Expected speech retention > $minRetentionDb dB for $path +$snrDb $mode, got $retentionDb")
                    }
                }
            }
        }
        for (snrDb in snrsDb) {
            for (mode in modes) {
                val avgPause = pauseCutsByKey[snrDb to mode]!!.average()
                val avgContrast = contrastByKey[snrDb to mode]!!.average()
                println("  --> AVG snr=+${snrDb.toInt()}dB mode=${mode.name}: pauseCut=${"%.2f".format(avgPause)}dB contrastGain=${"%.2f".format(avgContrast)}dB")
                if (avgPause < 5.5) {
                    failures.add("Expected 4-clip average pause cut >= 5.5 dB at +${snrDb.toInt()} dB $mode, got $avgPause")
                }
                val minContrastAvg = if (snrDb <= 3f) 2.6 else 3.5
                if (avgContrast < minContrastAvg) {
                    failures.add("Expected 4-clip average contrast gain >= $minContrastAvg dB at +${snrDb.toInt()} dB $mode, got $avgContrast")
                }
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun benchmark_realOsrHumanSpeechPlusRestaurantCrowd() {
        val sr = 48000
        val restaurant = WavTestUtil.scaleToTargetRmsDb(
            WavTestUtil.loadResourceWav("crowd_audio/restaurant_crowd.wav", sr).monoSamples,
            -28f,
        )
        val osrSpeech = WavTestUtil.scaleToTargetRmsDb(
            WavTestUtil.loadResourceWav("crowd_audio/osr_clean_speech.wav", sr).monoSamples,
            -21f,
        )
        val len = minOf(restaurant.size, osrSpeech.size)
        val mix = FloatArray(len) { i ->
            val sp = if (i >= (1.8 * sr).toInt()) osrSpeech[i] else 0f
            (restaurant[i] + sp).coerceIn(-0.98f, 0.98f)
        }
        val speechRef = FloatArray(len) { i -> if (i >= (1.8 * sr).toInt()) osrSpeech[i] else 0f }

        val isActive = BooleanArray(len)
        val win = 480
        var p = 0
        while (p < len) {
            val end = minOf(len, p + win)
            val db = WavTestUtil.rmsDb(speechRef, p, end)
            val act = db > -34f
            for (i in p until end) isActive[i] = act
            p = end
        }

        val startEval = (2.0 * sr).toInt()
        val outDir = File("build/crowd_benchmark")
        WavTestUtil.writeMono16BitWav(File(outDir, "restaurant_mix_noisy.wav"), mix, sr)
        val failures = mutableListOf<String>()

        println("=== REAL OSR HUMAN SPEECH + RESTAURANT CROWD (+7 dB SNR) ===")
        for (mode in listOf(ProcessingMode.LOW_LATENCY, ProcessingMode.DEEP_DENOISE)) {
            val baseSettings = DspSettings(
                captureSource = CaptureSource.PHONE_MIC,
                processingMode = mode,
                fidelityMode = AudioFidelityMode.HIFI_STEREO,
                vocalProfile = VocalProfile.FLAT,
                eqGains = VocalProfile.FLAT.gainsDb,
                noiseReductionPercent = 0,
                compressorPercent = 0,
                voiceGainDb = 0f,
                feedbackGuardOverride = true,
            )
            val onSettings = baseSettings.copy(noiseReductionPercent = 90)
            val cleanOffRef = runCleanPhaseMatchedRef(speechRef, sr, baseSettings, CaptureSource.PHONE_MIC, false)
            val cleanOnRef = runCleanPhaseMatchedRef(
                speechRef,
                sr,
                onSettings,
                CaptureSource.PHONE_MIC,
                includeCrossoverPhase = true,
            )
            val outOff = runProcessor(mix, sr, baseSettings, CaptureSource.PHONE_MIC)
            val outOn = runProcessor(mix, sr, onSettings, CaptureSource.PHONE_MIC)

            val (_, baseSiSdr, _) = evalMixtureMetrics(outOff, outOff, cleanOffRef, isActive, startEval)
            val (retDb, onSiSdr, contrastGainDb) = evalMixtureMetrics(outOn, outOff, cleanOnRef, isActive, startEval)

            var offPauseSq = 0.0; var onPauseSq = 0.0
            val pauseLag = 0
            for (i in startEval until len - 24) {
                if (!isActive[i]) {
                    offPauseSq += outOff[i] * outOff[i]
                    onPauseSq += outOn[i + pauseLag] * outOn[i + pauseLag]
                }
            }
            val pauseCut = 10.0 * log10(max(1e-12, offPauseSq) / max(1e-12, onPauseSq))
            println(
                "  OSR+Restaurant mode=${mode.name} pauseCut=${"%.2f".format(pauseCut)}dB " +
                    "contrastGain=${"%.2f".format(contrastGainDb)}dB deltaSI-SDR=${"%.2f".format(onSiSdr - baseSiSdr)}dB " +
                    "speechRet=${"%.2f".format(retDb)}dB",
            )
            val tag = if (mode == ProcessingMode.LOW_LATENCY) "low_latency" else "deep_denoise"
            WavTestUtil.writeMono16BitWav(File(outDir, "restaurant_mix_$tag.wav"), outOn, sr)
            if (pauseCut < 3.5) failures.add("Expected OSR pause crowd cut >= 3.5 dB in $mode, got $pauseCut")
            if (contrastGainDb < 2.2) failures.add("Expected OSR contrastGain >= 2.2 dB in $mode, got $contrastGainDb")
            if (retDb < -2.5) failures.add("Expected OSR speechRet >= -2.5 dB in $mode, got $retDb")
            val deltaSiSdr = onSiSdr - baseSiSdr
            val minDeltaSiSdr = if (mode == ProcessingMode.LOW_LATENCY) 0.0 else -1.0
            if (deltaSiSdr <= minDeltaSiSdr) {
                failures.add("Expected OSR deltaSI-SDR > $minDeltaSiSdr dB in $mode, got $deltaSiSdr")
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
