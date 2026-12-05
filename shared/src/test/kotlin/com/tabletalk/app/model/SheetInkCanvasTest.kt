package com.tabletalk.app.model

import com.tabletalk.app.data.CharacterSheetStore
import com.tabletalk.app.vision.AspectRatioPreset
import com.tabletalk.app.vision.DocumentEnhanceMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.math.abs

class SheetInkCanvasTest {

    @Test
    fun repeatedHpWriteAndPrecisionEraseAcrossRestartsLeavesPngBitIdenticalAndVectorsCrispAt4xZoom() {
        val tempDir = Files.createTempDirectory("tabletalk_sheet_ink_test_1").toFile()
        try {
            val store1 = CharacterSheetStore(tempDir)
            var lib = store1.createCharacter("Garrick Stonehelm", "Lv 5 Fighter")
            val charId = lib.activeCharacter!!.id

            // Create a dummy clean printed sheet page (US Letter portrait aspect 85x110).
            val pixels = IntArray(85 * 110) { idx ->
                val y = idx / 85
                val x = idx % 85
                if (x == 10 || y == 20) 0xFF1E293B.toInt() else 0xFFFAFAFA.toInt()
            }
            lib = store1.addFlattenedPage(
                characterId = charId,
                rendered = RenderedMapImage(85, 110, pixels),
                title = "Combat & HP",
                enhanceMode = DocumentEnhanceMode.CLEAN_PAPER,
                aspectPreset = AspectRatioPreset.LETTER_PORTRAIT,
            )
            val page = lib.activePage!!
            val pngFile = store1.pageFile(charId, page)
            assertTrue(pngFile.exists())
            val baselinePngBytes = pngFile.readBytes()
            val baselineSha256 = sha256(baselinePngBytes)

            val history = SheetInkHistory()

            // Round 1: Write HP "42" in Pencil + HP stamp + Highlighter streak on Spell/Ability slot.
            var ink = store1.loadInkPage(charId, page)
            assertTrue(ink.strokes.isEmpty() && ink.stamps.isEmpty())

            val hpStroke1 = SheetInkStroke(
                id = "hp_1",
                tool = SheetInkTool.PENCIL,
                colorArgb = SheetInkPalette.PENCIL_COLOR,
                widthNorm = SheetInkPalette.PENCIL_WIDTH_NORM,
                alpha = SheetInkPalette.PENCIL_ALPHA,
                points = listOf(NormalizedPoint(0.22f, 0.25f), NormalizedPoint(0.26f, 0.27f)),
            )
            val highlighterStroke = SheetInkStroke(
                id = "hl_keep",
                tool = SheetInkTool.HIGHLIGHTER,
                colorArgb = SheetInkPalette.HIGHLIGHTER_SWATCHES[0].first,
                widthNorm = SheetInkPalette.HIGHLIGHTER_WIDTH_NORM,
                alpha = SheetInkPalette.HIGHLIGHTER_ALPHA,
                points = listOf(NormalizedPoint(0.65f, 0.72f), NormalizedPoint(0.82f, 0.72f)),
            )
            val hpStamp1 = SheetTextStamp(
                id = "st_hp1",
                text = "42",
                labelPrefix = "HP",
                x = 0.25f,
                y = 0.26f,
                colorArgb = SheetInkPalette.PEN_SWATCHES[1].first,
            )

            history.pushUndo(ink)
            ink = ink.copy(strokes = listOf(hpStroke1, highlighterStroke), stamps = listOf(hpStamp1))
            store1.saveInkPage(charId, page, ink)

            // Restart 1
            val store2 = CharacterSheetStore(tempDir)
            val reloadedLib1 = store2.loadLibrary()
            val reloadedChar1 = reloadedLib1.activeCharacter!!
            val reloadedPage1 = reloadedLib1.activePage!!
            assertNotNull("Expected inkFileName recorded in library.json", reloadedPage1.inkFileName)
            var ink2 = store2.loadInkPage(reloadedChar1.id, reloadedPage1)
            assertEquals(2, ink2.strokes.size)
            assertEquals(1, ink2.stamps.size)
            assertEquals("HP: 42", ink2.stamps[0].displayText())

            // Precision erase ONLY HP area (0.245, 0.26) — highlighter at (0.73, 0.72) stays intact.
            ink2 = SheetInkEngine.eraseAt(
                page = ink2,
                pt = NormalizedPoint(0.245f, 0.26f),
                radiusNorm = 0.035f,
                pageAspect = 85f / 110f,
            )
            assertEquals(1, ink2.strokes.size)
            assertEquals("hl_keep", ink2.strokes[0].id)
            assertTrue("HP stamp should be erased", ink2.stamps.isEmpty())

            // Write new HP "37" in Red Pen + updated HP stamp, verify Undo/Redo & save.
            val hpStroke2 = SheetInkStroke(
                id = "hp_2",
                tool = SheetInkTool.PEN,
                colorArgb = SheetInkPalette.PEN_SWATCHES[2].first,
                widthNorm = SheetInkPalette.PEN_WIDTH_NORM,
                alpha = 1f,
                points = listOf(NormalizedPoint(0.23f, 0.255f), NormalizedPoint(0.27f, 0.265f)),
            )
            val hpStamp2 = SheetTextStamp(
                id = "st_hp2",
                text = "37",
                labelPrefix = "HP",
                x = 0.25f,
                y = 0.26f,
                colorArgb = SheetInkPalette.PEN_SWATCHES[2].first,
            )
            history.pushUndo(ink2)
            ink2 = ink2.copy(strokes = ink2.strokes + hpStroke2, stamps = listOf(hpStamp2))

            val undone = history.undo(ink2)!!
            assertEquals(1, undone.strokes.size)
            assertTrue(undone.stamps.isEmpty())
            val redone = history.redo(undone)!!
            assertEquals(2, redone.strokes.size)
            assertEquals("HP: 37", redone.stamps[0].displayText())

            store2.saveInkPage(reloadedChar1.id, reloadedPage1, redone)

            // Restart 2
            val store3 = CharacterSheetStore(tempDir)
            val reloadedLib2 = store3.loadLibrary()
            val finalInk = store3.loadInkPage(reloadedLib2.activeCharacter!!.id, reloadedLib2.activePage!!)
            assertEquals(2, finalInk.strokes.size)
            assertEquals(1, finalInk.stamps.size)
            assertEquals("HP: 37", finalInk.stamps[0].displayText())

            // Verify vectors remain crisp & exact at 4x zoom via MapGridEngine coordinate mapping.
            val zoom4x = MapViewportTransform(scale = 4.0f, panX = 120f, panY = -180f)
            for (pt in finalInk.strokes.flatMap { it.points }) {
                val (sx, sy) = MapGridEngine.boardToScreen(pt, 600f, 800f, 85f / 110f, zoom4x)
                val roundTrip = MapGridEngine.screenToBoard(sx, sy, 600f, 800f, 85f / 110f, zoom4x)
                assertTrue("4x zoom X round-trip drift", abs(pt.x - roundTrip.x) < 1e-4f)
                assertTrue("4x zoom Y round-trip drift", abs(pt.y - roundTrip.y) < 1e-4f)
            }

            // CRITICAL CHECK: Underlying PNG sheet pixels must remain 100% bit-for-bit untouched.
            val finalPngBytes = store3.pageFile(reloadedLib2.activeCharacter!!.id, reloadedLib2.activePage!!).readBytes()
            assertEquals(baselineSha256, sha256(finalPngBytes))
            assertArrayEquals(baselinePngBytes, finalPngBytes)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun precisionEraserSplitsStrokeIntoSurvivingSegmentsAndNoOpsOnMiss() {
        val longLine = SheetInkStroke(
            id = "line_1",
            tool = SheetInkTool.PEN,
            colorArgb = SheetInkPalette.PEN_SWATCHES[0].first,
            widthNorm = SheetInkPalette.PEN_WIDTH_NORM,
            alpha = 1f,
            points = listOf(
                NormalizedPoint(0.10f, 0.50f),
                NormalizedPoint(0.30f, 0.50f),
                NormalizedPoint(0.50f, 0.50f),
                NormalizedPoint(0.70f, 0.50f),
                NormalizedPoint(0.90f, 0.50f),
            ),
        )
        val initial = SheetInkPage(pageId = "p1", strokes = listOf(longLine))

        // Erasing far away must return exact same instance (no Undo pollution).
        val missed = SheetInkEngine.eraseAt(initial, NormalizedPoint(0.50f, 0.12f), radiusNorm = 0.03f)
        assertSame(initial, missed)

        // Erasing the middle vertex (0.50, 0.50) splits the stroke into left and right sub-strokes.
        val split = SheetInkEngine.eraseAt(initial, NormalizedPoint(0.50f, 0.50f), radiusNorm = 0.03f)
        assertEquals(2, split.strokes.size)
        assertEquals(listOf(NormalizedPoint(0.10f, 0.50f), NormalizedPoint(0.30f, 0.50f)), split.strokes[0].points)
        assertEquals(listOf(NormalizedPoint(0.70f, 0.50f), NormalizedPoint(0.90f, 0.50f)), split.strokes[1].points)
        assertFalse(split.strokes[0].id == split.strokes[1].id)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
