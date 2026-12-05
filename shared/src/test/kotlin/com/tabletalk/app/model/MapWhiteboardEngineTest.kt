package com.tabletalk.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class MapWhiteboardEngineTest {

    @Test
    fun toolsProduceExpectedGeometrySnappingAndAoeReadouts() {
        val spec = GridSpec(type = GridType.SQUARE, columns = 20, rows = 14)

        // Freehand point decimation rejects micro-jitter duplicates
        var freehand = emptyList<NormalizedPoint>()
        freehand = MapWhiteboardEngine.appendFreehandPoint(freehand, NormalizedPoint(0.25f, 0.25f))
        freehand = MapWhiteboardEngine.appendFreehandPoint(freehand, NormalizedPoint(0.2505f, 0.2505f))
        freehand = MapWhiteboardEngine.appendFreehandPoint(freehand, NormalizedPoint(0.40f, 0.25f))
        assertEquals(2, freehand.size)

        // Straight wall line snaps cleanly to square grid corners when enabled
        val snappedWall = MapWhiteboardEngine.buildWallLinePoints(
            start = NormalizedPoint(0.11f, 0.13f),
            end = NormalizedPoint(0.39f, 0.51f),
            spec = spec,
            snapToGrid = true,
        )
        assertEquals(0.10f, snappedWall[0].x, 0.001f)
        assertEquals(2f / 14f, snappedWall[0].y, 0.001f)
        assertEquals(0.40f, snappedWall[1].x, 0.001f)
        assertEquals(7f / 14f, snappedWall[1].y, 0.001f)

        // Circle AoE radius = 3.0 squares (15 ft)
        val radiusCells = MapWhiteboardEngine.circleRadiusCells(
            center = NormalizedPoint(0.25f, 0.50f),
            edge = NormalizedPoint(0.40f, 0.50f),
            spec = spec,
        )
        assertEquals(3.0f, radiusCells, 0.01f)
        assertEquals("3 sq (15 ft)", MapWhiteboardEngine.formatDistanceReadout(radiusCells, spec))

        // Hex AoE distance measurement
        val hexSpec = GridSpec(type = GridType.HEX_POINTY, columns = 12, rows = 10)
        val c0 = MapGridEngine.cellCenterNormalized(GridCell(4, 4), hexSpec)
        val c1 = MapGridEngine.cellCenterNormalized(GridCell(6, 4), hexSpec)
        val hexCells = MapWhiteboardEngine.circleRadiusCells(c0, c1, hexSpec)
        assertEquals(2.0f, hexCells, 0.08f)
        assertEquals("2 hex (10 ft)", MapWhiteboardEngine.formatDistanceReadout(hexCells, hexSpec))

        // Cone template produces 3 symmetric vertices around aim vector (~53.1° full aperture)
        val ar = MapGridEngine.boardAspectRatio(spec, MapBackgroundMode.WHITEBOARD_GRID)
        val cone = MapWhiteboardEngine.buildConeVertices(
            apex = NormalizedPoint(0.50f, 0.50f),
            aim = NormalizedPoint(0.65f, 0.50f),
            boardAspect = ar,
        )
        assertEquals(3, cone.size)
        assertEquals(0.50f, cone[0].x, 0.0001f)
        assertEquals(0.50f, cone[0].y, 0.0001f)
        // Upper and lower corners mirror symmetrically across horizontal centerline y=0.50
        assertEquals(cone[1].x, cone[2].x, 0.001f)
        assertEquals(0.50f - cone[1].y, cone[2].y - 0.50f, 0.002f)
        val baseWidthAspect = abs(cone[2].y - cone[1].y)
        val lengthAspect = hypot(((0.65f - 0.50f) * ar).toDouble(), 0.0).toFloat()
        assertEquals(lengthAspect, baseWidthAspect, 0.004f)
    }

    @Test
    fun permissionLockAndAuthorScopedEraseUndoRedoWorkCleanly() {
        val initial = MapCanvasState(
            gridSpec = GridSpec(type = GridType.SQUARE, columns = 20, rows = 14),
            quickMapInitialized = true,
        )

        val gmStroke = VectorStroke(
            id = "s-gm",
            authorPeerId = "gm-1",
            kind = StrokeKind.LINE,
            colorArgb = 0xFFEF4444L,
            points = listOf(NormalizedPoint(0.2f, 0.2f), NormalizedPoint(0.5f, 0.2f)),
        )
        val p1Stroke = VectorStroke(
            id = "s-p1",
            authorPeerId = "p1",
            kind = StrokeKind.FREEHAND,
            colorArgb = 0xFF2563EBL,
            points = listOf(NormalizedPoint(0.3f, 0.6f), NormalizedPoint(0.4f, 0.7f)),
        )

        // Locked player cannot draw
        assertFalse(MapWhiteboardEngine.canDraw(inRoom = true, localRole = PeerRole.PLAYER, allowPlayersToDraw = false))
        assertEquals(MapTool.POINTER, MapWhiteboardEngine.effectiveTool(MapTool.FREEHAND, canDraw = false))
        val rejected = MapWhiteboardEngine.commitStroke(initial, p1Stroke, inRoom = true, localRole = PeerRole.PLAYER, allowPlayersToDraw = false)
        assertEquals(0, rejected.strokes.size)

        // Map Cam can never draw
        assertFalse(MapWhiteboardEngine.canDraw(inRoom = true, localRole = PeerRole.MAP_CAM, allowPlayersToDraw = true))

        // GM commits stroke, unlocked player commits stroke
        var state = MapWhiteboardEngine.commitStroke(initial, gmStroke, inRoom = true, localRole = PeerRole.GM, allowPlayersToDraw = false)
        state = MapWhiteboardEngine.commitStroke(state, p1Stroke, inRoom = true, localRole = PeerRole.PLAYER, allowPlayersToDraw = true)
        assertEquals(2, state.strokes.size)

        // Player cannot erase GM's stroke, CAN erase their own stroke via hit-test
        val hitGm = MapWhiteboardEngine.hitTestStroke(
            pt = NormalizedPoint(0.35f, 0.20f),
            strokes = state.strokes,
            boardAspect = 20f / 14f,
            filter = { s ->
                MapWhiteboardEngine.canEraseStroke(s, inRoom = true, localPeerId = "p1", localRole = PeerRole.PLAYER, allowPlayersToDraw = true)
            },
        )
        assertNull(hitGm)

        val hitP1 = MapWhiteboardEngine.hitTestStroke(
            pt = NormalizedPoint(0.35f, 0.65f),
            strokes = state.strokes,
            boardAspect = 20f / 14f,
            filter = { s ->
                MapWhiteboardEngine.canEraseStroke(s, inRoom = true, localPeerId = "p1", localRole = PeerRole.PLAYER, allowPlayersToDraw = true)
            },
        )
        assertNotNull(hitP1)
        assertEquals("s-p1", hitP1!!.id)

        // Player clear removes only own strokes, preserving GM wall, and undo restores it cleanly
        val clearedByPlayer = MapWhiteboardEngine.clearInk(
            state = state,
            inRoom = true,
            localPeerId = "p1",
            localRole = PeerRole.PLAYER,
            allowPlayersToDraw = true,
        )
        assertEquals(listOf("s-gm"), clearedByPlayer.strokes.map { it.id })

        val undone = MapWhiteboardEngine.undo(clearedByPlayer, inRoom = true, localPeerId = "p1", localRole = PeerRole.PLAYER, allowPlayersToDraw = true)
        assertEquals(2, undone.strokes.size)
        val redone = MapWhiteboardEngine.redo(undone, inRoom = true, localPeerId = "p1", localRole = PeerRole.PLAYER, allowPlayersToDraw = true)
        assertEquals(listOf("s-gm"), redone.strokes.map { it.id })
    }

    @Test
    fun cached250VectorStrokesMaintain60FpsCompositingAndExportValidPngOnAlexaTab8Viewport() {
        val spec = GridSpec(type = GridType.SQUARE, columns = 28, rows = 18, canvasTheme = CanvasTheme.PARCHMENT)
        val aspect = MapGridEngine.boardAspectRatio(spec, MapBackgroundMode.WHITEBOARD_GRID)
        val strokes = (0 until 250).map { i ->
            val col = i % 20
            val row = i / 20
            val x0 = 0.04f + col * 0.045f
            val y0 = 0.05f + row * 0.065f
            when (i % 4) {
                0 -> VectorStroke(
                    id = "st-$i",
                    authorPeerId = "gm",
                    kind = StrokeKind.FREEHAND,
                    colorArgb = 0xFFEF4444L,
                    widthNorm = 0.0045f,
                    points = listOf(
                        NormalizedPoint(x0, y0),
                        NormalizedPoint(x0 + 0.015f, y0 + 0.02f),
                        NormalizedPoint(x0 + 0.03f, y0 + 0.01f),
                    ),
                )
                1 -> VectorStroke(
                    id = "st-$i",
                    authorPeerId = "gm",
                    kind = StrokeKind.LINE,
                    colorArgb = 0xFF111827L,
                    widthNorm = 0.0045f,
                    points = listOf(
                        NormalizedPoint(x0, y0),
                        NormalizedPoint(x0 + 0.035f, y0 + 0.03f),
                    ),
                )
                2 -> VectorStroke(
                    id = "st-$i",
                    authorPeerId = "gm",
                    kind = StrokeKind.CIRCLE_AOE,
                    colorArgb = 0xFF2563EBL,
                    widthNorm = 0.0045f,
                    points = listOf(
                        NormalizedPoint(x0 + 0.018f, y0 + 0.02f),
                        NormalizedPoint(x0 + 0.035f, y0 + 0.02f),
                    ),
                )
                else -> VectorStroke(
                    id = "st-$i",
                    authorPeerId = "gm",
                    kind = StrokeKind.CONE_AOE,
                    colorArgb = 0xFFF59E0BL,
                    widthNorm = 0.0045f,
                    points = MapWhiteboardEngine.buildConeVertices(
                        apex = NormalizedPoint(x0, y0),
                        aim = NormalizedPoint(x0 + 0.035f, y0 + 0.025f),
                        boardAspect = aspect,
                    ),
                )
            }
        }

        val canvasState = MapCanvasState(
            backgroundMode = MapBackgroundMode.WHITEBOARD_GRID,
            gridSpec = spec,
            strokes = strokes,
            quickMapInitialized = true,
        )

        // Alexa Tab 8 1340x800 viewport: prime cache once with 250 strokes, then benchmark 30 cached composite frames
        val w = 1340
        val h = 800
        val cache = IncrementalStrokeRasterCache(w, h)
        cache.syncStrokes(strokes)
        val base = IntArray(w * h) { (spec.canvasTheme.backgroundArgb or 0xFF000000L).toInt() }
        val out = IntArray(w * h)
        val draft = VectorStroke(
            id = "draft-live",
            authorPeerId = "gm",
            kind = StrokeKind.FREEHAND,
            colorArgb = 0xFFA855F7L,
            points = listOf(NormalizedPoint(0.45f, 0.45f), NormalizedPoint(0.48f, 0.47f)),
        )

        // Warmup JIT
        cache.compositeOver(base, draft, out)

        val t0 = System.nanoTime()
        repeat(30) { frameIdx ->
            if (frameIdx == 15) {
                // Simulate appending 1 stroke O(1) incrementally without full rebuild
                cache.syncStrokes(strokes + draft.copy(id = "appended-251"))
            }
            cache.compositeOver(base, draft, out)
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        val avgFrameMs = elapsedMs / 30.0
        assertTrue(
            "Expected < 15.0 ms/frame (60 fps budget = 16.67 ms), observed $avgFrameMs ms/frame",
            avgFrameMs < 15.0,
        )

        // Bounding-box eraser sweep over 250 strokes stays sub-millisecond
        val hitT0 = System.nanoTime()
        var found: VectorStroke? = null
        repeat(20) {
            found = MapWhiteboardEngine.hitTestStroke(NormalizedPoint(0.05f, 0.06f), strokes, aspect)
        }
        val hitAvgMs = (System.nanoTime() - hitT0) / 20_000_000.0
        assertNotNull(found)
        assertTrue("Expected < 2.0 ms hitTest over 250 strokes, observed $hitAvgMs ms", hitAvgMs < 2.0)

        // Export valid PNG snapshot
        val png = MapSnapshotRenderer.renderAndEncodePng(canvasState, maxDimension = 640)
        assertTrue(png.size > 512)
        // PNG magic signature 89 50 4E 47 0D 0A 1A 0A
        assertEquals(0x89.toByte(), png[0])
        assertEquals(0x50.toByte(), png[1])
        assertEquals(0x4E.toByte(), png[2])
        assertEquals(0x47.toByte(), png[3])
    }
}
