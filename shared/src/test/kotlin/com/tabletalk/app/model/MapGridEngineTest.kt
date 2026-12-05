package com.tabletalk.app.model

import com.tabletalk.app.network.TableJsonObj
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class MapGridEngineTest {

    @Test
    fun squareGridHitTestingAndCenterRoundTrip() {
        assertNull(MapGridEngine.hitTestCell(NormalizedPoint(-0.01f, 0.5f), GridSpec()))
        assertNull(MapGridEngine.hitTestCell(NormalizedPoint(1.0f, 0.5f), GridSpec()))
        assertNull(MapGridEngine.hitTestCell(NormalizedPoint(0.5f, 1.0f), GridSpec()))

        assertEquals("A1", GridCell(0, 0).label())
        assertEquals("C4", GridCell(2, 3).label())
        assertEquals("AN28", GridCell(39, 27).label())

        for ((cols, rows) in listOf(8 to 8, 20 to 14, 40 to 40)) {
            val spec = GridSpec(type = GridType.SQUARE, columns = cols, rows = rows)
            for (r in 0 until rows) {
                for (c in 0 until cols) {
                    val cell = GridCell(c, r)
                    val center = MapGridEngine.cellCenterNormalized(cell, spec)
                    val hit = MapGridEngine.hitTestCell(center, spec)
                    assertEquals("Square center miss for $cell in ${cols}x$rows", cell, hit)
                }
            }
        }
    }

    @Test
    fun hexPointyAndHexFlatHitTestingAndPerturbedInteriors() {
        val configs = listOf(
            GridSpec(type = GridType.HEX_POINTY, columns = 10, rows = 10),
            GridSpec(type = GridType.HEX_FLAT, columns = 10, rows = 10),
            GridSpec(type = GridType.HEX_POINTY, columns = 24, rows = 18),
            GridSpec(type = GridType.HEX_FLAT, columns = 24, rows = 18),
        )
        for (spec in configs) {
            for (r in 0 until spec.rows) {
                for (c in 0 until spec.columns) {
                    val cell = GridCell(c, r)
                    val center = MapGridEngine.cellCenterNormalized(cell, spec)
                    assertEquals("Hex center miss $cell (${spec.type})", cell, MapGridEngine.hitTestCell(center, spec))

                    val verts = MapGridEngine.hexVerticesNormalized(cell, spec)
                    assertEquals(6, verts.size)
                    // Nudge 30% toward vertex 0 and vertex 3 -> must stay strictly inside same hex cell!
                    val probeA = NormalizedPoint(
                        center.x + (verts[0].x - center.x) * 0.30f,
                        center.y + (verts[0].y - center.y) * 0.30f,
                    )
                    val probeB = NormalizedPoint(
                        center.x + (verts[3].x - center.x) * 0.30f,
                        center.y + (verts[3].y - center.y) * 0.30f,
                    )
                    assertEquals("Hex probeA miss $cell", cell, MapGridEngine.hitTestCell(probeA, spec))
                    assertEquals("Hex probeB miss $cell", cell, MapGridEngine.hitTestCell(probeB, spec))
                }
            }
        }
    }

    @Test
    fun strokeCoordinateRoundTripAcrossPhoneAlexaTab8AndDesktopViewports() {
        val viewports = listOf(
            390f to 844f,   // Phone
            1340f to 800f,  // Alexa Tab 8 (5:3 landscape)
            1180f to 760f,  // Desktop
        )
        val gridSpec = GridSpec(
            type = GridType.HEX_POINTY,
            columns = 24,
            rows = 16,
            opacity = 0.6f,
            canvasTheme = CanvasTheme.DARK_SLATE,
            showOverCamera = true,
        )
        val boardAspect = MapGridEngine.boardAspectRatio(gridSpec, MapBackgroundMode.WHITEBOARD_GRID)
        val stroke = VectorStroke(
            id = "s-1",
            authorPeerId = "gm-1",
            kind = StrokeKind.FREEHAND,
            colorArgb = 0xFF2DD4BFL,
            widthNorm = 0.005f,
            points = listOf(
                NormalizedPoint(0.125f, 0.1875f),
                NormalizedPoint(0.512f, 0.495f),
                NormalizedPoint(0.875f, 0.8125f),
            ),
            createdAtMs = 123456789L,
        )

        val transforms = listOf(
            MapViewportTransform.FIT,
            MapViewportTransform(scale = 2.5f, panX = -110f, panY = 75f),
            MapViewportTransform(scale = 5.0f, panX = 240f, panY = -160f),
        )

        for ((vw, vh) in viewports) {
            for (t in transforms) {
                for (pt in stroke.points) {
                    val (sx, sy) = MapGridEngine.boardToScreen(pt, vw, vh, boardAspect, t)
                    val back = MapGridEngine.screenToBoard(sx, sy, vw, vh, boardAspect, t)
                    val err = hypot((back.x - pt.x).toDouble(), (back.y - pt.y).toDouble())
                    assertTrue("Round-trip error $err too high on viewport ${vw}x$vh", err < 1e-4)
                }
            }
        }

        val gridJson = MapCanvasCodec.encodeGridSpec(gridSpec).toJsonString()
        val decodedGrid = MapCanvasCodec.decodeGridSpec(TableJsonObj.parseObject(gridJson))
        assertEquals(gridSpec, decodedGrid)

        val strokeJson = MapCanvasCodec.encodeStroke(stroke).toJsonString()
        val decodedStroke = MapCanvasCodec.decodeStroke(TableJsonObj.parseObject(strokeJson))
        assertNotNull(decodedStroke)
        assertEquals(stroke.id, decodedStroke!!.id)
        assertEquals(stroke.points.size, decodedStroke.points.size)
        assertTrue(abs(decodedStroke.points[1].x - stroke.points[1].x) < 1e-5f)
    }
}
