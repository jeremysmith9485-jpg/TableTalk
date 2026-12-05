package com.tabletalk.app.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Combines decoded per-peer PCM16 / mono float streams into one 48 kHz mono far-end reference
 * & playout feed for TableTalk's native audio engines, while tracking per-peer RMS dB levels
 * for speaking-ring UI indicators and applying Dan Dugan gain-sharing during multi-talker
 * crosstalk so `TableTalkAec` never receives clipped far-end audio.
 */
class VoipPeerAudioMixer(
    val outputSampleRate: Int = 48000,
    private val onPeerLevelDb: ((peerId: String, rmsDb: Float) -> Unit)? = null,
) {
    companion object {
        private const val PEER_RING_CAPACITY = 4800 // 100 ms @ 48 kHz
        private const val MAX_BACKLOG_SAMPLES = 2880 // 60 ms @ 48 kHz
        private const val LEVEL_EMIT_INTERVAL_MS = 50L
        private const val SILENCE_THRESHOLD_DB = -72f
        private const val SPEAK_ACTIVITY_THRESHOLD_DB = -48f
    }

    private class PeerStream(val peerId: String) {
        val ring = FloatArray(PEER_RING_CAPACITY)
        var head = 0
        var tail = 0
        var count = 0
        var gain = 1.0f
        var smoothedDb = -85f
        var lastEmittedDb = -85f
        var lastEmitTimeMs = 0L
        var hadSignalOnLastEmit = false
        var hasReceivedSamples = false

        fun pushSample(sample: Float) {
            if (count >= MAX_BACKLOG_SAMPLES) {
                // Drop oldest sample to cap playout backlog at 60 ms.
                tail = (tail + 1) % ring.size
                count--
            } else if (count == ring.size) {
                tail = (tail + 1) % ring.size
                count--
            }
            ring[head] = if (sample.isFinite()) sample else 0f
            head = (head + 1) % ring.size
            count++
        }

        fun popSampleOrZero(): Float {
            if (count <= 0) return 0f
            val s = ring[tail]
            tail = (tail + 1) % ring.size
            count--
            return s
        }
    }

    private val lock = Any()
    private val peers = LinkedHashMap<String, PeerStream>()
    private val dugan = DuganAutomixer(maxSlots = 8)
    private var duganInputs = FloatArray(8)
    private var duganMask = BooleanArray(8)
    private var resampleScratch = FloatArray(2048)

    fun registerPeer(peerId: String) {
        synchronized(lock) {
            peers.getOrPut(peerId) { PeerStream(peerId) }
        }
    }

    fun unregisterPeer(peerId: String) {
        synchronized(lock) {
            val removed = peers.remove(peerId)
            if (removed != null && peers.isEmpty()) {
                dugan.reset()
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            peers.clear()
            dugan.reset()
        }
    }

    fun setPeerGain(peerId: String, gain: Float) {
        val clamped = gain.coerceIn(0f, 2f)
        synchronized(lock) {
            peers[peerId]?.gain = clamped
        }
    }

    fun pushPeerPcm16(
        peerId: String,
        data: ByteArray,
        byteOffset: Int,
        byteLength: Int,
        sampleRate: Int,
        channels: Int,
        littleEndian: Boolean = true,
    ) {
        val ch = channels.coerceAtLeast(1)
        val bytesPerFrame = ch * 2
        if (byteLength < bytesPerFrame || byteOffset < 0 || byteOffset + byteLength > data.size) return
        val frameCount = byteLength / bytesPerFrame
        if (frameCount <= 0) return

        ensureResampleCapacity(frameCount)
        val bb = ByteBuffer.wrap(data, byteOffset, frameCount * bytesPerFrame)
            .order(if (littleEndian) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)

        for (i in 0 until frameCount) {
            var sum = 0f
            for (c in 0 until ch) {
                sum += bb.short.toFloat() / 32768f
            }
            resampleScratch[i] = sum / ch
        }

        pushPeerFloatMono(peerId, resampleScratch, frameCount, sampleRate)
    }

    fun pushPeerFloatMono(peerId: String, samples: FloatArray, frameCount: Int, sampleRate: Int) {
        val n = min(frameCount, samples.size)
        if (n <= 0) return

        val inRate = sampleRate.coerceAtLeast(8000)
        val emitPair: Pair<String, Float>? = synchronized(lock) {
            val stream = peers.getOrPut(peerId) { PeerStream(peerId) }
            var sumSq = 0.0
            for (i in 0 until n) {
                val s = if (samples[i].isFinite()) samples[i] else 0f
                sumSq += s.toDouble() * s.toDouble()
            }

            if (inRate == outputSampleRate) {
                for (i in 0 until n) {
                    stream.pushSample(samples[i])
                }
            } else {
                val outFrames = max(1, ((n.toLong() * outputSampleRate) / inRate).toInt())
                val step = if (outFrames > 1) (n - 1).toDouble() / (outFrames - 1) else 0.0
                for (o in 0 until outFrames) {
                    val pos = o * step
                    val idx0 = pos.toInt().coerceIn(0, n - 1)
                    val idx1 = min(idx0 + 1, n - 1)
                    val frac = (pos - idx0).toFloat()
                    val v0 = if (samples[idx0].isFinite()) samples[idx0] else 0f
                    val v1 = if (samples[idx1].isFinite()) samples[idx1] else 0f
                    stream.pushSample(v0 + (v1 - v0) * frac)
                }
            }

            val rms = sqrt(sumSq / n).toFloat()
            val rawDb = (20f * log10(rms + 1e-6f)).coerceIn(-85f, 0f)
            if (!stream.hasReceivedSamples) {
                stream.smoothedDb = rawDb
                stream.hasReceivedSamples = true
            } else {
                val alpha = if (rawDb > stream.smoothedDb) 0.55f else 0.15f
                stream.smoothedDb = stream.smoothedDb * (1f - alpha) + rawDb * alpha
            }

            val now = System.currentTimeMillis()
            val crossedSpeaking =
                (stream.smoothedDb >= SPEAK_ACTIVITY_THRESHOLD_DB && stream.lastEmittedDb < SPEAK_ACTIVITY_THRESHOLD_DB) ||
                    (stream.smoothedDb < SILENCE_THRESHOLD_DB && stream.hadSignalOnLastEmit)
            val significantJump = abs(stream.smoothedDb - stream.lastEmittedDb) >= 12f
            val elapsed = now - stream.lastEmitTimeMs >= LEVEL_EMIT_INTERVAL_MS
            if (onPeerLevelDb != null && (crossedSpeaking || significantJump || elapsed)) {
                stream.lastEmitTimeMs = now
                stream.lastEmittedDb = stream.smoothedDb
                stream.hadSignalOnLastEmit = stream.smoothedDb >= SILENCE_THRESHOLD_DB
                Pair(peerId, stream.smoothedDb)
            } else {
                null
            }
        }

        if (emitPair != null) {
            onPeerLevelDb?.invoke(emitPair.first, emitPair.second)
        }
    }

    /**
     * Mixes up to [frameCount] mono samples from all registered remote peers into [outMono].
     * Always fills `outMono[0 until frameCount]` (writing `0f` during silence).
     *
     * @return Number of active contributing peer streams during this block.
     */
    fun mixInto(outMono: FloatArray, frameCount: Int): Int {
        val frames = min(frameCount, outMono.size)
        if (frames <= 0) return 0

        synchronized(lock) {
            if (peers.isEmpty()) {
                outMono.fill(0f, 0, frames)
                return 0
            }

            val activeStreams = ArrayList<PeerStream>(peers.size)
            for (stream in peers.values) {
                if (stream.count > 0 && stream.gain > 0.0001f) {
                    activeStreams.add(stream)
                } else if (stream.count > 0) {
                    // Drain muted peer's queued frames so its buffer does not drift when unmuted.
                    val drain = min(stream.count, frames)
                    for (i in 0 until drain) {
                        stream.popSampleOrZero()
                    }
                }
            }

            val activeCount = activeStreams.size
            if (activeCount == 0) {
                outMono.fill(0f, 0, frames)
                return 0
            }

            val slotCount = min(activeCount, dugan.maxSlots)
            if (duganInputs.size < dugan.maxSlots) {
                duganInputs = FloatArray(dugan.maxSlots)
                duganMask = BooleanArray(dugan.maxSlots)
            }

            val multiNormScale = if (activeCount >= 2) (1f / sqrt(activeCount.toFloat())) else 1f
            for (i in 0 until frames) {
                duganMask.fill(false)
                var unitySum = 0f
                for (p in 0 until activeCount) {
                    val sample = activeStreams[p].popSampleOrZero() * activeStreams[p].gain
                    unitySum += sample
                    if (p < slotCount) {
                        duganInputs[p] = sample
                        duganMask[p] = abs(sample) > 1e-6f || activeStreams[p].gain > 0f
                    }
                }
                val duganSample = dugan.mixSample(duganInputs, duganMask, slotCount)
                val combined = if (activeCount == 1) {
                    unitySum.coerceIn(-0.98f, 0.98f)
                } else {
                    val normalizedUnity = unitySum * multiNormScale
                    val blended = 0.60f * duganSample + 0.40f * normalizedUnity
                    (0.95f * tanh((blended / 0.95f).toDouble())).toFloat()
                }
                outMono[i] = combined
            }
            return activeCount
        }
    }

    private fun ensureResampleCapacity(needed: Int) {
        if (resampleScratch.size < needed) {
            resampleScratch = FloatArray(max(needed, resampleScratch.size * 2))
        }
    }
}
