package com.tabletalk.app

import com.tabletalk.app.audio.RemoteJitterBuffer
import com.tabletalk.app.audio.SharedTableCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.sin

class SharedTableCodecTest {

    @Test
    fun pcm16RoundTrip_preservesHeaderAndSignal() {
        val input = FloatArray(256) { i -> (sin(2.0 * PI * 440.0 * i / 48000.0) * 0.5).toFloat() }
        val packet = SharedTableCodec.encodePcm16(
            samples = input,
            frameCount = 256,
            sampleRate = 48000,
            seq = 42,
            lowLatencyFlag = true,
        )

        assertEquals(8 + 256 * 2, packet.size)
        assertEquals(SharedTableCodec.MAGIC_PCM_16, packet[0])

        val decoded = SharedTableCodec.decode(packet)
        assertNotNull(decoded)
        decoded!!
        assertEquals(48000, decoded.sampleRate)
        assertEquals(42, decoded.sequence)
        assertTrue(decoded.lowLatencyFlag)
        assertEquals(256, decoded.samples.size)

        for (i in input.indices) {
            assertEquals(input[i], decoded.samples[i], 0.001f)
        }
    }

    @Test
    fun adpcm4RoundTrip_achievesHighSnrAnd4to1Compression() {
        val state = SharedTableCodec.EncoderState()
        val warmup = FloatArray(256) { i -> (sin(2.0 * PI * 400.0 * i / 48000.0) * 0.6).toFloat() }
        SharedTableCodec.encodeAdpcm4(
            samples = warmup,
            frameCount = 256,
            sampleRate = 48000,
            state = state,
            lowLatencyFlag = true,
        )

        val input = FloatArray(256) { i -> (sin(2.0 * PI * 400.0 * (i + 256) / 48000.0) * 0.6).toFloat() }
        val packet = SharedTableCodec.encodeAdpcm4(
            samples = input,
            frameCount = 256,
            sampleRate = 48000,
            state = state,
            lowLatencyFlag = true,
        )

        assertEquals(12 + 128, packet.size)
        assertEquals(SharedTableCodec.MAGIC_ADPCM_4, packet[0])

        val decoded = SharedTableCodec.decode(packet)
        assertNotNull(decoded)
        decoded!!
        assertEquals(256, decoded.samples.size)

        var signalPower = 0.0
        var errorPower = 0.0
        for (i in input.indices) {
            signalPower += input[i] * input[i]
            val err = input[i] - decoded.samples[i]
            errorPower += err * err
        }
        val snrDb = 10.0 * log10(signalPower / errorPower.coerceAtLeast(1e-12))
        assertTrue("Expected ADPCM SNR > 20 dB, got $snrDb dB", snrDb > 20.0)
    }

    @Test
    fun jitterBuffer_pushesAndPopsSamplesCleanly() {
        val jitter = RemoteJitterBuffer()
        val packet = FloatArray(256) { 0.25f }
        jitter.pushPacket(packet, sourceRate = 48000, targetRate = 48000)
        assertEquals(256, jitter.available())

        val out = FloatArray(128)
        val read = jitter.popBlock(out, 128)
        assertEquals(128, read)
        assertEquals(128, jitter.available())
        assertEquals(0.25f, out[0], 1e-6f)
    }
}
