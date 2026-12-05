package com.tabletalk.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

class VoipPeerAudioMixerTest {

    private fun encodeSinePcm16(
        frames: Int,
        sampleRate: Int,
        freqHz: Double,
        amplitude: Float,
        channels: Int = 1,
    ): ByteArray {
        val bb = ByteBuffer.allocate(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val s = (amplitude * sin(2.0 * PI * freqHz * i / sampleRate)).toFloat()
            val pcm = (s.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
            for (c in 0 until channels) {
                bb.putShort(pcm)
            }
        }
        return bb.array()
    }

    @Test
    fun singlePeerDecodesPcm16AndReportsSpeakingLevel() {
        val reportedLevels = mutableListOf<Pair<String, Float>>()
        val mixer = VoipPeerAudioMixer(outputSampleRate = 48000) { peerId, db ->
            reportedLevels.add(peerId to db)
        }
        mixer.registerPeer("p1")

        val pcm = encodeSinePcm16(frames = 480, sampleRate = 48000, freqHz = 440.0, amplitude = 0.25f)
        val out = FloatArray(480)
        var lastActive = 0
        repeat(6) {
            mixer.pushPeerPcm16("p1", pcm, 0, pcm.size, sampleRate = 48000, channels = 1, littleEndian = true)
            lastActive = mixer.mixInto(out, 480)
        }

        assertEquals(1, lastActive)
        val peak = out.maxOf { abs(it) }
        assertTrue("Expected single-peer peak around 0.25, got $peak", peak in 0.20f..0.28f)
        assertTrue("Expected RMS dB callback for p1", reportedLevels.isNotEmpty())
        assertTrue("Expected loud speaking level > -30 dB, got ${reportedLevels.last().second}", reportedLevels.last().second > -30f)
    }

    @Test
    fun perPeerGainAndLocalMuteAreApplied() {
        val mixer = VoipPeerAudioMixer(outputSampleRate = 48000)
        mixer.registerPeer("p1")
        mixer.setPeerGain("p1", 0.5f)

        val pcm = encodeSinePcm16(frames = 480, sampleRate = 48000, freqHz = 300.0, amplitude = 0.4f)
        mixer.pushPeerPcm16("p1", pcm, 0, pcm.size, sampleRate = 48000, channels = 1)
        val halfOut = FloatArray(480)
        mixer.mixInto(halfOut, 480)
        val halfPeak = halfOut.maxOf { abs(it) }
        assertTrue("Expected half-gain peak near 0.20, got $halfPeak", halfPeak in 0.16f..0.24f)

        mixer.setPeerGain("p1", 0f)
        mixer.pushPeerPcm16("p1", pcm, 0, pcm.size, sampleRate = 48000, channels = 1)
        val mutedOut = FloatArray(480)
        val activeWhenMuted = mixer.mixInto(mutedOut, 480)
        assertEquals(0, activeWhenMuted)
        assertTrue("Expected digital silence when muted", mutedOut.all { it == 0f })
    }

    @Test
    fun multiPeerMixStaysUnclippedUnderLoudCrosstalk() {
        val mixer = VoipPeerAudioMixer(outputSampleRate = 48000)
        listOf("p1", "p2", "p3").forEach { mixer.registerPeer(it) }

        val p1 = encodeSinePcm16(480, 48000, 260.0, 0.90f)
        val p2 = encodeSinePcm16(480, 48000, 410.0, 0.90f)
        val p3 = encodeSinePcm16(480, 48000, 620.0, 0.90f)
        mixer.pushPeerPcm16("p1", p1, 0, p1.size, 48000, 1)
        mixer.pushPeerPcm16("p2", p2, 0, p2.size, 48000, 1)
        mixer.pushPeerPcm16("p3", p3, 0, p3.size, 48000, 1)

        val out = FloatArray(480)
        val active = mixer.mixInto(out, 480)
        assertEquals(3, active)
        val peak = out.maxOf { abs(it) }
        assertTrue("Expected non-silent multi-peer mix", peak > 0.15f)
        assertTrue("Expected soft-clipped output <= 0.96, got $peak", peak <= 0.96f)
    }

    @Test
    fun resamplesAndDownmixesStereoToMono() {
        val mixer = VoipPeerAudioMixer(outputSampleRate = 48000)
        mixer.registerPeer("p1")

        // 10 ms @ 16 kHz = 160 stereo frames -> 480 mono frames @ 48 kHz
        val pcm16kStereo = encodeSinePcm16(frames = 160, sampleRate = 16000, freqHz = 500.0, amplitude = 0.5f, channels = 2)
        mixer.pushPeerPcm16("p1", pcm16kStereo, 0, pcm16kStereo.size, sampleRate = 16000, channels = 2)

        val out = FloatArray(480)
        val active = mixer.mixInto(out, 480)
        assertEquals(1, active)
        val endPeak = out.slice(400 until 480).maxOf { abs(it) }
        assertTrue("Expected resampled audio throughout full 480-sample 48 kHz block, got tail peak $endPeak", endPeak > 0.25f)

        mixer.unregisterPeer("p1")
        mixer.pushPeerPcm16("p1", pcm16kStereo, 0, pcm16kStereo.size, sampleRate = 16000, channels = 2)
        mixer.unregisterPeer("p1")
        val afterUnregister = FloatArray(480)
        assertEquals(0, mixer.mixInto(afterUnregister, 480))
    }
}
