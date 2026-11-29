package com.tabletalk.app.audio

import com.tabletalk.app.model.AudioFidelityMode
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.EQ_BAND_SPECS
import com.tabletalk.app.model.FilterType
import com.tabletalk.app.model.ProcessingMode
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.math.tanh

/**
 * Direct Form II Transposed biquad filter implementing RBJ Audio EQ Cookbook coefficients.
 */
class BiquadFilter {
    private var b0 = 1.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0

    private var z1 = 0.0
    private var z2 = 0.0

    var enabled: Boolean = true

    fun reset() {
        z1 = 0.0
        z2 = 0.0
    }

    fun configure(
        type: FilterType,
        freqHz: Double,
        sampleRate: Double,
        q: Double = 0.707,
        gainDb: Double = 0.0,
    ) {
        val safeRate = max(8000.0, sampleRate)
        val clampedFreq = freqHz.coerceIn(10.0, safeRate * 0.46)
        val safeQ = max(0.1, q)
        val omega = 2.0 * PI * clampedFreq / safeRate
        val sinW = sin(omega)
        val cosW = cos(omega)
        val alpha = sinW / (2.0 * safeQ)

        var rawB0 = 1.0
        var rawB1 = 0.0
        var rawB2 = 0.0
        var rawA0 = 1.0
        var rawA1 = 0.0
        var rawA2 = 0.0

        when (type) {
            FilterType.LOWPASS -> {
                rawB0 = (1.0 - cosW) / 2.0
                rawB1 = 1.0 - cosW
                rawB2 = (1.0 - cosW) / 2.0
                rawA0 = 1.0 + alpha
                rawA1 = -2.0 * cosW
                rawA2 = 1.0 - alpha
            }
            FilterType.HIGHPASS -> {
                rawB0 = (1.0 + cosW) / 2.0
                rawB1 = -(1.0 + cosW)
                rawB2 = (1.0 + cosW) / 2.0
                rawA0 = 1.0 + alpha
                rawA1 = -2.0 * cosW
                rawA2 = 1.0 - alpha
            }
            FilterType.BANDPASS -> {
                rawB0 = alpha
                rawB1 = 0.0
                rawB2 = -alpha
                rawA0 = 1.0 + alpha
                rawA1 = -2.0 * cosW
                rawA2 = 1.0 - alpha
            }
            FilterType.PEAKING -> {
                val amp = 10.0.pow(gainDb / 40.0)
                rawB0 = 1.0 + alpha * amp
                rawB1 = -2.0 * cosW
                rawB2 = 1.0 - alpha * amp
                rawA0 = 1.0 + alpha / amp
                rawA1 = -2.0 * cosW
                rawA2 = 1.0 - alpha / amp
            }
            FilterType.LOWSHELF -> {
                val amp = 10.0.pow(gainDb / 40.0)
                val shelfAlpha = sinW / 2.0 * sqrt((amp + 1.0 / amp) * (1.0 / safeQ - 1.0) + 2.0)
                val twoSqrtAAlpha = 2.0 * sqrt(amp) * shelfAlpha
                rawB0 = amp * ((amp + 1.0) - (amp - 1.0) * cosW + twoSqrtAAlpha)
                rawB1 = 2.0 * amp * ((amp - 1.0) - (amp + 1.0) * cosW)
                rawB2 = amp * ((amp + 1.0) - (amp - 1.0) * cosW - twoSqrtAAlpha)
                rawA0 = (amp + 1.0) + (amp - 1.0) * cosW + twoSqrtAAlpha
                rawA1 = -2.0 * ((amp - 1.0) + (amp + 1.0) * cosW)
                rawA2 = (amp + 1.0) + (amp - 1.0) * cosW - twoSqrtAAlpha
            }
            FilterType.HIGHSHELF -> {
                val amp = 10.0.pow(gainDb / 40.0)
                val shelfAlpha = sinW / 2.0 * sqrt((amp + 1.0 / amp) * (1.0 / safeQ - 1.0) + 2.0)
                val twoSqrtAAlpha = 2.0 * sqrt(amp) * shelfAlpha
                rawB0 = amp * ((amp + 1.0) + (amp - 1.0) * cosW + twoSqrtAAlpha)
                rawB1 = -2.0 * amp * ((amp - 1.0) + (amp + 1.0) * cosW)
                rawB2 = amp * ((amp + 1.0) + (amp - 1.0) * cosW - twoSqrtAAlpha)
                rawA0 = (amp + 1.0) - (amp - 1.0) * cosW + twoSqrtAAlpha
                rawA1 = 2.0 * ((amp - 1.0) - (amp + 1.0) * cosW)
                rawA2 = (amp + 1.0) - (amp - 1.0) * cosW - twoSqrtAAlpha
            }
            FilterType.ALLPASS -> {
                rawB0 = 1.0 - alpha
                rawB1 = -2.0 * cosW
                rawB2 = 1.0 + alpha
                rawA0 = 1.0 + alpha
                rawA1 = -2.0 * cosW
                rawA2 = 1.0 - alpha
            }
        }

        b0 = rawB0 / rawA0
        b1 = rawB1 / rawA0
        b2 = rawB2 / rawA0
        a1 = rawA1 / rawA0
        a2 = rawA2 / rawA0
    }

    fun process(input: Float): Float {
        if (!enabled) return input
        val x = input.toDouble()
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y.toFloat()
    }

    /**
     * Evaluates |H(e^(j*omega))|^2 at normalized angular frequency [omegaRad].
     */
    fun magnitudeSquaredAt(omegaRad: Double): Double {
        if (!enabled) return 1.0
        val cos1 = cos(omegaRad)
        val sin1 = sin(omegaRad)
        val cos2 = cos(2.0 * omegaRad)
        val sin2 = sin(2.0 * omegaRad)

        val numReal = b0 + b1 * cos1 + b2 * cos2
        val numImag = -(b1 * sin1 + b2 * sin2)
        val denReal = 1.0 + a1 * cos1 + a2 * cos2
        val denImag = -(a1 * sin1 + a2 * sin2)

        val numSq = numReal * numReal + numImag * numImag
        val denSq = max(1e-18, denReal * denReal + denImag * denImag)
        return numSq / denSq
    }
}

/**
 * Full TableTone biquad cascade: Primary HPF, Secondary HPF (Deep Noise), Hiss LPF, and 6-band Vocal EQ.
 */
class TableToneFilterChain {
    private val primaryHighpass = BiquadFilter()
    private val secondaryHighpass = BiquadFilter()
    private val hissLowpass = BiquadFilter()
    private val eqFilters = Array(6) { BiquadFilter() }
    private val rightEqFilters = Array(6) { BiquadFilter() }

    private var perEarEqEnabled = false
    private var bypassed = false

    fun reset() {
        primaryHighpass.reset()
        secondaryHighpass.reset()
        hissLowpass.reset()
        for (filter in eqFilters) filter.reset()
        for (filter in rightEqFilters) filter.reset()
    }

    fun configure(settings: DspSettings, sampleRate: Int, scoMode: Boolean = false) {
        val sr = sampleRate.toDouble()
        bypassed = settings.processingMode == ProcessingMode.UNPROCESSED
        perEarEqEnabled = settings.perEarEqEnabled
        if (bypassed) {
            primaryHighpass.enabled = false
            secondaryHighpass.enabled = false
            hissLowpass.enabled = false
            for (filter in eqFilters) filter.enabled = false
            for (filter in rightEqFilters) filter.enabled = false
            return
        }

        val isLowLatency = settings.processingMode == ProcessingMode.LOW_LATENCY
        val isDeepNoise = settings.processingMode == ProcessingMode.DEEP_DENOISE
        val isKaraoke = settings.processingMode == ProcessingMode.KARAOKE
        val isSpeechFast = settings.fidelityMode == AudioFidelityMode.SPEECH_FAST
        val nr = settings.noiseReductionPercent.toDouble()

        val hpfFreq = if (isKaraoke) {
            60.0
        } else {
            val baseHpf = if (nr == 0.0) {
                45.0
            } else if (isLowLatency) {
                75.0 + (nr / 100.0) * 45.0
            } else {
                70.0 + (nr / 100.0) * 30.0
            }
            if (isSpeechFast) max(110.0, baseHpf) else baseHpf
        }

        primaryHighpass.enabled = true
        primaryHighpass.configure(FilterType.HIGHPASS, hpfFreq, sr, q = 0.707)

        secondaryHighpass.enabled = isDeepNoise && nr > 0.0
        if (secondaryHighpass.enabled) {
            secondaryHighpass.configure(FilterType.HIGHPASS, hpfFreq, sr, q = 0.707)
        }

        val lpfEnabled = if (isKaraoke) {
            scoMode
        } else {
            nr > 0.0 || isSpeechFast || scoMode
        }
        hissLowpass.enabled = lpfEnabled
        if (lpfEnabled) {
            val lpfFreq = if (isKaraoke) {
                5500.0
            } else {
                val baseLpf = when {
                    nr == 0.0 -> if (scoMode) 5500.0 else 14000.0
                    isLowLatency -> 9600.0 - nr * 18.0
                    else -> 8200.0 - nr * 16.0
                }
                val speechLpf = if (isSpeechFast) min(7200.0, baseLpf) else baseLpf
                if (scoMode) min(speechLpf, 5500.0) else speechLpf
            }
            hissLowpass.configure(FilterType.LOWPASS, lpfFreq, sr, q = 0.707)
        }

        for (i in EQ_BAND_SPECS.indices) {
            val spec = EQ_BAND_SPECS[i]
            val rawGainDb = settings.eqGains.getOrElse(i) { 0f }.toDouble()
            val gainDb = if (scoMode && i == 5 && rawGainDb > 0.0) 0.0 else rawGainDb
            val filter = eqFilters[i]
            // Dynamically bypass near-zero bands to save CPU in low-latency processing.
            if (abs(gainDb) < 0.1) {
                filter.enabled = false
            } else {
                filter.enabled = true
                filter.configure(
                    type = spec.filterType,
                    freqHz = spec.frequencyHz.toDouble(),
                    sampleRate = sr,
                    q = spec.q,
                    gainDb = gainDb,
                )
            }

            val rFilter = rightEqFilters[i]
            if (perEarEqEnabled) {
                val rRawDb = settings.rightEqGains.getOrElse(i) { 0f }.toDouble()
                val rGainDb = if (scoMode && i == 5 && rRawDb > 0.0) 0.0 else rRawDb
                if (abs(rGainDb) < 0.1) {
                    rFilter.enabled = false
                } else {
                    rFilter.enabled = true
                    rFilter.configure(
                        type = spec.filterType,
                        freqHz = spec.frequencyHz.toDouble(),
                        sampleRate = sr,
                        q = spec.q,
                        gainDb = rGainDb,
                    )
                }
            } else {
                rFilter.enabled = false
            }
        }
    }

    fun processPreFilters(sample: Float): Float {
        if (bypassed) return sample
        var y = primaryHighpass.process(sample)
        y = secondaryHighpass.process(y)
        return hissLowpass.process(y)
    }

    fun processEq(sample: Float): Float {
        if (bypassed) return sample
        var y = sample
        for (filter in eqFilters) {
            y = filter.process(y)
        }
        return y
    }

    fun processRightEq(sample: Float): Float {
        if (bypassed) return sample
        if (!perEarEqEnabled) return processEq(sample)
        var y = sample
        for (filter in rightEqFilters) {
            y = filter.process(y)
        }
        return y
    }

    fun processSample(sample: Float): Float = processEq(processPreFilters(sample))

    /**
     * Computes the 64-point log-spaced EQ response curve in dB ([-16, +16] dB) for visualization.
     */
    fun computeEqResponseCurveDb(
        sampleRate: Int,
        pointCount: Int = 64,
        minHz: Float = 70f,
        maxHz: Float = 8500f,
    ): FloatArray {
        val out = FloatArray(pointCount)
        if (bypassed) return out
        val sr = max(8000.0, sampleRate.toDouble())
        val ratio = (maxHz / minHz).toDouble()
        for (i in 0 until pointCount) {
            val t = i.toDouble() / max(1, pointCount - 1)
            val freq = minHz * ratio.pow(t)
            val omega = 2.0 * PI * freq / sr
            var magSq = 1.0
            for (filter in eqFilters) {
                magSq *= filter.magnitudeSquaredAt(omega)
            }
            val db = 10.0 * log10(max(1e-12, magSq))
            out[i] = db.toFloat().coerceIn(-16f, 16f)
        }
        return out
    }
}

/**
 * Pure helper for computing the visualizer EQ curve directly from [DspSettings] without audio state.
 */
fun computeStaticEqCurveDb(settings: DspSettings, sampleRate: Int = 48000): FloatArray {
    val chain = TableToneFilterChain()
    chain.configure(settings, sampleRate)
    return chain.computeEqResponseCurveDb(sampleRate)
}

/**
 * JVM-testable reference implementation of C++ `MultibandNoiseSuppressor` (TableTalkDsp.cpp):
 * Zero-lookahead 5-band LR4 phase-coherent crossover + IMCRA modulation-gated Wiener suppressor
 * + parallel transient silverware/clatter guard (TNR).
 */
class MultibandNoiseSuppressor {

    companion object {
        const val NUM_BANDS = 5
        const val MIN_WINDOWS = 8
        private const val LR_Q = 0.7071067811865476
        private val NOISE_CEIL_DB = floatArrayOf(-8f, -10f, -10f, -12f, -10f)
        private val MIN_GAIN_LOW_DB = floatArrayOf(-24f, -20f, -18f, -16f, -22f)
        private val MIN_GAIN_DEEP_DB = floatArrayOf(-32f, -28f, -26f, -24f, -30f)
        private val BASE_BETA = floatArrayOf(2.25f, 1.60f, 1.40f, 1.25f, 2.00f)
    }

    private val lp1600a = BiquadFilter()
    private val lp1600b = BiquadFilter()
    private val hp1600a = BiquadFilter()
    private val hp1600b = BiquadFilter()

    private val ap3800Low = BiquadFilter()
    private val ap650High = BiquadFilter()
    private val ap240High = BiquadFilter()
    private val ap240Mid = BiquadFilter()

    private val lp650a = BiquadFilter()
    private val lp650b = BiquadFilter()
    private val hp650a = BiquadFilter()
    private val hp650b = BiquadFilter()

    private val lp240a = BiquadFilter()
    private val lp240b = BiquadFilter()
    private val hp240a = BiquadFilter()
    private val hp240b = BiquadFilter()

    private val lp3800a = BiquadFilter()
    private val lp3800b = BiquadFilter()
    private val hp3800a = BiquadFilter()
    private val hp3800b = BiquadFilter()

    private var configuredRate = 0

    private val fastPower = FloatArray(NUM_BANDS) { 1e-8f }
    private val slowPower = FloatArray(NUM_BANDS) { 1e-8f }
    private val modPeak = FloatArray(NUM_BANDS) { 1e-4f }
    private val modValley = FloatArray(NUM_BANDS) { 1e-4f }
    private val noiseFloorDb = FloatArray(NUM_BANDS) { -62f }
    private val prevWienerGain = FloatArray(NUM_BANDS) { 1f }
    private val smoothGain = FloatArray(NUM_BANDS) { 1f }

    private val minWinDb = Array(NUM_BANDS) { FloatArray(MIN_WINDOWS) { -62f } }
    private val curWinPowSum = DoubleArray(NUM_BANDS)
    private var minWinIdx = 0
    private var minWinSampleCount = 0
    private var minWinLenSamples = 8640
    private var warmupSamples = 0
    private var warmupTargetSamples = 1920
    private var minInitDone = false

    private val bandsScratch = FloatArray(NUM_BANDS)
    private val modScratch = FloatArray(NUM_BANDS)
    private val bandDbScratch = FloatArray(NUM_BANDS)
    private val slowDbScratch = FloatArray(NUM_BANDS)
    private val snrPostScratch = FloatArray(NUM_BANDS)

    private val tnrFastEnv = FloatArray(2)
    private val tnrBaseEnv = FloatArray(2) { 1e-4f }
    private val tnrGain = FloatArray(2) { 1f }

    var lastSampleAttenLinear: Float = 1f
        private set
    var lastMaxCompRedDb: Float = 0f
        private set

    private val bandCompFastEnv = FloatArray(NUM_BANDS)
    private val bandCompSlowEnv = FloatArray(NUM_BANDS)
    private val bandWdrcGain = FloatArray(NUM_BANDS) { 1f }
    private val yBandScratch = FloatArray(NUM_BANDS)
    private var compFastAtk = 0f
    private var compFastRel = 0f
    private var compSlowAtk = 0f
    private var compSlowRel = 0f
    private var wdrcAtk = 0f
    private var wdrcRel = 0f

    private var powAtk = 0f
    private var powRel = 0f
    private var slowPowCoeff = 0f
    private var modFastCoeff = 0f
    private var modSlowCoeff = 0f
    private var noiseDownCoeff = 0f
    private var noiseUpStatStepDb = 0f
    private var noiseUpModStepDb = 0f
    private var noiseToneStepDb = 0f
    private var gainAtk = 0f
    private var gainRelLow = 0f
    private var gainRelDeep = 0f
    private var tnrFastAtk = 0f
    private var tnrFastRel = 0f
    private var tnrBaseCoeff = 0f
    private var tnrGainAtk = 0f
    private var tnrGainRel = 0f

    fun reset() {
        lp1600a.reset(); lp1600b.reset(); hp1600a.reset(); hp1600b.reset()
        ap3800Low.reset(); ap650High.reset(); ap240High.reset(); ap240Mid.reset()
        lp650a.reset(); lp650b.reset(); hp650a.reset(); hp650b.reset()
        lp240a.reset(); lp240b.reset(); hp240a.reset(); hp240b.reset()
        lp3800a.reset(); lp3800b.reset(); hp3800a.reset(); hp3800b.reset()

        for (i in 0 until NUM_BANDS) {
            fastPower[i] = 1e-8f
            slowPower[i] = 1e-8f
            modPeak[i] = 1e-4f
            modValley[i] = 1e-4f
            noiseFloorDb[i] = -62f
            prevWienerGain[i] = 1f
            smoothGain[i] = 1f
            bandCompFastEnv[i] = 0f
            bandCompSlowEnv[i] = 0f
            bandWdrcGain[i] = 1f
            curWinPowSum[i] = 0.0
            minWinDb[i].fill(-62f)
        }
        minWinIdx = 0
        minWinSampleCount = 0
        warmupSamples = 0
        minInitDone = false
        tnrFastEnv[0] = 0f; tnrFastEnv[1] = 0f
        tnrBaseEnv[0] = 1e-4f; tnrBaseEnv[1] = 1e-4f
        tnrGain[0] = 1f; tnrGain[1] = 1f
        lastSampleAttenLinear = 1f
    }

    fun configure(sampleRate: Int) {
        val safeRate = max(8000, sampleRate)
        if (safeRate == configuredRate) return
        configuredRate = safeRate
        reset()

        val sr = safeRate.toDouble()
        val f0 = min(240.0, sr * 0.10)
        val f1 = min(650.0, sr * 0.18)
        val f2 = min(1600.0, sr * 0.28)
        val f3 = min(3800.0, sr * 0.38)

        lp1600a.configure(FilterType.LOWPASS, f2, sr, LR_Q)
        lp1600b.configure(FilterType.LOWPASS, f2, sr, LR_Q)
        hp1600a.configure(FilterType.HIGHPASS, f2, sr, LR_Q)
        hp1600b.configure(FilterType.HIGHPASS, f2, sr, LR_Q)

        ap3800Low.configure(FilterType.ALLPASS, f3, sr, LR_Q)
        ap650High.configure(FilterType.ALLPASS, f1, sr, LR_Q)
        ap240High.configure(FilterType.ALLPASS, f0, sr, LR_Q)
        ap240Mid.configure(FilterType.ALLPASS, f0, sr, LR_Q)

        lp650a.configure(FilterType.LOWPASS, f1, sr, LR_Q)
        lp650b.configure(FilterType.LOWPASS, f1, sr, LR_Q)
        hp650a.configure(FilterType.HIGHPASS, f1, sr, LR_Q)
        hp650b.configure(FilterType.HIGHPASS, f1, sr, LR_Q)

        lp240a.configure(FilterType.LOWPASS, f0, sr, LR_Q)
        lp240b.configure(FilterType.LOWPASS, f0, sr, LR_Q)
        hp240a.configure(FilterType.HIGHPASS, f0, sr, LR_Q)
        hp240b.configure(FilterType.HIGHPASS, f0, sr, LR_Q)

        lp3800a.configure(FilterType.LOWPASS, f3, sr, LR_Q)
        lp3800b.configure(FilterType.LOWPASS, f3, sr, LR_Q)
        hp3800a.configure(FilterType.HIGHPASS, f3, sr, LR_Q)
        hp3800b.configure(FilterType.HIGHPASS, f3, sr, LR_Q)

        val srf = safeRate.toFloat()
        minWinLenSamples = max(1, (0.150f * srf).toInt())
        warmupTargetSamples = max(64, (0.040f * srf).toInt())
        powAtk = 1f - exp(-1f / max(1f, 0.003f * srf))
        powRel = 1f - exp(-1f / max(1f, 0.026f * srf))
        slowPowCoeff = 1f - exp(-1f / max(1f, 0.025f * srf))
        modFastCoeff = 1f - exp(-1f / max(1f, 0.006f * srf))
        modSlowCoeff = 1f - exp(-1f / max(1f, 0.130f * srf))
        noiseDownCoeff = 1f - exp(-1f / max(1f, 0.280f * srf))
        noiseUpStatStepDb = 16.0f / srf
        noiseUpModStepDb = 5.5f / srf
        noiseToneStepDb = 0.15f / srf
        gainAtk = 1f - exp(-1f / max(1f, 0.0025f * srf))
        gainRelLow = 1f - exp(-1f / max(1f, 0.044f * srf))
        gainRelDeep = 1f - exp(-1f / max(1f, 0.042f * srf))
        tnrFastAtk = 1f - exp(-1f / max(1f, 0.00025f * srf))
        tnrFastRel = 1f - exp(-1f / max(1f, 0.006f * srf))
        tnrBaseCoeff = 1f - exp(-1f / max(1f, 0.045f * srf))
        tnrGainAtk = 1f - exp(-1f / max(1f, 0.0003f * srf))
        tnrGainRel = 1f - exp(-1f / max(1f, 0.028f * srf))
        compFastAtk = 1f - exp(-1f / max(1f, 0.00005f * srf))
        compFastRel = 1f - exp(-1f / max(1f, 0.016f * srf))
        compSlowAtk = 1f - exp(-1f / max(1f, 0.085f * srf))
        compSlowRel = 1f - exp(-1f / max(1f, 0.140f * srf))
        wdrcAtk = 1f - exp(-1f / max(1f, 0.008f * srf))
        wdrcRel = 1f - exp(-1f / max(1f, 0.025f * srf))
    }

    fun splitBands(input: Float, outBands: FloatArray) {
        val lp2 = lp1600b.process(lp1600a.process(input))
        val hp2 = hp1600b.process(hp1600a.process(input))

        val lowMid = ap3800Low.process(lp2)
        val subLow = lp650b.process(lp650a.process(lowMid))
        val band2Raw = hp650b.process(hp650a.process(lowMid))

        outBands[0] = lp240b.process(lp240a.process(subLow))
        outBands[1] = hp240b.process(hp240a.process(subLow))
        outBands[2] = ap240Mid.process(band2Raw)

        val high = ap240High.process(ap650High.process(hp2))
        outBands[3] = lp3800b.process(lp3800a.process(high))
        outBands[4] = hp3800b.process(hp3800a.process(high))
    }

    fun processSample(
        input: Float,
        nrFrac: Float,
        isDeepNoise: Boolean,
        enableSuppression: Boolean = true,
        compressorPercent: Int = 0,
        wdrcEnabled: Boolean = false,
        preGainLin: Float = 1f,
    ): Float {
        splitBands(input, bandsScratch)

        var sumBandDb = 0f
        for (k in 0 until NUM_BANDS) {
            val b = bandsScratch[k]
            val pInst = b * b + 1e-12f
            if (!fastPower[k].isFinite()) fastPower[k] = 1e-8f
            if (!slowPower[k].isFinite()) slowPower[k] = 1e-8f
            fastPower[k] += (if (pInst > fastPower[k]) powAtk else powRel) * (pInst - fastPower[k])
            slowPower[k] += slowPowCoeff * (pInst - slowPower[k])

            val env = sqrt(fastPower[k])
            if (!modPeak[k].isFinite()) modPeak[k] = 1e-4f
            if (!modValley[k].isFinite()) modValley[k] = 1e-4f
            modPeak[k] += (if (env > modPeak[k]) modFastCoeff else modSlowCoeff) * (env - modPeak[k])
            modValley[k] += (if (env < modValley[k]) modFastCoeff else modSlowCoeff) * (env - modValley[k])

            modScratch[k] = ((modPeak[k] - modValley[k]) / (modPeak[k] + 1e-6f)).coerceIn(0f, 1f)

            bandDbScratch[k] = (10f * log10(max(1e-10f, fastPower[k]))).coerceIn(-88f, 0f)
            slowDbScratch[k] = (10f * log10(max(1e-10f, slowPower[k]))).coerceIn(-88f, 0f)
            sumBandDb += bandDbScratch[k]
            if (minInitDone) {
                curWinPowSum[k] += pInst.toDouble()
            }
        }

        if (!minInitDone) {
            warmupSamples++
            if (warmupSamples >= warmupTargetSamples) {
                minInitDone = true
                for (k in 0 until NUM_BANDS) {
                    curWinPowSum[k] = 0.0
                    minWinDb[k].fill(slowDbScratch[k])
                }
                minWinSampleCount = 0
            }
        } else {
            minWinSampleCount++
            if (minWinSampleCount >= minWinLenSamples) {
                minWinSampleCount = 0
                minWinIdx = (minWinIdx + 1) % MIN_WINDOWS
                for (k in 0 until NUM_BANDS) {
                    val meanPow = max(1e-10, curWinPowSum[k] / minWinLenSamples.toDouble())
                    minWinDb[k][minWinIdx] = (10.0 * log10(meanPow)).toFloat().coerceIn(-88f, 0f)
                    curWinPowSum[k] = 0.0
                }
            }
        }

        for (k in 0 until NUM_BANDS) {
            if (!noiseFloorDb[k].isFinite()) noiseFloorDb[k] = -62f

            var minStatDb = slowDbScratch[k]
            if (minInitDone) {
                var m0 = Float.MAX_VALUE
                var m1 = Float.MAX_VALUE
                for (w in 0 until MIN_WINDOWS) {
                    val v = minWinDb[k][w]
                    if (v < m0) {
                        m1 = m0; m0 = v
                    } else if (v < m1) {
                        m1 = v
                    }
                }
                minStatDb = m1
            }

            var maxOtherBandDb = -88f
            for (j in 0 until NUM_BANDS) {
                if (j != k && bandDbScratch[j] > maxOtherBandDb) {
                    maxOtherBandDb = bandDbScratch[j]
                }
            }
            val isSustainedTone = (bandDbScratch[k] > -48f) &&
                (((bandDbScratch[k] - maxOtherBandDb) > 11.5f) || ((k in 1..3) && (modScratch[k] < 0.06f)))
            val modFactor = 1f - (modScratch[k] / 0.58f).coerceIn(0f, 1f)
            val biasDb = if (isDeepNoise) (2.9f + 1.2f * modFactor) else (2.2f + 1.2f * modFactor)

            if (bandDbScratch[k] < noiseFloorDb[k]) {
                noiseFloorDb[k] += noiseDownCoeff * (bandDbScratch[k] - noiseFloorDb[k])
            } else if (isSustainedTone) {
                val step = if (modScratch[k] < 0.22f) noiseToneStepDb else noiseUpModStepDb * 0.03f
                noiseFloorDb[k] = min(bandDbScratch[k], noiseFloorDb[k] + step)
            } else {
                val targetFloor = min(bandDbScratch[k], minStatDb + biasDb)
                if (targetFloor > noiseFloorDb[k]) {
                    val step = if (modScratch[k] < 0.50f) noiseUpStatStepDb else noiseUpModStepDb
                    noiseFloorDb[k] = min(targetFloor, noiseFloorDb[k] + step)
                } else if (modScratch[k] < 0.42f) {
                    noiseFloorDb[k] = min(bandDbScratch[k], noiseFloorDb[k] + noiseUpStatStepDb * 0.35f)
                }
            }
            noiseFloorDb[k] = noiseFloorDb[k].coerceIn(-82f, NOISE_CEIL_DB[k])

            val noiseLin = 10.0.pow(noiseFloorDb[k] * 0.1).toFloat()
            snrPostScratch[k] = max(0f, fastPower[k] / max(1e-10f, noiseLin))
        }

        var g0 = 1f
        var g1 = 1f
        var g2 = 1f
        var g3 = 1f
        var g4 = 1f

        if (enableSuppression) {
            val mod0 = (modScratch[0] / 0.35f).coerceIn(0f, 1f)
            val coreSnrLin =
                0.15f * snrPostScratch[0] * mod0 +
                    0.35f * snrPostScratch[1] +
                    0.30f * snrPostScratch[2] +
                    0.20f * snrPostScratch[3]
            val coreSnrDb = 10f * log10(max(1f, coreSnrLin))
            val coreMod = max(modScratch[1], max(modScratch[2], modScratch[3]))
            val voicePresence = ((coreSnrDb - 2.6f) / 7.0f * (0.30f + 0.70f * (coreMod / 0.35f).coerceIn(0f, 1f)))
                .coerceIn(0f, 1f)

            val modeBetaScale = if (isDeepNoise) 1.38f else 1.0f
            val gainRel = if (isDeepNoise) gainRelDeep else gainRelLow

            for (k in 0 until NUM_BANDS) {
                val gamma = max(0f, snrPostScratch[k] - 1f)
                val xi = 0.85f * (prevWienerGain[k] * prevWienerGain[k]) * max(0f, snrPostScratch[k] - 0.5f) +
                    0.15f * gamma

                val bandSnrDb = 10f * log10(max(1f, snrPostScratch[k]))
                val bandSpp = (((bandSnrDb - 2.4f) / 6.5f).coerceIn(0f, 1f) * 0.65f + 0.35f * voicePresence)
                    .coerceIn(0f, 1f)
                var modRelief = 1f - 0.52f * modScratch[k]
                if (k == 1 || k == 4) {
                    modRelief *= (1f - 0.28f * voicePresence)
                }
                val babbleBoost = if (isDeepNoise) (1f + 1.75f * (1f - bandSpp)) else (1f + 1.25f * (1f - bandSpp))
                val beta = max(0.05f, BASE_BETA[k] * nrFrac * modeBetaScale * modRelief * babbleBoost)
                val wiener = if (xi > 1e-6f) (xi / (xi + beta)) else 0f

                val maxCutDb = (if (isDeepNoise) MIN_GAIN_DEEP_DB[k] else MIN_GAIN_LOW_DB[k]) * nrFrac
                val minGainLin = 10.0.pow((maxCutDb / 20f).toDouble()).toFloat()
                val targetGain = minGainLin + (1f - minGainLin) * wiener
                prevWienerGain[k] = targetGain.coerceIn(minGainLin, 1f)

                if (!smoothGain[k].isFinite()) smoothGain[k] = 1f
                val coeff = if (targetGain > smoothGain[k]) gainAtk else gainRel
                smoothGain[k] += coeff * (targetGain - smoothGain[k])
            }

            val coreEnv = sqrt(fastPower[2])
            for (t in 0 until 2) {
                val bandIdx = t + 3
                val absB = abs(bandsScratch[bandIdx])
                if (!tnrFastEnv[t].isFinite()) tnrFastEnv[t] = 0f
                if (!tnrBaseEnv[t].isFinite()) tnrBaseEnv[t] = 1e-4f
                tnrFastEnv[t] += (if (absB > tnrFastEnv[t]) tnrFastAtk else tnrFastRel) * (absB - tnrFastEnv[t])
                tnrBaseEnv[t] += tnrBaseCoeff * (absB - tnrBaseEnv[t])

                val ratio = tnrFastEnv[t] / max(1e-4f, tnrBaseEnv[t])
                val thresh = if (t == 1) 4.2f else 5.5f
                var tnrTarget = 1f
                if (ratio > thresh && tnrFastEnv[t] > 0.025f) {
                    val sharpExcess = ((ratio - thresh) / thresh).coerceIn(0f, 1f)
                    val hfDominance = if (t == 1) {
                        (tnrFastEnv[1] / (coreEnv * 0.6f + 0.01f)).coerceIn(0.35f, 1f)
                    } else {
                        0.75f
                    }
                    val maxClatterCutDb = (if (isDeepNoise) -16f else -10f) * nrFrac * sharpExcess * hfDominance
                    tnrTarget = 10.0.pow((maxClatterCutDb / 20f).toDouble()).toFloat()
                }
                if (!tnrGain[t].isFinite()) tnrGain[t] = 1f
                val tnrCoeff = if (tnrTarget < tnrGain[t]) tnrGainAtk else tnrGainRel
                tnrGain[t] += tnrCoeff * (tnrTarget - tnrGain[t])
            }

            g0 = smoothGain[0]
            g1 = smoothGain[1]
            g2 = smoothGain[2]
            g3 = smoothGain[3] * tnrGain[0]
            g4 = smoothGain[4] * tnrGain[1]

            val num = fastPower[0].toDouble() * g0 +
                fastPower[1].toDouble() * g1 +
                fastPower[2].toDouble() * g2 +
                fastPower[3].toDouble() * g3 +
                fastPower[4].toDouble() * g4
            val den = fastPower[0].toDouble() +
                fastPower[1].toDouble() +
                fastPower[2].toDouble() +
                fastPower[3].toDouble() +
                fastPower[4].toDouble() + 1e-12
            lastSampleAttenLinear = (num / den).toFloat().coerceIn(1e-3f, 1f)
        } else {
            lastSampleAttenLinear = 1f
        }

        val compPct = compressorPercent.coerceIn(0, 100)
        val compFrac = compPct.toFloat() / 100f
        val compThreshDb = -6.2f - 11.6f * compFrac
        val compRatio = 2.0f + 18.0f * compFrac
        val compSlope = 1f - (1f / compRatio)
        val gainDbOffset = 20f * log10(max(1e-3f, preGainLin))
        var maxCompRed = 0f

        for (k in 0 until NUM_BANDS) {
            val g = when (k) {
                0 -> g0
                1 -> g1
                2 -> g2
                3 -> g3
                else -> g4
            }
            var yBand = bandsScratch[k] * g

            if (wdrcEnabled) {
                val envDb = bandDbScratch[k] + gainDbOffset
                val active = if (!enableSuppression) {
                    envDb > -62f && (modScratch[k] > 0.08f || envDb > -52f)
                } else {
                    snrPostScratch[k] > 1.8f
                }
                var targetWdrc = 1f
                if (k >= 1 && active && envDb > -62f && envDb < -22f) {
                    val liftFrac = ((-22f - envDb) / 24f).coerceIn(0f, 1f)
                    val maxLiftDb = if (k >= 3) 6.5f else 4.2f
                    targetWdrc = 10.0.pow(((maxLiftDb * liftFrac) / 20f).toDouble()).toFloat()
                }
                if (!bandWdrcGain[k].isFinite()) bandWdrcGain[k] = 1f
                val wCoeff = if (targetWdrc > bandWdrcGain[k]) wdrcRel else wdrcAtk
                bandWdrcGain[k] += wCoeff * (targetWdrc - bandWdrcGain[k])
                yBand *= bandWdrcGain[k]
            } else {
                bandWdrcGain[k] += wdrcAtk * (1f - bandWdrcGain[k])
            }

            if (compPct > 0) {
                val absB = abs(yBand) * preGainLin
                if (!bandCompSlowEnv[k].isFinite()) bandCompSlowEnv[k] = 0f
                if (!bandCompFastEnv[k].isFinite()) bandCompFastEnv[k] = 0f
                val slowIn = min(absB, bandCompSlowEnv[k] * 2.5f + 0.04f)
                bandCompSlowEnv[k] += (if (slowIn > bandCompSlowEnv[k]) compSlowAtk else compSlowRel) * (slowIn - bandCompSlowEnv[k])
                val fastTarget = max(absB, bandCompSlowEnv[k])
                bandCompFastEnv[k] += (if (fastTarget > bandCompFastEnv[k]) compFastAtk else compFastRel) * (fastTarget - bandCompFastEnv[k])
            } else {
                bandCompSlowEnv[k] = 0f
                bandCompFastEnv[k] = 0f
            }
            yBandScratch[k] = yBand
        }

        var ySum = 0f
        if (compPct > 0) {
            val threshLin = 10.0.pow((compThreshDb / 20.0)).toFloat()
            for (k in 0 until NUM_BANDS) {
                val leftEnv = if (k > 0) bandCompFastEnv[k - 1] else 0f
                val rightEnv = if (k < NUM_BANDS - 1) bandCompFastEnv[k + 1] else 0f
                val coupledNeighbor = max(0.58f * leftEnv, 0.30f * rightEnv)
                val effEnv = if (bandCompFastEnv[k] > threshLin * 0.70f) {
                    max(bandCompFastEnv[k], coupledNeighbor)
                } else {
                    bandCompFastEnv[k]
                }
                val envDb = 20f * log10(max(1e-6f, effEnv))
                val overDb = envDb - compThreshDb
                val redDb = when {
                    overDb <= -1f -> 0f
                    overDb < 1f -> {
                        val knee = overDb + 1f
                        compSlope * 2.10f * (knee * knee) * 0.25f
                    }
                    else -> min(24f, compSlope * 2.10f * overDb)
                }
                if (redDb > 0f) {
                    if (redDb > maxCompRed) maxCompRed = redDb
                    yBandScratch[k] *= 10.0.pow((-redDb / 20.0)).toFloat()
                }
                ySum += yBandScratch[k]
            }
        } else {
            for (k in 0 until NUM_BANDS) {
                ySum += yBandScratch[k]
            }
        }
        lastMaxCompRedDb = maxCompRed
        return ySum
    }

    fun getSpeechNoiseFloorDb(): Float = 0.5f * (noiseFloorDb[2] + noiseFloorDb[3])
}

/**
 * JVM-testable reference implementation of C++ `FeedbackHowlGuard`:
 * zero-lookahead narrowband howl/squeak notch guard for sustained (> 65 ms) tones >= 1.8 kHz.
 */
class FeedbackHowlGuard {

    private val hpf1600 = BiquadFilter()
    private val lpf1200 = BiquadFilter()
    private val notch = BiquadFilter()

    private var configuredRate = 0
    private var holdThreshSamples = 3120
    private var holdSamples = 0
    private var halfPeriodSamples = 0
    private var reconfigCooldown = 0
    private var wasHowlActive = false

    private var prevHf = 0f
    private var avgHalfPeriod = 12f
    private var notchFreqHz = 4000.0

    private var hfEnv = 0f
    private var midEnv = 0f
    private var hfPeak = 1e-4f
    private var hfValley = 1e-4f
    private var notchMix = 0f

    private var envAtk = 0f
    private var envRel = 0f
    private var modFast = 0f
    private var modSlowPeak = 0f
    private var modSlowValley = 0f
    private var mixAtk = 0f
    private var mixRel = 0f

    fun reset() {
        hpf1600.reset()
        lpf1200.reset()
        notch.reset()
        holdSamples = 0
        halfPeriodSamples = 0
        reconfigCooldown = 0
        wasHowlActive = false
        prevHf = 0f
        avgHalfPeriod = 12f
        notchFreqHz = 4000.0
        hfEnv = 0f
        midEnv = 0f
        hfPeak = 1e-4f
        hfValley = 1e-4f
        notchMix = 0f
    }

    fun configure(sampleRate: Int) {
        val safeRate = max(8000, sampleRate)
        if (safeRate == configuredRate) return
        configuredRate = safeRate
        reset()

        val sr = safeRate.toDouble()
        hpf1600.configure(FilterType.HIGHPASS, min(1600.0, sr * 0.30), sr, q = 0.707)
        lpf1200.configure(FilterType.LOWPASS, min(1200.0, sr * 0.22), sr, q = 0.707)
        notch.configure(FilterType.PEAKING, min(4000.0, sr * 0.42), sr, q = 3.5, gainDb = -20.0)

        val srf = safeRate.toFloat()
        holdThreshSamples = max(64, (0.055f * srf).toInt())
        envAtk = 1f - exp(-1f / max(1f, 0.004f * srf))
        envRel = 1f - exp(-1f / max(1f, 0.025f * srf))
        modFast = 1f - exp(-1f / max(1f, 0.006f * srf))
        modSlowPeak = 1f - exp(-1f / max(1f, 0.090f * srf))
        modSlowValley = 1f - exp(-1f / max(1f, 0.035f * srf))
        mixAtk = 1f - exp(-1f / max(1f, 0.015f * srf))
        mixRel = 1f - exp(-1f / max(1f, 0.500f * srf))
    }

    fun processSample(input: Float): Float {
        val safeIn = if (input.isFinite()) input else 0f
        val hf = hpf1600.process(safeIn)
        val mid = lpf1200.process(safeIn)

        val absHf = abs(hf)
        val absMid = abs(mid)
        if (!hfEnv.isFinite()) hfEnv = 0f
        if (!midEnv.isFinite()) midEnv = 0f
        hfEnv += (if (absHf > hfEnv) envAtk else envRel) * (absHf - hfEnv)
        midEnv += (if (absMid > midEnv) envAtk else envRel) * (absMid - midEnv)

        if (!hfPeak.isFinite()) hfPeak = 1e-4f
        if (!hfValley.isFinite()) hfValley = 1e-4f
        hfPeak += (if (hfEnv > hfPeak) modFast else modSlowPeak) * (hfEnv - hfPeak)
        hfValley += (if (hfEnv < hfValley) modFast else modSlowValley) * (hfEnv - hfValley)
        val hfMod = ((hfPeak - hfValley) / (hfPeak + 1e-6f)).coerceIn(0f, 1f)

        val maxHalf = max(4, configuredRate / 1800)
        halfPeriodSamples = min(configuredRate, halfPeriodSamples + 1)
        if ((prevHf <= 0f && hf > 0f) || (prevHf >= 0f && hf < 0f)) {
            if (halfPeriodSamples in 2..maxHalf) {
                avgHalfPeriod += 0.12f * (halfPeriodSamples.toFloat() - avgHalfPeriod)
            }
            halfPeriodSamples = 0
        }
        prevHf = hf

        val instantTrigger = (hfEnv > 0.10f) && (hfEnv > midEnv * 1.8f) && (hfMod < 0.10f)
        if (instantTrigger) {
            holdSamples = min(holdThreshSamples + configuredRate, holdSamples + 1)
        } else if ((hfEnv < 0.06f) || (hfMod > 0.18f) || (hfEnv < midEnv * 1.25f)) {
            holdSamples = max(0, holdSamples - 2)
        }

        val howlActive = holdSamples >= holdThreshSamples
        if (reconfigCooldown > 0) reconfigCooldown--

        val sr = max(8000, configuredRate).toDouble()
        val maxNotchHz = min(8000.0, sr * 0.42)
        val estFreq = (sr / (2.0 * max(2f, avgHalfPeriod))).coerceIn(1800.0, maxNotchHz)

        if (howlActive) {
            if (!wasHowlActive || (reconfigCooldown <= 0 && abs(estFreq - notchFreqHz) > notchFreqHz * 0.08)) {
                notchFreqHz = estFreq
                notch.configure(FilterType.PEAKING, notchFreqHz, sr, q = 3.5, gainDb = -20.0)
                reconfigCooldown = max(64, (0.025f * configuredRate.toFloat()).toInt())
            }
        }
        wasHowlActive = howlActive

        val mixTarget = if (howlActive) 1f else 0f
        notchMix = (notchMix + (if (mixTarget > notchMix) mixAtk else mixRel) * (mixTarget - notchMix))
            .coerceIn(0f, 1f)

        if (notchMix <= 1e-4f) {
            return safeIn
        }
        val notched = notch.process(safeIn)
        return safeIn + notchMix * (notched * 0.55f - safeIn)
    }
}

/**
 * Tunable headphone active noise canceller (ANC) matching C++ AdaptiveAncCanceller bit-for-bit.
 */
class AdaptiveAncCanceller {

    companion object {
        const val TAP_COUNT = 40
        const val IR_TAPS = 32
        const val HIST_SIZE = 256
        const val DIRECT_DELAY_SIZE = 2048
    }

    private val bandLpf = BiquadFilter()
    private var configuredRate = 0
    private var configuredCutoff = 0.0f
    private var decimFactor = 16
    private var decimCount = 0
    private var decimAccum = 0.0f

    private var dcR = 0.999
    private var dcPrevX = 0.0
    private var dcPrevY = 0.0

    private var allpassC = 0.0
    private var apPrevX = 0.0
    private var apPrevY = 0.0

    private var reconAlpha = 0.1f
    private var reconState = 0.0f
    private var subBassAlpha = 0.01f
    private var subBassState = 0.0f
    private var gainSmoothCoeff = 0.002f
    private var curGain = 0.0f
    private var gainInitialized = false
    private var pipelineLagSec = 0.001f

    private var prevPredSub = 0.0f
    private var currPredSub = 0.0f
    private var refPow = 1e-6f
    private var smoothInPow = 1e-8f
    private var smoothErrPow = 1e-8f
    var lockGainDb = 0.0f
        private set

    private var useSecondaryIr = false
    private val secondaryIr = FloatArray(IR_TAPS).apply { this[0] = 1.0f }
    private var histWrite = 0
    private val hist = FloatArray(HIST_SIZE)
    private val fxHist = FloatArray(HIST_SIZE)
    private val weights = FloatArray(TAP_COUNT)
    private val uScratch = FloatArray(TAP_COUNT)
    private val uDelScratch = FloatArray(IR_TAPS)

    private var directWrite = 0
    private val directDelay = FloatArray(DIRECT_DELAY_SIZE)

    fun reset() {
        bandLpf.reset()
        decimCount = 0
        decimAccum = 0.0f
        dcPrevX = 0.0
        dcPrevY = 0.0
        apPrevX = 0.0
        apPrevY = 0.0
        reconState = 0.0f
        subBassState = 0.0f
        curGain = 0.0f
        gainInitialized = false
        prevPredSub = 0.0f
        currPredSub = 0.0f
        refPow = 1e-6f
        smoothInPow = 1e-8f
        smoothErrPow = 1e-8f
        lockGainDb = 0.0f
        histWrite = 0
        hist.fill(0.0f)
        fxHist.fill(0.0f)
        weights.fill(0.0f)
        directWrite = 0
        directDelay.fill(0.0f)
    }

    fun setSecondaryPath(calibrated: Boolean, ir: List<Float>) {
        if (!calibrated || ir.size < IR_TAPS) {
            if (useSecondaryIr) {
                useSecondaryIr = false
                secondaryIr.fill(0.0f)
                secondaryIr[0] = 1.0f
                fxHist.fill(0.0f)
                weights.fill(0.0f)
            }
            return
        }
        var changed = !useSecondaryIr
        for (i in 0 until IR_TAPS) {
            val raw = ir[i]
            val v = if (raw.isFinite()) raw.coerceIn(-4.0f, 4.0f) else 0.0f
            if (abs(v - secondaryIr[i]) > 1e-5f) {
                changed = true
            }
            secondaryIr[i] = v
        }
        useSecondaryIr = true
        if (changed) {
            fxHist.fill(0.0f)
            weights.fill(0.0f)
        }
    }

    fun configure(sampleRate: Int, cutoffHz: Float) {
        val safeRate = max(8000, sampleRate)
        val clampedCutoff = cutoffHz.coerceIn(80.0f, 600.0f)
        val sr = safeRate.toDouble()
        val srf = safeRate.toFloat()

        if (safeRate != configuredRate) {
            reset()
            configuredRate = safeRate
            decimFactor = max(1, (safeRate + 1500) / 3000)
            dcR = exp(-2.0 * PI * 5.0 / sr)
            reconAlpha = 1.0f - exp(-2.0f * PI.toFloat() * 900.0f / srf)
            subBassAlpha = 1.0f - exp(-2.0f * PI.toFloat() * 110.0f / srf)
            gainSmoothCoeff = 1.0f - exp(-1.0f / max(1.0f, 0.012f * srf))
            configuredCutoff = -1.0f
        }

        if (abs(clampedCutoff - configuredCutoff) > 0.5f) {
            configuredCutoff = clampedCutoff
            bandLpf.configure(FilterType.LOWPASS, clampedCutoff.toDouble(), sr, 0.70710678)
            val fc = sqrt(55.0 * clampedCutoff.toDouble())
            val t = tan(PI * min(fc, sr * 0.40) / sr)
            allpassC = (t - 1.0) / (t + 1.0)
            val tauLpf = 1.41421356f / (2.0f * PI.toFloat() * clampedCutoff)
            val tauRecon = (1.5f * (decimFactor - 1).toFloat()) / srf + (1.0f / (2.0f * PI.toFloat() * 900.0f))
            pipelineLagSec = tauLpf + tauRecon
        }
    }

    fun processSample(
        input: Float,
        enabled: Boolean,
        mode: Int,
        targetGain: Float,
        delayMs: Float,
        cosPhi: Float,
        sinPhi: Float,
    ): Float {
        if (!enabled && curGain < 1e-5f) {
            gainInitialized = false
            lockGainDb = 0.0f
            return 0.0f
        }

        if (!gainInitialized || !curGain.isFinite()) {
            curGain = targetGain
            gainInitialized = true
        }

        val x = if (input.isFinite()) input.toDouble() else 0.0
        var dc = x - dcPrevX + dcR * dcPrevY
        if (!dc.isFinite()) dc = 0.0
        dcPrevX = x
        dcPrevY = dc

        val bandLimited = bandLpf.process(dc.toFloat())

        decimAccum += bandLimited
        decimCount++
        if (decimCount >= decimFactor) {
            val subSample = decimAccum / decimFactor.toFloat()
            decimAccum = 0.0f
            decimCount = 0

            val histMask = HIST_SIZE - 1
            hist[histWrite and histMask] = subSample

            val subRate = configuredRate.toFloat() / decimFactor.toFloat()
            val totalLeadSec = delayMs.coerceIn(0.0f, 25.0f) * 0.001f + pipelineLagSec
            val lagSub = (totalLeadSec * subRate).coerceIn(1.0f, 120.0f)
            val dInt = lagSub.toInt()
            val frac = lagSub - dInt.toFloat()

            var predNow = 0.0f
            var norm = 1e-5f
            if (useSecondaryIr) {
                for (m in 0 until IR_TAPS) {
                    val baseIdx = histWrite - dInt - m
                    uDelScratch[m] = (1.0f - frac) * hist[baseIdx and histMask] +
                        frac * hist[(baseIdx - 1) and histMask]
                }
                var xfNow = 0.0f
                for (m in 0 until IR_TAPS) {
                    xfNow += secondaryIr[m] * uDelScratch[m]
                }
                fxHist[histWrite and histMask] = xfNow.coerceIn(-4.0f, 4.0f)
                for (k in 0 until TAP_COUNT) {
                    val uk = fxHist[(histWrite - k) and histMask]
                    uScratch[k] = uk
                    predNow += weights[k] * uk
                    norm += uk * uk
                }
            } else {
                for (k in 0 until TAP_COUNT) {
                    val baseIdx = histWrite - dInt - k
                    val uk = (1.0f - frac) * hist[baseIdx and histMask] +
                        frac * hist[(baseIdx - 1) and histMask]
                    uScratch[k] = uk
                    predNow += weights[k] * uk
                    norm += uk * uk
                }
            }

            val err = subSample - predNow
            val pSub = subSample * subSample
            refPow += 0.02f * (pSub - refPow)

            if (pSub <= 8.0f * refPow + 1e-4f) {
                val mu = (if (useSecondaryIr) 0.14f else 0.12f) / norm
                val wClamp = if (useSecondaryIr) 4.0f else 2.0f
                for (k in 0 until TAP_COUNT) {
                    weights[k] = (weights[k] * 0.99985f + mu * err * uScratch[k]).coerceIn(-wClamp, wClamp)
                }
            }

            var predFuture = 0.0f
            for (k in 0 until TAP_COUNT) {
                predFuture += weights[k] * hist[(histWrite - k) and histMask]
            }
            predFuture = predFuture.coerceIn(-1.5f, 1.5f)

            smoothInPow += 0.05f * (pSub - smoothInPow)
            smoothErrPow += 0.05f * ((err * err) - smoothErrPow)
            lockGainDb = if (smoothInPow > 1e-7f) {
                (10.0f * log10(max(1e-9f, smoothInPow) / max(1e-9f, smoothErrPow))).coerceIn(0.0f, 26.0f)
            } else {
                0.0f
            }

            prevPredSub = currPredSub
            currPredSub = predFuture
            histWrite++
        }

        val interpFrac = (decimCount + 1).toFloat() / decimFactor.toFloat()
        val interpSample = prevPredSub + interpFrac * (currPredSub - prevPredSub)
        reconState += reconAlpha * (interpSample - reconState)
        if (!reconState.isFinite()) reconState = 0.0f

        val delayMask = DIRECT_DELAY_SIZE - 1
        directDelay[directWrite and delayMask] = bandLimited
        val delaySamples = delayMs.coerceIn(0.0f, 25.0f) * 0.001f * configuredRate.toFloat()
        val d0 = delaySamples.toInt()
        val dFrac = delaySamples - d0.toFloat()
        val directWave = directDelay[(directWrite - d0) and delayMask] * (1.0f - dFrac) +
            directDelay[(directWrite - d0 - 1) and delayMask] * dFrac
        directWrite++

        subBassState += subBassAlpha * (bandLimited - subBassState)
        if (!subBassState.isFinite()) subBassState = 0.0f

        val targetWave = when (mode) {
            1 -> directWave
            2 -> 0.72f * reconState + 0.28f * subBassState
            else -> reconState
        }

        val tw = targetWave.toDouble()
        var q = allpassC * tw + apPrevX - allpassC * apPrevY
        if (!q.isFinite()) q = 0.0
        if (abs(q) < 1e-20) q = 0.0
        apPrevX = tw
        apPrevY = q

        val phaseAligned = targetWave * cosPhi + q.toFloat() * sinPhi

        curGain += gainSmoothCoeff * (targetGain - curGain)
        var anti = -phaseAligned * curGain
        val absA = abs(anti)
        if (absA > 0.45f) {
            val sgn = if (anti >= 0.0f) 1.0f else -1.0f
            anti = sgn * (0.45f + 0.20f * tanh((absA - 0.45f) / 0.20f))
        }
        return if (anti.isFinite()) anti else 0.0f
    }
}
