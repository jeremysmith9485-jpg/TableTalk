package com.tabletalk.app.audio

import com.tabletalk.app.model.FilterType
import kotlin.math.PI
import kotlin.math.sin

/**
 * Generates realistic simulated conference-room audio (HVAC rumble + crowd murmur + synthetic vowel speech)
 * so users can tune EQ and noise-reduction settings before sitting down at a real table.
 */
class RoomSimSynthesizer {

    private var lcgState = 0x5DEECE66DL
    private var pinkB0 = 0.0
    private var pinkB1 = 0.0
    private var pinkB2 = 0.0

    private val rumbleFilter = BiquadFilter()
    private val murmurFilter = BiquadFilter()
    private val formant1Filter = BiquadFilter()
    private val formant2Filter = BiquadFilter()

    private var configuredRate = 0
    private var sawPhase = 0.0
    private var syllableSampleCounter = 0
    private var syllableIndex = 0

    // 8-step vowel formant sequence (f0 Hz, F1 Hz, F2 Hz, activeSpeech)
    private val steps = arrayOf(
        doubleArrayOf(154.0, 560.0, 2200.0, 1.0),
        doubleArrayOf(166.0, 680.0, 2480.0, 1.0),
        doubleArrayOf(178.0, 520.0, 2650.0, 1.0),
        doubleArrayOf(160.0, 620.0, 2300.0, 0.0), // natural brief inter-word pause
        doubleArrayOf(172.0, 740.0, 2550.0, 1.0),
        doubleArrayOf(182.0, 500.0, 2760.0, 1.0),
        doubleArrayOf(162.0, 640.0, 2150.0, 1.0),
        doubleArrayOf(150.0, 580.0, 2260.0, 0.0),
    )

    private var speechGateEnv = 0.0

    private fun ensureConfigured(sampleRate: Int) {
        if (configuredRate == sampleRate) return
        configuredRate = sampleRate
        rumbleFilter.configure(FilterType.LOWPASS, 140.0, sampleRate.toDouble(), q = 0.707)
        murmurFilter.configure(FilterType.BANDPASS, 460.0, sampleRate.toDouble(), q = 1.4)
        updateFormants(sampleRate)
    }

    private fun updateFormants(sampleRate: Int) {
        val step = steps[syllableIndex]
        formant1Filter.configure(FilterType.BANDPASS, step[1], sampleRate.toDouble(), q = 4.5)
        formant2Filter.configure(FilterType.BANDPASS, step[2], sampleRate.toDouble(), q = 5.5)
    }

    private fun nextWhiteNoise(): Double {
        lcgState = (lcgState * 25214903917L + 11L) and ((1L shl 48) - 1L)
        val u = (lcgState ushr 16).toDouble() / 4294967296.0
        return u * 2.0 - 1.0
    }

    fun fillBlock(output: FloatArray, frameCount: Int, sampleRate: Int) {
        ensureConfigured(sampleRate)
        val stepSamples = (sampleRate * 0.32).toInt().coerceAtLeast(1)

        for (i in 0 until frameCount) {
            if (syllableSampleCounter >= stepSamples) {
                syllableSampleCounter = 0
                syllableIndex = (syllableIndex + 1) % steps.size
                updateFormants(sampleRate)
            }
            syllableSampleCounter++

            val step = steps[syllableIndex]
            val targetEnv = step[3]
            speechGateEnv += 0.0025 * (targetEnv - speechGateEnv)

            // Pink-filtered noise for HVAC rumble & distant crowd murmur
            val white = nextWhiteNoise()
            pinkB0 = 0.99765 * pinkB0 + white * 0.0990460
            pinkB1 = 0.96300 * pinkB1 + white * 0.2965164
            pinkB2 = 0.57000 * pinkB2 + white * 1.0526913
            val pink = (pinkB0 + pinkB1 + pinkB2 + white * 0.1848) * 0.12

            val rumble = rumbleFilter.process(pink.toFloat()) * 0.55f
            val murmur = murmurFilter.process(pink.toFloat()) * 0.22f

            // Sawtooth glottal excitation -> dual vocal formants
            sawPhase += step[0] / sampleRate.toDouble()
            if (sawPhase >= 1.0) sawPhase -= 1.0
            val saw = (2.0 * sawPhase - 1.0).toFloat()
            val f1 = formant1Filter.process(saw)
            val f2 = formant2Filter.process(saw)
            val voice = (f1 * 0.52f + f2 * 0.36f) * speechGateEnv.toFloat() * 0.38f

            output[i] = (rumble + murmur + voice).coerceIn(-0.95f, 0.95f)
        }
    }
}

/**
 * Generates a gentle 4-note ascending C-major arpeggio chime (C5-E5-G5-C6) for headphone check.
 */
class ChimeSynthesizer {
    private val noteFreqs = floatArrayOf(523.25f, 659.25f, 783.99f, 1046.50f)

    @Volatile
    private var sampleCursor = -1

    fun trigger() {
        sampleCursor = 0
    }

    fun mixInto(output: FloatArray, frameCount: Int, sampleRate: Int) {
        var cursor = sampleCursor
        if (cursor < 0) return

        val totalSamples = (sampleRate * 1.25f).toInt()
        val noteInterval = (sampleRate * 0.30f).toInt().coerceAtLeast(1)
        val noteLen = (sampleRate * 0.35f).toInt().coerceAtLeast(1)

        for (i in 0 until frameCount) {
            if (cursor >= totalSamples) {
                sampleCursor = -1
                return
            }
            var sum = 0f
            for (n in noteFreqs.indices) {
                val start = n * noteInterval
                val local = cursor - start
                if (local in 0 until noteLen) {
                    val t = local.toFloat() / sampleRate
                    val env = if (t < 0.01f) t / 0.01f else kotlin.math.exp(-9.0 * (t - 0.01)).toFloat()
                    // Pure sine + subtle triangle harmonic
                    val phase = 2.0 * PI * noteFreqs[n] * t
                    sum += (sin(phase).toFloat() * 0.85f + sin(phase * 2.0).toFloat() * 0.12f) * env * 0.18f
                }
            }
            output[i] = (output[i] + sum).coerceIn(-0.98f, 0.98f)
            cursor++
        }
        sampleCursor = cursor
    }
}
