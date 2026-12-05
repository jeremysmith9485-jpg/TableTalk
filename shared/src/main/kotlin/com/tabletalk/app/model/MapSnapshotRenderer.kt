package com.tabletalk.app.model

import com.tabletalk.app.network.VideoFrameSnapshot
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class RenderedMapImage(
    val width: Int,
    val height: Int,
    val argbPixels: IntArray,
)

/**
 * Reusable offscreen ARGB ink layer cache enabling O(1) incremental stroke append
 * and fast alpha compositing for smooth 60 fps rendering at 200+ strokes.
 */
class IncrementalStrokeRasterCache(
    val width: Int,
    val height: Int,
) {
    val inkArgb = IntArray(width * height)
    private val cachedIds = ArrayList<String>()

    fun syncStrokes(strokes: List<VectorStroke>) {
        if (strokes.size >= cachedIds.size) {
            var prefixMatches = true
            for (i in cachedIds.indices) {
                if (strokes[i].id != cachedIds[i]) {
                    prefixMatches = false
                    break
                }
            }
            if (prefixMatches) {
                for (i in cachedIds.size until strokes.size) {
                    rasterizeStroke(inkArgb, width, height, strokes[i])
                    cachedIds.add(strokes[i].id)
                }
                return
            }
        }

        inkArgb.fill(0)
        cachedIds.clear()
        for (stroke in strokes) {
            rasterizeStroke(inkArgb, width, height, stroke)
            cachedIds.add(stroke.id)
        }
    }

    fun compositeOver(
        baseArgb: IntArray,
        draftStroke: VectorStroke?,
        outArgb: IntArray,
    ) {
        val len = min(min(baseArgb.size, inkArgb.size), outArgb.size)
        for (i in 0 until len) {
            val fg = inkArgb[i]
            val a = fg ushr 24
            outArgb[i] = when (a) {
                0 -> baseArgb[i]
                255 -> fg
                else -> blendArgb(baseArgb[i], fg, a)
            }
        }
        if (draftStroke != null && draftStroke.points.isNotEmpty()) {
            rasterizeStroke(outArgb, width, height, draftStroke)
        }
    }

    internal companion object {
        fun blendArgb(dst: Int, src: Int, srcAlpha: Int = src ushr 24): Int {
            if (srcAlpha <= 0) return dst
            if (srcAlpha >= 255) return src
            val inv = 255 - srcAlpha
            val dr = (dst ushr 16) and 0xFF
            val dg = (dst ushr 8) and 0xFF
            val db = dst and 0xFF
            val sr = (src ushr 16) and 0xFF
            val sg = (src ushr 8) and 0xFF
            val sb = src and 0xFF
            val r = (sr * srcAlpha + dr * inv) / 255
            val g = (sg * srcAlpha + dg * inv) / 255
            val b = (sb * srcAlpha + db * inv) / 255
            val da = (dst ushr 24) and 0xFF
            val a = min(255, srcAlpha + (da * inv) / 255)
            return (a shl 24) or (r shl 16) or (g shl 8) or b
        }

        fun rasterizeStroke(
            buf: IntArray,
            w: Int,
            h: Int,
            stroke: VectorStroke,
        ) {
            if (stroke.points.isEmpty() || w <= 0 || h <= 0) return
            val color = (stroke.colorArgb or 0xFF000000L).toInt()
            val radiusPx = max(1f, (stroke.widthNorm * min(w, h)) * 0.5f)
            when (stroke.kind) {
                StrokeKind.FREEHAND -> {
                    if (stroke.points.size == 1) {
                        val p = stroke.points[0]
                        drawDisc(buf, w, h, p.x * w, p.y * h, radiusPx, color)
                    } else {
                        for (i in 0 until stroke.points.lastIndex) {
                            val a = stroke.points[i]
                            val b = stroke.points[i + 1]
                            drawThickSegment(buf, w, h, a.x * w, a.y * h, b.x * w, b.y * h, radiusPx, color)
                        }
                    }
                }
                StrokeKind.LINE -> {
                    val a = stroke.points.first()
                    val b = stroke.points.last()
                    drawThickSegment(buf, w, h, a.x * w, a.y * h, b.x * w, b.y * h, radiusPx, color)
                }
                StrokeKind.CIRCLE_AOE -> {
                    val c = stroke.points.first()
                    val e = stroke.points.last()
                    val cx = c.x * w
                    val cy = c.y * h
                    val r = hypot((e.x * w - cx).toDouble(), (e.y * h - cy).toDouble()).toFloat()
                    val fillColor = (color and 0x00FFFFFF) or (0x33 shl 24)
                    drawFilledCircle(buf, w, h, cx, cy, r, fillColor)
                    drawCircleRing(buf, w, h, cx, cy, r, radiusPx, color)
                }
                StrokeKind.CONE_AOE -> {
                    if (stroke.points.size < 3) return
                    val p0 = stroke.points[0]
                    val p1 = stroke.points[1]
                    val p2 = stroke.points[2]
                    val fillColor = (color and 0x00FFFFFF) or (0x38 shl 24)
                    fillTriangle(
                        buf, w, h,
                        p0.x * w, p0.y * h,
                        p1.x * w, p1.y * h,
                        p2.x * w, p2.y * h,
                        fillColor,
                    )
                    drawThickSegment(buf, w, h, p0.x * w, p0.y * h, p1.x * w, p1.y * h, radiusPx, color)
                    drawThickSegment(buf, w, h, p1.x * w, p1.y * h, p2.x * w, p2.y * h, radiusPx, color)
                    drawThickSegment(buf, w, h, p2.x * w, p2.y * h, p0.x * w, p0.y * h, radiusPx, color)
                }
            }
        }

        private fun putPixel(buf: IntArray, w: Int, h: Int, x: Int, y: Int, argb: Int) {
            if (x in 0 until w && y in 0 until h) {
                val idx = y * w + x
                val a = argb ushr 24
                buf[idx] = if (a >= 255) argb else blendArgb(buf[idx], argb, a)
            }
        }

        private fun drawDisc(buf: IntArray, w: Int, h: Int, cx: Float, cy: Float, radius: Float, argb: Int) {
            val rCeil = ceil(radius).toInt()
            val x0 = max(0, floor(cx - rCeil).toInt())
            val x1 = min(w - 1, ceil(cx + rCeil).toInt())
            val y0 = max(0, floor(cy - rCeil).toInt())
            val y1 = min(h - 1, ceil(cy + rCeil).toInt())
            val r2 = radius * radius
            for (y in y0..y1) {
                val dy = y + 0.5f - cy
                for (x in x0..x1) {
                    val dx = x + 0.5f - cx
                    if (dx * dx + dy * dy <= r2) {
                        putPixel(buf, w, h, x, y, argb)
                    }
                }
            }
        }

        fun drawThickSegment(
            buf: IntArray,
            w: Int,
            h: Int,
            x0: Float,
            y0: Float,
            x1: Float,
            y1: Float,
            radius: Float,
            argb: Int,
        ) {
            val minX = max(0, floor(min(x0, x1) - radius - 1f).toInt())
            val maxX = min(w - 1, ceil(max(x0, x1) + radius + 1f).toInt())
            val minY = max(0, floor(min(y0, y1) - radius - 1f).toInt())
            val maxY = min(h - 1, ceil(max(y0, y1) + radius + 1f).toInt())
            val dx = x1 - x0
            val dy = y1 - y0
            val lenSq = dx * dx + dy * dy
            val r2 = radius * radius
            for (y in minY..maxY) {
                val py = y + 0.5f
                for (x in minX..maxX) {
                    val px = x + 0.5f
                    val distSq = if (lenSq <= 1e-6f) {
                        (px - x0) * (px - x0) + (py - y0) * (py - y0)
                    } else {
                        val t = (((px - x0) * dx + (py - y0) * dy) / lenSq).coerceIn(0f, 1f)
                        val cx = x0 + t * dx
                        val cy = y0 + t * dy
                        (px - cx) * (px - cx) + (py - cy) * (py - cy)
                    }
                    if (distSq <= r2) {
                        putPixel(buf, w, h, x, y, argb)
                    }
                }
            }
        }

        private fun drawFilledCircle(buf: IntArray, w: Int, h: Int, cx: Float, cy: Float, r: Float, argb: Int) {
            val x0 = max(0, floor(cx - r).toInt())
            val x1 = min(w - 1, ceil(cx + r).toInt())
            val y0 = max(0, floor(cy - r).toInt())
            val y1 = min(h - 1, ceil(cy + r).toInt())
            val r2 = r * r
            for (y in y0..y1) {
                val dy = y + 0.5f - cy
                for (x in x0..x1) {
                    val dx = x + 0.5f - cx
                    if (dx * dx + dy * dy <= r2) {
                        putPixel(buf, w, h, x, y, argb)
                    }
                }
            }
        }

        private fun drawCircleRing(buf: IntArray, w: Int, h: Int, cx: Float, cy: Float, r: Float, halfWidth: Float, argb: Int) {
            val outer = r + halfWidth
            val inner = max(0f, r - halfWidth)
            val x0 = max(0, floor(cx - outer).toInt())
            val x1 = min(w - 1, ceil(cx + outer).toInt())
            val y0 = max(0, floor(cy - outer).toInt())
            val y1 = min(h - 1, ceil(cy + outer).toInt())
            val o2 = outer * outer
            val i2 = inner * inner
            for (y in y0..y1) {
                val dy = y + 0.5f - cy
                for (x in x0..x1) {
                    val dx = x + 0.5f - cx
                    val d2 = dx * dx + dy * dy
                    if (d2 <= o2 && d2 >= i2) {
                        putPixel(buf, w, h, x, y, argb)
                    }
                }
            }
        }

        private fun fillTriangle(
            buf: IntArray,
            w: Int,
            h: Int,
            x0: Float,
            y0: Float,
            x1: Float,
            y1: Float,
            x2: Float,
            y2: Float,
            argb: Int,
        ) {
            val minX = max(0, floor(min(x0, min(x1, x2))).toInt())
            val maxX = min(w - 1, ceil(max(x0, max(x1, x2))).toInt())
            val minY = max(0, floor(min(y0, min(y1, y2))).toInt())
            val maxY = min(h - 1, ceil(max(y0, max(y1, y2))).toInt())
            for (y in minY..maxY) {
                val py = y + 0.5f
                for (x in minX..maxX) {
                    val px = x + 0.5f
                    val d1 = (px - x1) * (y0 - y1) - (x0 - x1) * (py - y1)
                    val d2 = (px - x2) * (y1 - y2) - (x1 - x2) * (py - y2)
                    val d3 = (px - x0) * (y2 - y0) - (x2 - x0) * (py - y0)
                    val hasNeg = d1 < 0f || d2 < 0f || d3 < 0f
                    val hasPos = d1 > 0f || d2 > 0f || d3 > 0f
                    if (!(hasNeg && hasPos)) {
                        putPixel(buf, w, h, x, y, argb)
                    }
                }
            }
        }
    }
}

/**
 * Pure-Kotlin snapshot rasterizer & RFC-2083 PNG exporter for TableTalk's Unified Map Canvas.
 */
object MapSnapshotRenderer {

    fun renderBoardArgb(
        state: MapCanvasState,
        cameraFrame: VideoFrameSnapshot? = null,
        maxDimension: Int = 1280,
    ): RenderedMapImage {
        val camAspect = if (cameraFrame != null && cameraFrame.height > 0) {
            cameraFrame.width.toFloat() / cameraFrame.height.toFloat()
        } else {
            16f / 9f
        }
        val aspect = MapGridEngine.boardAspectRatio(state.gridSpec, state.backgroundMode, camAspect)
        val cap = maxDimension.coerceIn(128, 2048)
        val (width, height) = if (aspect >= 1f) {
            cap to (cap / aspect).roundToInt().coerceAtLeast(64)
        } else {
            (cap * aspect).roundToInt().coerceAtLeast(64) to cap
        }

        val pixels = IntArray(width * height)
        if (state.backgroundMode == MapBackgroundMode.CAMERA_FEED &&
            cameraFrame != null &&
            cameraFrame.width > 0 &&
            cameraFrame.height > 0 &&
            cameraFrame.argbPixels.size >= cameraFrame.width * cameraFrame.height
        ) {
            blitScaledNearest(
                src = cameraFrame.argbPixels,
                srcW = cameraFrame.width,
                srcH = cameraFrame.height,
                dst = pixels,
                dstW = width,
                dstH = height,
            )
            if (state.gridSpec.showOverCamera) {
                drawGrid(pixels, width, height, state.gridSpec)
            }
        } else {
            val bg = if (state.backgroundMode == MapBackgroundMode.CAMERA_FEED) {
                0xFF111827.toInt()
            } else {
                (state.gridSpec.canvasTheme.backgroundArgb or 0xFF000000L).toInt()
            }
            pixels.fill(bg)
            if (state.backgroundMode == MapBackgroundMode.WHITEBOARD_GRID || state.gridSpec.showOverCamera) {
                drawGrid(pixels, width, height, state.gridSpec)
            }
        }

        for (stroke in state.strokes) {
            IncrementalStrokeRasterCache.rasterizeStroke(pixels, width, height, stroke)
        }
        return RenderedMapImage(width = width, height = height, argbPixels = pixels)
    }

    fun encodePng(image: RenderedMapImage): ByteArray {
        val w = image.width
        val h = image.height
        val raw = ByteArray(h * (1 + w * 4))
        var pos = 0
        for (y in 0 until h) {
            raw[pos++] = 0 // Filter type None
            val rowBase = y * w
            for (x in 0 until w) {
                val argb = image.argbPixels[rowBase + x]
                raw[pos++] = ((argb ushr 16) and 0xFF).toByte() // R
                raw[pos++] = ((argb ushr 8) and 0xFF).toByte()  // G
                raw[pos++] = (argb and 0xFF).toByte()           // B
                raw[pos++] = ((argb ushr 24) and 0xFF).toByte() // A
            }
        }

        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        val compressedOut = ByteArrayOutputStream()
        deflater.setInput(raw)
        deflater.finish()
        val buf = ByteArray(16384)
        while (!deflater.finished()) {
            val count = deflater.deflate(buf)
            if (count > 0) compressedOut.write(buf, 0, count)
        }
        deflater.end()

        val out = ByteArrayOutputStream()
        // PNG Signature
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))

        val ihdr = ByteBuffer.allocate(13)
            .putInt(w)
            .putInt(h)
            .put(8.toByte()) // bit depth
            .put(6.toByte()) // RGBA
            .put(0.toByte())
            .put(0.toByte())
            .put(0.toByte())
            .array()
        writeChunk(out, "IHDR", ihdr)
        writeChunk(out, "IDAT", compressedOut.toByteArray())
        writeChunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    fun renderAndEncodePng(
        state: MapCanvasState,
        cameraFrame: VideoFrameSnapshot? = null,
        maxDimension: Int = 1280,
    ): ByteArray = encodePng(renderBoardArgb(state, cameraFrame, maxDimension))

    private fun writeChunk(out: ByteArrayOutputStream, type: String, data: ByteArray) {
        val lenBytes = ByteBuffer.allocate(4).putInt(data.size).array()
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply {
            update(typeBytes)
            update(data)
        }
        val crcBytes = ByteBuffer.allocate(4).putInt(crc.value.toInt()).array()
        out.write(lenBytes)
        out.write(typeBytes)
        out.write(data)
        out.write(crcBytes)
    }

    private fun blitScaledNearest(
        src: IntArray,
        srcW: Int,
        srcH: Int,
        dst: IntArray,
        dstW: Int,
        dstH: Int,
    ) {
        for (y in 0 until dstH) {
            val sy = (y * srcH) / dstH
            val srcRow = sy * srcW
            val dstRow = y * dstW
            for (x in 0 until dstW) {
                val sx = (x * srcW) / dstW
                dst[dstRow + x] = src[srcRow + sx] or 0xFF000000.toInt()
            }
        }
    }

    private fun drawGrid(pixels: IntArray, width: Int, height: Int, rawSpec: GridSpec) {
        val s = rawSpec.clamped()
        val alpha = (s.opacity * 255f).roundToInt().coerceIn(0, 255)
        if (alpha <= 0) return
        val rgb = (s.lineColorArgb and 0x00FFFFFFL).toInt()
        val lineColor = (alpha shl 24) or rgb

        if (s.type == GridType.SQUARE) {
            for (c in 0..s.columns) {
                val x = ((c.toFloat() / s.columns.toFloat()) * (width - 1)).roundToInt().coerceIn(0, width - 1)
                for (y in 0 until height) {
                    val idx = y * width + x
                    pixels[idx] = IncrementalStrokeRasterCache.blendArgb(pixels[idx], lineColor, alpha)
                }
            }
            for (r in 0..s.rows) {
                val y = ((r.toFloat() / s.rows.toFloat()) * (height - 1)).roundToInt().coerceIn(0, height - 1)
                val rowBase = y * width
                for (x in 0 until width) {
                    pixels[rowBase + x] = IncrementalStrokeRasterCache.blendArgb(pixels[rowBase + x], lineColor, alpha)
                }
            }
            return
        }

        for (r in 0 until s.rows) {
            for (c in 0 until s.columns) {
                val verts = MapGridEngine.hexVerticesNormalized(GridCell(c, r), s)
                for (i in verts.indices) {
                    val a = verts[i]
                    val b = verts[(i + 1) % verts.size]
                    IncrementalStrokeRasterCache.drawThickSegment(
                        pixels, width, height,
                        a.x * width, a.y * height,
                        b.x * width, b.y * height,
                        0.75f, lineColor,
                    )
                }
            }
        }
    }
}
