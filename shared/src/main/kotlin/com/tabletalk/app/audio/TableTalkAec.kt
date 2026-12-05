package com.tabletalk.app.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * JVM/Kotlin mirror of [core/dsp/TableTalkAec.cpp]:
 * 256-pt FFT / 128-sample hop PBFDAF acoustic echo canceller (48 partitions = 128 ms @ 48 kHz)
 * with dual Main/Shadow filters, double-talk protection, and gentle residual suppression.
 */
class TableTalkAec {

    companion object {
        const val FFT_SIZE = 256
        const val HOP_SIZE = 128
        const val BINS = FFT_SIZE / 2 + 1
        const val PARTITIONS = 48
    }

    private var configuredRate = 48000
    private var wasEnabled = false

    private val cosTable = FloatArray(FFT_SIZE / 2)
    private val sinTable = FloatArray(FFT_SIZE / 2)
    private val bitRev = IntArray(FFT_SIZE)

    private val farPrev = FloatArray(HOP_SIZE)
    private val farAccum = FloatArray(HOP_SIZE)
    private val micAccum = FloatArray(HOP_SIZE)
    private val outFifo = FloatArray(HOP_SIZE)
    private var blockPos = 0

    private var head = 0
    private var constrainCursor = 0
    private var shadowBeatStreak = 0
    private var dtHangover = 0
    private var warmupHops = 0
    private var converged = false
    private var doubleTalkActive = false

    private var resGain = 1.0f
    private var smoothMicEng = 1e-8
    private var smoothErrEng = 1e-8
    var erleDb: Float = 0.0f
        private set
    val isDoubleTalk: Boolean
        get() = doubleTalkActive

    private val xRe = Array(PARTITIONS) { FloatArray(BINS) }
    private val xIm = Array(PARTITIONS) { FloatArray(BINS) }
    private val wMainRe = Array(PARTITIONS) { FloatArray(BINS) }
    private val wMainIm = Array(PARTITIONS) { FloatArray(BINS) }
    private val wShadRe = Array(PARTITIONS) { FloatArray(BINS) }
    private val wShadIm = Array(PARTITIONS) { FloatArray(BINS) }
    private val binPower = FloatArray(BINS) { 1.0f }

    private val fftRe = FloatArray(FFT_SIZE)
    private val fftIm = FloatArray(FFT_SIZE)

    init {
        var bits = 0
        while ((1 shl bits) < FFT_SIZE) bits++
        for (i in 0 until FFT_SIZE) {
            var r = 0
            for (b in 0 until bits) {
                if (((i shr b) and 1) != 0) r = r or (1 shl (bits - 1 - b))
            }
            bitRev[i] = r
        }
        for (k in 0 until FFT_SIZE / 2) {
            val ang = 2.0 * PI * k / FFT_SIZE
            cosTable[k] = cos(ang).toFloat()
            sinTable[k] = sin(ang).toFloat()
        }
        reset()
    }

    fun reset() {
        farPrev.fill(0f)
        farAccum.fill(0f)
        micAccum.fill(0f)
        outFifo.fill(0f)
        blockPos = 0
        head = 0
        constrainCursor = 0
        shadowBeatStreak = 0
        dtHangover = 0
        warmupHops = 0
        converged = false
        doubleTalkActive = false
        resGain = 1.0f
        smoothMicEng = 1e-8
        smoothErrEng = 1e-8
        erleDb = 0.0f
        for (p in 0 until PARTITIONS) {
            xRe[p].fill(0f)
            xIm[p].fill(0f)
            wMainRe[p].fill(0f)
            wMainIm[p].fill(0f)
            wShadRe[p].fill(0f)
            wShadIm[p].fill(0f)
        }
        binPower.fill(0.05f)
        fftRe.fill(0f)
        fftIm.fill(0f)
    }

    fun configure(sampleRate: Int) {
        val safeRate = max(8000, sampleRate)
        if (safeRate != configuredRate) {
            configuredRate = safeRate
            reset()
        }
    }

    private fun fftInPlace(inverse: Boolean) {
        for (i in 0 until FFT_SIZE) {
            val j = bitRev[i]
            if (i < j) {
                val tr = fftRe[i]; fftRe[i] = fftRe[j]; fftRe[j] = tr
                val ti = fftIm[i]; fftIm[i] = fftIm[j]; fftIm[j] = ti
            }
        }
        val sinSign = if (inverse) 1.0f else -1.0f
        var len = 2
        while (len <= FFT_SIZE) {
            val half = len shr 1
            val step = FFT_SIZE / len
            var i = 0
            while (i < FFT_SIZE) {
                for (j in 0 until half) {
                    val twIdx = j * step
                    val wRe = cosTable[twIdx]
                    val wIm = sinSign * sinTable[twIdx]
                    val idx1 = i + j
                    val idx2 = idx1 + half
                    val tRe = fftRe[idx2] * wRe - fftIm[idx2] * wIm
                    val tIm = fftRe[idx2] * wIm + fftIm[idx2] * wRe
                    fftRe[idx2] = fftRe[idx1] - tRe
                    fftIm[idx2] = fftIm[idx1] - tIm
                    fftRe[idx1] += tRe
                    fftIm[idx1] += tIm
                }
                i += len
            }
            len = len shl 1
        }
        if (inverse) {
            val invN = 1.0f / FFT_SIZE
            for (i in 0 until FFT_SIZE) {
                fftRe[i] *= invN
                fftIm[i] *= invN
            }
        }
    }

    private fun fftReal(timeIn: FloatArray, outRe: FloatArray, outIm: FloatArray) {
        for (i in 0 until FFT_SIZE) {
            fftRe[i] = timeIn[i]
            fftIm[i] = 0f
        }
        fftInPlace(inverse = false)
        fftRe.copyInto(outRe, 0, 0, BINS)
        fftIm.copyInto(outIm, 0, 0, BINS)
    }

    private fun ifftReal(inRe: FloatArray, inIm: FloatArray, outTime: FloatArray) {
        for (k in 0 until BINS) {
            fftRe[k] = inRe[k]
            fftIm[k] = if (k == 0 || k == BINS - 1) 0f else inIm[k]
        }
        for (k in 1 until BINS - 1) {
            fftRe[FFT_SIZE - k] = fftRe[k]
            fftIm[FFT_SIZE - k] = -fftIm[k]
        }
        fftInPlace(inverse = true)
        fftRe.copyInto(outTime, 0, 0, FFT_SIZE)
    }

    private fun constrainPartition(wRe: FloatArray, wIm: FloatArray) {
        val timeW = FloatArray(FFT_SIZE)
        ifftReal(wRe, wIm, timeW)
        for (i in HOP_SIZE until FFT_SIZE) timeW[i] = 0f
        fftReal(timeW, wRe, wIm)
    }

    private fun dot(a: FloatArray, b: FloatArray, len: Int, aOff: Int = 0, bOff: Int = 0): Float {
        var s = 0f
        for (i in 0 until len) s += a[aOff + i] * b[bOff + i]
        return s
    }

    private fun processHop() {
        val xFrame = FloatArray(FFT_SIZE)
        farPrev.copyInto(xFrame, 0, 0, HOP_SIZE)
        farAccum.copyInto(xFrame, HOP_SIZE, 0, HOP_SIZE)
        farAccum.copyInto(farPrev, 0, 0, HOP_SIZE)

        head = (head + PARTITIONS - 1) % PARTITIONS
        fftReal(xFrame, xRe[head], xIm[head])

        val yMainRe = FloatArray(BINS)
        val yMainIm = FloatArray(BINS)
        val yShadRe = FloatArray(BINS)
        val yShadIm = FloatArray(BINS)

        for (p in 0 until PARTITIONS) {
            val xIdx = (head + p) % PARTITIONS
            val xr = xRe[xIdx]
            val xi = xIm[xIdx]
            val wmr = wMainRe[p]
            val wmi = wMainIm[p]
            val wsr = wShadRe[p]
            val wsi = wShadIm[p]
            for (k in 0 until BINS) {
                val xrk = xr[k]
                val xik = xi[k]
                yMainRe[k] += wmr[k] * xrk - wmi[k] * xik
                yMainIm[k] += wmr[k] * xik + wmi[k] * xrk
                yShadRe[k] += wsr[k] * xrk - wsi[k] * xik
                yShadIm[k] += wsr[k] * xik + wsi[k] * xrk
            }
        }

        val yMainTime = FloatArray(FFT_SIZE)
        val yShadTime = FloatArray(FFT_SIZE)
        ifftReal(yMainRe, yMainIm, yMainTime)
        ifftReal(yShadRe, yShadIm, yShadTime)

        val eMain = FloatArray(HOP_SIZE)
        val eShad = FloatArray(HOP_SIZE)
        for (i in 0 until HOP_SIZE) {
            val m = micAccum[i]
            eMain[i] = (m - yMainTime[HOP_SIZE + i]).coerceIn(-1.5f, 1.5f)
            eShad[i] = (m - yShadTime[HOP_SIZE + i]).coerceIn(-1.5f, 1.5f)
        }

        val farEng = dot(farAccum, farAccum, HOP_SIZE)
        val micEng = dot(micAccum, micAccum, HOP_SIZE)
        val eMainEng = dot(eMain, eMain, HOP_SIZE)
        val eShadEng = dot(eShad, eShad, HOP_SIZE)
        val yMainEng = dot(yMainTime, yMainTime, HOP_SIZE, HOP_SIZE, HOP_SIZE)
        val micYDot = dot(micAccum, yMainTime, HOP_SIZE, 0, HOP_SIZE)
        val rho = if (micEng > 1e-10f && yMainEng > 1e-10f) {
            micYDot / sqrt(micEng * yMainEng + 1e-12f)
        } else 0f

        val xNewRe = xRe[head]
        val xNewIm = xIm[head]
        for (k in 0 until BINS) {
            val instP = xNewRe[k] * xNewRe[k] + xNewIm[k] * xNewIm[k]
            binPower[k] = (0.85f * binPower[k] + 0.15f * instP).let {
                if (!it.isFinite() || it < 1e-4f) 1e-4f else it
            }
        }

        val farActive = farEng > 2e-6f
        warmupHops++
        if (farActive && !converged && warmupHops > 16 && eMainEng < 0.25f * (micEng + 1e-9f)) {
            converged = true
        }

        var instantDt = false
        if (farActive && converged) {
            if (eMainEng > 0.22f * (micEng + 1e-9f) &&
                (micEng > 1.45f * (yMainEng + 1e-7f) || rho < 0.82f)
            ) {
                instantDt = true
            }
        } else if (farActive && yMainEng > 0.20f * (micEng + 1e-9f)) {
            if (eMainEng > 0.50f * (micEng + 1e-9f) && rho < 0.45f) {
                instantDt = true
            }
        } else if (!farActive && micEng > 2e-6f) {
            instantDt = true
        }

        dtHangover = if (instantDt) 4 else max(0, dtHangover - 1)
        doubleTalkActive = dtHangover > 0

        if (farActive) {
            val ePad = FloatArray(FFT_SIZE)
            val eShadRe = FloatArray(BINS)
            val eShadIm = FloatArray(BINS)
            eShad.copyInto(ePad, HOP_SIZE, 0, HOP_SIZE)
            fftReal(ePad, eShadRe, eShadIm)

            val adaptMain = !doubleTalkActive
            val eMainRe = FloatArray(BINS)
            val eMainIm = FloatArray(BINS)
            if (adaptMain) {
                ePad.fill(0f, 0, HOP_SIZE)
                eMain.copyInto(ePad, HOP_SIZE, 0, HOP_SIZE)
                fftReal(ePad, eMainRe, eMainIm)
            }

            val muShadow = 0.75f
            val muMain = 0.55f
            val leak = 0.99995f
            val reg = 1e-2f

            val stepShad = FloatArray(BINS)
            val stepMain = FloatArray(BINS)
            for (k in 0 until BINS) {
                val instP = xNewRe[k] * xNewRe[k] + xNewIm[k] * xNewIm[k]
                val psd = 0.70f * binPower[k] + 0.30f * instP
                val denom = PARTITIONS * psd + reg
                stepShad[k] = muShadow / denom
                stepMain[k] = if (adaptMain) (muMain / denom) else 0f
            }

            for (p in 0 until PARTITIONS) {
                val xIdx = (head + p) % PARTITIONS
                val xr = xRe[xIdx]
                val xi = xIm[xIdx]
                val wsr = wShadRe[p]
                val wsi = wShadIm[p]
                val wmr = wMainRe[p]
                val wmi = wMainIm[p]
                for (k in 0 until BINS) {
                    val xrk = xr[k]
                    val xik = xi[k]
                    val ss = stepShad[k]
                    val gsr = eShadRe[k] * xrk + eShadIm[k] * xik
                    val gsi = eShadIm[k] * xrk - eShadRe[k] * xik
                    wsr[k] = (wsr[k] * leak + ss * gsr).coerceIn(-32f, 32f)
                    wsi[k] = (wsi[k] * leak + ss * gsi).coerceIn(-32f, 32f)
                    if (adaptMain) {
                        val sm = stepMain[k]
                        val gmr = eMainRe[k] * xrk + eMainIm[k] * xik
                        val gmi = eMainIm[k] * xrk - eMainRe[k] * xik
                        wmr[k] = (wmr[k] * leak + sm * gmr).coerceIn(-32f, 32f)
                        wmi[k] = (wmi[k] * leak + sm * gmi).coerceIn(-32f, 32f)
                    }
                }
            }

            for (s in 0 until 24) {
                val p = (constrainCursor + s) % PARTITIONS
                constrainPartition(wShadRe[p], wShadIm[p])
                if (adaptMain) constrainPartition(wMainRe[p], wMainIm[p])
            }
            constrainCursor = (constrainCursor + 24) % PARTITIONS

            val shadowSafeImprove = !doubleTalkActive &&
                eShadEng < 0.85f * eMainEng &&
                eShadEng < 0.88f * (micEng + 1e-9f)
            val shadowEchoPathChange =
                eShadEng < 0.25f * eMainEng &&
                eShadEng < 0.15f * (micEng + 1e-9f)
            if (shadowSafeImprove || shadowEchoPathChange) {
                shadowBeatStreak++
            } else {
                shadowBeatStreak = 0
            }

            if (shadowBeatStreak >= 2) {
                for (p in 0 until PARTITIONS) {
                    wShadRe[p].copyInto(wMainRe[p])
                    wShadIm[p].copyInto(wMainIm[p])
                }
                eShad.copyInto(eMain)
                shadowBeatStreak = 0
                converged = true
            } else if (eShadEng > 1.6f * (eMainEng + 1e-7f) && !doubleTalkActive) {
                for (p in 0 until PARTITIONS) {
                    wMainRe[p].copyInto(wShadRe[p])
                    wMainIm[p].copyInto(wShadIm[p])
                }
            }
        }

        val finalErrEng = dot(eMain, eMain, HOP_SIZE)

        var targetResGain = 1.0f
        if (farActive && !doubleTalkActive && converged && finalErrEng < 0.08f * (micEng + 1e-9f)) {
            val ratio = sqrt(finalErrEng / (yMainEng + 1e-8f)).coerceIn(0f, 1f)
            targetResGain = (0.28f + 0.55f * ratio).coerceIn(0.25f, 0.90f)
        }
        val resAlpha = if (doubleTalkActive) 0.90f else if (targetResGain > resGain) 0.65f else 0.20f
        resGain += resAlpha * (targetResGain - resGain)

        for (i in 0 until HOP_SIZE) {
            val cleaned = eMain[i] * resGain
            outFifo[i] = if (cleaned.isFinite()) cleaned.coerceIn(-1f, 1f) else 0f
        }

        val postErrEng = dot(outFifo, outFifo, HOP_SIZE)
        if (farActive && !doubleTalkActive && micEng > 2e-6f) {
            smoothMicEng += 0.12 * (micEng - smoothMicEng)
            smoothErrEng += 0.12 * (postErrEng - smoothErrEng)
            val ratio = (smoothMicEng + 1e-9) / (smoothErrEng + 1e-9)
            erleDb = (10.0 * log10(max(1.0, ratio))).toFloat().coerceIn(0f, 45f)
        }
    }

    fun processBlock(
        farEndMono: FloatArray?,
        nearMicMono: FloatArray,
        outCleanedMono: FloatArray,
        frameCount: Int,
        sampleRate: Int,
        enabled: Boolean,
    ) {
        if (frameCount <= 0) return
        if (!enabled || farEndMono == null) {
            if (wasEnabled) {
                reset()
                wasEnabled = false
            }
            nearMicMono.copyInto(outCleanedMono, 0, 0, frameCount)
            return
        }
        if (!wasEnabled) {
            configure(sampleRate)
            wasEnabled = true
        } else if (max(8000, sampleRate) != configuredRate) {
            configure(sampleRate)
        }

        for (i in 0 until frameCount) {
            val far = if (farEndMono[i].isFinite()) farEndMono[i] else 0f
            val mic = if (nearMicMono[i].isFinite()) nearMicMono[i] else 0f
            outCleanedMono[i] = outFifo[blockPos]
            farAccum[blockPos] = far
            micAccum[blockPos] = mic
            blockPos++
            if (blockPos >= HOP_SIZE) {
                processHop()
                blockPos = 0
            }
        }
    }
}
