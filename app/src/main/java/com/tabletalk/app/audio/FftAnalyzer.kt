package com.tabletalk.app.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Zero-allocation 512-point radix-2 FFT projecting live output into 44 log-spaced spectrum bars (70 Hz–8.5 kHz).
 */
class FftAnalyzer(
    private val fftSize: Int = 512,
    private val barCount: Int = 44,
) {
    private val hannWindow = FloatArray(fftSize) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (fftSize - 1)))).toFloat()
    }
    private val real = FloatArray(fftSize)
    private val imag = FloatArray(fftSize)
    private val magnitudes = FloatArray(fftSize / 2)
    private val smoothedBars = FloatArray(barCount)

    private val bitReverse = IntArray(fftSize)
    private val cosTable = FloatArray(fftSize / 2)
    private val sinTable = FloatArray(fftSize / 2)

    init {
        val bits = Integer.numberOfTrailingZeros(fftSize)
        for (i in 0 until fftSize) {
            bitReverse[i] = Integer.reverse(i) ushr (32 - bits)
        }
        for (i in 0 until fftSize / 2) {
            val angle = -2.0 * PI * i / fftSize
            cosTable[i] = cos(angle).toFloat()
            sinTable[i] = sin(angle).toFloat()
        }
    }

    fun reset() {
        smoothedBars.fill(0f)
    }

    /**
     * Analyzes the latest [frameCount] mono samples and returns a snapshot list of 44 normalized bar levels [0..1].
     */
    fun analyze(samples: FloatArray, frameCount: Int, sampleRate: Int): List<Float> {
        val copyCount = minOf(frameCount, fftSize)
        val offset = fftSize - copyCount
        for (i in 0 until offset) {
            real[i] = 0f
            imag[i] = 0f
        }
        for (i in 0 until copyCount) {
            val sampleIdx = frameCount - copyCount + i
            real[offset + i] = samples[sampleIdx] * hannWindow[offset + i]
            imag[offset + i] = 0f
        }

        // Bit-reversed permutation in-place
        for (i in 0 until fftSize) {
            val j = bitReverse[i]
            if (i < j) {
                val tmpR = real[i]
                real[i] = real[j]
                real[j] = tmpR
            }
        }

        var halfSize = 1
        while (halfSize < fftSize) {
            val step = fftSize / (halfSize * 2)
            var i = 0
            while (i < fftSize) {
                var k = 0
                for (j in 0 until halfSize) {
                    val idx1 = i + j
                    val idx2 = idx1 + halfSize
                    val c = cosTable[k]
                    val s = sinTable[k]
                    val tReal = real[idx2] * c - imag[idx2] * s
                    val tImag = real[idx2] * s + imag[idx2] * c
                    real[idx2] = real[idx1] - tReal
                    imag[idx2] = imag[idx1] - tImag
                    real[idx1] += tReal
                    imag[idx1] += tImag
                    k += step
                }
                i += halfSize * 2
            }
            halfSize *= 2
        }

        val half = fftSize / 2
        val scale = 2.0f / fftSize
        for (i in 1 until half) {
            val mag = sqrt(real[i] * real[i] + imag[i] * imag[i]) * scale
            magnitudes[i] = mag
        }

        val minHz = 70.0
        val maxHz = minOf(8500.0, sampleRate * 0.45)
        val ratio = maxHz / minHz
        val binHz = sampleRate.toDouble() / fftSize

        for (b in 0 until barCount) {
            val f0 = minHz * ratio.pow(b.toDouble() / barCount)
            val f1 = minHz * ratio.pow((b + 1).toDouble() / barCount)
            val binStart = max(1, (f0 / binHz).toInt())
            val binEnd = minOf(half - 1, max(binStart, (f1 / binHz).toInt()))
            var peak = 0f
            for (bin in binStart..binEnd) {
                if (magnitudes[bin] > peak) peak = magnitudes[bin]
            }
            val db = 20f * log10(max(1e-5f, peak))
            val norm = ((db + 72f) / 72f).coerceIn(0f, 1f)
            val coeff = if (norm > smoothedBars[b]) 0.45f else 0.22f
            smoothedBars[b] += coeff * (norm - smoothedBars[b])
        }

        return smoothedBars.toList()
    }
}
