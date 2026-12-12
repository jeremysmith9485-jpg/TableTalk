package com.tabletalk.app.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class HomographySolverTest {

    @Test
    fun tiltedTrapezoidRectificationAchievesSubHalfPixelRmse() {
        val outW = 1000
        val outH = 750
        val dstRect = listOf(
            Point2f(0f, 0f),
            Point2f((outW - 1).toFloat(), 0f),
            Point2f((outW - 1).toFloat(), (outH - 1).toFloat()),
            Point2f(0f, (outH - 1).toFloat()),
        )
        // Simulated ~40-degree oblique camera capture of a tabletop battlemap inside 1280x720.
        val tiltedSrc = listOf(
            Point2f(290f, 110f),
            Point2f(980f, 145f),
            Point2f(1140f, 650f),
            Point2f(150f, 610f),
        )

        val hForward = HomographySolver.solve(tiltedSrc, dstRect)
        val hInverse = HomographySolver.solve(dstRect, tiltedSrc)
        assertNotNull(hForward)
        assertNotNull(hInverse)

        // Generate 9x9 interior map grid intersections in rectified space and project into oblique camera space.
        val gridRect = ArrayList<Point2f>()
        val gridOblique = ArrayList<Point2f>()
        for (gy in 1..9) {
            for (gx in 1..9) {
                val pDst = Point2f(gx * 100f, gy * 75f)
                gridRect.add(pDst)
                gridOblique.add(hInverse!!.mapPoint(pDst))
            }
        }

        val rmse = HomographySolver.estimateReprojectionRmse(hForward!!, gridOblique, gridRect)
        assertTrue("Expected interior grid rectification RMSE < 0.5 px, got $rmse", rmse < 0.5)
        assertTrue("Expected near-exact DLT RMSE < 0.01 px, got $rmse", rmse < 0.01)

        // Check H * H^-1 == I
        val identity = hForward.compose(hInverse!!)
        val expected = HomographyMatrix.identity().m
        for (i in 0 until 9) {
            assertTrue("Expected identity[$i]=${expected[i]}, got ${identity.m[i]}", abs(identity.m[i] - expected[i]) < 1e-5)
        }
    }

    @Test
    fun orderAndClampConvexRepairsSwappedBowtieAndConcaveQuads() {
        val scrambled = QuadCorners(
            topLeft = Point2f(1.25f, 0.90f),   // actually bottom-right & out of bounds
            topRight = Point2f(-0.15f, 0.85f), // actually bottom-left & out of bounds
            bottomRight = Point2f(0.15f, 0.12f), // actually top-left
            bottomLeft = Point2f(0.88f, 0.14f),  // actually top-right
        )
        val repaired = HomographySolver.orderAndClampConvex(scrambled, minMargin = 0.02f)
        assertTrue("Repaired quad must be strictly convex", HomographySolver.isStrictlyConvex(repaired))
        for (pt in repaired.asList()) {
            assertTrue("Clamped x out of bounds: ${pt.x}", pt.x in 0.02f..0.98f)
            assertTrue("Clamped y out of bounds: ${pt.y}", pt.y in 0.02f..0.98f)
        }
        assertTrue(repaired.topLeft.x < repaired.topRight.x)
        assertTrue(repaired.topLeft.y < repaired.bottomLeft.y)

        // Concave arrowhead drag: top-left pushed deep inside diagonal toward bottom-right
        val concave = QuadCorners(
            topLeft = Point2f(0.65f, 0.65f),
            topRight = Point2f(0.90f, 0.10f),
            bottomRight = Point2f(0.90f, 0.90f),
            bottomLeft = Point2f(0.10f, 0.90f),
        )
        val fixedConcave = HomographySolver.orderAndClampConvex(concave)
        assertTrue("Fixed concave quad must be strictly convex", HomographySolver.isStrictlyConvex(fixedConcave))
    }

    @Test
    fun aspectPresetsAndRotationProduceExpectedDimensionsAndAlignedTransform() {
        val obliqueNorm = QuadCorners(
            topLeft = Point2f(0.20f, 0.15f),
            topRight = Point2f(0.82f, 0.18f),
            bottomRight = Point2f(0.92f, 0.85f),
            bottomLeft = Point2f(0.10f, 0.82f),
        )

        val widescreen = HomographySolver.solveRectification(
            cornersNormalized = obliqueNorm,
            srcWidth = 1920,
            srcHeight = 1080,
            targetMaxDim = 1280,
            aspectPreset = AspectRatioPreset.WIDESCREEN_16_9,
            quarterTurns = 0,
        )
        assertEquals(1280, widescreen.outWidth)
        assertEquals(720, widescreen.outHeight)
        assertEquals(0, widescreen.outWidth % 2)
        assertEquals(0, widescreen.outHeight % 2)

        val squareRotated = HomographySolver.solveRectification(
            cornersNormalized = obliqueNorm,
            srcWidth = 1920,
            srcHeight = 1080,
            targetMaxDim = 800,
            aspectPreset = AspectRatioPreset.SQUARE_1_1,
            quarterTurns = 1,
        )
        assertEquals(800, squareRotated.outWidth)
        assertEquals(800, squareRotated.outHeight)

        // Check rotated top-left source maps near (outWidth-1, 0) for 90 deg clockwise turn.
        val srcPx = squareRotated.clampedCorners.toPixelSpace(1920, 1080)
        val mappedTl = squareRotated.srcToDst.mapPoint(srcPx.topLeft)
        assertTrue("Expected x ~ 799, got ${mappedTl.x}", abs(mappedTl.x - 799f) < 0.5f)
        assertTrue("Expected y ~ 0, got ${mappedTl.y}", abs(mappedTl.y) < 0.5f)
    }

    @Test
    fun moveCornerKeepingConvexPreservesCornerIndicesAndClampsSmoothlyAcrossDiagonal() {
        val initial = QuadCorners() // (0.08,0.08), (0.92,0.08), (0.92,0.92), (0.08,0.92)
        // Tilt topLeft past (topLeft.x + topLeft.y > topRight.x + topRight.y) if topRight is closer to (0,0)
        val tilted = moveAndAssertSingleCorner(
            quad = initial,
            cornerIndex = 1,
            target = Point2f(0.45f, 0.04f),
        )
        // Even with tilted topRight at (0.45, 0.04), orderAndClampConvex must keep exact indices
        val preserved = HomographySolver.orderAndClampConvex(tilted, minMargin = 0.01f)
        assertEquals(tilted.topLeft, preserved.topLeft)
        assertEquals(tilted.topRight, preserved.topRight)
        assertEquals(tilted.bottomRight, preserved.bottomRight)
        assertEquals(tilted.bottomLeft, preserved.bottomLeft)

        // Move topLeft deep toward opposite bottomRight diagonal: other 3 corners stay fixed & CW convexity holds
        val clampedDrag = HomographySolver.moveCornerKeepingConvex(
            quad = initial,
            cornerIndex = 0,
            target = Point2f(0.85f, 0.85f),
            minMargin = 0.01f,
        )
        assertTrue("Dragged quad must stay strictly CW convex", HomographySolver.isStrictlyClockwiseConvex(clampedDrag))
        assertEquals(initial.topRight, clampedDrag.topRight)
        assertEquals(initial.bottomRight, clampedDrag.bottomRight)
        assertEquals(initial.bottomLeft, clampedDrag.bottomLeft)
        assertTrue("Expected topLeft clamped shy of diagonal (~<=0.52), got ${clampedDrag.topLeft}", clampedDrag.topLeft.x < 0.55f)
    }

    private fun moveAndAssertSingleCorner(quad: QuadCorners, cornerIndex: Int, target: Point2f): QuadCorners {
        val next = HomographySolver.moveCornerKeepingConvex(quad, cornerIndex, target, minMargin = 0.01f)
        assertTrue(HomographySolver.isStrictlyClockwiseConvex(next))
        val origPts = quad.asList()
        val nextPts = next.asList()
        for (i in 0 until 4) {
            if (i != cornerIndex) {
                assertEquals(origPts[i], nextPts[i])
            }
        }
        return next
    }
}
