package com.tabletalk.app.model

import com.tabletalk.app.network.VideoFrameSnapshot
import com.tabletalk.app.vision.AspectRatioPreset
import com.tabletalk.app.vision.DocumentEnhanceMode
import com.tabletalk.app.vision.Point2f
import com.tabletalk.app.vision.QuadCorners

object SheetQuadDefaults {
    val FULL_FRAME = QuadCorners(
        topLeft = Point2f(0f, 0f),
        topRight = Point2f(1f, 0f),
        bottomRight = Point2f(1f, 1f),
        bottomLeft = Point2f(0f, 1f),
    )

    val INSET_SHEET = QuadCorners(
        topLeft = Point2f(0.06f, 0.06f),
        topRight = Point2f(0.94f, 0.06f),
        bottomRight = Point2f(0.94f, 0.94f),
        bottomLeft = Point2f(0.06f, 0.94f),
    )
}

/**
 * Persisted single flattened page of a player's character sheet.
 * `inkFileName` is reserved forward-compatibly for Phase 4.2 character-sheet ink overlays.
 */
data class CharacterSheetPage(
    val id: String,
    val title: String,
    val pngFileName: String,
    val width: Int,
    val height: Int,
    val enhanceMode: DocumentEnhanceMode = DocumentEnhanceMode.CLEAN_PAPER,
    val aspectPreset: AspectRatioPreset = AspectRatioPreset.LETTER_PORTRAIT,
    val quarterTurns: Int = 0,
    val createdAtMs: Long = System.currentTimeMillis(),
    val inkFileName: String? = null,
)

/**
 * Multi-page character sheet dossier owned by one character.
 */
data class CharacterSheetDoc(
    val id: String,
    val characterName: String,
    val subtitle: String = "",
    val pages: List<CharacterSheetPage> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Full character sheet library persisted locally on the player's device.
 */
data class CharacterSheetLibrary(
    val characters: List<CharacterSheetDoc> = emptyList(),
    val activeCharacterId: String? = null,
    val activePageId: String? = null,
    val statusMessage: String? = null,
) {
    val activeCharacter: CharacterSheetDoc?
        get() = characters.firstOrNull { it.id == activeCharacterId } ?: characters.firstOrNull()

    val activePage: CharacterSheetPage?
        get() {
            val ch = activeCharacter ?: return null
            return ch.pages.firstOrNull { it.id == activePageId } ?: ch.pages.firstOrNull()
        }
}

/**
 * Queued source page produced by photo gallery, file picker, multi-page PDF import, or live camera.
 */
data class ScannerQueueItem(
    val label: String,
    val frame: VideoFrameSnapshot,
    val defaultCorners: QuadCorners = SheetQuadDefaults.INSET_SHEET,
    val defaultEnhanceMode: DocumentEnhanceMode = DocumentEnhanceMode.CLEAN_PAPER,
    val defaultAspectPreset: AspectRatioPreset = AspectRatioPreset.LETTER_PORTRAIT,
)

/**
 * Active interactive 4-corner keystone + cleanup editor state before flattening to PNG.
 */
data class SheetScannerDraft(
    val sourceLabel: String,
    val sourceFrame: VideoFrameSnapshot,
    val corners: QuadCorners = SheetQuadDefaults.INSET_SHEET,
    val aspectPreset: AspectRatioPreset = AspectRatioPreset.LETTER_PORTRAIT,
    val quarterTurns: Int = 0,
    val enhanceMode: DocumentEnhanceMode = DocumentEnhanceMode.CLEAN_PAPER,
    val previewFlattened: Boolean = false,
    val pendingQueue: List<ScannerQueueItem> = emptyList(),
    val totalBatchCount: Int = 1,
    val batchIndex: Int = 1,
)
