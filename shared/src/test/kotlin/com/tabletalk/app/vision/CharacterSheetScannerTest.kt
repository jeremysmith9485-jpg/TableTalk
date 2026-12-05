package com.tabletalk.app.vision

import com.tabletalk.app.data.CharacterSheetStore
import com.tabletalk.app.network.VideoFrameSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt

class CharacterSheetScannerTest {

    @Test
    fun twoPageSkewedCharacterSheetFlattensCleansShadowReordersAndSurvivesRestart() {
        val tempDir = Files.createTempDirectory("tabletalk_sheet_test_1").toFile()
        try {
            val skewedQuad = QuadCorners(
                topLeft = Point2f(0.14f, 0.12f),
                topRight = Point2f(0.82f, 0.08f),
                bottomRight = Point2f(0.90f, 0.90f),
                bottomLeft = Point2f(0.08f, 0.86f),
            )

            // Page 1: skewed tabletop photo with uneven lamp shadow on left edge & dark stat boxes.
            val photo1 = synthesizeSkewedSheetPhoto(
                width = 640,
                height = 480,
                quadNorm = skewedQuad,
                shadowStrength = 0.52f,
            )
            val page1Rendered = ArgbDocumentWarper.warpAndEnhance(
                source = photo1,
                cornersNormalized = skewedQuad,
                targetMaxDim = 1100,
                aspectPreset = AspectRatioPreset.LETTER_PORTRAIT,
                quarterTurns = 0,
                enhanceMode = DocumentEnhanceMode.CLEAN_PAPER,
            )

            // Upright US Letter portrait dimensions.
            assertTrue("Expected portrait height > width, got ${page1Rendered.width}x${page1Rendered.height}", page1Rendered.height > page1Rendered.width)
            val ratio = page1Rendered.width.toFloat() / page1Rendered.height.toFloat()
            assertTrue("Expected Letter aspect ~0.773, got $ratio", abs(ratio - (8.5f / 11f)) < 0.03f)

            // Verify Clean Paper lifted the shadowed left paper margin to crisp bright white while keeping center dark ink dark.
            val leftPaperRgb = sampleMeanLuma(page1Rendered.argbPixels, page1Rendered.width, page1Rendered.height, 0.10f, 0.10f, 10)
            val rightPaperRgb = sampleMeanLuma(page1Rendered.argbPixels, page1Rendered.width, page1Rendered.height, 0.90f, 0.10f, 10)
            val centerInkLuma = sampleMinLuma(page1Rendered.argbPixels, page1Rendered.width, page1Rendered.height, 0.50f, 0.50f, 16)
            assertTrue("Expected shadow removal on left paper margin (>= 205), got $leftPaperRgb", leftPaperRgb >= 205.0)
            assertTrue("Expected bright right paper margin (>= 210), got $rightPaperRgb", rightPaperRgb >= 210.0)
            assertTrue("Expected crisp dark stat border ink (<= 95), got $centerInkLuma", centerInkLuma <= 95)

            // Page 2: skewed photo flattened with High-Contrast B&W.
            val photo2 = synthesizeSkewedSheetPhoto(
                width = 640,
                height = 480,
                quadNorm = skewedQuad,
                shadowStrength = 0.45f,
            )
            val page2Rendered = ArgbDocumentWarper.warpAndEnhance(
                source = photo2,
                cornersNormalized = skewedQuad,
                targetMaxDim = 1100,
                aspectPreset = AspectRatioPreset.LETTER_PORTRAIT,
                quarterTurns = 0,
                enhanceMode = DocumentEnhanceMode.HIGH_CONTRAST_BW,
            )

            val store1 = CharacterSheetStore(tempDir)
            var lib = store1.createCharacter("Lyra Nightbreeze", "Lv 7 Ranger")
            val charId = lib.activeCharacter!!.id

            lib = store1.addFlattenedPage(
                characterId = charId,
                rendered = page1Rendered,
                title = "Core Stats & Skills",
                enhanceMode = DocumentEnhanceMode.CLEAN_PAPER,
                aspectPreset = AspectRatioPreset.LETTER_PORTRAIT,
            )
            lib = store1.addFlattenedPage(
                characterId = charId,
                rendered = page2Rendered,
                title = "Spells & Inventory",
                enhanceMode = DocumentEnhanceMode.HIGH_CONTRAST_BW,
                aspectPreset = AspectRatioPreset.LETTER_PORTRAIT,
            )
            lib = store1.addFlattenedPage(
                characterId = charId,
                rendered = page1Rendered,
                title = "Scratch Throwaway",
                enhanceMode = DocumentEnhanceMode.ORIGINAL,
                aspectPreset = AspectRatioPreset.LETTER_PORTRAIT,
            )
            val scratchPage = lib.activeCharacter!!.pages[2]
            val scratchFile = store1.pageFile(charId, scratchPage)
            assertTrue(scratchFile.exists())

            // Delete temporary 3rd page and verify its PNG file is removed from disk.
            lib = store1.deletePage(charId, scratchPage.id)
            assertFalse("Deleted page PNG should be removed", scratchFile.exists())
            assertEquals(2, lib.activeCharacter!!.pages.size)

            // Reorder Page 2 before Page 1.
            lib = store1.reorderPage(charId, fromIndex = 1, toIndex = 0)
            assertEquals("Spells & Inventory", lib.activeCharacter!!.pages[0].title)
            assertEquals("Core Stats & Skills", lib.activeCharacter!!.pages[1].title)

            // Simulate full app restart by instantiating a brand-new CharacterSheetStore from tempDir.
            val storeAfterRestart = CharacterSheetStore(tempDir)
            val reloaded = storeAfterRestart.loadLibrary()
            assertEquals(1, reloaded.characters.size)
            val reloadedChar = reloaded.characters[0]
            assertEquals("Lyra Nightbreeze", reloadedChar.characterName)
            assertEquals("Lv 7 Ranger", reloadedChar.subtitle)
            assertEquals(2, reloadedChar.pages.size)
            assertEquals("Spells & Inventory", reloadedChar.pages[0].title)
            assertEquals(DocumentEnhanceMode.HIGH_CONTRAST_BW, reloadedChar.pages[0].enhanceMode)
            assertEquals("Core Stats & Skills", reloadedChar.pages[1].title)
            assertEquals(DocumentEnhanceMode.CLEAN_PAPER, reloadedChar.pages[1].enhanceMode)

            for (page in reloadedChar.pages) {
                val pngFile = storeAfterRestart.pageFile(reloadedChar.id, page)
                assertTrue("Persisted PNG missing: ${pngFile.absolutePath}", pngFile.exists())
                val bytes = pngFile.readBytes()
                assertTrue(bytes.size > 100)
                // Verify RFC-2083 PNG magic bytes: 89 50 4E 47 0D 0A 1A 0A
                assertEquals(0x89.toByte(), bytes[0])
                assertEquals(0x50.toByte(), bytes[1])
                assertEquals(0x4E.toByte(), bytes[2])
                assertEquals(0x47.toByte(), bytes[3])
                val decoded = ImageIO.read(pngFile)
                assertNotNull(decoded)
                assertEquals(page.width, decoded.width)
                assertEquals(page.height, decoded.height)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun multiCharacterIsolationRotationAndCleanDeletion() {
        val tempDir = Files.createTempDirectory("tabletalk_sheet_test_2").toFile()
        try {
            val landscapeQuad = QuadCorners(
                topLeft = Point2f(0.10f, 0.15f),
                topRight = Point2f(0.90f, 0.15f),
                bottomRight = Point2f(0.90f, 0.85f),
                bottomLeft = Point2f(0.10f, 0.85f),
            )
            val landscapePhoto = synthesizeSkewedSheetPhoto(
                width = 480,
                height = 360,
                quadNorm = landscapeQuad,
                shadowStrength = 0.25f,
            )
            val rotatedPortrait = ArgbDocumentWarper.warpAndEnhance(
                source = landscapePhoto,
                cornersNormalized = landscapeQuad,
                targetMaxDim = 800,
                aspectPreset = AspectRatioPreset.FREE,
                quarterTurns = 1,
                enhanceMode = DocumentEnhanceMode.CLEAN_PAPER,
            )
            assertTrue("90° rotation of landscape crop should swap dimensions", rotatedPortrait.height > rotatedPortrait.width)

            val store = CharacterSheetStore(tempDir)
            var lib = store.createCharacter("Character Alpha")
            val alphaId = lib.activeCharacter!!.id
            lib = store.addFlattenedPage(alphaId, rotatedPortrait, title = "Alpha Front")

            lib = store.createCharacter("Character Beta")
            val betaId = lib.activeCharacter!!.id
            lib = store.addFlattenedPage(betaId, rotatedPortrait, title = "Beta Front")

            val alphaDir = File(tempDir, alphaId)
            assertTrue(alphaDir.exists())
            lib = store.deleteCharacter(alphaId)
            assertFalse("Character directory should be removed on delete", alphaDir.exists())

            val restarted = CharacterSheetStore(tempDir).loadLibrary()
            assertEquals(1, restarted.characters.size)
            assertEquals("Character Beta", restarted.characters[0].characterName)
            assertEquals(1, restarted.characters[0].pages.size)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun synthesizeSkewedSheetPhoto(
        width: Int,
        height: Int,
        quadNorm: QuadCorners,
        shadowStrength: Float,
    ): VideoFrameSnapshot {
        val unitSquare = listOf(Point2f(0f, 0f), Point2f(1f, 0f), Point2f(1f, 1f), Point2f(0f, 1f))
        val hPhotoToSheet = HomographySolver.solve(quadNorm.asList(), unitSquare)!!
        val pixels = IntArray(width * height)

        for (y in 0 until height) {
            val ny = y.toFloat() / (height - 1).toFloat()
            for (x in 0 until width) {
                val nx = x.toFloat() / (width - 1).toFloat()
                val sheetPt = hPhotoToSheet.mapPoint(Point2f(nx, ny))
                val u = sheetPt.x
                val v = sheetPt.y

                pixels[y * width + x] = if (u in 0f..1f && v in 0f..1f) {
                    // Simulated uneven illumination shadow on left side -> full brightness on right side.
                    val illum = (1f - shadowStrength) + shadowStrength * u
                    val isCenterLine = abs(v - 0.5f) < 0.03f && u in 0.2f..0.8f
                    val isBoxEdge = (abs(u - 0.5f) < 0.025f && v in 0.25f..0.75f)
                    val baseVal = if (isCenterLine || isBoxEdge) 28f else 235f
                    val rgb = (baseVal * illum).roundToInt().coerceIn(0, 255)
                    (0xFF shl 24) or (rgb shl 16) or (rgb shl 8) or rgb
                } else {
                    // Dark wooden tabletop outside the sheet.
                    0xFF2B2118.toInt()
                }
            }
        }
        return VideoFrameSnapshot(
            peerId = "synth_sheet",
            width = width,
            height = height,
            argbPixels = pixels,
            timestampMs = 0L,
        )
    }

    private fun sampleMeanLuma(pixels: IntArray, w: Int, h: Int, u: Float, v: Float, boxRadius: Int): Double {
        val cx = (u * (w - 1)).roundToInt()
        val cy = (v * (h - 1)).roundToInt()
        var sum = 0L
        var count = 0
        for (y in (cy - boxRadius).coerceAtLeast(0)..(cy + boxRadius).coerceAtMost(h - 1)) {
            for (x in (cx - boxRadius).coerceAtLeast(0)..(cx + boxRadius).coerceAtMost(w - 1)) {
                val px = pixels[y * w + x]
                val luma = (77 * ((px ushr 16) and 0xFF) + 150 * ((px ushr 8) and 0xFF) + 29 * (px and 0xFF)) shr 8
                sum += luma
                count++
            }
        }
        return if (count == 0) 0.0 else sum.toDouble() / count.toDouble()
    }

    private fun sampleMinLuma(pixels: IntArray, w: Int, h: Int, u: Float, v: Float, boxRadius: Int): Int {
        val cx = (u * (w - 1)).roundToInt()
        val cy = (v * (h - 1)).roundToInt()
        var best = 255
        for (y in (cy - boxRadius).coerceAtLeast(0)..(cy + boxRadius).coerceAtMost(h - 1)) {
            for (x in (cx - boxRadius).coerceAtLeast(0)..(cx + boxRadius).coerceAtMost(w - 1)) {
                val px = pixels[y * w + x]
                val luma = (77 * ((px ushr 16) and 0xFF) + 150 * ((px ushr 8) and 0xFF) + 29 * (px and 0xFF)) shr 8
                if (luma < best) best = luma
            }
        }
        return best
    }
}
