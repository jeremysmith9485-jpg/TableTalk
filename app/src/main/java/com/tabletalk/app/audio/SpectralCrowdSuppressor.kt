package com.tabletalk.app.audio

import com.tabletalk.app.model.FilterType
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

/**
 * Low-delay (95 samples = 1.98 ms @ 48 kHz) zero-padded linear-convolution STFT spectral crowd-noise
 * suppressor (96-sample symmetric sqrt(Hann) window, 32-sample hop, 256-pt FFT -> 129 bins) using
 * 8-window percentile Minimum Statistics + Conditional IMCRA + Spectral-Contrast/Flatness foreground
 * detection + OM-LSA gain + parallel 0-ms high-band TNR clatter guard.
 *
 * Mirrors C++ `SpectralCrowdSuppressor` in `TableTalkDsp.cpp` with zero per-sample allocations.
 */
class SpectralCrowdSuppressor {

    companion object {
        const val FFT_SIZE = 256
        const val NUM_BINS = FFT_SIZE / 2 + 1
        const val WIN_LEN = 96
        const val HOP = 32
        const val MIN_WINDOWS = 8
    }

    private var configuredRate = 0

    private val anaWin = FloatArray(WIN_LEN)
    private val synWin = FloatArray(WIN_LEN)
    private val gMinBin = FloatArray(NUM_BINS)

    private val bitRev = IntArray(FFT_SIZE)
    private val twiddleRe = FloatArray(FFT_SIZE / 2)
    private val twiddleIm = FloatArray(FFT_SIZE / 2)

    private val inRing = FloatArray(WIN_LEN)
    private var inWritePos = 0
    private val outOverlap = FloatArray(WIN_LEN)
    private var hopCounter = 0

    private val fftRe = FloatArray(FFT_SIZE)
    private val fftIm = FloatArray(FFT_SIZE)
    private val framePow = FloatArray(NUM_BINS)
    private val fastPsd = FloatArray(NUM_BINS) { 1e-10f }
    private val slowPsd = FloatArray(NUM_BINS) { 1e-10f }
    private val noisePsd = FloatArray(NUM_BINS) { 1e-7f }
    private val curWinMin = FloatArray(NUM_BINS) { 1e-7f }
    private val minWin = Array(NUM_BINS) { FloatArray(MIN_WINDOWS) { 1e-7f } }
    private val prevGain = FloatArray(NUM_BINS) { 1f }
    private val prevGamma = FloatArray(NUM_BINS) { 1f }
    private val rawGain = FloatArray(NUM_BINS) { 1f }

    private var minWinIdx = 0
    private var minWinFrameCount = 0
    private var minWinLenFrames = 262
    private var warmupFrames = 0
    private var psdInitDone = false

    private var powNorm = 1e-4f
    private var fastPsdCoeff = 0.15f
    private var slowPsdCoeff = 0.03f
    private var noiseDownCoeff = 0.10f
    private var noiseUpBaseCoeff = 0.004f
    private var minPullCoeff = 0.003f
    private var xiAlpha = 0.980f
    private var vocalBinLo = 1
    private var vocalBinHi = 22
    private var lastAvgAttenLinear = 1f
    private var lastSpeechNoiseFloorDb = -62f

    // Parallel 0-ms high-band TNR clatter guard (catches sharp silverware/dish transients)
    private val tnrHpf = BiquadFilter()
    private var tnrFastEnv = 0f
    private var tnrBaseEnv = 1e-4f
    private var tnrGain = 1f
    private var tnrFastAtk = 0f
    private var tnrFastRel = 0f
    private var tnrBaseCoeff = 0f
    private var tnrGainAtk = 0f
    private var tnrGainRel = 0f

    var lastSampleAttenLinear: Float = 1f
        private set

    fun reset() {
        inRing.fill(0f)
        inWritePos = 0
        outOverlap.fill(0f)
        hopCounter = 0
        for (k in 0 until NUM_BINS) {
            framePow[k] = 0f
            fastPsd[k] = 1e-10f
            slowPsd[k] = 1e-10f
            noisePsd[k] = 1e-7f
            curWinMin[k] = 1e-7f
            minWin[k].fill(1e-7f)
            prevGain[k] = 1f
            prevGamma[k] = 1f
            rawGain[k] = 1f
        }
        minWinIdx = 0
        minWinFrameCount = 0
        warmupFrames = 0
        psdInitDone = false
        lastAvgAttenLinear = 1f
        lastSpeechNoiseFloorDb = -62f
        lastSampleAttenLinear = 1f

        tnrHpf.reset()
        tnrFastEnv = 0f
        tnrBaseEnv = 1e-4f
        tnrGain = 1f
    }

    fun configure(sampleRate: Int) {
        val safeRate = max(8000, sampleRate)
        if (safeRate == configuredRate) return
        configuredRate = safeRate
        reset()

        val log2N = 8
        for (i in 0 until FFT_SIZE) {
            var rev = 0
            var x = i
            for (b in 0 until log2N) {
                rev = (rev shl 1) or (x and 1)
                x = x ushr 1
            }
            bitRev[i] = rev
        }
        for (i in 0 until FFT_SIZE / 2) {
            val angle = -2.0 * PI * i / FFT_SIZE
            twiddleRe[i] = cos(angle).toFloat()
            twiddleIm[i] = sin(angle).toFloat()
        }

        // 3x overlap (WIN_LEN=96, HOP=32): sum_{j=0..2} sin^2(pi*(r+32j+0.5)/96) == 1.5 identically -> synScale = 2/3
        var sumW = 0.0
        for (m in 0 until WIN_LEN) {
            val w = sin(PI * (m + 0.5) / WIN_LEN.toDouble())
            anaWin[m] = w.toFloat()
            synWin[m] = ((2.0 / 3.0) * w).toFloat()
            sumW += w
        }
        powNorm = (4.0 / max(1.0, sumW * sumW)).toFloat()

        val hzPerBin = safeRate.toDouble() / FFT_SIZE.toDouble()
        vocalBinLo = max(1, (180.0 / hzPerBin).toInt())
        vocalBinHi = min(NUM_BINS - 2, (3800.0 / hzPerBin).toInt())

        for (k in 0 until NUM_BINS) {
            val freq = k * hzPerBin
            gMinBin[k] = when {
                freq < 240.0 -> -28f
                freq < 1600.0 -> -22f
                freq <= 3800.0 -> -18f
                else -> -26f
            }
        }

        val frameRate = safeRate.toFloat() / HOP.toFloat()
        minWinLenFrames = max(1, (0.175f * frameRate).toInt())
        fastPsdCoeff = 1f - exp(-1f / max(1f, 0.005f * frameRate))
        slowPsdCoeff = 1f - exp(-1f / max(1f, 0.028f * frameRate))
        noiseDownCoeff = 1f - exp(-1f / max(1f, 0.045f * frameRate))
        noiseUpBaseCoeff = 1f - exp(-1f / max(1f, 0.180f * frameRate))
        minPullCoeff = 1f - exp(-1f / max(1f, 0.220f * frameRate))
        xiAlpha = exp(-1f / max(1f, 0.035f * frameRate))

        val srf = safeRate.toFloat()
        tnrHpf.configure(FilterType.HIGHPASS, min(2800.0, safeRate * 0.35), safeRate.toDouble(), 0.707)
        tnrFastAtk = 1f - exp(-1f / max(1f, 0.00025f * srf))
        tnrFastRel = 1f - exp(-1f / max(1f, 0.006f * srf))
        tnrBaseCoeff = 1f - exp(-1f / max(1f, 0.045f * srf))
        tnrGainAtk = 1f - exp(-1f / max(1f, 0.0003f * srf))
        tnrGainRel = 1f - exp(-1f / max(1f, 0.028f * srf))
    }

    private fun fftInPlace(inverse: Boolean) {
        for (i in 0 until FFT_SIZE) {
            val j = bitRev[i]
            if (i < j) {
                val tr = fftRe[i]; fftRe[i] = fftRe[j]; fftRe[j] = tr
                val ti = fftIm[i]; fftIm[i] = fftIm[j]; fftIm[j] = ti
            }
        }
        var len = 2
        while (len <= FFT_SIZE) {
            val half = len ushr 1
            val step = FFT_SIZE / len
            var i = 0
            while (i < FFT_SIZE) {
                var twIdx = 0
                for (j in 0 until half) {
                    val wr = twiddleRe[twIdx]
                    val wi = if (inverse) -twiddleIm[twIdx] else twiddleIm[twIdx]
                    val uRe = fftRe[i + j]
                    val uIm = fftIm[i + j]
                    val vRe = fftRe[i + j + half] * wr - fftIm[i + j + half] * wi
                    val vIm = fftRe[i + j + half] * wi + fftIm[i + j + half] * wr
                    fftRe[i + j] = uRe + vRe
                    fftIm[i + j] = uIm + vIm
                    fftRe[i + j + half] = uRe - vRe
                    fftIm[i + j + half] = uIm - vIm
                    twIdx += step
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) {
            val invN = 1f / FFT_SIZE.toFloat()
            for (i in 0 until FFT_SIZE) {
                fftRe[i] *= invN
                fftIm[i] *= invN
            }
        }
    }

    private fun e1Approx(v: Float): Float {
        if (v < 1e-4f) return 8.63f
        return if (v < 1.0f) {
            -ln(v) - 0.57721566f + v - 0.25f * v * v + (1f / 18f) * v * v * v
        } else {
            val num = v * v + 2.334733f * v + 0.250621f
            val den = v * v + 3.330657f * v + 1.681534f
            (exp(-v) / v) * (num / den)
        }
    }

    private fun processFrame(nrFrac: Float) {
        // Zero-padded 96 -> 256 linear-convolution STFT frame (inWritePos points to oldest of 96 samples)
        for (m in 0 until WIN_LEN) {
            var idx = inWritePos + m
            if (idx >= WIN_LEN) idx -= WIN_LEN
            fftRe[m] = inRing[idx] * anaWin[m]
            fftIm[m] = 0f
        }
        for (m in WIN_LEN until FFT_SIZE) {
            fftRe[m] = 0f
            fftIm[m] = 0f
        }
        fftInPlace(inverse = false)

        var totalNonDcPow = 1e-12f
        var peakBin = 1
        var peakBinPow = -1f
        var logVocalSum = 0.0
        var linVocalSum = 0.0
        var vocalCount = 0
        var totalInEnergy = 1e-12

        for (k in 0 until NUM_BINS) {
            val re = fftRe[k]
            val im = fftIm[k]
            val p = (re * re + im * im) * powNorm + 1e-12f
            framePow[k] = p
            totalInEnergy += p.toDouble()

            if (!psdInitDone) {
                fastPsd[k] = p
                slowPsd[k] = p
                noisePsd[k] = 1e-7f
                curWinMin[k] = 1e-7f
                minWin[k].fill(1e-7f)
            } else {
                fastPsd[k] += fastPsdCoeff * (p - fastPsd[k])
                slowPsd[k] += slowPsdCoeff * (p - slowPsd[k])
            }

            if (k >= 1) {
                totalNonDcPow += p
                if (p > peakBinPow) {
                    peakBinPow = p
                    peakBin = k
                }
            }
            if (k in vocalBinLo..vocalBinHi) {
                logVocalSum += ln(p.toDouble())
                linVocalSum += p.toDouble()
                vocalCount++
            }
        }
        psdInitDone = true

        // Contiguous 3-bin narrowband tone guard (protects continuous pure sine waves without catching crowd babble)
        val pPrev = if (peakBin > 1) framePow[peakBin - 1] else 0f
        val pNext = if (peakBin < NUM_BINS - 1) framePow[peakBin + 1] else 0f
        val contig3Ratio = (pPrev + framePow[peakBin] + pNext) / totalNonDcPow
        val isNarrowbandTone = contig3Ratio > 0.88f

        if (!isNarrowbandTone) {
            if (warmupFrames < 20) {
                warmupFrames++
                if (warmupFrames == 20) {
                    for (k in 0 until NUM_BINS) {
                        curWinMin[k] = slowPsd[k]
                        minWin[k].fill(slowPsd[k])
                    }
                }
            } else {
                for (k in 0 until NUM_BINS) {
                    curWinMin[k] = min(curWinMin[k], slowPsd[k])
                }
            }
        }

        minWinFrameCount++
        if (minWinFrameCount >= minWinLenFrames) {
            minWinFrameCount = 0
            if (warmupFrames >= 20 && !isNarrowbandTone) {
                minWinIdx = (minWinIdx + 1) % MIN_WINDOWS
                for (k in 0 until NUM_BINS) {
                    minWin[k][minWinIdx] = curWinMin[k]
                    curWinMin[k] = slowPsd[k]
                }
            }
        }

        val meanVocal = linVocalSum / max(1, vocalCount)
        val geomMean = kotlin.math.exp(logVocalSum / max(1, vocalCount))
        val sfm = (geomMean / max(1e-12, meanVocal)).toFloat().coerceIn(0f, 1f)

        var peakBins = 0
        var vocalFastSum = 1e-12f
        var vocalNoiseSum = 1e-12f
        for (k in vocalBinLo..vocalBinHi) {
            val lo = max(1, k - 3)
            val hi = min(NUM_BINS - 1, k + 3)
            var locSum = 0f
            for (j in lo..hi) locSum += framePow[j]
            val locMean = locSum / (hi - lo + 1)
            if (framePow[k] > locMean * 2.0f) peakBins++
            vocalFastSum += fastPsd[k]
            vocalNoiseSum += noisePsd[k]
        }
        val peakFrac = peakBins.toFloat() / max(1, vocalCount)
        val frameSnrDb = 10f * log10(max(1f, vocalFastSum / vocalNoiseSum))

        val tonalCue = ((0.28f - sfm) / 0.22f).coerceIn(0f, 1f)
        val contrastCue = ((peakFrac - 0.12f) / 0.22f).coerceIn(0f, 1f)
        val snrCue = ((frameSnrDb - 2.2f) / 6.5f).coerceIn(0f, 1f)
        val fgVoiceProb = (snrCue * (0.40f * tonalCue + 0.40f * contrastCue + 0.30f * snrCue)).coerceIn(0f, 1f)

        var speechNoiseSum = 0f
        var speechNoiseCount = 0
        var attenEnergyNum = 0.0

        for (k in 0 until NUM_BINS) {
            // 3rd-smallest value across 8 sub-windows (~25-37th percentile)
            var m0 = Float.MAX_VALUE
            var m1 = Float.MAX_VALUE
            var m2 = Float.MAX_VALUE
            for (w in 0 until MIN_WINDOWS) {
                val v = minWin[k][w]
                if (v < m0) {
                    m2 = m1; m1 = m0; m0 = v
                } else if (v < m1) {
                    m2 = m1; m1 = v
                } else if (v < m2) {
                    m2 = v
                }
            }
            val pctStat = min(m2, curWinMin[k].coerceAtLeast(m0))

            val prevBin = framePow[max(0, k - 1)]
            val nextBin = framePow[min(NUM_BINS - 1, k + 1)]
            val localPow = 0.25f * prevBin + 0.50f * framePow[k] + 0.25f * nextBin
            val gl = localPow / max(1e-12f, noisePsd[k])

            val snrDirect = ((gl - 2.6f) / 4.2f).coerceIn(0f, 1f)
            val snrMarginal = ((gl - 1.4f) / 2.4f).coerceIn(0f, 1f)
            val binPeakRatio = framePow[k] / max(1e-12f, localPow)
            val harmonicBoost = if (binPeakRatio > 1.20f) 0.22f else 0f
            val pBin = max(snrDirect, snrMarginal * (0.35f + 0.65f * fgVoiceProb + harmonicBoost))
                .coerceIn(0.02f, 0.99f)

            if (isNarrowbandTone) {
                if (slowPsd[k] < noisePsd[k]) {
                    noisePsd[k] += noiseDownCoeff * (slowPsd[k] - noisePsd[k])
                }
            } else {
                val speechFreeze = (1f - pBin) * (1f - pBin)
                val upCoeff = noiseUpBaseCoeff * speechFreeze
                val minTarget = if (warmupFrames >= 20) pctStat * 1.80f else slowPsd[k]
                if (slowPsd[k] < noisePsd[k]) {
                    noisePsd[k] += noiseDownCoeff * (slowPsd[k] - noisePsd[k])
                } else {
                    noisePsd[k] += upCoeff * (slowPsd[k] - noisePsd[k])
                    if (noisePsd[k] < minTarget) {
                        noisePsd[k] += minPullCoeff * (minTarget - noisePsd[k])
                    }
                }
                noisePsd[k] = noisePsd[k].coerceIn(1e-10f, 0.16f)
            }

            if (k in vocalBinLo..vocalBinHi) {
                speechNoiseSum += noisePsd[k]
                speechNoiseCount++
            }

            val gamma = min(45f, framePow[k] / max(1e-12f, noisePsd[k]))
            val xi = xiAlpha * (prevGain[k] * prevGain[k]) * prevGamma[k] + (1f - xiAlpha) * max(gamma - 1f, 0f)
            prevGamma[k] = gamma

            val gMin = 10.0.pow((gMinBin[k] * nrFrac / 20f).toDouble()).toFloat()
            val v = ((xi / (1f + xi)) * gamma).coerceIn(1e-4f, 12f)
            val gLsa = ((xi / (1f + xi)) * exp(0.5f * e1Approx(v))).coerceIn(gMin, 1f)
            val gOm = gLsa.pow(pBin) * gMin.pow(1f - pBin)
            rawGain[k] = gOm.coerceIn(gMin, 1f)
        }

        if (speechNoiseCount > 0) {
            val avgBinNoise = speechNoiseSum / speechNoiseCount
            val estBandPow = avgBinNoise * speechNoiseCount * 0.5f
            lastSpeechNoiseFloorDb = (10f * log10(max(1e-10f, estBandPow))).coerceIn(-82f, -10f)
        }

        // 3-bin spectral gain smoothing eliminates musical noise
        for (k in 0 until NUM_BINS) {
            val gL = rawGain[max(0, k - 1)]
            val gC = rawGain[k]
            val gR = rawGain[min(NUM_BINS - 1, k + 1)]
            val g = if (nrFrac <= 0.001f) 1f else (0.15f * gL + 0.70f * gC + 0.15f * gR).coerceIn(0.01f, 1f)
            prevGain[k] = g
            attenEnergyNum += framePow[k].toDouble() * g.toDouble()

            fftRe[k] *= g
            fftIm[k] *= g
            if (k in 1 until FFT_SIZE / 2) {
                val mirror = FFT_SIZE - k
                fftRe[mirror] *= g
                fftIm[mirror] *= g
            }
        }
        lastAvgAttenLinear = (attenEnergyNum / totalInEnergy).toFloat().coerceIn(1e-3f, 1f)

        fftInPlace(inverse = true)

        for (r in 0 until WIN_LEN) {
            outOverlap[r] += fftRe[r] * synWin[r]
        }
    }

    fun processSample(input: Float, nrFrac: Float): Float {
        inRing[inWritePos] = if (input.isFinite()) input else 0f
        inWritePos++
        if (inWritePos >= WIN_LEN) inWritePos = 0

        hopCounter++
        if (hopCounter >= HOP) {
            hopCounter = 0
            for (r in 0 until WIN_LEN - HOP) {
                outOverlap[r] = outOverlap[r + HOP]
            }
            for (r in WIN_LEN - HOP until WIN_LEN) {
                outOverlap[r] = 0f
            }
            processFrame(nrFrac)
        }
        val ySpec = outOverlap[hopCounter]

        // Parallel 0-ms high-band TNR clatter guard for sharp silverware/dish spikes
        val hf = tnrHpf.process(ySpec)
        val absHf = abs(hf)
        if (!tnrFastEnv.isFinite()) tnrFastEnv = 0f
        if (!tnrBaseEnv.isFinite()) tnrBaseEnv = 1e-4f
        tnrFastEnv += (if (absHf > tnrFastEnv) tnrFastAtk else tnrFastRel) * (absHf - tnrFastEnv)
        tnrBaseEnv += tnrBaseCoeff * (absHf - tnrBaseEnv)
        val ratio = tnrFastEnv / max(1e-4f, tnrBaseEnv)
        var tnrTarget = 1f
        if (ratio > 4.0f && tnrFastEnv > 0.020f) {
            val sharpExcess = ((ratio - 4.0f) / 4.0f).coerceIn(0f, 1f)
            val cutDb = -16f * nrFrac * sharpExcess
            tnrTarget = 10.0.pow((cutDb / 20f).toDouble()).toFloat()
        }
        if (!tnrGain.isFinite()) tnrGain = 1f
        val tc = if (tnrTarget < tnrGain) tnrGainAtk else tnrGainRel
        tnrGain += tc * (tnrTarget - tnrGain)

        lastSampleAttenLinear = (lastAvgAttenLinear * tnrGain).coerceIn(1e-3f, 1f)
        val lowBand = ySpec - hf
        return lowBand + hf * tnrGain
    }

    fun getSpeechNoiseFloorDb(): Float = lastSpeechNoiseFloorDb
}
