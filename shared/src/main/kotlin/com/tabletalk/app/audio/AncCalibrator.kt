package com.tabletalk.app.audio

import com.tabletalk.app.model.AncCalibrationResult
import com.tabletalk.app.model.FilterType
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Generates and analyzes a 3-second 45–450 Hz exponential chirp sweep held near an earbud
 * to extract the 32-tap sub-rate (~3 kHz) secondary path impulse response S_hat(z) + acoustic delay
 * for 0.0 ms runtime Filtered-X NLMS (FxNLMS) Active Noise Cancellation.
 */
object AncCalibrator {

    const val IR_TAPS = 32
    const val CHIRP_PRE_SILENCE_SEC = 0.080f
    const val CHIRP_DURATION_SEC = 3.0f
    const val CHIRP_POST_SILENCE_SEC = 0.120f
    const val CHIRP_START_HZ = 45.0
    const val CHIRP_END_HZ = 450.0

    fun defaultSecondaryIr(): List<Float> = listOf(1.0f) + List(IR_TAPS - 1) { 0.0f }

    /**
     * Synthesizes a mono reference chirp buffer (`preSilence + 3.0s log sweep + postSilence`)
     * with smooth raised-cosine edge tapers to prevent mechanical driver clicks.
     */
    fun generateLogChirp(
        sampleRate: Int,
        durationSec: Float = CHIRP_DURATION_SEC,
        fStartHz: Double = CHIRP_START_HZ,
        fEndHz: Double = CHIRP_END_HZ,
    ): FloatArray {
        val safeRate = max(8000, sampleRate)
        val preSamples = (safeRate * CHIRP_PRE_SILENCE_SEC).toInt()
        val sweepSamples = max(safeRate / 4, (safeRate * durationSec).toInt())
        val postSamples = (safeRate * CHIRP_POST_SILENCE_SEC).toInt()
        val total = preSamples + sweepSamples + postSamples
        val out = FloatArray(total)

        val taperSamples = min(sweepSamples / 8, (safeRate * 0.025f).toInt().coerceAtLeast(16))
        val dur = sweepSamples.toDouble() / safeRate.toDouble()
        val ratio = max(1.05, fEndHz / max(20.0, fStartHz))
        val lnRatio = ln(ratio)
        val phaseScale = 2.0 * PI * fStartHz * dur / lnRatio

        for (i in 0 until sweepSamples) {
            val t = i.toDouble() / safeRate.toDouble()
            val norm = t / dur
            val phase = phaseScale * (exp(norm * lnRatio) - 1.0)
            val taper = when {
                i < taperSamples -> 0.5 * (1.0 - cos(PI * i / taperSamples))
                i >= sweepSamples - taperSamples -> 0.5 * (1.0 - cos(PI * (sweepSamples - 1 - i) / taperSamples))
                else -> 1.0
            }
            out[preSamples + i] = (0.55 * taper * sin(phase)).toFloat()
        }
        return out
    }

    /**
     * Deconvolves [recordedMono] against [referenceChirp] at AdaptiveAncCanceller's sub-rate (~3 kHz)
     * via regularized Toeplitz Wiener deconvolution to recover the 32-tap secondary path IR + bulk lag.
     */
    fun estimateSecondaryPath(
        recordedMono: FloatArray,
        referenceChirp: FloatArray,
        sampleRate: Int,
        cutoffHz: Float = 450.0f,
    ): Result<AncCalibrationResult> {
        val safeRate = max(8000, sampleRate)
        val len = min(recordedMono.size, referenceChirp.size)
        val decimFactor = max(1, (safeRate + 1500) / 3000)
        val subLen = len / decimFactor
        if (subLen < 160) {
            return Result.failure(IllegalStateException("Recorded sweep buffer too short for FxNLMS calibration."))
        }

        val sr = safeRate.toDouble()
        val srf = safeRate.toFloat()
        val dcR = exp(-2.0 * PI * 5.0 / sr)
        val bandLpf = BiquadFilter().apply {
            configure(FilterType.LOWPASS, cutoffHz.coerceIn(80f, 600f).toDouble(), sr, 0.70710678)
        }
        val reconAlpha = 1.0f - exp(-2.0f * PI.toFloat() * 900.0f / srf)

        val refSub = DoubleArray(subLen)
        val recSub = DoubleArray(subLen)

        var dcPrevX = 0.0
        var dcPrevY = 0.0
        var reconState = 0.0f
        var accRef = 0.0f
        var accRec = 0.0f
        var subIdx = 0
        // Simulate exact sub-sample interpolation hold delay (~decimFactor/2 samples)
        val interpHoldDelay = FloatArray(max(1, decimFactor / 2))
        var interpPtr = 0

        for (i in 0 until subLen * decimFactor) {
            val rawRef = if (referenceChirp[i].isFinite()) referenceChirp[i] else 0f
            accRef += rawRef

            val rawRec = if (recordedMono[i].isFinite()) recordedMono[i].toDouble() else 0.0
            val dc = rawRec - dcPrevX + dcR * dcPrevY
            dcPrevX = rawRec
            dcPrevY = dc
            val bandRec = bandLpf.process(dc.toFloat())
            reconState += reconAlpha * (bandRec - reconState)
            interpHoldDelay[interpPtr] = reconState
            interpPtr = (interpPtr + 1) % interpHoldDelay.size
            accRec += interpHoldDelay[interpPtr]

            if ((i + 1) % decimFactor == 0) {
                refSub[subIdx] = (accRef / decimFactor).toDouble()
                recSub[subIdx] = (accRec / decimFactor).toDouble()
                accRef = 0f
                accRec = 0f
                subIdx++
            }
        }

        // Remove any residual DC offset in sub-rate signals
        var meanRef = 0.0
        var meanRec = 0.0
        for (i in 0 until subLen) {
            meanRef += refSub[i]
            meanRec += recSub[i]
        }
        meanRef /= subLen
        meanRec /= subLen
        var refPower = 0.0
        var recPower = 0.0
        for (i in 0 until subLen) {
            refSub[i] -= meanRef
            recSub[i] -= meanRec
            refPower += refSub[i] * refSub[i]
            recPower += recSub[i] * recSub[i]
        }
        if (refPower < 1e-8 || recPower < 1e-7) {
            return Result.failure(
                IllegalStateException("Could not detect headphone ANC calibration sweep. Hold earbud 2–4 cm from mic and raise volume."),
            )
        }

        val subRate = safeRate.toFloat() / decimFactor.toFloat()
        val maxLag = min(subLen / 3, max(96, (0.035f * subRate).toInt() + IR_TAPS))

        // Compute cross-correlation r_dy[lag] for lag in 0 until maxLag
        val xcorr = DoubleArray(maxLag)
        var xcorrPeakAbs = 0.0
        for (lag in 0 until maxLag) {
            var sum = 0.0
            for (n in lag until subLen) {
                sum += recSub[n] * refSub[n - lag]
            }
            val valNorm = sum / (subLen - lag)
            xcorr[lag] = valNorm
            if (abs(valNorm) > xcorrPeakAbs) {
                xcorrPeakAbs = abs(valNorm)
            }
        }

        val minXcorr = 0.04 * sqrt((refPower / subLen) * (recPower / subLen))
        if (xcorrPeakAbs < max(1e-7, minXcorr)) {
            return Result.failure(
                IllegalStateException("Sweep SNR too low for reliable FxNLMS fit. Raise volume and retry."),
            )
        }

        // Locate onset of secondary impulse response (allows 1 pre-cursor tap before first >=30% energy lobe)
        var maxEnergyIdx = 0
        var maxEnergyVal = 0.0
        for (lag in 0 until maxLag) {
            val e = xcorr[lag] * xcorr[lag]
            if (e > maxEnergyVal) {
                maxEnergyVal = e
                maxEnergyIdx = lag
            }
        }
        var onsetLag = maxEnergyIdx
        val threshSq = 0.10 * maxEnergyVal
        for (lag in 0 until maxEnergyIdx) {
            if (xcorr[lag] * xcorr[lag] >= threshSq) {
                onsetLag = lag
                break
            }
        }
        val dBulkSub = max(0, onsetLag - 1)
        val taps = min(IR_TAPS, subLen - dBulkSub - 1)
        if (taps < 8) {
            return Result.failure(IllegalStateException("Calibration delay window truncated IR length."))
        }

        // Solve regularized normal equations (R_xx + lambda*I) * h = r_dx for h[0..IR_TAPS-1]
        val mat = Array(IR_TAPS) { DoubleArray(IR_TAPS) }
        val rhs = DoubleArray(IR_TAPS)

        val autoCorr = DoubleArray(IR_TAPS)
        for (k in 0 until IR_TAPS) {
            var ac = 0.0
            val count = subLen - dBulkSub - k
            for (n in dBulkSub + k until subLen) {
                ac += refSub[n - dBulkSub] * refSub[n - dBulkSub - k]
            }
            autoCorr[k] = ac / max(1, count)
        }
        val reg = max(1e-8, autoCorr[0] * 0.008)
        val diffReg = max(1e-8, autoCorr[0] * 0.04)
        for (i in 0 until IR_TAPS) {
            for (j in 0 until IR_TAPS) {
                val lagDiff = abs(i - j)
                var regTerm = if (i == j) reg else 0.0
                // First-difference smoothness penalty suppresses out-of-band Nyquist oscillation (>450 Hz)
                if (i == j) {
                    regTerm += if (i == 0 || i == IR_TAPS - 1) diffReg else 2.0 * diffReg
                } else if (abs(i - j) == 1) {
                    regTerm -= diffReg
                }
                mat[i][j] = autoCorr[lagDiff] + regTerm
            }
            var cross = 0.0
            val nStart = dBulkSub + i
            for (n in nStart until subLen) {
                cross += recSub[n] * refSub[n - nStart]
            }
            rhs[i] = cross / max(1, subLen - nStart)
        }

        val rawIr = solveSymmetricLinearSystem(mat, rhs)
        // Apply smooth tail window on final 8 taps to avoid truncation ringing
        for (m in 24 until IR_TAPS) {
            val w = 0.5 * (1.0 + cos(PI * (m - 23) / 9.0))
            rawIr[m] *= w
        }

        // Normalize IR so mean DFT magnitude in 60–300 Hz equals 1.0 (preserves earbud tilt + phase, avoids scalar volume jump)
        val probeFreqs = doubleArrayOf(65.0, 95.0, 130.0, 180.0, 240.0, 300.0)
        var magSum = 0.0
        for (f in probeFreqs) {
            val omega = 2.0 * PI * f / subRate.toDouble()
            var re = 0.0
            var im = 0.0
            for (m in 0 until IR_TAPS) {
                re += rawIr[m] * cos(omega * m)
                im -= rawIr[m] * sin(omega * m)
            }
            magSum += sqrt(re * re + im * im)
        }
        val meanMag = max(1e-4, magSum / probeFreqs.size)
        val normIr = List(IR_TAPS) { idx ->
            (rawIr[idx] / meanMag).toFloat().coerceIn(-3.5f, 3.5f)
        }

        val tauLpf = 1.41421356f / (2.0f * PI.toFloat() * cutoffHz.coerceIn(80f, 600f))
        val tauRecon = (1.5f * (decimFactor - 1).toFloat()) / srf + (1.0f / (2.0f * PI.toFloat() * 900.0f))
        val pipelineSub = (tauLpf + tauRecon) * subRate
        val bulkAfterPipelineSub = max(0.0f, dBulkSub.toFloat() - pipelineSub)
        val measuredDelayMs = (bulkAfterPipelineSub / subRate * 1000.0f).coerceIn(0.0f, 25.0f)

        val confidence = ((xcorrPeakAbs / max(1e-9, minXcorr)) / 10.0).toFloat().coerceIn(0.30f, 0.99f)
        return Result.success(
            AncCalibrationResult(
                measuredDelayMs = measuredDelayMs,
                secondaryIr = normIr,
                confidence = confidence,
            ),
        )
    }

    private fun solveSymmetricLinearSystem(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
        val n = b.size
        val m = Array(n) { r -> a[r].clone() }
        val x = b.clone()

        for (col in 0 until n) {
            var pivotRow = col
            var maxVal = abs(m[col][col])
            for (r in col + 1 until n) {
                val v = abs(m[r][col])
                if (v > maxVal) {
                    maxVal = v
                    pivotRow = r
                }
            }
            if (pivotRow != col) {
                val tmpRow = m[col]; m[col] = m[pivotRow]; m[pivotRow] = tmpRow
                val tmpB = x[col]; x[col] = x[pivotRow]; x[pivotRow] = tmpB
            }
            val diag = if (abs(m[col][col]) < 1e-12) 1e-12 else m[col][col]
            for (r in col + 1 until n) {
                val factor = m[r][col] / diag
                if (factor == 0.0) continue
                for (c in col until n) {
                    m[r][c] -= factor * m[col][c]
                }
                x[r] -= factor * x[col]
            }
        }

        val sol = DoubleArray(n)
        for (r in n - 1 downTo 0) {
            var sum = x[r]
            for (c in r + 1 until n) {
                sum -= m[r][c] * sol[c]
            }
            val diag = if (abs(m[r][r]) < 1e-12) 1e-12 else m[r][r]
            sol[r] = sum / diag
        }
        return sol
    }
}
