package com.tabletalk.app.vision

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class Point2f(
    val x: Float,
    val y: Float,
)

/**
 * 4-corner normalized quadrilateral (`[0..1]` in top-left image coordinates) ordered as
 * `(topLeft, topRight, bottomRight, bottomLeft)`.
 */
data class QuadCorners(
    val topLeft: Point2f = Point2f(0.08f, 0.08f),
    val topRight: Point2f = Point2f(0.92f, 0.08f),
    val bottomRight: Point2f = Point2f(0.92f, 0.92f),
    val bottomLeft: Point2f = Point2f(0.08f, 0.92f),
) {
    fun asList(): List<Point2f> = listOf(topLeft, topRight, bottomRight, bottomLeft)

    fun toPixelSpace(width: Int, height: Int): QuadCorners {
        val maxX = max(1, width - 1).toFloat()
        val maxY = max(1, height - 1).toFloat()
        return QuadCorners(
            topLeft = Point2f(topLeft.x * maxX, topLeft.y * maxY),
            topRight = Point2f(topRight.x * maxX, topRight.y * maxY),
            bottomRight = Point2f(bottomRight.x * maxX, bottomRight.y * maxY),
            bottomLeft = Point2f(bottomLeft.x * maxX, bottomLeft.y * maxY),
        )
    }

    fun fromPixelSpace(width: Int, height: Int): QuadCorners {
        val maxX = max(1, width - 1).toFloat()
        val maxY = max(1, height - 1).toFloat()
        return QuadCorners(
            topLeft = Point2f(topLeft.x / maxX, topLeft.y / maxY),
            topRight = Point2f(topRight.x / maxX, topRight.y / maxY),
            bottomRight = Point2f(bottomRight.x / maxX, bottomRight.y / maxY),
            bottomLeft = Point2f(bottomLeft.x / maxX, bottomLeft.y / maxY),
        )
    }

    fun rotated90(quarterTurns: Int): QuadCorners {
        val steps = ((quarterTurns % 4) + 4) % 4
        if (steps == 0) return this
        val pts = asList()
        return QuadCorners(
            topLeft = pts[(0 + steps) % 4],
            topRight = pts[(1 + steps) % 4],
            bottomRight = pts[(2 + steps) % 4],
            bottomLeft = pts[(3 + steps) % 4],
        )
    }
}

enum class AspectRatioPreset(val label: String, val ratio: Float?) {
    FREE("Free", null),
    WIDESCREEN_16_9("16:9", 16f / 9f),
    TABLE_4_3("4:3", 4f / 3f),
    SQUARE_1_1("1:1", 1f),
    LETTER_PORTRAIT("Letter (8.5×11)", 8.5f / 11f),
    A4_PORTRAIT("A4", 210f / 297f),
}

enum class DocumentEnhanceMode(val wireValue: String, val label: String) {
    ORIGINAL("original", "Original Photo"),
    CLEAN_PAPER("clean_paper", "Clean Paper"),
    HIGH_CONTRAST_BW("high_contrast_bw", "High-Contrast B&W"),
    ;

    companion object {
        fun fromWire(value: String?): DocumentEnhanceMode =
            entries.firstOrNull { it.wireValue == value } ?: ORIGINAL
    }
}

/**
 * Row-major `3x3` planar projective transform (`m[0..8]`).
 */
class HomographyMatrix(val m: DoubleArray) {
    init {
        require(m.size == 9) { "HomographyMatrix requires 9 elements, got ${m.size}" }
    }

    fun mapPoint(x: Double, y: Double): Pair<Double, Double> {
        val w = m[6] * x + m[7] * y + m[8]
        if (abs(w) < 1e-12) return Pair(x, y)
        val u = (m[0] * x + m[1] * y + m[2]) / w
        val v = (m[3] * x + m[4] * y + m[5]) / w
        return Pair(u, v)
    }

    fun mapPoint(p: Point2f): Point2f {
        val (u, v) = mapPoint(p.x.toDouble(), p.y.toDouble())
        return Point2f(u.toFloat(), v.toFloat())
    }

    fun invert(): HomographyMatrix? {
        val a00 = m[0]; val a01 = m[1]; val a02 = m[2]
        val a10 = m[3]; val a11 = m[4]; val a12 = m[5]
        val a20 = m[6]; val a21 = m[7]; val a22 = m[8]

        val c00 = a11 * a22 - a12 * a21
        val c01 = -(a10 * a22 - a12 * a20)
        val c02 = a10 * a21 - a11 * a20
        val c10 = -(a01 * a22 - a02 * a21)
        val c11 = a00 * a22 - a02 * a20
        val c12 = -(a00 * a21 - a01 * a20)
        val c20 = a01 * a12 - a02 * a11
        val c21 = -(a00 * a12 - a02 * a10)
        val c22 = a00 * a11 - a01 * a10

        val det = a00 * c00 + a01 * c01 + a02 * c02
        if (!det.isFinite() || abs(det) < 1e-12) return null

        val raw = doubleArrayOf(
            c00 / det, c10 / det, c20 / det,
            c01 / det, c11 / det, c21 / det,
            c02 / det, c12 / det, c22 / det,
        )
        return normalized(raw)
    }

    fun compose(other: HomographyMatrix): HomographyMatrix {
        val out = DoubleArray(9)
        for (r in 0 until 3) {
            val r3 = r * 3
            for (c in 0 until 3) {
                out[r3 + c] =
                    m[r3 + 0] * other.m[0 + c] +
                    m[r3 + 1] * other.m[3 + c] +
                    m[r3 + 2] * other.m[6 + c]
            }
        }
        return normalized(out)
    }

    fun toFloatArray9(): FloatArray = FloatArray(9) { i -> m[i].toFloat() }

    override fun equals(other: Any?): Boolean =
        this === other || (other is HomographyMatrix && m.contentEquals(other.m))

    override fun hashCode(): Int = m.contentHashCode()

    companion object {
        fun identity(): HomographyMatrix = HomographyMatrix(
            doubleArrayOf(
                1.0, 0.0, 0.0,
                0.0, 1.0, 0.0,
                0.0, 0.0, 1.0,
            ),
        )

        fun normalized(raw: DoubleArray): HomographyMatrix {
            val copy = raw.copyOf()
            val norm = copy[8]
            if (norm.isFinite() && abs(norm) > 1e-12) {
                for (i in 0 until 9) copy[i] /= norm
            }
            return HomographyMatrix(copy)
        }
    }
}

data class WarpGeometry(
    val srcToDst: HomographyMatrix,
    val dstToSrc: HomographyMatrix,
    val clampedCorners: QuadCorners,
    val outWidth: Int,
    val outHeight: Int,
)

/**
 * Pure-Kotlin 8-DOF Direct Linear Transform planar homography solver with Hartley isotropic
 * normalization, convexity enforcement for interactive 4-corner UI handles, and aspect-ratio
 * rectification geometry calculation.
 */
object HomographySolver {

    fun isStrictlyConvex(quad: QuadCorners, minCrossEps: Float = 1e-5f): Boolean {
        val pts = quad.asList()
        var sign = 0f
        for (i in 0 until 4) {
            val p0 = pts[i]
            val p1 = pts[(i + 1) % 4]
            val p2 = pts[(i + 2) % 4]
            val dx1 = p1.x - p0.x
            val dy1 = p1.y - p0.y
            val dx2 = p2.x - p1.x
            val dy2 = p2.y - p1.y
            val cross = dx1 * dy2 - dy1 * dx2
            if (!cross.isFinite() || abs(cross) <= minCrossEps) return false
            if (sign == 0f) {
                sign = cross
            } else if ((sign > 0f && cross < 0f) || (sign < 0f && cross > 0f)) {
                return false
            }
        }
        return true
    }

    fun isStrictlyClockwiseConvex(quad: QuadCorners, minCrossEps: Float = 1e-5f): Boolean {
        val pts = quad.asList()
        for (i in 0 until 4) {
            val p0 = pts[i]
            val p1 = pts[(i + 1) % 4]
            val p2 = pts[(i + 2) % 4]
            val cross = (p1.x - p0.x) * (p2.y - p1.y) - (p1.y - p0.y) * (p2.x - p1.x)
            if (!cross.isFinite() || cross <= minCrossEps) return false
        }
        return true
    }

    fun orderAndClampConvex(quad: QuadCorners, minMargin: Float = 0.0f): QuadCorners {
        val lo = minMargin.coerceIn(0f, 0.25f)
        val hi = 1f - lo
        fun clampPt(p: Point2f) = Point2f(
            x = (if (p.x.isFinite()) p.x else 0.5f).coerceIn(lo, hi),
            y = (if (p.y.isFinite()) p.y else 0.5f).coerceIn(lo, hi),
        )

        val clamped = quad.asList().map(::clampPt)
        val clampedQuad = QuadCorners(clamped[0], clamped[1], clamped[2], clamped[3])
        // Preserve caller's corner index identities when already a valid upright CW convex quad.
        val leftMidX = (clamped[0].x + clamped[3].x) * 0.5f
        val rightMidX = (clamped[1].x + clamped[2].x) * 0.5f
        val topMidY = (clamped[0].y + clamped[1].y) * 0.5f
        val botMidY = (clamped[3].y + clamped[2].y) * 0.5f
        if (leftMidX < rightMidX &&
            topMidY < botMidY &&
            isStrictlyClockwiseConvex(clampedQuad, minCrossEps = 1e-4f) &&
            polygonArea(clamped) >= 1e-4f
        ) {
            return clampedQuad
        }

        val cx = clamped.sumOf { it.x.toDouble() }.toFloat() / 4f
        val cy = clamped.sumOf { it.y.toDouble() }.toFloat() / 4f

        // Sort clockwise around centroid in Y-down screen space.
        val angularSorted = clamped.sortedBy { p -> atan2((p.y - cy).toDouble(), (p.x - cx).toDouble()) }
        var startIdx = 0
        var bestSum = Float.POSITIVE_INFINITY
        for (i in 0 until 4) {
            val sum = angularSorted[i].x + angularSorted[i].y
            if (sum < bestSum) {
                bestSum = sum
                startIdx = i
            }
        }
        val pts = MutableList(4) { i -> angularSorted[(startIdx + i) % 4] }

        // Enforce strict clockwise convexity in Y-down space (cross > 0 for every vertex).
        for (iter in 0 until 4) {
            for (i in 0 until 4) {
                val prev = pts[(i + 3) % 4]
                val curr = pts[i]
                val next = pts[(i + 1) % 4]
                val cross = (curr.x - prev.x) * (next.y - curr.y) - (curr.y - prev.y) * (next.x - curr.x)
                if (cross <= 1e-4f) {
                    val ex = next.x - prev.x
                    val ey = next.y - prev.y
                    val len = hypot(ex.toDouble(), ey.toDouble()).toFloat().coerceAtLeast(1e-5f)
                    // Outward normal for clockwise Y-down edge prev->next points to the left: (+ey, -ex).
                    val nx = ey / len
                    val ny = -ex / len
                    val mx = (prev.x + next.x) * 0.5f
                    val my = (prev.y + next.y) * 0.5f
                    val pushDist = max(0.02f, min(0.18f, len * 0.18f))
                    pts[i] = clampPt(Point2f(mx + nx * pushDist, my + ny * pushDist))
                }
            }
        }

        val ordered = QuadCorners(pts[0], pts[1], pts[2], pts[3])
        if (!isStrictlyConvex(ordered, minCrossEps = 1e-5f) || polygonArea(pts) < 1e-4f) {
            val safeLo = max(lo, 0.08f)
            val safeHi = 1f - safeLo
            return QuadCorners(
                topLeft = Point2f(safeLo, safeLo),
                topRight = Point2f(safeHi, safeLo),
                bottomRight = Point2f(safeHi, safeHi),
                bottomLeft = Point2f(safeLo, safeHi),
            )
        }
        return ordered
    }

    /**
     * Moves a single corner index `[0..3]` toward [target] while keeping the other 3 corners
     * fixed and preserving strict clockwise convexity without rotating corner indices.
     */
    fun moveCornerKeepingConvex(
        quad: QuadCorners,
        cornerIndex: Int,
        target: Point2f,
        minMargin: Float = 0.01f,
    ): QuadCorners {
        val lo = minMargin.coerceIn(0f, 0.25f)
        val hi = 1f - lo
        fun clampPt(p: Point2f) = Point2f(
            x = (if (p.x.isFinite()) p.x else 0.5f).coerceIn(lo, hi),
            y = (if (p.y.isFinite()) p.y else 0.5f).coerceIn(lo, hi),
        )
        fun withCorner(pts: List<Point2f>, idx: Int, pt: Point2f): QuadCorners {
            val m = pts.toMutableList()
            m[idx] = pt
            return QuadCorners(m[0], m[1], m[2], m[3])
        }

        val base = orderAndClampConvex(quad, minMargin = lo)
        if (cornerIndex !in 0..3) return base

        val basePts = base.asList()
        val desired = clampPt(target)
        val direct = withCorner(basePts, cornerIndex, desired)
        if (isStrictlyClockwiseConvex(direct, minCrossEps = 1e-4f) && polygonArea(direct.asList()) >= 2e-4f) {
            return direct
        }

        val prev = basePts[(cornerIndex + 3) % 4]
        val next = basePts[(cornerIndex + 1) % 4]
        val opp = basePts[(cornerIndex + 2) % 4]
        val planeMargin = 0.015f

        fun projectHalfPlane(p: Point2f, a: Point2f, b: Point2f): Point2f {
            val vx = b.x - a.x
            val vy = b.y - a.y
            val len = hypot(vx.toDouble(), vy.toDouble()).toFloat()
            if (len < 1e-6f) return p
            val cross = (p.x - a.x) * vy - (p.y - a.y) * vx
            val req = planeMargin * len
            if (cross >= req) return p
            val push = (req - cross) / (len * len)
            return Point2f(p.x + vy * push, p.y - vx * push)
        }

        var proj = desired
        for (pass in 0 until 4) {
            proj = projectHalfPlane(proj, prev, next)
            proj = projectHalfPlane(proj, prev, opp)
            proj = projectHalfPlane(proj, opp, next)
            proj = clampPt(proj)
        }
        val projectedQuad = withCorner(basePts, cornerIndex, proj)
        if (isStrictlyClockwiseConvex(projectedQuad, minCrossEps = 1e-4f) && polygonArea(projectedQuad.asList()) >= 2e-4f) {
            return projectedQuad
        }

        val origin = basePts[cornerIndex]
        var goodT = 0f
        var badT = 1f
        for (step in 0 until 16) {
            val midT = 0.5f * (goodT + badT)
            val candidatePt = clampPt(
                Point2f(
                    x = origin.x + (desired.x - origin.x) * midT,
                    y = origin.y + (desired.y - origin.y) * midT,
                ),
            )
            val candQuad = withCorner(basePts, cornerIndex, candidatePt)
            if (isStrictlyClockwiseConvex(candQuad, minCrossEps = 1e-4f) && polygonArea(candQuad.asList()) >= 2e-4f) {
                goodT = midT
            } else {
                badT = midT
            }
        }
        val safePt = clampPt(
            Point2f(
                x = origin.x + (desired.x - origin.x) * goodT,
                y = origin.y + (desired.y - origin.y) * goodT,
            ),
        )
        return withCorner(basePts, cornerIndex, safePt)
    }

    fun solve(src: List<Point2f>, dst: List<Point2f>): HomographyMatrix? {
        if (src.size != 4 || dst.size != 4) return null

        val (srcNorm, tSrc) = normalizePoints(src) ?: return null
        val (dstNorm, tDst) = normalizePoints(dst) ?: return null

        val a = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val x = srcNorm[i].first
            val y = srcNorm[i].second
            val u = dstNorm[i].first
            val v = dstNorm[i].second

            val r0 = i * 2
            a[r0][0] = x
            a[r0][1] = y
            a[r0][2] = 1.0
            a[r0][6] = -u * x
            a[r0][7] = -u * y
            a[r0][8] = u

            val r1 = r0 + 1
            a[r1][3] = x
            a[r1][4] = y
            a[r1][5] = 1.0
            a[r1][6] = -v * x
            a[r1][7] = -v * y
            a[r1][8] = v
        }

        val hVec = solveLinearSystem8x8(a) ?: return null
        val hNorm = HomographyMatrix(
            doubleArrayOf(
                hVec[0], hVec[1], hVec[2],
                hVec[3], hVec[4], hVec[5],
                hVec[6], hVec[7], 1.0,
            ),
        )
        val tDstInv = tDst.invert() ?: return null
        return HomographyMatrix.normalized(tDstInv.compose(hNorm).compose(tSrc).m)
    }

    fun solveRectification(
        cornersNormalized: QuadCorners,
        srcWidth: Int,
        srcHeight: Int,
        targetMaxDim: Int = 1280,
        aspectPreset: AspectRatioPreset = AspectRatioPreset.FREE,
        quarterTurns: Int = 0,
    ): WarpGeometry {
        val clamped = orderAndClampConvex(cornersNormalized)
        val safeSrcW = max(16, srcWidth)
        val safeSrcH = max(16, srcHeight)
        val srcPx = clamped.toPixelSpace(safeSrcW, safeSrcH)

        val topW = hypot((srcPx.topRight.x - srcPx.topLeft.x).toDouble(), (srcPx.topRight.y - srcPx.topLeft.y).toDouble())
        val botW = hypot((srcPx.bottomRight.x - srcPx.bottomLeft.x).toDouble(), (srcPx.bottomRight.y - srcPx.bottomLeft.y).toDouble())
        val leftH = hypot((srcPx.bottomLeft.x - srcPx.topLeft.x).toDouble(), (srcPx.bottomLeft.y - srcPx.topLeft.y).toDouble())
        val rightH = hypot((srcPx.bottomRight.x - srcPx.topRight.x).toDouble(), (srcPx.bottomRight.y - srcPx.topRight.y).toDouble())

        val rawRatio = max(0.2, ((topW + botW) * 0.5) / max(1.0, (leftH + rightH) * 0.5))
        val presetRatio = aspectPreset.ratio?.toDouble()
        val oddTurns = (((quarterTurns % 4) + 4) % 4) % 2 == 1
        val targetRatio = when {
            presetRatio != null -> presetRatio
            oddTurns -> 1.0 / rawRatio
            else -> rawRatio
        }.coerceIn(0.25, 4.0)

        val cappedMax = max(16, targetMaxDim)
        val (rawOutW, rawOutH) = if (targetRatio >= 1.0) {
            cappedMax to (cappedMax / targetRatio).roundToInt()
        } else {
            (cappedMax * targetRatio).roundToInt() to cappedMax
        }
        val outW = snapEven(rawOutW.coerceIn(16, cappedMax))
        val outH = snapEven(rawOutH.coerceIn(16, cappedMax))

        val baseDst = QuadCorners(
            topLeft = Point2f(0f, 0f),
            topRight = Point2f((outW - 1).toFloat(), 0f),
            bottomRight = Point2f((outW - 1).toFloat(), (outH - 1).toFloat()),
            bottomLeft = Point2f(0f, (outH - 1).toFloat()),
        ).rotated90(quarterTurns)

        val srcList = srcPx.asList()
        val dstList = baseDst.asList()
        val srcToDst = solve(srcList, dstList) ?: HomographyMatrix.identity()
        val dstToSrc = solve(dstList, srcList) ?: srcToDst.invert() ?: HomographyMatrix.identity()

        return WarpGeometry(
            srcToDst = srcToDst,
            dstToSrc = dstToSrc,
            clampedCorners = clamped,
            outWidth = outW,
            outHeight = outH,
        )
    }

    fun estimateReprojectionRmse(
        h: HomographyMatrix,
        src: List<Point2f>,
        dst: List<Point2f>,
    ): Double {
        if (src.isEmpty() || src.size != dst.size) return Double.POSITIVE_INFINITY
        var sqSum = 0.0
        for (i in src.indices) {
            val (px, py) = h.mapPoint(src[i].x.toDouble(), src[i].y.toDouble())
            val dx = px - dst[i].x.toDouble()
            val dy = py - dst[i].y.toDouble()
            sqSum += dx * dx + dy * dy
        }
        return sqrt(sqSum / src.size)
    }

    private fun snapEven(v: Int): Int {
        val even = v and -2
        return max(16, even)
    }

    private fun polygonArea(pts: List<Point2f>): Float {
        var area = 0f
        for (i in pts.indices) {
            val a = pts[i]
            val b = pts[(i + 1) % pts.size]
            area += a.x * b.y - b.x * a.y
        }
        return abs(area) * 0.5f
    }

    private fun normalizePoints(pts: List<Point2f>): Pair<List<Pair<Double, Double>>, HomographyMatrix>? {
        var cx = 0.0
        var cy = 0.0
        for (p in pts) {
            cx += p.x
            cy += p.y
        }
        cx /= pts.size
        cy /= pts.size

        var meanDist = 0.0
        for (p in pts) {
            meanDist += hypot(p.x - cx, p.y - cy)
        }
        meanDist /= pts.size
        if (!meanDist.isFinite() || meanDist < 1e-9) return null

        val scale = sqrt(2.0) / meanDist
        val normPts = pts.map { p -> Pair((p.x - cx) * scale, (p.y - cy) * scale) }
        val t = HomographyMatrix(
            doubleArrayOf(
                scale, 0.0, -scale * cx,
                0.0, scale, -scale * cy,
                0.0, 0.0, 1.0,
            ),
        )
        return normPts to t
    }

    private fun solveLinearSystem8x8(m: Array<DoubleArray>): DoubleArray? {
        val n = 8
        for (col in 0 until n) {
            var pivotRow = col
            var maxVal = abs(m[col][col])
            for (r in (col + 1) until n) {
                val v = abs(m[r][col])
                if (v > maxVal) {
                    maxVal = v
                    pivotRow = r
                }
            }
            if (maxVal < 1e-12) return null
            if (pivotRow != col) {
                val tmp = m[col]
                m[col] = m[pivotRow]
                m[pivotRow] = tmp
            }

            val diag = m[col][col]
            for (c in col..n) {
                m[col][c] /= diag
            }
            for (r in 0 until n) {
                if (r == col) continue
                val factor = m[r][col]
                if (abs(factor) < 1e-18) continue
                for (c in col..n) {
                    m[r][c] -= factor * m[col][c]
                }
            }
        }
        return DoubleArray(n) { r -> m[r][n] }
    }
}
