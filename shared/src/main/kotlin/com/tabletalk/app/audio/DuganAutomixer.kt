package com.tabletalk.app.audio

import kotlin.math.max

/**
 * Dan Dugan gain-sharing automatic microphone / Shared Table multi-sender mixer.
 * Computes fast vocal speech envelope vs. slow noise floor per participant slot and shares unity
 * total gain (`sum g_m <= 1.0`) so NOM = 0 dB regardless of how many table devices are open.
 */
class DuganAutomixer(val maxSlots: Int = 8) {
    private val fastEnv = FloatArray(maxSlots)
    private val noiseFloor = FloatArray(maxSlots) { 1e-4f }
    private val smoothedGain = FloatArray(maxSlots)
    private val activityScratch = FloatArray(maxSlots)

    fun reset() {
        fastEnv.fill(0f)
        noiseFloor.fill(1e-4f)
        smoothedGain.fill(0f)
    }

    fun currentGains(): FloatArray = smoothedGain.copyOf()

    fun mixSample(inputs: FloatArray, activeMask: BooleanArray, slotCount: Int = maxSlots): Float {
        val count = minOf(slotCount, maxSlots, inputs.size, activeMask.size)
        var activitySum = 0f
        for (m in 0 until count) {
            if (!activeMask[m]) {
                activityScratch[m] = 0f
                smoothedGain[m] *= 0.95f
                continue
            }
            val a = kotlin.math.abs(if (inputs[m].isFinite()) inputs[m] else 0f)
            fastEnv[m] += (if (a > fastEnv[m]) 0.015f else 0.0012f) * (a - fastEnv[m])
            noiseFloor[m] += (if (a < noiseFloor[m]) 0.005f else 0.00015f) * (a - noiseFloor[m])
            val floor = max(1e-4f, noiseFloor[m])
            val speechExcess = max(0f, fastEnv[m] - 1.5f * floor)
            activityScratch[m] = speechExcess
            activitySum += speechExcess
        }

        val nomFloor = 1e-3f
        val denom = activitySum + nomFloor
        var sum = 0f
        var gainTotal = 0f
        for (m in 0 until count) {
            if (!activeMask[m]) continue
            val targetGain = if (activitySum > 1e-6f) {
                activityScratch[m] / denom
            } else {
                0f
            }
            smoothedGain[m] += 0.02f * (targetGain - smoothedGain[m])
            gainTotal += smoothedGain[m]
        }
        val normScale = if (gainTotal > 1f) (1f / gainTotal) else 1f
        for (m in 0 until count) {
            if (!activeMask[m]) continue
            val s = if (inputs[m].isFinite()) inputs[m] else 0f
            sum += s * (smoothedGain[m] * normScale)
        }
        return sum
    }
}
