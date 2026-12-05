package com.tabletalk.app.model

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin geometry engine for TableTalk's Unified Map Canvas across Square, odd-r Pointy Hex,
 * and odd-q Flat Hex grids, plus zoom/pan viewport transforms and normalized `[0..1]` stroke mapping.
 */
object MapGridEngine {

    private val SQRT3 = sqrt(3.0)
    private const val MIN_SCALE = 1f
    private const val MAX_SCALE = 6f

    fun boardAspectRatio(
        spec: GridSpec,
        mode: MapBackgroundMode,
        cameraAspect: Float = 16f / 9f,
    ): Float {
        if (mode == MapBackgroundMode.CAMERA_FEED) {
            return (if (cameraAspect.isFinite()) cameraAspect else 16f / 9f).coerceIn(0.25f, 4f)
        }
        val s = spec.clamped()
        return when (s.type) {
            GridType.SQUARE -> (s.columns.toFloat() / s.rows.toFloat()).coerceIn(0.25f, 4f)
            GridType.HEX_POINTY -> {
                val totalW = (s.columns + 0.5) * SQRT3
                val totalH = s.rows * 1.5 + 0.5
                (totalW / totalH).toFloat().coerceIn(0.25f, 4f)
            }
            GridType.HEX_FLAT -> {
                val totalW = s.columns * 1.5 + 0.5
                val totalH = (s.rows + 0.5) * SQRT3
                (totalW / totalH).toFloat().coerceIn(0.25f, 4f)
            }
        }
    }

    fun computeBaseBoardRect(
        viewportW: Float,
        viewportH: Float,
        boardAspect: Float,
    ): BoardRect {
        val vw = max(1f, viewportW)
        val vh = max(1f, viewportH)
        val ar = boardAspect.coerceIn(0.25f, 4f)
        val vpAspect = vw / vh
        val bw: Float
        val bh: Float
        if (vpAspect >= ar) {
            bh = vh
            bw = vh * ar
        } else {
            bw = vw
            bh = vw / ar
        }
        val left = (vw - bw) * 0.5f
        val top = (vh - bh) * 0.5f
        return BoardRect(left = left, top = top, width = bw, height = bh)
    }

    fun clampTransform(
        transform: MapViewportTransform,
        viewportW: Float,
        viewportH: Float,
        boardAspect: Float,
    ): MapViewportTransform {
        val vw = max(1f, viewportW)
        val vh = max(1f, viewportH)
        val scale = (if (transform.scale.isFinite()) transform.scale else 1f).coerceIn(MIN_SCALE, MAX_SCALE)
        val base = computeBaseBoardRect(vw, vh, boardAspect)
        val scaledW = base.width * scale
        val scaledH = base.height * scale
        val maxPanX = max(vw * 0.15f, (scaledW - vw) * 0.5f + vw * 0.1f)
        val maxPanY = max(vh * 0.15f, (scaledH - vh) * 0.5f + vh * 0.1f)
        val px = if (scale <= 1.001f) 0f else (if (transform.panX.isFinite()) transform.panX else 0f).coerceIn(-maxPanX, maxPanX)
        val py = if (scale <= 1.001f) 0f else (if (transform.panY.isFinite()) transform.panY else 0f).coerceIn(-maxPanY, maxPanY)
        return MapViewportTransform(scale = scale, panX = px, panY = py)
    }

    fun applyZoomAtPivot(
        current: MapViewportTransform,
        zoomFactor: Float,
        pivotX: Float,
        pivotY: Float,
        panDeltaX: Float,
        panDeltaY: Float,
        viewportW: Float,
        viewportH: Float,
        boardAspect: Float,
    ): MapViewportTransform {
        val vw = max(1f, viewportW)
        val vh = max(1f, viewportH)
        val oldScale = current.scale.coerceIn(MIN_SCALE, MAX_SCALE)
        val newScale = (oldScale * zoomFactor).coerceIn(MIN_SCALE, MAX_SCALE)
        val cx = vw * 0.5f
        val cy = vh * 0.5f
        val relX = pivotX - cx
        val relY = pivotY - cy
        val ratio = newScale / oldScale
        val newPanX = relX - (relX - current.panX) * ratio + panDeltaX
        val newPanY = relY - (relY - current.panY) * ratio + panDeltaY
        return clampTransform(
            MapViewportTransform(scale = newScale, panX = newPanX, panY = newPanY),
            vw,
            vh,
            boardAspect,
        )
    }

    fun transformedBoardRect(
        viewportW: Float,
        viewportH: Float,
        boardAspect: Float,
        transform: MapViewportTransform,
    ): BoardRect {
        val vw = max(1f, viewportW)
        val vh = max(1f, viewportH)
        val base = computeBaseBoardRect(vw, vh, boardAspect)
        val t = clampTransform(transform, vw, vh, boardAspect)
        val cx = vw * 0.5f
        val cy = vh * 0.5f
        val left = cx + (base.left - cx) * t.scale + t.panX
        val top = cy + (base.top - cy) * t.scale + t.panY
        return BoardRect(
            left = left,
            top = top,
            width = base.width * t.scale,
            height = base.height * t.scale,
        )
    }

    fun boardToScreen(
        pt: NormalizedPoint,
        viewportW: Float,
        viewportH: Float,
        boardAspect: Float,
        transform: MapViewportTransform,
    ): Pair<Float, Float> {
        val rect = transformedBoardRect(viewportW, viewportH, boardAspect, transform)
        return Pair(
            rect.left + pt.x * rect.width,
            rect.top + pt.y * rect.height,
        )
    }

    fun screenToBoard(
        sx: Float,
        sy: Float,
        viewportW: Float,
        viewportH: Float,
        boardAspect: Float,
        transform: MapViewportTransform,
    ): NormalizedPoint {
        val rect = transformedBoardRect(viewportW, viewportH, boardAspect, transform)
        val w = max(1e-4f, rect.width)
        val h = max(1e-4f, rect.height)
        return NormalizedPoint(
            x = (sx - rect.left) / w,
            y = (sy - rect.top) / h,
        )
    }

    fun hitTestCell(pt: NormalizedPoint, spec: GridSpec): GridCell? {
        if (!pt.x.isFinite() || !pt.y.isFinite()) return null
        if (pt.x < 0f || pt.x >= 1f || pt.y < 0f || pt.y >= 1f) return null
        val s = spec.clamped()
        return when (s.type) {
            GridType.SQUARE -> {
                val col = floor((pt.x * s.columns).toDouble()).toInt().coerceIn(0, s.columns - 1)
                val row = floor((pt.y * s.rows).toDouble()).toInt().coerceIn(0, s.rows - 1)
                GridCell(col, row)
            }
            GridType.HEX_POINTY -> hitTestHexPointyOddR(pt.x.toDouble(), pt.y.toDouble(), s.columns, s.rows)
            GridType.HEX_FLAT -> hitTestHexFlatOddQ(pt.x.toDouble(), pt.y.toDouble(), s.columns, s.rows)
        }
    }

    fun cellCenterNormalized(cell: GridCell, spec: GridSpec): NormalizedPoint {
        val s = spec.clamped()
        val col = cell.col.coerceIn(0, s.columns - 1)
        val row = cell.row.coerceIn(0, s.rows - 1)
        return when (s.type) {
            GridType.SQUARE -> NormalizedPoint(
                x = (col + 0.5f) / s.columns.toFloat(),
                y = (row + 0.5f) / s.rows.toFloat(),
            )
            GridType.HEX_POINTY -> {
                val totalW = (s.columns + 0.5) * SQRT3
                val totalH = s.rows * 1.5 + 0.5
                val px = ((col + 0.5) + if ((row and 1) == 1) 0.5 else 0.0) * SQRT3
                val py = 1.0 + row * 1.5
                NormalizedPoint((px / totalW).toFloat(), (py / totalH).toFloat())
            }
            GridType.HEX_FLAT -> {
                val totalW = s.columns * 1.5 + 0.5
                val totalH = (s.rows + 0.5) * SQRT3
                val px = 1.0 + col * 1.5
                val py = ((row + 0.5) + if ((col and 1) == 1) 0.5 else 0.0) * SQRT3
                NormalizedPoint((px / totalW).toFloat(), (py / totalH).toFloat())
            }
        }
    }

    fun hexVerticesNormalized(cell: GridCell, spec: GridSpec): List<NormalizedPoint> {
        val s = spec.clamped()
        if (s.type == GridType.SQUARE) {
            val l = cell.col / s.columns.toFloat()
            val t = cell.row / s.rows.toFloat()
            val r = (cell.col + 1) / s.columns.toFloat()
            val b = (cell.row + 1) / s.rows.toFloat()
            return listOf(
                NormalizedPoint(l, t),
                NormalizedPoint(r, t),
                NormalizedPoint(r, b),
                NormalizedPoint(l, b),
            )
        }
        val (totalW, totalH, cxUnits, cyUnits, startAngleDeg) = when (s.type) {
            GridType.HEX_POINTY -> {
                val tw = (s.columns + 0.5) * SQRT3
                val th = s.rows * 1.5 + 0.5
                val cx = ((cell.col + 0.5) + if ((cell.row and 1) == 1) 0.5 else 0.0) * SQRT3
                val cy = 1.0 + cell.row * 1.5
                HexSpecTuple(tw, th, cx, cy, 30.0)
            }
            GridType.HEX_FLAT -> {
                val tw = s.columns * 1.5 + 0.5
                val th = (s.rows + 0.5) * SQRT3
                val cx = 1.0 + cell.col * 1.5
                val cy = ((cell.row + 0.5) + if ((cell.col and 1) == 1) 0.5 else 0.0) * SQRT3
                HexSpecTuple(tw, th, cx, cy, 0.0)
            }
            GridType.SQUARE -> HexSpecTuple(1.0, 1.0, 0.5, 0.5, 0.0)
        }

        val verts = ArrayList<NormalizedPoint>(6)
        for (i in 0 until 6) {
            val rad = Math.toRadians(60.0 * i + startAngleDeg)
            val vx = (cxUnits + cos(rad)) / totalW
            val vy = (cyUnits + sin(rad)) / totalH
            verts.add(NormalizedPoint(vx.toFloat(), vy.toFloat()))
        }
        return verts
    }

    fun snapToGridPoint(pt: NormalizedPoint, spec: GridSpec): NormalizedPoint {
        val s = spec.clamped()
        val cx = pt.x.coerceIn(0f, 1f)
        val cy = pt.y.coerceIn(0f, 1f)
        if (s.type == GridType.SQUARE) {
            val sx = ((cx * s.columns).roundToInt().toFloat() / s.columns.toFloat()).coerceIn(0f, 1f)
            val sy = ((cy * s.rows).roundToInt().toFloat() / s.rows.toFloat()).coerceIn(0f, 1f)
            return NormalizedPoint(sx, sy)
        }
        val cell = hitTestCell(NormalizedPoint(cx.coerceAtMost(0.9999f), cy.coerceAtMost(0.9999f)), s)
            ?: return NormalizedPoint(cx, cy)
        return cellCenterNormalized(cell, s)
    }

    private data class HexSpecTuple(
        val totalW: Double,
        val totalH: Double,
        val cxUnits: Double,
        val cyUnits: Double,
        val startAngleDeg: Double,
    )

    private fun hitTestHexPointyOddR(nx: Double, ny: Double, cols: Int, rows: Int): GridCell? {
        val totalW = (cols + 0.5) * SQRT3
        val totalH = rows * 1.5 + 0.5
        val px = nx * totalW - 0.5 * SQRT3
        val py = ny * totalH - 1.0
        val qFrac = (SQRT3 / 3.0 * px - 1.0 / 3.0 * py)
        val rFrac = (2.0 / 3.0 * py)
        val (rq, rr) = cubeRoundAxial(qFrac, rFrac)
        val col = rq + ((rr - (rr and 1)) / 2)
        val row = rr
        if (col !in 0 until cols || row !in 0 until rows) return null
        return GridCell(col, row)
    }

    private fun hitTestHexFlatOddQ(nx: Double, ny: Double, cols: Int, rows: Int): GridCell? {
        val totalW = cols * 1.5 + 0.5
        val totalH = (rows + 0.5) * SQRT3
        val px = nx * totalW - 1.0
        val py = ny * totalH - 0.5 * SQRT3
        val qFrac = (2.0 / 3.0 * px)
        val rFrac = (-1.0 / 3.0 * px + SQRT3 / 3.0 * py)
        val (rq, rr) = cubeRoundAxial(qFrac, rFrac)
        val col = rq
        val row = rr + ((rq - (rq and 1)) / 2)
        if (col !in 0 until cols || row !in 0 until rows) return null
        return GridCell(col, row)
    }

    private fun cubeRoundAxial(qf: Double, rf: Double): Pair<Int, Int> {
        val sf = -qf - rf
        var rq = qf.roundToInt()
        var rr = rf.roundToInt()
        val rs = sf.roundToInt()
        val dq = abs(rq - qf)
        val dr = abs(rr - rf)
        val ds = abs(rs - sf)
        if (dq > dr && dq > ds) {
            rq = -rr - rs
        } else if (dr > ds) {
            rr = -rq - rs
        }
        return Pair(rq, rr)
    }
}
