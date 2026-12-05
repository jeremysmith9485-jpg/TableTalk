package com.tabletalk.app.vision

import com.tabletalk.app.model.RenderedMapImage
import com.tabletalk.app.model.SheetScannerDraft
import com.tabletalk.app.network.VideoFrameSnapshot
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin ARGB perspective warper and document cleanup pipeline for character sheets.
 * Mirrors the projective homography + summed-area-table shadow removal in `core/vision/PerspectiveWarp.cpp`.
 */
object ArgbDocumentWarper {

    fun warpAndEnhance(
        source: VideoFrameSnapshot,
        cornersNormalized: QuadCorners,
        targetMaxDim: Int = 1600,
        aspectPreset: AspectRatioPreset = AspectRatioPreset.LETTER_PORTRAIT,
        quarterTurns: Int = 0,
        enhanceMode: DocumentEnhanceMode = DocumentEnhanceMode.CLEAN_PAPER,
    ): RenderedMapImage {
        val srcW = source.width
        val srcH = source.height
        if (srcW < 2 || srcH < 2 || source.argbPixels.size < srcW * srcH) {
            return RenderedMapImage(1, 1, intArrayOf(0xFFFFFFFF.toInt()))
        }

        val geom = HomographySolver.solveRectification(
            cornersNormalized = cornersNormalized,
            srcWidth = srcW,
            srcHeight = srcH,
            targetMaxDim = targetMaxDim,
            aspectPreset = aspectPreset,
            quarterTurns = quarterTurns,
        )

        val outW = geom.outWidth.coerceAtLeast(1)
        val outH = geom.outHeight.coerceAtLeast(1)
        val h = geom.dstToSrc.m
        val srcPx = source.argbPixels
        val warped = IntArray(outW * outH)

        val h0 = h[0]; val h1 = h[1]; val h2 = h[2]
        val h3 = h[3]; val h4 = h[4]; val h5 = h[5]
        val h6 = h[6]; val h7 = h[7]; val h8 = h[8]

        for (y in 0 until outH) {
            val dy = y + 0.5
            var uNum = h1 * dy + h2
            var vNum = h4 * dy + h5
            var wDen = h7 * dy + h8

            // Advance 0.5 px horizontally first to sample pixel centers.
            uNum += h0 * 0.5
            vNum += h3 * 0.5
            wDen += h6 * 0.5

            val rowOffset = y * outW
            for (x in 0 until outW) {
                val argb = if (kotlin.math.abs(wDen) < 1e-12) {
                    0xFFFFFFFF.toInt()
                } else {
                    val sx = (uNum / wDen).toFloat()
                    val sy = (vNum / wDen).toFloat()
                    sampleBilinearArgb(srcPx, srcW, srcH, sx, sy)
                }
                warped[rowOffset + x] = argb
                uNum += h0
                vNum += h3
                wDen += h6
            }
        }

        if (enhanceMode != DocumentEnhanceMode.ORIGINAL) {
            applyEnhanceInPlace(warped, outW, outH, enhanceMode)
        }
        return RenderedMapImage(outW, outH, warped)
    }

    fun warpPreviewSnapshot(
        draft: SheetScannerDraft,
        previewMaxDim: Int = 900,
    ): VideoFrameSnapshot {
        val rendered = warpAndEnhance(
            source = draft.sourceFrame,
            cornersNormalized = draft.corners,
            targetMaxDim = previewMaxDim,
            aspectPreset = draft.aspectPreset,
            quarterTurns = draft.quarterTurns,
            enhanceMode = draft.enhanceMode,
        )
        return VideoFrameSnapshot(
            peerId = "sheet_preview",
            width = rendered.width,
            height = rendered.height,
            argbPixels = rendered.argbPixels,
            timestampMs = System.currentTimeMillis(),
        )
    }

    private fun sampleBilinearArgb(
        src: IntArray,
        w: Int,
        h: Int,
        fx: Float,
        fy: Float,
    ): Int {
        if (!fx.isFinite() || !fy.isFinite() || fx < -0.5f || fy < -0.5f || fx > w - 0.5f || fy > h - 0.5f) {
            return 0xFFFFFFFF.toInt()
        }
        val cx = fx.coerceIn(0f, (w - 1).toFloat())
        val cy = fy.coerceIn(0f, (h - 1).toFloat())
        val x0 = floor(cx).toInt().coerceIn(0, w - 1)
        val y0 = floor(cy).toInt().coerceIn(0, h - 1)
        val x1 = min(x0 + 1, w - 1)
        val y1 = min(y0 + 1, h - 1)
        val wx = cx - x0
        val wy = cy - y0
        val iwx = 1f - wx
        val iwy = 1f - wy

        val c00 = src[y0 * w + x0]
        val c10 = src[y0 * w + x1]
        val c01 = src[y1 * w + x0]
        val c11 = src[y1 * w + x1]

        val w00 = iwx * iwy
        val w10 = wx * iwy
        val w01 = iwx * wy
        val w11 = wx * wy

        val r = (
            ((c00 ushr 16) and 0xFF) * w00 +
                ((c10 ushr 16) and 0xFF) * w10 +
                ((c01 ushr 16) and 0xFF) * w01 +
                ((c11 ushr 16) and 0xFF) * w11
            ).roundToInt().coerceIn(0, 255)
        val g = (
            ((c00 ushr 8) and 0xFF) * w00 +
                ((c10 ushr 8) and 0xFF) * w10 +
                ((c01 ushr 8) and 0xFF) * w01 +
                ((c11 ushr 8) and 0xFF) * w11
            ).roundToInt().coerceIn(0, 255)
        val b = (
            (c00 and 0xFF) * w00 +
                (c10 and 0xFF) * w10 +
                (c01 and 0xFF) * w01 +
                (c11 and 0xFF) * w11
            ).roundToInt().coerceIn(0, 255)

        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun applyEnhanceInPlace(
        argb: IntArray,
        w: Int,
        h: Int,
        mode: DocumentEnhanceMode,
    ) {
        val satStride = w + 1
        val integral = LongArray(satStride * (h + 1))

        for (y in 0 until h) {
            var rowSum = 0L
            val srcRow = y * w
            val prevSat = y * satStride
            val curSat = (y + 1) * satStride
            for (x in 0 until w) {
                val px = argb[srcRow + x]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val luma = (77 * r + 150 * g + 29 * b) shr 8
                rowSum += luma.toLong()
                integral[curSat + x + 1] = integral[prevSat + x + 1] + rowSum
            }
        }

        val radius = max(12, min(w, h) / 14)

        for (y in 0 until h) {
            val y0 = max(0, y - radius)
            val y1 = min(h - 1, y + radius)
            val satTop = y0 * satStride
            val satBot = (y1 + 1) * satStride
            val rowOffset = y * w

            for (x in 0 until w) {
                val x0 = max(0, x - radius)
                val x1 = min(w - 1, x + radius)
                val area = ((y1 - y0 + 1) * (x1 - x0 + 1)).toFloat()
                val sum = integral[satBot + x1 + 1] -
                    integral[satTop + x1 + 1] -
                    integral[satBot + x0] +
                    integral[satTop + x0]
                val bg = (sum.toFloat() / area).coerceIn(32f, 255f)

                val px = argb[rowOffset + x]
                val r = ((px ushr 16) and 0xFF).toFloat()
                val g = ((px ushr 8) and 0xFF).toFloat()
                val b = (px and 0xFF).toFloat()

                if (mode == DocumentEnhanceMode.HIGH_CONTRAST_BW) {
                    val luma = 0.299f * r + 0.587f * g + 0.114f * b
                    val ratio = luma / bg
                    val outV = when {
                        ratio <= 0.74f -> 16
                        ratio >= 0.89f -> 255
                        else -> (16f + (ratio - 0.74f) * (239f / 0.15f)).roundToInt().coerceIn(0, 255)
                    }
                    argb[rowOffset + x] = (0xFF shl 24) or (outV shl 16) or (outV shl 8) or outV
                } else {
                    // CLEAN_PAPER: remove illumination shadows while preserving colored highlights & ink.
                    val scale = 250f / bg
                    val nr = cleanChannel(r * scale)
                    val ng = cleanChannel(g * scale)
                    val nb = cleanChannel(b * scale)
                    argb[rowOffset + x] = (0xFF shl 24) or (nr shl 16) or (ng shl 8) or nb
                }
            }
        }
    }

    private fun cleanChannel(raw: Float): Int {
        val lifted = if (raw > 188f) {
            188f + (raw - 188f) * 1.15f
        } else {
            raw * 0.94f
        }
        return lifted.roundToInt().coerceIn(0, 255)
    }
}
