package com.tabletalk.app

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class WavAudio(
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int,
    val audioFormat: Int,
    val monoSamples: FloatArray,
)

object WavTestUtil {

    fun loadResourceWav(resourcePath: String, targetSampleRate: Int = 48000): WavAudio {
        val stream = WavTestUtil::class.java.classLoader?.getResourceAsStream(resourcePath)
            ?: File("src/test/resources/$resourcePath").takeIf { it.exists() }?.inputStream()
            ?: File("app/src/test/resources/$resourcePath").takeIf { it.exists() }?.inputStream()
            ?: error("Missing test audio resource: $resourcePath")
        val raw = stream.use { readWav(it) }
        return if (raw.sampleRate == targetSampleRate) {
            raw
        } else {
            raw.copy(
                sampleRate = targetSampleRate,
                monoSamples = resampleLinear(raw.monoSamples, raw.sampleRate, targetSampleRate),
            )
        }
    }

    fun readWav(file: File): WavAudio = file.inputStream().use { readWav(it) }

    fun readWav(input: InputStream): WavAudio {
        val bytes = input.readBytes()
        require(bytes.size >= 44) { "WAV too small: ${bytes.size}" }
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val riff = String(bytes, 0, 4, Charsets.US_ASCII)
        val wave = String(bytes, 8, 4, Charsets.US_ASCII)
        require(riff == "RIFF" && wave == "WAVE") { "Not a RIFF/WAVE file ($riff/$wave)" }

        var audioFormat = 1
        var channels = 1
        var sampleRate = 48000
        var bitsPerSample = 16
        var dataOffset = -1
        var dataSize = 0

        var pos = 12
        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkSize = buf.getInt(pos + 4)
            val payloadStart = pos + 8
            if (chunkId == "fmt " && payloadStart + 16 <= bytes.size) {
                audioFormat = buf.getShort(payloadStart).toInt() and 0xFFFF
                channels = buf.getShort(payloadStart + 2).toInt() and 0xFFFF
                sampleRate = buf.getInt(payloadStart + 4)
                bitsPerSample = buf.getShort(payloadStart + 14).toInt() and 0xFFFF
                if (audioFormat == 0xFFFE && chunkSize >= 40 && payloadStart + 26 <= bytes.size) {
                    audioFormat = buf.getShort(payloadStart + 24).toInt() and 0xFFFF
                }
            } else if (chunkId == "data") {
                dataOffset = payloadStart
                dataSize = min(chunkSize, bytes.size - payloadStart)
                break
            }
            val paddedSize = chunkSize + (chunkSize and 1)
            pos = payloadStart + max(0, paddedSize)
        }
        require(dataOffset >= 0 && dataSize > 0) { "No data chunk in WAV" }

        val bytesPerSample = max(1, bitsPerSample / 8)
        val bytesPerFrame = bytesPerSample * max(1, channels)
        val totalFrames = dataSize / bytesPerFrame
        val mono = FloatArray(totalFrames)

        var idx = dataOffset
        for (f in 0 until totalFrames) {
            var chSum = 0.0
            for (c in 0 until channels) {
                val sample = when {
                    audioFormat == 3 && bitsPerSample == 32 -> {
                        buf.getFloat(idx).toDouble()
                    }
                    audioFormat == 1 && bitsPerSample == 16 -> {
                        buf.getShort(idx).toDouble() / 32768.0
                    }
                    audioFormat == 1 && bitsPerSample == 24 -> {
                        val b0 = bytes[idx].toInt() and 0xFF
                        val b1 = bytes[idx + 1].toInt() and 0xFF
                        val b2 = bytes[idx + 2].toInt() // signed
                        val signed = (b2 shl 16) or (b1 shl 8) or b0
                        signed.toDouble() / 8388608.0
                    }
                    audioFormat == 1 && bitsPerSample == 32 -> {
                        buf.getInt(idx).toDouble() / 2147483648.0
                    }
                    audioFormat == 1 && bitsPerSample == 8 -> {
                        ((bytes[idx].toInt() and 0xFF) - 128).toDouble() / 128.0
                    }
                    else -> error("Unsupported WAV format=$audioFormat bits=$bitsPerSample")
                }
                chSum += sample
                idx += bytesPerSample
            }
            mono[f] = (chSum / channels).toFloat().coerceIn(-1f, 1f)
        }

        return WavAudio(
            sampleRate = sampleRate,
            channels = channels,
            bitsPerSample = bitsPerSample,
            audioFormat = audioFormat,
            monoSamples = mono,
        )
    }

    fun writeMono16BitWav(file: File, samples: FloatArray, sampleRate: Int) {
        file.parentFile?.mkdirs()
        val dataSize = samples.size * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(sampleRate)
        header.putInt(sampleRate * 2)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize)

        val pcmBytes = ByteArray(dataSize)
        val pcmBuf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) {
            val clamped = (s.coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            pcmBuf.putShort(clamped)
        }

        file.outputStream().use { out ->
            out.write(header.array())
            out.write(pcmBytes)
        }
    }

    fun resampleLinear(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (srcRate == dstRate || input.isEmpty()) return input.copyOf()
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val outLen = max(1, (input.size / ratio).toInt())
        val out = FloatArray(outLen)
        for (i in 0 until outLen) {
            val pos = i * ratio
            val idx = pos.toInt().coerceIn(0, input.size - 1)
            val frac = (pos - idx).toFloat()
            val s0 = input[idx]
            val s1 = input[min(input.size - 1, idx + 1)]
            out[i] = s0 + frac * (s1 - s0)
        }
        return out
    }

    fun rmsDb(samples: FloatArray, start: Int = 0, end: Int = samples.size): Float {
        val lo = max(0, start)
        val hi = min(samples.size, end)
        if (hi <= lo) return -90f
        var sumSq = 0.0
        for (i in lo until hi) {
            val v = samples[i].toDouble()
            sumSq += v * v
        }
        val rms = sqrt(sumSq / (hi - lo))
        return (20.0 * log10(max(1e-5, rms))).toFloat()
    }

    fun scaleToTargetRmsDb(samples: FloatArray, targetDb: Float, start: Int = 0, end: Int = samples.size): FloatArray {
        val currentDb = rmsDb(samples, start, end)
        val gain = Math.pow(10.0, ((targetDb - currentDb) / 20.0)).toFloat()
        return FloatArray(samples.size) { i -> (samples[i] * gain).coerceIn(-0.98f, 0.98f) }
    }

    /**
     * Builds realistic multi-formant modulated speech alternating active phrases and 1.2s crowd pauses
     * at the target RMS dBFS.
     */
    fun generateForegroundSpeechWithPauses(
        totalSamples: Int,
        sampleRate: Int,
        targetActiveRmsDb: Float,
    ): Pair<FloatArray, BooleanArray> {
        val out = FloatArray(totalSamples)
        val isActive = BooleanArray(totalSamples)
        // Cycle: 1.8 s active speech, 1.2 s pause
        val cycleSamples = (3.0 * sampleRate).toInt()
        val activeSamples = (1.8 * sampleRate).toInt()

        var phase = 0.0
        var activeSqSum = 0.0
        var activeCount = 0

        for (n in 0 until totalSamples) {
            val inCycle = n % cycleSamples
            // Keep first 1.5 s as initial crowd noise calibration window, then start speech cycles
            val speaking = n >= (1.5 * sampleRate).toInt() && inCycle < activeSamples
            isActive[n] = speaking
            if (speaking) {
                val t = n.toDouble() / sampleRate
                // Syllabic ~4.2 Hz modulation + consonant micro-pauses
                val syllEnv = 0.55 + 0.45 * sin(2.0 * PI * 4.2 * t)
                val fadeIn = min(1.0, inCycle / (0.04 * sampleRate))
                val fadeOut = min(1.0, (activeSamples - inCycle) / (0.04 * sampleRate))
                val env = syllEnv * fadeIn * fadeOut

                // Varying fundamental frequency 135..175 Hz
                val f0 = 148.0 + 18.0 * sin(2.0 * PI * 1.1 * t)
                phase += f0 / sampleRate
                if (phase >= 1.0) phase -= 1.0

                // Rich harmonic vocal spectrum across F0, F1 (~580 Hz), F2 (~1850 Hz), F3 (~2850 Hz)
                val h1 = sin(2.0 * PI * phase) * 0.42
                val h2 = sin(2.0 * PI * phase * 2.0) * 0.30
                val h3 = sin(2.0 * PI * phase * 4.0) * 0.35
                val h4 = sin(2.0 * PI * phase * 7.0) * 0.18
                val h5 = sin(2.0 * PI * phase * 12.0) * 0.22
                val h6 = sin(2.0 * PI * phase * 18.0) * 0.12
                val sample = ((h1 + h2 + h3 + h4 + h5 + h6) * env).toFloat()
                out[n] = sample
                activeSqSum += (sample * sample).toDouble()
                activeCount++
            }
        }

        if (activeCount > 0) {
            val curActiveDb = (20.0 * log10(max(1e-5, sqrt(activeSqSum / activeCount)))).toFloat()
            val gain = Math.pow(10.0, ((targetActiveRmsDb - curActiveDb) / 20.0)).toFloat()
            for (n in 0 until totalSamples) {
                out[n] = (out[n] * gain).coerceIn(-0.95f, 0.95f)
            }
        }
        return out to isActive
    }
}
