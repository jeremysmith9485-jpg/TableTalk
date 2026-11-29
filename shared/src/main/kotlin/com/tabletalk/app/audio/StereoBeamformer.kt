package com.tabletalk.app.audio

/**
 * 2-channel broadside delay-and-sum + 24-tap leaky Griffiths-Jim NLMS sidelobe canceller
 * matching `tabletalk::StereoBeamformer` in C++.
 */
class StereoBeamformer {
    companion object {
        const val TAPS = 24
    }

    private val diffHist = FloatArray(TAPS)
    private val weights = FloatArray(TAPS)
    private var sumPow = 1e-6f
    private var diffPow = 1e-6f

    fun reset() {
        diffHist.fill(0f)
        weights.fill(0f)
        sumPow = 1e-6f
        diffPow = 1e-6f
    }

    fun processSample(left: Float, right: Float, enabled: Boolean): Float {
        val safeL = if (left.isFinite()) left else 0f
        val safeR = if (right.isFinite()) right else 0f
        val sum = 0.5f * (safeL + safeR)
        if (!enabled) return sum
        val diff = 0.5f * (safeL - safeR)

        for (k in TAPS - 1 downTo 1) {
            diffHist[k] = diffHist[k - 1]
        }
        diffHist[0] = diff

        var cancel = 0f
        var diffEng = 0f
        for (k in 0 until TAPS) {
            val d = diffHist[k]
            cancel += weights[k] * d
            diffEng += d * d
        }
        val out = sum - cancel

        sumPow += 0.008f * (sum * sum - sumPow)
        diffPow += 0.008f * (diff * diff - diffPow)

        val onAxisDominant = sumPow > 60.0f * diffPow + 1e-8f
        if (!onAxisDominant && diffEng > 1e-8f) {
            val step = 0.35f * out.coerceIn(-0.5f, 0.5f) / (diffEng + 1e-4f)
            for (k in 0 until TAPS) {
                weights[k] = (weights[k] * 0.9998f + step * diffHist[k]).coerceIn(-4f, 4f)
            }
        }
        return if (out.isFinite()) out else sum
    }

    fun processBlock(left: FloatArray, right: FloatArray, outMono: FloatArray, frames: Int, enabled: Boolean) {
        val count = minOf(frames, left.size, right.size, outMono.size)
        for (i in 0 until count) {
            outMono[i] = processSample(left[i], right[i], enabled)
        }
    }
}
