package com.tabletalk.app.model

import com.tabletalk.app.network.TableJsonArr
import com.tabletalk.app.network.TableJsonObj
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin vector stroke splitting Precision Eraser, per-page Undo/Redo stacks,
 * and JSON serialization for non-destructive character-sheet markup.
 */
object SheetInkEngine {

    fun appendPointFiltered(
        points: List<NormalizedPoint>,
        next: NormalizedPoint,
        minDeltaNorm: Float = 0.0012f,
    ): List<NormalizedPoint> {
        val clamped = NormalizedPoint(
            x = (if (next.x.isFinite()) next.x else 0f).coerceIn(0f, 1f),
            y = (if (next.y.isFinite()) next.y else 0f).coerceIn(0f, 1f),
        )
        val last = points.lastOrNull() ?: return listOf(clamped)
        val dist = hypot((clamped.x - last.x).toDouble(), (clamped.y - last.y).toDouble()).toFloat()
        return if (dist >= minDeltaNorm) points + clamped else points
    }

    /**
     * Erases *only* user ink strokes and text stamps intersecting `(pt, radiusNorm)`.
     * Partially erased polyline strokes split cleanly into surviving sub-strokes; the
     * underlying flattened PNG sheet is never modified.
     *
     * Returns the exact original [page] instance when nothing was erased.
     */
    fun eraseAt(
        page: SheetInkPage,
        pt: NormalizedPoint,
        radiusNorm: Float = 0.022f,
        pageAspect: Float = 8.5f / 11f,
    ): SheetInkPage {
        val safeAspect = (if (pageAspect.isFinite()) pageAspect else 1f).coerceIn(0.25f, 4f)
        val r = radiusNorm.coerceIn(0.003f, 0.12f)
        var anyChanged = false

        val survivingStamps = ArrayList<SheetTextStamp>(page.stamps.size)
        for (stamp in page.stamps) {
            if (isStampHit(stamp, pt, r, safeAspect)) {
                anyChanged = true
            } else {
                survivingStamps.add(stamp)
            }
        }

        val survivingStrokes = ArrayList<SheetInkStroke>(page.strokes.size)
        for (stroke in page.strokes) {
            val hitRadius = r + stroke.widthNorm * 0.5f
            val pts = stroke.points
            if (pts.isEmpty()) {
                anyChanged = true
                continue
            }
            if (pts.size == 1) {
                val p = pts[0]
                val d = distAspect(p.x, p.y, pt.x, pt.y, safeAspect)
                if (d <= hitRadius) {
                    anyChanged = true
                } else {
                    survivingStrokes.add(stroke)
                }
                continue
            }

            val segments = splitStrokeExcludingCircle(stroke, pt, hitRadius, safeAspect)
            if (segments.size == 1 && segments[0].points.size == pts.size && segments[0].id == stroke.id) {
                survivingStrokes.add(stroke)
            } else {
                anyChanged = true
                survivingStrokes.addAll(segments)
            }
        }

        if (!anyChanged) return page
        return page.copy(
            strokes = survivingStrokes,
            stamps = survivingStamps,
            updatedAtMs = System.currentTimeMillis(),
        )
    }

    private fun splitStrokeExcludingCircle(
        stroke: SheetInkStroke,
        center: NormalizedPoint,
        hitRadius: Float,
        pageAspect: Float,
    ): List<SheetInkStroke> {
        val pts = stroke.points
        // Evaluate each segment pts[i] -> pts[i + 1]: keep segments strictly outside hitRadius.
        val chunks = ArrayList<ArrayList<NormalizedPoint>>()
        var currentChunk: ArrayList<NormalizedPoint>? = null
        var hadAnyHit = false

        for (i in 0 until pts.lastIndex) {
            val a = pts[i]
            val b = pts[i + 1]
            val segDist = pointToSegmentDistAspect(
                px = center.x,
                py = center.y,
                ax = a.x,
                ay = a.y,
                bx = b.x,
                by = b.y,
                aspect = pageAspect,
            )
            if (segDist <= hitRadius) {
                hadAnyHit = true
                val cur = currentChunk
                if (cur != null && cur.size >= 2) {
                    chunks.add(cur)
                }
                currentChunk = null
            } else {
                val cur = currentChunk ?: ArrayList<NormalizedPoint>().also {
                    it.add(a)
                    currentChunk = it
                }
                if (cur.lastOrNull() != a && currentChunk === cur && cur.isEmpty()) {
                    cur.add(a)
                }
                cur.add(b)
            }
        }
        val tail = currentChunk
        if (tail != null && tail.size >= 2) {
            chunks.add(tail)
        }

        if (!hadAnyHit) return listOf(stroke)
        if (chunks.isEmpty()) return emptyList()
        if (chunks.size == 1) {
            return listOf(stroke.copy(id = "${stroke.id}_s0", points = chunks[0]))
        }
        return chunks.mapIndexed { idx, chunkPts ->
            stroke.copy(
                id = "${stroke.id}_s$idx",
                points = chunkPts,
            )
        }
    }

    private fun isStampHit(
        stamp: SheetTextStamp,
        pt: NormalizedPoint,
        radiusNorm: Float,
        pageAspect: Float,
    ): Boolean {
        val label = stamp.displayText()
        val halfW = max(0.032f, label.length * stamp.fontSizeNorm * 0.34f / pageAspect)
        val halfH = max(0.018f, stamp.fontSizeNorm * 0.9f)
        val dx = abs(pt.x - stamp.x)
        val dy = abs(pt.y - stamp.y)
        val clampedDx = max(0f, dx - halfW)
        val clampedDy = max(0f, dy - halfH)
        return hypot((clampedDx * pageAspect).toDouble(), clampedDy.toDouble()).toFloat() <= radiusNorm
    }

    private fun distAspect(x1: Float, y1: Float, x2: Float, y2: Float, aspect: Float): Float {
        val dx = (x1 - x2) * aspect
        val dy = y1 - y2
        return hypot(dx.toDouble(), dy.toDouble()).toFloat()
    }

    private fun pointToSegmentDistAspect(
        px: Float,
        py: Float,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        aspect: Float,
    ): Float {
        val sx = (bx - ax) * aspect
        val sy = by - ay
        val wx = (px - ax) * aspect
        val wy = py - ay
        val lenSq = sx * sx + sy * sy
        if (lenSq <= 1e-10f) {
            return hypot(wx.toDouble(), wy.toDouble()).toFloat()
        }
        val t = ((wx * sx + wy * sy) / lenSq).coerceIn(0f, 1f)
        val cx = wx - t * sx
        val cy = wy - t * sy
        return hypot(cx.toDouble(), cy.toDouble()).toFloat()
    }

    fun toJson(page: SheetInkPage): String {
        val strokesArr = TableJsonArr()
        for (s in page.strokes) {
            val ptsArr = TableJsonArr()
            for (p in s.points) {
                ptsArr.add(
                    TableJsonObj()
                        .put("x", p.x.toDouble())
                        .put("y", p.y.toDouble()),
                )
            }
            strokesArr.add(
                TableJsonObj()
                    .put("id", s.id)
                    .put("tool", s.tool.wireValue)
                    .put("colorArgb", s.colorArgb)
                    .put("widthNorm", s.widthNorm.toDouble())
                    .put("alpha", s.alpha.toDouble())
                    .put("createdAtMs", s.createdAtMs)
                    .put("points", ptsArr),
            )
        }

        val stampsArr = TableJsonArr()
        for (st in page.stamps) {
            stampsArr.add(
                TableJsonObj()
                    .put("id", st.id)
                    .put("text", st.text)
                    .put("labelPrefix", st.labelPrefix)
                    .put("x", st.x.toDouble())
                    .put("y", st.y.toDouble())
                    .put("colorArgb", st.colorArgb)
                    .put("fontSizeNorm", st.fontSizeNorm.toDouble())
                    .put("createdAtMs", st.createdAtMs),
            )
        }

        return TableJsonObj()
            .put("version", 1)
            .put("pageId", page.pageId)
            .put("updatedAtMs", page.updatedAtMs)
            .put("strokes", strokesArr)
            .put("stamps", stampsArr)
            .toJsonString()
    }

    fun fromJson(raw: String, fallbackPageId: String): SheetInkPage {
        return runCatching {
            val root = TableJsonObj.parseObject(raw)
            val pageId = root.optString("pageId").ifBlank { fallbackPageId }
            val strokes = ArrayList<SheetInkStroke>()
            val strokesArr = root.optArr("strokes")
            if (strokesArr != null) {
                for (i in 0 until strokesArr.length()) {
                    val sObj = strokesArr.getObj(i)
                    val sId = sObj.optString("id")
                    if (sId.isNotBlank()) {
                        val ptsArr = sObj.optArr("points")
                        val pts = ArrayList<NormalizedPoint>()
                        if (ptsArr != null) {
                            for (j in 0 until ptsArr.length()) {
                                val pObj = ptsArr.getObj(j)
                                pts.add(
                                    NormalizedPoint(
                                        x = pObj.optDouble("x", 0.0).toFloat(),
                                        y = pObj.optDouble("y", 0.0).toFloat(),
                                    ),
                                )
                            }
                        }
                        if (pts.isNotEmpty()) {
                            strokes.add(
                                SheetInkStroke(
                                    id = sId,
                                    tool = SheetInkTool.fromWire(sObj.optString("tool")),
                                    colorArgb = sObj.optLong("colorArgb", SheetInkPalette.PENCIL_COLOR),
                                    widthNorm = sObj.optDouble("widthNorm", SheetInkPalette.PENCIL_WIDTH_NORM.toDouble()).toFloat(),
                                    alpha = sObj.optDouble("alpha", 1.0).toFloat().coerceIn(0.05f, 1f),
                                    points = pts,
                                    createdAtMs = sObj.optLong("createdAtMs", 0L),
                                ),
                            )
                        }
                    }
                }
            }

            val stamps = ArrayList<SheetTextStamp>()
            val stampsArr = root.optArr("stamps")
            if (stampsArr != null) {
                for (i in 0 until stampsArr.length()) {
                    val stObj = stampsArr.getObj(i)
                    val stId = stObj.optString("id")
                    if (stId.isNotBlank()) {
                        stamps.add(
                            SheetTextStamp(
                                id = stId,
                                text = stObj.optString("text"),
                                labelPrefix = stObj.optString("labelPrefix"),
                                x = stObj.optDouble("x", 0.5).toFloat(),
                                y = stObj.optDouble("y", 0.5).toFloat(),
                                colorArgb = stObj.optLong("colorArgb", 0xFF1D4ED8L),
                                fontSizeNorm = stObj.optDouble("fontSizeNorm", 0.024).toFloat(),
                                createdAtMs = stObj.optLong("createdAtMs", 0L),
                            ),
                        )
                    }
                }
            }

            SheetInkPage(
                pageId = pageId,
                strokes = strokes,
                stamps = stamps,
                updatedAtMs = root.optLong("updatedAtMs", 0L),
            )
        }.getOrElse {
            SheetInkPage(pageId = fallbackPageId)
        }
    }
}

/**
 * Per-page Undo/Redo stack holder for non-destructive character-sheet markup.
 */
class SheetInkHistory(
    private val maxDepth: Int = 60,
) {
    private val undoMap = HashMap<String, ArrayDeque<SheetInkPage>>()
    private val redoMap = HashMap<String, ArrayDeque<SheetInkPage>>()

    fun pushUndo(previous: SheetInkPage) {
        if (previous.pageId.isBlank()) return
        val stack = undoMap.getOrPut(previous.pageId) { ArrayDeque() }
        stack.addLast(previous)
        while (stack.size > maxDepth) {
            stack.removeFirst()
        }
        redoMap[previous.pageId]?.clear()
    }

    fun undo(current: SheetInkPage): SheetInkPage? {
        val stack = undoMap[current.pageId] ?: return null
        if (stack.isEmpty()) return null
        val prev = stack.removeLast()
        redoMap.getOrPut(current.pageId) { ArrayDeque() }.addLast(current)
        return prev
    }

    fun redo(current: SheetInkPage): SheetInkPage? {
        val stack = redoMap[current.pageId] ?: return null
        if (stack.isEmpty()) return null
        val next = stack.removeLast()
        undoMap.getOrPut(current.pageId) { ArrayDeque() }.addLast(current)
        return next
    }

    fun canUndo(pageId: String): Boolean = !undoMap[pageId].isNullOrEmpty()

    fun canRedo(pageId: String): Boolean = !redoMap[pageId].isNullOrEmpty()

    fun clearPage(pageId: String) {
        undoMap.remove(pageId)
        redoMap.remove(pageId)
    }
}
