package com.tabletalk.app.model

import com.tabletalk.app.data.CharacterSheetStore
import com.tabletalk.app.data.NotesStore
import com.tabletalk.app.vision.AspectRatioPreset
import com.tabletalk.app.vision.DocumentEnhanceMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import kotlin.math.abs

class NotesAndFloatingMiniSheetTest {

    @Test
    fun pinZoomedHpEditDragCollapseExpandAcrossPhoneTab8AndDesktopPreservesZoomPositionAndInk() {
        // Verify responsive Split View vs 1-tap Sheet <-> Notes switcher thresholds
        assertFalse("Phone 390x844 must use 1-tap switcher", FloatingMiniSheetEngine.shouldUseSplitView(390f, 844f))
        assertTrue("Alexa Tab 8 landscape 1340x800 must use Split View", FloatingMiniSheetEngine.shouldUseSplitView(1340f, 800f))
        assertTrue("Desktop 1180x760 must use Split View", FloatingMiniSheetEngine.shouldUseSplitView(1180f, 760f))

        val tempDir = Files.createTempDirectory("tabletalk_minisheet_test").toFile()
        try {
            val store = CharacterSheetStore(tempDir)
            var lib = store.createCharacter("Aria Stormwind", "Lv 9 Wizard")
            val charId = lib.activeCharacter!!.id
            val pagePixels = IntArray(85 * 110) { 0xFFFFFFFF.toInt() }
            lib = store.addFlattenedPage(
                characterId = charId,
                rendered = RenderedMapImage(85, 110, pagePixels),
                title = "Page 1 · Stats",
                enhanceMode = DocumentEnhanceMode.CLEAN_PAPER,
                aspectPreset = AspectRatioPreset.LETTER_PORTRAIT,
            )
            val page = lib.activePage!!
            val baselinePngBytes = store.pageFile(charId, page).readBytes()

            val pageAspect = 85f / 110f
            val viewports = listOf(
                390f to 844f,   // Phone
                1340f to 800f,  // Alexa Tab 8
                1180f to 760f,  // Desktop
            )

            // Step 1: Zoom Page 1 onto the HP box (~0.26, 0.24) at 3.5x and pin Mini-Sheet.
            val hpFocus = SavedZoomCrop(scale = 3.5f, focusNormX = 0.26f, focusNormY = 0.24f)
            val hpTransformDesktop = FloatingMiniSheetEngine.transformForZoomCrop(hpFocus, 600f, 760f, pageAspect)
            val capturedCrop = FloatingMiniSheetEngine.captureZoomCrop(hpTransformDesktop, 600f, 760f, pageAspect)
            assertEquals(3.5f, capturedCrop.scale, 0.01f)
            assertTrue("Captured X near HP box", abs(capturedCrop.focusNormX - 0.26f) < 0.02f)
            assertTrue("Captured Y near HP box", abs(capturedCrop.focusNormY - 0.24f) < 0.02f)

            var mini = FloatingMiniSheetEngine.pinPage(
                existing = FloatingMiniSheetState(),
                characterId = charId,
                pageId = page.id,
                pageTitle = "${lib.activeCharacter!!.characterName} · ${page.title}",
                crop = capturedCrop,
            )
            assertTrue(mini.isPinned)
            assertFalse(mini.isCollapsed)

            // Step 2: Test drag, edge-snap, resize, quick-edit HP ink, collapse, and re-expand across all 3 viewports.
            for ((idx, vp) in viewports.withIndex()) {
                val (cw, ch) = vp
                mini = FloatingMiniSheetEngine.dragCard(
                    state = mini,
                    deltaX = if (idx % 2 == 0) -220f else 180f,
                    deltaY = 95f,
                    containerW = cw,
                    containerH = ch,
                    cardW = mini.widthDp,
                    cardH = mini.heightDp,
                )
                mini = FloatingMiniSheetEngine.snapToNearestEdge(mini, cw, mini.widthDp)
                mini = FloatingMiniSheetEngine.resizeCard(mini, deltaW = 30f, deltaH = 20f, containerW = cw, containerH = ch)

                val savedPosX = mini.posNormX
                val savedPosY = mini.posNormY
                val savedEdge = mini.snappedEdge
                val savedWidth = mini.widthDp
                val savedHeight = mini.heightDp

                // Collapse to pill and re-expand — crop, position, edge, and size must remain preserved.
                mini = FloatingMiniSheetEngine.setCollapsed(mini, true)
                assertTrue(mini.isCollapsed)
                assertEquals(capturedCrop, mini.savedCrop)
                assertEquals(savedPosX, mini.posNormX, 1e-4f)
                assertEquals(savedPosY, mini.posNormY, 1e-4f)
                assertEquals(savedEdge, mini.snappedEdge)

                mini = FloatingMiniSheetEngine.setCollapsed(mini, false)
                assertFalse(mini.isCollapsed)
                assertEquals(capturedCrop, mini.savedCrop)
                assertEquals(savedPosX, mini.posNormX, 1e-4f)
                assertEquals(savedPosY, mini.posNormY, 1e-4f)
                assertEquals(savedWidth, mini.widthDp, 1e-4f)
                assertEquals(savedHeight, mini.heightDp, 1e-4f)

                // Verify mini-sheet canvas transform centers the saved HP region cleanly.
                val miniT = FloatingMiniSheetEngine.transformForZoomCrop(mini.savedCrop, mini.widthDp, mini.heightDp, pageAspect)
                val miniCenter = MapGridEngine.screenToBoard(mini.widthDp * 0.5f, mini.heightDp * 0.5f, mini.widthDp, mini.heightDp, pageAspect, miniT)
                assertTrue(abs(miniCenter.x - capturedCrop.focusNormX) < 0.03f)
                assertTrue(abs(miniCenter.y - capturedCrop.focusNormY) < 0.03f)
            }

            // Step 3: Edit HP inside the mini-sheet and verify persistence across restart without modifying PNG.
            val currentInk = store.loadInkPage(charId, page)
            val hpStroke = SheetInkStroke(
                id = "mini_hp_edit",
                tool = SheetInkTool.PEN,
                colorArgb = SheetInkPalette.PEN_SWATCHES[2].first,
                widthNorm = SheetInkPalette.PEN_WIDTH_NORM,
                alpha = 1f,
                points = listOf(NormalizedPoint(0.24f, 0.23f), NormalizedPoint(0.28f, 0.25f)),
            )
            val hpStamp = SheetTextStamp(
                id = "mini_hp_stamp",
                text = "29",
                labelPrefix = "HP",
                x = 0.26f,
                y = 0.24f,
            )
            store.saveInkPage(charId, page, currentInk.copy(strokes = listOf(hpStroke), stamps = listOf(hpStamp)))

            val restarted = CharacterSheetStore(tempDir)
            val reloadedInk = restarted.loadInkPage(charId, page)
            assertEquals(1, reloadedInk.strokes.size)
            assertEquals("HP: 29", reloadedInk.stamps.single().displayText())
            assertArrayEquals(baselinePngBytes, restarted.pageFile(charId, page).readBytes())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun tabbedNotesWorkspaceSearchAutoSaveSketchModeAndRestartPersistence() {
        val tempDir = Files.createTempDirectory("tabletalk_notes_test").toFile()
        try {
            val store1 = NotesStore(tempDir)
            val initial = store1.loadWorkspace()
            assertEquals(listOf("Session Log", "NPCs", "Quests", "Scratchpad"), initial.notes.map { it.title })

            // Add custom note tab + auto-save body text + search filter
            var state = store1.createNote("Waterdeep Leads")
            val customId = state.activeNote!!.id
            state = store1.updateNoteBody(customId, "Met Durnan at the Yawning Portal about Xanathar.")
            val searchMatches = state.copy(searchQuery = "Yawning Portal").filteredNotes
            assertEquals(1, searchMatches.size)
            assertEquals("Waterdeep Leads", searchMatches[0].title)

            // Toggle Sketch Mode on Scratchpad and draw + precision-erase a sketch stroke
            val scratchId = state.notes.first { it.title == "Scratchpad" }.id
            store1.setSketchMode(scratchId, true)
            val sketchLine = SheetInkStroke(
                id = "sk_1",
                tool = SheetInkTool.PEN,
                colorArgb = SheetInkPalette.PEN_SWATCHES[1].first,
                widthNorm = SheetInkPalette.PEN_WIDTH_NORM,
                alpha = 1f,
                points = listOf(
                    NormalizedPoint(0.10f, 0.20f),
                    NormalizedPoint(0.25f, 0.20f),
                    NormalizedPoint(0.45f, 0.20f),
                    NormalizedPoint(0.65f, 0.20f),
                    NormalizedPoint(0.85f, 0.20f),
                ),
            )
            val erasedMid = SheetInkEngine.eraseAt(
                page = SheetInkPage(pageId = scratchId, strokes = listOf(sketchLine)),
                pt = NormalizedPoint(0.45f, 0.20f),
                radiusNorm = 0.03f,
                pageAspect = 1.2f,
            )
            assertEquals(2, erasedMid.strokes.size)
            store1.saveNoteSketch(scratchId, erasedMid)

            // Restart NotesStore and verify everything survives intact
            val reloaded = NotesStore(tempDir).loadWorkspace()
            assertEquals(5, reloaded.notes.size)
            assertEquals("Met Durnan at the Yawning Portal about Xanathar.", reloaded.notes.first { it.id == customId }.bodyText)
            val reloadedScratch = reloaded.notes.first { it.id == scratchId }
            assertTrue(reloadedScratch.sketchMode)
            assertEquals(2, reloadedScratch.sketchInk.strokes.size)
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
