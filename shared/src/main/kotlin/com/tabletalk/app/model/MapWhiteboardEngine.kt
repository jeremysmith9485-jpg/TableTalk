package com.tabletalk.app.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin whiteboard engine handling draw/erase permissions, AoE geometry & cell/feet
 * measurements, bounding-box accelerated stroke eraser hit-testing, and immutable Undo/Redo.
 */
object MapWhiteboardEngine {

    const val MAX_HISTORY_DEPTH = 100
    private val SQRT3 = sqrt(3.0)

    fun canDraw(
        inRoom: Boolean,
        localRole: PeerRole,
        allowPlayersToDraw: Boolean,
    ): Boolean {
        if (!inRoom) return true
        return when (localRole) {
            PeerRole.GM -> true
            PeerRole.PLAYER -> allowPlayersToDraw
            PeerRole.MAP_CAM -> false
        }
    }

    fun effectiveTool(requested: MapTool, canDraw: Boolean): MapTool =
        if (canDraw) requested else MapTool.POINTER

    fun canEraseStroke(
        stroke: VectorStroke,
        inRoom: Boolean,
        localPeerId: String?,
        localRole: PeerRole,
        allowPlayersToDraw: Boolean,
    ): Boolean {
        if (!canDraw(inRoom = inRoom, localRole = localRole, allowPlayersToDraw = allowPlayersToDraw)) {
            return false
        }
        if (!inRoom || localRole == PeerRole.GM) return true
        return !localPeerId.isNullOrBlank() && stroke.authorPeerId == localPeerId
    }

    fun appendFreehandPoint(
        points: List<NormalizedPoint>,
        next: NormalizedPoint,
        minDeltaNorm: Float = 0.0025f,
    ): List<NormalizedPoint> {
        val clamped = NormalizedPoint(next.x.coerceIn(0f, 1f), next.y.coerceIn(0f, 1f))
        val prev = points.lastOrNull() ?: return listOf(clamped)
        val dist = hypot((clamped.x - prev.x).toDouble(), (clamped.y - prev.y).toDouble()).toFloat()
        return if (dist >= minDeltaNorm) points + clamped else points
    }

    fun buildWallLinePoints(
        start: NormalizedPoint,
        end: NormalizedPoint,
        spec: GridSpec,
        snapToGrid: Boolean,
    ): List<NormalizedPoint> {
        val a = NormalizedPoint(start.x.coerceIn(0f, 1f), start.y.coerceIn(0f, 1f))
        val b = NormalizedPoint(end.x.coerceIn(0f, 1f), end.y.coerceIn(0f, 1f))
        if (!snapToGrid) return listOf(a, b)
        return listOf(
            MapGridEngine.snapToGridPoint(a, spec),
            MapGridEngine.snapToGridPoint(b, spec),
        )
    }

    fun distanceInCells(
        a: NormalizedPoint,
        b: NormalizedPoint,
        spec: GridSpec,
        mode: MapBackgroundMode = MapBackgroundMode.WHITEBOARD_GRID,
        cameraAspect: Float = 16f / 9f,
    ): Float {
        val s = spec.clamped()
        val dx = (b.x - a.x).toDouble()
        val dy = (b.y - a.y).toDouble()
        return when {
            s.type == GridType.SQUARE || mode == MapBackgroundMode.CAMERA_FEED -> {
                val aspect = MapGridEngine.boardAspectRatio(s, mode, cameraAspect).toDouble()
                val cellWidthNorm = if (mode == MapBackgroundMode.CAMERA_FEED) {
                    1.0 / s.columns.toDouble()
                } else {
                    1.0 / s.columns.toDouble()
                }
                val cellHeightNorm = if (mode == MapBackgroundMode.CAMERA_FEED) {
                    (cellWidthNorm * aspect)
                } else {
                    1.0 / s.rows.toDouble()
                }
                hypot(dx / cellWidthNorm, dy / cellHeightNorm).toFloat()
            }
            s.type == GridType.HEX_POINTY -> {
                val totalW = (s.columns + 0.5) * SQRT3
                val totalH = s.rows * 1.5 + 0.5
                (hypot(dx * totalW, dy * totalH) / SQRT3).toFloat()
            }
            else -> {
                val totalW = s.columns * 1.5 + 0.5
                val totalH = (s.rows + 0.5) * SQRT3
                (hypot(dx * totalW, dy * totalH) / SQRT3).toFloat()
            }
        }
    }

    fun circleRadiusCells(
        center: NormalizedPoint,
        edge: NormalizedPoint,
        spec: GridSpec,
        mode: MapBackgroundMode = MapBackgroundMode.WHITEBOARD_GRID,
        cameraAspect: Float = 16f / 9f,
    ): Float = distanceInCells(center, edge, spec, mode, cameraAspect)

    fun coneLengthCells(
        apex: NormalizedPoint,
        aim: NormalizedPoint,
        spec: GridSpec,
        mode: MapBackgroundMode = MapBackgroundMode.WHITEBOARD_GRID,
        cameraAspect: Float = 16f / 9f,
    ): Float = distanceInCells(apex, aim, spec, mode, cameraAspect)

    fun formatDistanceReadout(
        cells: Float,
        spec: GridSpec,
        feetPerCell: Int = 5,
    ): String {
        val safeCells = if (cells.isFinite() && cells >= 0f) cells else 0f
        val roundedCells = kotlin.math.round(safeCells * 10f) / 10f
        val feet = kotlin.math.round(safeCells * feetPerCell).toInt()
        val unit = if (spec.type == GridType.SQUARE) "sq" else "hex"
        val cellLabel = if (abs(roundedCells - roundedCells.toInt()) < 0.05f) {
            "${roundedCells.toInt()}"
        } else {
            "$roundedCells"
        }
        return "$cellLabel $unit ($feet ft)"
    }

    /**
     * Builds a 5e tabletop cone triangle (`[apex, leftTip, rightTip]`) in normalized `[0..1]` space
     * using aspect-corrected geometry (`~53.1°` full aperture so cone width at base equals length).
     */
    fun buildConeVertices(
        apex: NormalizedPoint,
        aim: NormalizedPoint,
        boardAspect: Float,
        halfAngleDeg: Float = 26.565f,
    ): List<NormalizedPoint> {
        val ar = boardAspect.coerceIn(0.25f, 4f).toDouble()
        val ax = apex.x.coerceIn(0f, 1f).toDouble() * ar
        val ay = apex.y.coerceIn(0f, 1f).toDouble()
        val bx = aim.x.coerceIn(0f, 1f).toDouble() * ar
        val by = aim.y.coerceIn(0f, 1f).toDouble()

        val vx = bx - ax
        val vy = by - ay
        val dist = hypot(vx, vy)
        if (dist < 1e-4) {
            return listOf(
                NormalizedPoint((ax / ar).toFloat(), ay.toFloat()),
                NormalizedPoint((ax / ar).toFloat(), ay.toFloat()),
                NormalizedPoint((ax / ar).toFloat(), ay.toFloat()),
            )
        }

        val rad = halfAngleDeg.toDouble() * (PI / 180.0)
        // Edge length scaled slightly by sec(halfAngle) so centerline altitude = dist
        val c = cos(rad)
        val s = sin(rad)
        val sideLen = dist / max(0.2, c)
        val ux = vx / dist
        val uy = vy / dist

        val lx = ax + sideLen * (ux * c - uy * s)
        val ly = ay + sideLen * (ux * s + uy * c)
        val rx = ax + sideLen * (ux * c + uy * s)
        val ry = ay + sideLen * (-ux * s + uy * c)

        return listOf(
            NormalizedPoint((ax / ar).toFloat().coerceIn(0f, 1f), ay.toFloat().coerceIn(0f, 1f)),
            NormalizedPoint((lx / ar).toFloat().coerceIn(0f, 1f), ly.toFloat().coerceIn(0f, 1f)),
            NormalizedPoint((rx / ar).toFloat().coerceIn(0f, 1f), ry.toFloat().coerceIn(0f, 1f)),
        )
    }

    fun computeStrokeBounds(stroke: VectorStroke, boardAspect: Float): StrokeBounds {
        if (stroke.points.isEmpty()) return StrokeBounds(0f, 0f, 0f, 0f)
        val ar = boardAspect.coerceIn(0.25f, 4f)
        if (stroke.kind == StrokeKind.CIRCLE_AOE && stroke.points.size >= 2) {
            val c = stroke.points.first()
            val e = stroke.points.last()
            val rAspect = hypot(((e.x - c.x) * ar).toDouble(), (e.y - c.y).toDouble()).toFloat()
            val rxNorm = rAspect / ar
            return StrokeBounds(
                minX = c.x - rxNorm,
                minY = c.y - rAspect,
                maxX = c.x + rxNorm,
                maxY = c.y + rAspect,
            )
        }
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (p in stroke.points) {
            minX = min(minX, p.x)
            minY = min(minY, p.y)
            maxX = max(maxX, p.x)
            maxY = max(maxY, p.y)
        }
        return StrokeBounds(minX, minY, maxX, maxY)
    }

    fun hitTestStroke(
        pt: NormalizedPoint,
        strokes: List<VectorStroke>,
        boardAspect: Float,
        toleranceNorm: Float = 0.02f,
        filter: (VectorStroke) -> Boolean = { true },
    ): VectorStroke? {
        if (strokes.isEmpty()) return null
        val ar = boardAspect.coerceIn(0.25f, 4f)
        val padX = toleranceNorm / min(1f, ar)
        val padY = toleranceNorm

        for (i in strokes.lastIndex downTo 0) {
            val stroke = strokes[i]
            if (stroke.points.isEmpty() || !filter(stroke)) continue
            val bounds = computeStrokeBounds(stroke, ar)
            val strokeTol = toleranceNorm + stroke.widthNorm * 0.75f
            if (pt.x < bounds.minX - padX || pt.x > bounds.maxX + padX ||
                pt.y < bounds.minY - padY || pt.y > bounds.maxY + padY
            ) {
                continue
            }
            if (strokeHitsPoint(pt, stroke, ar, strokeTol)) {
                return stroke
            }
        }
        return null
    }

    private fun strokeHitsPoint(
        pt: NormalizedPoint,
        stroke: VectorStroke,
        boardAspect: Float,
        tol: Float,
    ): Boolean {
        val px = pt.x * boardAspect
        val py = pt.y
        return when (stroke.kind) {
            StrokeKind.FREEHAND -> {
                if (stroke.points.size == 1) {
                    val a = stroke.points[0]
                    hypot((px - a.x * boardAspect).toDouble(), (py - a.y).toDouble()) <= tol
                } else {
                    for (i in 0 until stroke.points.lastIndex) {
                        val a = stroke.points[i]
                        val b = stroke.points[i + 1]
                        if (pointToSegmentDist(px, py, a.x * boardAspect, a.y, b.x * boardAspect, b.y) <= tol) {
                            return true
                        }
                    }
                    false
                }
            }
            StrokeKind.LINE -> {
                val a = stroke.points.first()
                val b = stroke.points.last()
                pointToSegmentDist(px, py, a.x * boardAspect, a.y, b.x * boardAspect, b.y) <= tol
            }
            StrokeKind.CIRCLE_AOE -> {
                val c = stroke.points.first()
                val e = stroke.points.last()
                val cx = c.x * boardAspect
                val cy = c.y
                val radius = hypot((e.x * boardAspect - cx).toDouble(), (e.y - cy).toDouble()).toFloat()
                val dist = hypot((px - cx).toDouble(), (py - cy).toDouble()).toFloat()
                dist <= radius + tol
            }
            StrokeKind.CONE_AOE -> {
                if (stroke.points.size < 3) return false
                val p0 = stroke.points[0]
                val p1 = stroke.points[1]
                val p2 = stroke.points[2]
                if (pointInTriangle(px, py, p0.x * boardAspect, p0.y, p1.x * boardAspect, p1.y, p2.x * boardAspect, p2.y)) {
                    return true
                }
                pointToSegmentDist(px, py, p0.x * boardAspect, p0.y, p1.x * boardAspect, p1.y) <= tol ||
                    pointToSegmentDist(px, py, p1.x * boardAspect, p1.y, p2.x * boardAspect, p2.y) <= tol ||
                    pointToSegmentDist(px, py, p2.x * boardAspect, p2.y, p0.x * boardAspect, p0.y) <= tol
            }
        }
    }

    private fun pointToSegmentDist(
        px: Float,
        py: Float,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
    ): Float {
        val abx = bx - ax
        val aby = by - ay
        val lenSq = abx * abx + aby * aby
        if (lenSq <= 1e-8f) {
            return hypot((px - ax).toDouble(), (py - ay).toDouble()).toFloat()
        }
        val t = (((px - ax) * abx + (py - ay) * aby) / lenSq).coerceIn(0f, 1f)
        val cx = ax + t * abx
        val cy = ay + t * aby
        return hypot((px - cx).toDouble(), (py - cy).toDouble()).toFloat()
    }

    private fun pointInTriangle(
        px: Float,
        py: Float,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        cx: Float,
        cy: Float,
    ): Boolean {
        val d1 = sign(px, py, ax, ay, bx, by)
        val d2 = sign(px, py, bx, by, cx, cy)
        val d3 = sign(px, py, cx, cy, ax, ay)
        val hasNeg = d1 < 0f || d2 < 0f || d3 < 0f
        val hasPos = d1 > 0f || d2 > 0f || d3 > 0f
        return !(hasNeg && hasPos)
    }

    private fun sign(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float): Float =
        (x1 - x3) * (y2 - y3) - (x2 - x3) * (y1 - y3)

    fun commitStroke(
        state: MapCanvasState,
        stroke: VectorStroke,
        inRoom: Boolean,
        localRole: PeerRole,
        allowPlayersToDraw: Boolean,
    ): MapCanvasState {
        if (stroke.points.isEmpty()) return state
        if (!canDraw(inRoom = inRoom, localRole = localRole, allowPlayersToDraw = allowPlayersToDraw)) {
            return state
        }
        val normalized = stroke.copy(
            widthNorm = stroke.widthNorm.coerceIn(0.001f, 0.05f),
            points = stroke.points.map { NormalizedPoint(it.x.coerceIn(0f, 1f), it.y.coerceIn(0f, 1f)) },
        )
        return state.copy(
            strokes = state.strokes + normalized,
            undoStack = (state.undoStack + MapHistoryAction.AddStroke(normalized)).takeLast(MAX_HISTORY_DEPTH),
            redoStack = emptyList(),
            quickMapInitialized = true,
        )
    }

    fun eraseStroke(
        state: MapCanvasState,
        strokeId: String,
        inRoom: Boolean,
        localPeerId: String?,
        localRole: PeerRole,
        allowPlayersToDraw: Boolean,
    ): MapCanvasState {
        val target = state.strokes.firstOrNull { it.id == strokeId } ?: return state
        if (!canEraseStroke(target, inRoom, localPeerId, localRole, allowPlayersToDraw)) return state
        return state.copy(
            strokes = state.strokes.filterNot { it.id == strokeId },
            undoStack = (state.undoStack + MapHistoryAction.RemoveStrokes(listOf(target))).takeLast(MAX_HISTORY_DEPTH),
            redoStack = emptyList(),
        )
    }

    fun clearInk(
        state: MapCanvasState,
        inRoom: Boolean,
        localPeerId: String?,
        localRole: PeerRole,
        allowPlayersToDraw: Boolean,
    ): MapCanvasState {
        if (!canDraw(inRoom = inRoom, localRole = localRole, allowPlayersToDraw = allowPlayersToDraw)) {
            return state
        }
        val removable = state.strokes.filter {
            canEraseStroke(it, inRoom, localPeerId, localRole, allowPlayersToDraw)
        }
        if (removable.isEmpty()) return state
        val removableIds = removable.map { it.id }.toSet()
        return state.copy(
            strokes = state.strokes.filterNot { it.id in removableIds },
            undoStack = (state.undoStack + MapHistoryAction.RemoveStrokes(removable)).takeLast(MAX_HISTORY_DEPTH),
            redoStack = emptyList(),
        )
    }

    fun undo(
        state: MapCanvasState,
        inRoom: Boolean,
        localPeerId: String?,
        localRole: PeerRole,
        allowPlayersToDraw: Boolean,
    ): MapCanvasState {
        if (state.undoStack.isEmpty()) return state
        if (!canDraw(inRoom = inRoom, localRole = localRole, allowPlayersToDraw = allowPlayersToDraw)) {
            return state
        }
        val action = state.undoStack.last()
        val permitted = when (action) {
            is MapHistoryAction.AddStroke ->
                canEraseStroke(action.stroke, inRoom, localPeerId, localRole, allowPlayersToDraw)
            is MapHistoryAction.RemoveStrokes ->
                action.strokes.all { canEraseStroke(it, inRoom, localPeerId, localRole, allowPlayersToDraw) }
        }
        if (!permitted) return state

        val nextStrokes = when (action) {
            is MapHistoryAction.AddStroke -> state.strokes.filterNot { it.id == action.stroke.id }
            is MapHistoryAction.RemoveStrokes -> {
                val existingIds = state.strokes.map { it.id }.toSet()
                state.strokes + action.strokes.filter { it.id !in existingIds }
            }
        }
        return state.copy(
            strokes = nextStrokes,
            undoStack = state.undoStack.dropLast(1),
            redoStack = (state.redoStack + action).takeLast(MAX_HISTORY_DEPTH),
        )
    }

    fun redo(
        state: MapCanvasState,
        inRoom: Boolean,
        localPeerId: String?,
        localRole: PeerRole,
        allowPlayersToDraw: Boolean,
    ): MapCanvasState {
        if (state.redoStack.isEmpty()) return state
        if (!canDraw(inRoom = inRoom, localRole = localRole, allowPlayersToDraw = allowPlayersToDraw)) {
            return state
        }
        val action = state.redoStack.last()
        val nextStrokes = when (action) {
            is MapHistoryAction.AddStroke ->
                if (state.strokes.any { it.id == action.stroke.id }) state.strokes else state.strokes + action.stroke
            is MapHistoryAction.RemoveStrokes -> {
                val removeIds = action.strokes.map { it.id }.toSet()
                state.strokes.filterNot { it.id in removeIds }
            }
        }
        return state.copy(
            strokes = nextStrokes,
            undoStack = (state.undoStack + action).takeLast(MAX_HISTORY_DEPTH),
            redoStack = state.redoStack.dropLast(1),
        )
    }
}
