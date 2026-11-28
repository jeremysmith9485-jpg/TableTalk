package com.tabletalk.app

import com.tabletalk.app.audio.MultibandNoiseSuppressor
import com.tabletalk.app.audio.TableToneFilterChain
import com.tabletalk.app.audio.computeStaticEqCurveDb
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.model.VocalProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class BiquadAndEqTest {

    @Test
    fun flatProfile_producesNearZeroEqCurve() {
        val settings = DspSettings(
            processingMode = ProcessingMode.LOW_LATENCY,
            vocalProfile = VocalProfile.FLAT,
            eqGains = VocalProfile.FLAT.gainsDb,
        )
        val curve = computeStaticEqCurveDb(settings, sampleRate = 48000)
        assertEquals(64, curve.size)
        for (db in curve) {
            assertTrue("Expected ~0 dB in flat curve, got $db", abs(db) < 0.05f)
        }
    }

    @Test
    fun unprocessedMode_bypassesAllFiltersAndReturnsZeroCurve() {
        val settings = DspSettings(
            processingMode = ProcessingMode.UNPROCESSED,
            vocalProfile = VocalProfile.MAX_CLARITY,
            eqGains = VocalProfile.MAX_CLARITY.gainsDb,
        )
        val curve = computeStaticEqCurveDb(settings, sampleRate = 48000)
        for (db in curve) {
            assertEquals(0f, db, 1e-5f)
        }

        val chain = TableToneFilterChain().apply { configure(settings, 48000) }
        val input = 0.42f
        assertEquals(input, chain.processSample(input), 1e-6f)
    }

    @Test
    fun conferenceProfile_cutsLowRumbleAndBoostsClarityZone() {
        val settings = DspSettings(
            processingMode = ProcessingMode.LOW_LATENCY,
            vocalProfile = VocalProfile.CONFERENCE,
            eqGains = VocalProfile.CONFERENCE.gainsDb,
        )
        val curve = computeStaticEqCurveDb(settings, sampleRate = 48000)
        // Lowest bin (~70 Hz) should be attenuated; ~2.5 kHz region (around index 45..52) should be boosted
        assertTrue("Expected low-frequency cut at 70 Hz, got ${curve.first()}", curve.first() < -4f)
        val clarityPeak = curve.slice(42..55).maxOrNull() ?: 0f
        assertTrue("Expected speech clarity boost around 2.5 kHz, got $clarityPeak", clarityPeak > 4f)
        for (db in curve) {
            assertTrue(db in -16f..16f)
        }
    }

    @Test
    fun multibandCrossoverTree_reconstructsFlatUnityMagnitudeAcrossSpeechBand() {
        val sr = 48000
        val testFreqs = listOf(150.0, 240.0, 500.0, 650.0, 1000.0, 1600.0, 2500.0, 3800.0, 6000.0)
        val bands = FloatArray(MultibandNoiseSuppressor.NUM_BANDS)
        val totalSamples = 4800 // 100 ms per tone
        val settle = 2400

        for (freq in testFreqs) {
            val suppressor = MultibandNoiseSuppressor().apply { configure(sr) }
            var inSq = 0.0
            var outSq = 0.0
            for (n in 0 until totalSamples) {
                val x = sin(2.0 * PI * freq * n / sr.toDouble()).toFloat()
                suppressor.splitBands(x, bands)
                val sum = bands[0] + bands[1] + bands[2] + bands[3] + bands[4]
                if (n >= settle) {
                    inSq += (x * x).toDouble()
                    outSq += (sum * sum).toDouble()
                }
            }
            val rmsRatio = sqrt(outSq / inSq)
            assertTrue(
                "Expected unity crossover sum (0.97..1.03) at $freq Hz, got $rmsRatio",
                rmsRatio in 0.97..1.03,
            )
        }
    }
}
