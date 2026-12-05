package com.tabletalk.app.model

/**
 * Single tab inside the player's local campaign notebook (`Session Log`, `NPCs`, `Quests`, `Scratchpad`, or custom).
 */
data class NoteTabDoc(
    val id: String,
    val title: String,
    val bodyText: String = "",
    val sketchMode: Boolean = false,
    val sketchInk: SheetInkPage = SheetInkPage(""),
    val updatedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Full Notes workspace state with active tab, search query, and Sketch Mode tool state.
 */
data class NotesWorkspaceState(
    val notes: List<NoteTabDoc> = emptyList(),
    val activeNoteId: String? = null,
    val searchQuery: String = "",
    val sketchTool: SheetInkTool = SheetInkTool.PEN,
    val sketchPenColorArgb: Long = SheetInkPalette.PEN_SWATCHES[0].first,
    val sketchHighlighterColorArgb: Long = SheetInkPalette.HIGHLIGHTER_SWATCHES[0].first,
    val canUndoSketch: Boolean = false,
    val canRedoSketch: Boolean = false,
) {
    val activeNote: NoteTabDoc?
        get() = notes.firstOrNull { it.id == activeNoteId } ?: notes.firstOrNull()

    val filteredNotes: List<NoteTabDoc>
        get() {
            val q = searchQuery.trim()
            if (q.isBlank()) return notes
            return notes.filter { note ->
                note.title.contains(q, ignoreCase = true) ||
                    note.bodyText.contains(q, ignoreCase = true)
            }
        }
}

enum class SheetNotesPaneMode(val label: String) {
    SHEET("Character Sheet"),
    NOTES("Notes"),
}

enum class FloatingSnapEdge {
    LEFT,
    RIGHT,
}

/**
 * Saved zoom scale + normalized focal coordinate (`0..1`) preserved across Floating Mini-Sheet
 * drag, collapse/expand, and full-screen return.
 */
data class SavedZoomCrop(
    val scale: Float = 1f,
    val focusNormX: Float = 0.5f,
    val focusNormY: Float = 0.5f,
)

/**
 * Persistent state of the root-mounted Floating Quick-Reference Mini-Sheet overlay.
 */
data class FloatingMiniSheetState(
    val isPinned: Boolean = false,
    val isCollapsed: Boolean = false,
    val quickEditInk: Boolean = false,
    val characterId: String? = null,
    val pageId: String? = null,
    val pageTitle: String = "",
    val savedCrop: SavedZoomCrop = SavedZoomCrop(),
    val posNormX: Float = 0.96f,
    val posNormY: Float = 0.16f,
    val widthDp: Float = 280f,
    val heightDp: Float = 240f,
    val snappedEdge: FloatingSnapEdge = FloatingSnapEdge.RIGHT,
)
