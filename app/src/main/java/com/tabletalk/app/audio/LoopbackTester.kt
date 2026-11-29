package com.tabletalk.app.audio

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.MicrophoneDirection
import android.os.Build
import androidx.core.content.ContextCompat
import com.tabletalk.app.model.AncCalibrationResult
import com.tabletalk.app.model.BufferProfile
import com.tabletalk.app.model.FilterType
import com.tabletalk.app.model.LoopbackResult
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Measures real-world mouth-to-ear latency using an acoustic 2900+3700 Hz 4.5 ms impulse burst
 * captured through the phone/tablet microphone while held near an earbud.
 */
class LoopbackTester(private val context: Context) {

    @SuppressLint("MissingPermission")
    fun measureOnce(
        sampleRate: Int,
        bufferFrames: Int,
        bufferProfile: BufferProfile,
        routeLabel: String,
        preferredMic: AudioDeviceInfo?,
        bypassSpatializer: Boolean,
    ): Result<LoopbackResult> {
        val granted = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            return Result.failure(IllegalStateException("Microphone permission is required for earbud delay measurement."))
        }

        val captureDurationSec = 0.50f
        val totalSamples = (sampleRate * captureDurationSec).toInt()
        val burstPreSilence = (sampleRate * 0.045f).toInt()
        val burstSamples = (sampleRate * 0.0045f).toInt().coerceAtLeast(32)

        val playbackStereo = ShortArray(totalSamples * 2)
        val attackSamples = max(1, (sampleRate * 0.0008f).toInt())
        for (i in 0 until burstSamples) {
            val t = i.toDouble() / sampleRate
            val env = if (i < attackSamples) {
                i.toDouble() / attackSamples
            } else {
                exp(-5.5 * (i - attackSamples).toDouble() / burstSamples)
            }
            val sine2900 = sin(2.0 * PI * 2900.0 * t)
            val triPhase = (3700.0 * t) % 1.0
            val tri3700 = 4.0 * abs(triPhase - 0.5) - 1.0
            val sample = ((sine2900 * 0.55 + tri3700 * 0.45) * env * 0.85 * 32767.0)
                .toInt()
                .coerceIn(-32767, 32767)
                .toShort()
            val idx = (burstPreSilence + i) * 2
            playbackStereo[idx] = sample
            playbackStereo[idx + 1] = sample
        }

        val minRecBytes = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val minPlayBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val recBufBytes = max(minRecBytes, bufferFrames * 4)
        val playBufBytes = max(minPlayBytes, bufferFrames * 8)

        val record = createAudioRecordWithFallback(sampleRate, recBufBytes, preferredMic)
        val track = createAudioTrackWithFallback(sampleRate, playBufBytes, bypassSpatializer)

        if (record == null || track == null) {
            runCatching { record?.release() }
            runCatching { track?.release() }
            return Result.failure(IllegalStateException("Audio loopback device initialization failed."))
        }

        val recorded = ShortArray(totalSamples)
        return try {
            record.startRecording()
            track.play()

            val chunk = max(128, bufferFrames)
            var playCursor = 0
            var recCursor = 0
            val tempRec = ShortArray(chunk)

            while (recCursor < totalSamples) {
                if (playCursor < playbackStereo.size) {
                    val toWrite = min(chunk * 2, playbackStereo.size - playCursor)
                    track.write(playbackStereo, playCursor, toWrite)
                    playCursor += toWrite
                }
                val toRead = min(chunk, totalSamples - recCursor)
                val readCount = record.read(tempRec, 0, toRead)
                if (readCount > 0) {
                    System.arraycopy(tempRec, 0, recorded, recCursor, readCount)
                    recCursor += readCount
                } else {
                    break
                }
            }

            analyzeImpulseResponse(
                recorded = recorded,
                sampleRate = sampleRate,
                burstPreSilence = burstPreSilence,
                bufferProfile = bufferProfile,
                routeLabel = routeLabel,
            )
        } finally {
            runCatching { record.stop() }
            runCatching { record.release() }
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    /**
     * Plays a 3-second 45–450 Hz log chirp through the headphones while recording through [preferredMic]
     * to fit the 32-tap FxNLMS secondary path S_hat(z) + hardware delay.
     */
    @SuppressLint("MissingPermission")
    fun calibrateAncOnce(
        sampleRate: Int,
        bufferFrames: Int,
        preferredMic: AudioDeviceInfo?,
        bypassSpatializer: Boolean,
        ancCutoffHz: Float,
    ): Result<AncCalibrationResult> {
        val granted = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            return Result.failure(IllegalStateException("Microphone permission is required for headphone ANC calibration."))
        }

        val chirpMono = AncCalibrator.generateLogChirp(sampleRate)
        val totalSamples = chirpMono.size
        val playbackStereo = ShortArray(totalSamples * 2)
        for (i in 0 until totalSamples) {
            val s = (chirpMono[i].coerceIn(-0.95f, 0.95f) * 32767.0f).toInt().coerceIn(-32767, 32767).toShort()
            playbackStereo[i * 2] = s
            playbackStereo[i * 2 + 1] = s
        }

        val minRecBytes = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val minPlayBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val recBufBytes = max(minRecBytes, bufferFrames * 8)
        val playBufBytes = max(minPlayBytes, bufferFrames * 16)

        val record = createAudioRecordWithFallback(sampleRate, recBufBytes, preferredMic)
        val track = createAudioTrackWithFallback(sampleRate, playBufBytes, bypassSpatializer)

        if (record == null || track == null) {
            runCatching { record?.release() }
            runCatching { track?.release() }
            return Result.failure(IllegalStateException("Audio calibration stream initialization failed."))
        }

        val recorded = FloatArray(totalSamples)
        return try {
            record.startRecording()
            track.play()

            val chunk = max(256, bufferFrames * 2)
            var playCursor = 0
            var recCursor = 0
            val tempRec = ShortArray(chunk)

            while (recCursor < totalSamples) {
                if (playCursor < playbackStereo.size) {
                    val toWrite = min(chunk * 2, playbackStereo.size - playCursor)
                    track.write(playbackStereo, playCursor, toWrite)
                    playCursor += toWrite
                }
                val toRead = min(chunk, totalSamples - recCursor)
                val readCount = record.read(tempRec, 0, toRead)
                if (readCount > 0) {
                    for (k in 0 until readCount) {
                        recorded[recCursor + k] = tempRec[k] / 32768.0f
                    }
                    recCursor += readCount
                } else {
                    break
                }
            }

            AncCalibrator.estimateSecondaryPath(
                recordedMono = recorded,
                referenceChirp = chirpMono,
                sampleRate = sampleRate,
                cutoffHz = ancCutoffHz,
            )
        } finally {
            runCatching { record.stop() }
            runCatching { record.release() }
            runCatching { track.stop() }
            runCatching { track.release() }
        }
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecordWithFallback(
        sampleRate: Int,
        bufferBytes: Int,
        preferredMic: AudioDeviceInfo?,
    ): AudioRecord? {
        val sources = intArrayOf(MediaRecorder.AudioSource.VOICE_RECOGNITION, MediaRecorder.AudioSource.MIC)
        for (src in sources) {
            val rec = runCatching {
                AudioRecord(src, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes)
            }.getOrNull()
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) {
                if (src == MediaRecorder.AudioSource.VOICE_RECOGNITION && preferredMic != null) {
                    rec.setPreferredDevice(preferredMic)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    rec.setPreferredMicrophoneDirection(MicrophoneDirection.MIC_DIRECTION_TOWARDS_USER)
                }
                return rec
            }
            runCatching { rec?.release() }
        }
        return null
    }

    private fun createAudioTrackWithFallback(
        sampleRate: Int,
        bufferBytes: Int,
        bypassSpatializer: Boolean,
    ): AudioTrack? {
        val perfModes = intArrayOf(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY, AudioTrack.PERFORMANCE_MODE_NONE)
        for (perf in perfModes) {
            val attrBuilder = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S_V2 && bypassSpatializer) {
                attrBuilder.setSpatializationBehavior(AudioAttributes.SPATIALIZATION_BEHAVIOR_NEVER)
            }
            val track = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(attrBuilder.build())
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build(),
                    )
                    .setBufferSizeInBytes(bufferBytes)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(perf)
                    .build()
            }.getOrNull()
            if (track != null && track.state == AudioTrack.STATE_INITIALIZED) {
                return track
            }
            runCatching { track?.release() }
        }
        return null
    }

    private fun analyzeImpulseResponse(
        recorded: ShortArray,
        sampleRate: Int,
        burstPreSilence: Int,
        bufferProfile: BufferProfile,
        routeLabel: String,
    ): Result<LoopbackResult> {
        val bandpass = BiquadFilter().apply {
            configure(FilterType.BANDPASS, 3100.0, sampleRate.toDouble(), q = 1.4)
        }
        val binSamples = max(1, (sampleRate * 0.002f).toInt())
        val totalBins = recorded.size / binSamples
        val binEnv = FloatArray(totalBins)

        for (b in 0 until totalBins) {
            var peak = 0f
            val base = b * binSamples
            for (k in 0 until binSamples) {
                val filtered = bandpass.process(recorded[base + k] / 32768f)
                val mag = abs(filtered)
                if (mag > peak) peak = mag
            }
            binEnv[b] = peak
        }

        val startBin = ((burstPreSilence + (sampleRate * 0.008f).toInt()) / binSamples)
            .coerceIn(1, max(1, totalBins - 2))
        val endBin = min(totalBins - 2, startBin + (440 / 2))

        val preBurstBins = max(1, burstPreSilence / binSamples)
        var baselineSum = 0f
        for (b in 0 until preBurstBins) {
            baselineSum += binEnv[b]
        }
        val baseline = baselineSum / preBurstBins

        var bestBin = -1
        var bestVal = 0f
        for (b in startBin..endBin) {
            if (binEnv[b] > bestVal) {
                bestVal = binEnv[b]
                bestBin = b
            }
        }

        val threshold = max(baseline * 3.8f, 0.012f)
        if (bestBin < 0 || bestVal < threshold) {
            return Result.failure(
                IllegalStateException("Could not detect earbud chime. Hold one earbud 2–4 cm from the bottom mic and raise media volume."),
            )
        }

        val y0 = binEnv[bestBin - 1]
        val y1 = binEnv[bestBin]
        val y2 = binEnv[bestBin + 1]
        val denom = y0 - 2f * y1 + y2
        val delta = if (abs(denom) > 1e-6f) (0.5f * (y0 - y2) / denom).coerceIn(-0.5f, 0.5f) else 0f

        val peakSample = (bestBin + delta + 0.5f) * binSamples
        val measuredMs = (((peakSample - burstPreSilence) / sampleRate.toFloat()) * 1000f)
            .coerceAtLeast(2.0f)
        val snr = bestVal / max(1e-4f, baseline)
        val confidence = ((snr - 3.5f) / 16f).coerceIn(0.25f, 0.99f)

        return Result.success(
            LoopbackResult(
                id = System.currentTimeMillis(),
                measuredMs = measuredMs,
                confidence = confidence,
                routeLabel = routeLabel,
                bufferProfile = bufferProfile,
                sampleRate = sampleRate,
                timestampMs = System.currentTimeMillis(),
            ),
        )
    }
}
