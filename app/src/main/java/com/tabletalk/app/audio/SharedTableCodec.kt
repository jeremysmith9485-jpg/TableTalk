package com.tabletalk.app.audio

import com.tabletalk.app.model.StreamCodec
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Binary Shared Table audio codec matching tabletone.ai.studio's WebSocket framing:
 * - Magic 0xA1 (161): 8-byte header + 16-bit LE PCM
 * - Magic 0xA2 (162): 12-byte header + 4-bit IMA-ADPCM (4:1 compression)
 */
object SharedTableCodec {

    const val MAGIC_PCM_16: Byte = 0xA1.toByte()
    const val MAGIC_ADPCM_4: Byte = 0xA2.toByte()

    private val IMA_INDEX_TABLE = intArrayOf(
        -1, -1, -1, -1, 2, 4, 6, 8,
        -1, -1, -1, -1, 2, 4, 6, 8,
    )

    private val IMA_STEP_TABLE = intArrayOf(
        7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
        19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
        50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
        130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
        337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
        876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
        2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
        5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
        15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
    )

    data class DecodedPacket(
        val samples: FloatArray,
        val sampleRate: Int,
        val sequence: Int,
        val lowLatencyFlag: Boolean,
    )

    class EncoderState {
        var predictor: Int = 0
        var stepIndex: Int = 0
        var sequence: Int = 0
    }

    fun encodePcm16(
        samples: FloatArray,
        frameCount: Int,
        sampleRate: Int,
        seq: Int,
        lowLatencyFlag: Boolean,
    ): ByteArray {
        val buf = ByteBuffer.allocate(8 + frameCount * 2).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(MAGIC_PCM_16)
        buf.put(if (lowLatencyFlag) 1.toByte() else 0.toByte())
        buf.putShort((seq and 0xFFFF).toShort())
        buf.putInt(sampleRate)
        for (i in 0 until frameCount) {
            val clamped = samples[i].coerceIn(-1f, 1f)
            val s16 = (clamped * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
            buf.putShort(s16)
        }
        return buf.array()
    }

    fun encodeAdpcm4(
        samples: FloatArray,
        frameCount: Int,
        sampleRate: Int,
        state: EncoderState,
        lowLatencyFlag: Boolean,
    ): ByteArray {
        val payloadBytes = (frameCount + 1) / 2
        val buf = ByteBuffer.allocate(12 + payloadBytes).order(ByteOrder.LITTLE_ENDIAN)
        val flags = (if (lowLatencyFlag) 1 else 0) or ((state.stepIndex and 0x7F) shl 1)
        val seq = state.sequence
        state.sequence = (seq + 1) and 0xFFFF

        buf.put(MAGIC_ADPCM_4)
        buf.put(flags.toByte())
        buf.putShort(seq.toShort())
        buf.putInt(sampleRate)
        buf.putShort(state.predictor.coerceIn(-32768, 32767).toShort())
        buf.putShort(frameCount.coerceIn(0, 65535).toShort())

        var pred = state.predictor
        var stepIdx = state.stepIndex.coerceIn(0, 88)
        var packed = 0

        for (i in 0 until frameCount) {
            val target = (samples[i].coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767)
            val step = IMA_STEP_TABLE[stepIdx]
            var diff = target - pred
            var nibble = 0
            if (diff < 0) {
                nibble = 8
                diff = -diff
            }
            var delta = step shr 3
            if (diff >= step) {
                nibble = nibble or 4
                diff -= step
                delta += step
            }
            if (diff >= (step shr 1)) {
                nibble = nibble or 2
                diff -= (step shr 1)
                delta += (step shr 1)
            }
            if (diff >= (step shr 2)) {
                nibble = nibble or 1
                delta += (step shr 2)
            }

            pred = if ((nibble and 8) != 0) pred - delta else pred + delta
            pred = pred.coerceIn(-32768, 32767)
            stepIdx = (stepIdx + IMA_INDEX_TABLE[nibble]).coerceIn(0, 88)

            if ((i and 1) == 0) {
                packed = nibble and 0x0F
            } else {
                packed = packed or ((nibble and 0x0F) shl 4)
                buf.put(packed.toByte())
            }
        }
        if ((frameCount and 1) == 1) {
            buf.put(packed.toByte())
        }

        state.predictor = pred
        state.stepIndex = stepIdx
        return buf.array()
    }

    fun encodeFrame(
        codec: StreamCodec,
        samples: FloatArray,
        frameCount: Int,
        sampleRate: Int,
        state: EncoderState,
        lowLatencyFlag: Boolean,
    ): ByteArray {
        return when (codec) {
            StreamCodec.PCM_16BIT -> {
                val seq = state.sequence
                state.sequence = (seq + 1) and 0xFFFF
                encodePcm16(samples, frameCount, sampleRate, seq, lowLatencyFlag)
            }
            else -> encodeAdpcm4(samples, frameCount, sampleRate, state, lowLatencyFlag)
        }
    }

    fun decode(bytes: ByteArray): DecodedPacket? {
        if (bytes.size < 8) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = buf.get()
        return when (magic) {
            MAGIC_PCM_16 -> {
                val flags = buf.get().toInt() and 0xFF
                val seq = buf.short.toInt() and 0xFFFF
                val sampleRate = buf.int.coerceIn(8000, 96000)
                val count = (bytes.size - 8) / 2
                val out = FloatArray(count)
                for (i in 0 until count) {
                    out[i] = buf.short / 32768f
                }
                DecodedPacket(out, sampleRate, seq, (flags and 1) != 0)
            }
            MAGIC_ADPCM_4 -> {
                if (bytes.size < 12) return null
                val flags = buf.get().toInt() and 0xFF
                val seq = buf.short.toInt() and 0xFFFF
                val sampleRate = buf.int.coerceIn(8000, 96000)
                var pred = buf.short.toInt()
                val sampleCount = buf.short.toInt() and 0xFFFF
                var stepIdx = ((flags ushr 1) and 0x7F).coerceIn(0, 88)

                val maxAvailable = (bytes.size - 12) * 2
                val count = min(sampleCount, maxAvailable)
                val out = FloatArray(count)
                var currentByte = 0

                for (i in 0 until count) {
                    val nibble = if ((i and 1) == 0) {
                        currentByte = buf.get().toInt() and 0xFF
                        currentByte and 0x0F
                    } else {
                        (currentByte ushr 4) and 0x0F
                    }
                    val step = IMA_STEP_TABLE[stepIdx]
                    var delta = step shr 3
                    if ((nibble and 4) != 0) delta += step
                    if ((nibble and 2) != 0) delta += (step shr 1)
                    if ((nibble and 1) != 0) delta += (step shr 2)
                    pred = if ((nibble and 8) != 0) pred - delta else pred + delta
                    pred = pred.coerceIn(-32768, 32767)
                    stepIdx = (stepIdx + IMA_INDEX_TABLE[nibble]).coerceIn(0, 88)
                    out[i] = pred / 32768f
                }
                DecodedPacket(out, sampleRate, seq, (flags and 1) != 0)
            }
            else -> null
        }
    }
}

/**
 * Thread-safe jitter buffer for Shared Table remote listeners with sample-rate resampling and drift guard.
 */
class RemoteJitterBuffer(private val capacity: Int = 48000) {
    private val ring = FloatArray(capacity)
    private var writePos = 0
    private var readPos = 0
    private var bufferedCount = 0

    @Synchronized
    fun clear() {
        writePos = 0
        readPos = 0
        bufferedCount = 0
    }

    @Synchronized
    fun available(): Int = bufferedCount

    @Synchronized
    fun pushPacket(
        samples: FloatArray,
        sourceRate: Int,
        targetRate: Int,
        targetJitterMs: Float = 8f,
    ) {
        val ratio = if (sourceRate == targetRate || sourceRate <= 0) {
            1.0
        } else {
            sourceRate.toDouble() / targetRate.toDouble()
        }
        val outCount = if (ratio == 1.0) {
            samples.size
        } else {
            max(1, (samples.size / ratio).toInt())
        }

        // Resync if buffer backlog exceeds 100 ms to protect low-latency listening
        val maxBacklog = (targetRate * 0.10f).toInt().coerceAtLeast(512)
        if (bufferedCount + outCount > maxBacklog) {
            val targetFill = (targetRate * (targetJitterMs / 1000f)).toInt().coerceIn(0, maxBacklog / 2)
            val drop = (bufferedCount - targetFill).coerceAtLeast(0)
            readPos = (readPos + drop) % capacity
            bufferedCount -= drop
        }

        for (i in 0 until outCount) {
            val sample = if (ratio == 1.0) {
                samples[i]
            } else {
                val srcIdx = i * ratio
                val idx0 = srcIdx.toInt().coerceIn(0, samples.lastIndex)
                val idx1 = min(samples.lastIndex, idx0 + 1)
                val frac = (srcIdx - idx0).toFloat()
                samples[idx0] * (1f - frac) + samples[idx1] * frac
            }
            if (bufferedCount < capacity) {
                ring[writePos] = sample
                writePos = (writePos + 1) % capacity
                bufferedCount++
            }
        }
    }

    @Synchronized
    fun popBlock(output: FloatArray, frameCount: Int): Int {
        val toRead = min(frameCount, bufferedCount)
        for (i in 0 until toRead) {
            output[i] = ring[readPos]
            readPos = (readPos + 1) % capacity
        }
        bufferedCount -= toRead
        for (i in toRead until frameCount) {
            output[i] = 0f
        }
        return toRead
    }
}
