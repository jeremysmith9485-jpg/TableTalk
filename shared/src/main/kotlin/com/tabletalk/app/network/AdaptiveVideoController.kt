package com.tabletalk.app.network

import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class VideoQualityTier(
    val label: String,
    val width: Int,
    val height: Int,
    val maxFps: Int,
    val maxBitrateBps: Int,
    val scaleDownBy: Double,
) {
    HD_720P("720p", 1280, 720, 24, 900_000, 1.0),
    SD_360P("360p", 640, 360, 20, 360_000, 2.0),
    LOW_180P("180p", 320, 180, 15, 140_000, 4.0),
    PAUSED("Paused (Audio Priority)", 0, 0, 0, 0, 4.0),
}

data class NetworkQualitySample(
    val availableOutgoingBitrateBps: Int,
    val packetLossPercent: Float,
    val rttMs: Int,
    val timestampMs: Long,
)

data class AdaptiveVideoDecision(
    val tier: VideoQualityTier,
    val videoActive: Boolean,
    val audioPriorityMultiplier: Double = 4.0,
    val reason: String,
)

/**
 * Downscaled ARGB frame snapshot suitable for cross-platform Compose Video Strip thumbnails.
 * [equals]/[hashCode] compare metadata so Compose recomposes on new frames in O(1).
 */
class VideoFrameSnapshot(
    val peerId: String,
    val width: Int,
    val height: Int,
    val argbPixels: IntArray,
    val timestampMs: Long,
) {
    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is VideoFrameSnapshot &&
                peerId == other.peerId &&
                width == other.width &&
                height == other.height &&
                timestampMs == other.timestampMs)

    override fun hashCode(): Int {
        var result = peerId.hashCode()
        result = 31 * result + width
        result = 31 * result + height
        result = 31 * result + timestampMs.hashCode()
        return result
    }
}

/**
 * Pure-Kotlin state machine enforcing TableTalk's strict Audio-First Bitrate Policy:
 * Opus VoIP audio keeps `4.0x` priority and a reserved `96 kbps` budget while player face cams
 * automatically step down (`720p -> 360p -> 180p -> PAUSED`) on congestion/loss and recover
 * smoothly only after sustained headroom.
 */
class AdaptiveVideoController(
    initialTier: VideoQualityTier = VideoQualityTier.HD_720P,
) {
    companion object {
        const val AUDIO_RESERVE_BPS = 96_000
        const val DEGRADE_STREAK_REQUIRED = 2
        const val RECOVERY_STREAK_REQUIRED = 5
        const val RECOVERY_COOLDOWN_MS = 8_000L
        const val RECOVERY_HEADROOM_BPS = 120_000
    }

    private var currentTier: VideoQualityTier = initialTier
    private var audioOnlySaver: Boolean = false
    private var degradedStreak: Int = 0
    private var healthyStreak: Int = 0
    private var lastDegradeMs: Long = 0L
    private var lastReason: String = "Nominal"

    fun setAudioOnlySaver(enabled: Boolean): AdaptiveVideoDecision {
        val wasEnabled = audioOnlySaver
        audioOnlySaver = enabled
        lastReason = if (enabled) "Audio-Only Saver" else "Nominal"
        if (!enabled && (wasEnabled || currentTier == VideoQualityTier.PAUSED)) {
            currentTier = VideoQualityTier.SD_360P
        }
        degradedStreak = 0
        healthyStreak = 0
        return currentDecision()
    }

    fun currentDecision(): AdaptiveVideoDecision {
        if (audioOnlySaver) {
            return AdaptiveVideoDecision(
                tier = VideoQualityTier.PAUSED,
                videoActive = false,
                audioPriorityMultiplier = 4.0,
                reason = "Audio-Only Saver",
            )
        }
        return AdaptiveVideoDecision(
            tier = currentTier,
            videoActive = currentTier != VideoQualityTier.PAUSED,
            audioPriorityMultiplier = 4.0,
            reason = lastReason,
        )
    }

    fun evaluate(sample: NetworkQualitySample): AdaptiveVideoDecision {
        if (audioOnlySaver) {
            return currentDecision()
        }

        val severe = sample.availableOutgoingBitrateBps < 180_000 || sample.packetLossPercent >= 8.0f
        if (severe) {
            healthyStreak = 0
            degradedStreak = 0
            val next = if (currentTier == VideoQualityTier.LOW_180P || sample.availableOutgoingBitrateBps < 140_000) {
                VideoQualityTier.PAUSED
            } else {
                stepDown(currentTier)
            }
            if (next != currentTier) {
                currentTier = next
                lastDegradeMs = sample.timestampMs
            }
            lastReason = "Severe congestion (${sample.availableOutgoingBitrateBps / 1000} kbps, ${"%.1f".format(sample.packetLossPercent)}% loss)"
            return currentDecision()
        }

        val neededBps = currentTier.maxBitrateBps + AUDIO_RESERVE_BPS
        val moderate = currentTier != VideoQualityTier.PAUSED && (
            sample.availableOutgoingBitrateBps < neededBps ||
                sample.packetLossPercent >= 3.5f ||
                sample.rttMs >= 260
            )
        if (moderate) {
            healthyStreak = 0
            degradedStreak++
            if (degradedStreak >= DEGRADE_STREAK_REQUIRED) {
                val next = stepDown(currentTier)
                if (next != currentTier) {
                    currentTier = next
                    lastDegradeMs = sample.timestampMs
                }
                degradedStreak = 0
                lastReason = "Audio-first step-down (${sample.availableOutgoingBitrateBps / 1000} kbps, ${"%.1f".format(sample.packetLossPercent)}% loss)"
            }
            return currentDecision()
        }

        degradedStreak = 0
        if (currentTier != VideoQualityTier.HD_720P &&
            sample.packetLossPercent <= 1.0f &&
            sample.rttMs <= 160 &&
            (sample.timestampMs - lastDegradeMs) >= RECOVERY_COOLDOWN_MS
        ) {
            val candidate = stepUp(currentTier)
            val recoveryReq = candidate.maxBitrateBps + AUDIO_RESERVE_BPS + RECOVERY_HEADROOM_BPS
            if (sample.availableOutgoingBitrateBps >= recoveryReq) {
                healthyStreak++
                if (healthyStreak >= RECOVERY_STREAK_REQUIRED) {
                    currentTier = candidate
                    healthyStreak = 0
                    lastReason = "Recovered (${candidate.label})"
                }
            } else {
                healthyStreak = 0
            }
        } else {
            healthyStreak = 0
            if (currentTier == VideoQualityTier.HD_720P) {
                lastReason = "Nominal"
            }
        }
        return currentDecision()
    }

    private fun stepDown(tier: VideoQualityTier): VideoQualityTier = when (tier) {
        VideoQualityTier.HD_720P -> VideoQualityTier.SD_360P
        VideoQualityTier.SD_360P -> VideoQualityTier.LOW_180P
        VideoQualityTier.LOW_180P -> VideoQualityTier.PAUSED
        VideoQualityTier.PAUSED -> VideoQualityTier.PAUSED
    }

    private fun stepUp(tier: VideoQualityTier): VideoQualityTier = when (tier) {
        VideoQualityTier.PAUSED -> VideoQualityTier.LOW_180P
        VideoQualityTier.LOW_180P -> VideoQualityTier.SD_360P
        VideoQualityTier.SD_360P -> VideoQualityTier.HD_720P
        VideoQualityTier.HD_720P -> VideoQualityTier.HD_720P
    }
}

/**
 * Fast nearest-downscaled BT.601 I420 -> ARGB converter producing compact thumbnails (`<= 320x180`)
 * shared across Desktop (`webrtc-java`) and Android (`stream-webrtc-android`).
 */
fun i420ToSnapshot(
    peerId: String,
    srcWidth: Int,
    srcHeight: Int,
    yBuf: ByteBuffer,
    strideY: Int,
    uBuf: ByteBuffer,
    strideU: Int,
    vBuf: ByteBuffer,
    strideV: Int,
    timestampMs: Long = System.currentTimeMillis(),
    maxOutWidth: Int = 320,
    maxOutHeight: Int = 180,
    rotationDeg: Int = 0,
): VideoFrameSnapshot? {
    if (srcWidth < 2 || srcHeight < 2) return null
    val normRot = ((rotationDeg % 360) + 360) % 360
    val dispW = if (normRot == 90 || normRot == 270) srcHeight else srcWidth
    val dispH = if (normRot == 90 || normRot == 270) srcWidth else srcHeight
    val scale = min(maxOutWidth.toFloat() / dispW, maxOutHeight.toFloat() / dispH).coerceAtMost(1.0f)
    val outW = max(16, (dispW * scale).roundToInt())
    val outH = max(16, (dispH * scale).roundToInt())
    val pixels = IntArray(outW * outH)

    val yCap = yBuf.limit()
    val uCap = uBuf.limit()
    val vCap = vBuf.limit()

    for (dy in 0 until outH) {
        val uy = (dy * dispH) / outH
        val outRow = dy * outW
        for (dx in 0 until outW) {
            val ux = (dx * dispW) / outW
            val sx: Int
            val sy: Int
            when (normRot) {
                90 -> {
                    sx = uy.coerceIn(0, srcWidth - 1)
                    sy = (srcHeight - 1 - ux).coerceIn(0, srcHeight - 1)
                }
                180 -> {
                    sx = (srcWidth - 1 - ux).coerceIn(0, srcWidth - 1)
                    sy = (srcHeight - 1 - uy).coerceIn(0, srcHeight - 1)
                }
                270 -> {
                    sx = (srcWidth - 1 - uy).coerceIn(0, srcWidth - 1)
                    sy = ux.coerceIn(0, srcHeight - 1)
                }
                else -> {
                    sx = ux.coerceIn(0, srcWidth - 1)
                    sy = uy.coerceIn(0, srcHeight - 1)
                }
            }
            val yIdx = sy * strideY + sx
            val uIdx = (sy shr 1) * strideU + (sx shr 1)
            val vIdx = (sy shr 1) * strideV + (sx shr 1)
            if (yIdx >= yCap || uIdx >= uCap || vIdx >= vCap) continue

            val yVal = (yBuf.get(yIdx).toInt() and 0xFF) - 16
            val uVal = (uBuf.get(uIdx).toInt() and 0xFF) - 128
            val vVal = (vBuf.get(vIdx).toInt() and 0xFF) - 128

            val yScaled = 298 * max(0, yVal)
            val r = ((yScaled + 409 * vVal + 128) shr 8).coerceIn(0, 255)
            val g = ((yScaled - 100 * uVal - 208 * vVal + 128) shr 8).coerceIn(0, 255)
            val b = ((yScaled + 516 * uVal + 128) shr 8).coerceIn(0, 255)
            pixels[outRow + dx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
    return VideoFrameSnapshot(
        peerId = peerId,
        width = outW,
        height = outH,
        argbPixels = pixels,
        timestampMs = timestampMs,
    )
}
