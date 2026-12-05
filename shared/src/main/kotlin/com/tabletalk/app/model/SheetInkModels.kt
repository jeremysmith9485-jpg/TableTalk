package com.tabletalk.app.model

enum class SheetInkTool(val wireValue: String, val label: String) {
    PAN_ZOOM("pan_zoom", "Pan"),
    PENCIL("pencil", "Pencil"),
    PEN("pen", "Pen"),
    HIGHLIGHTER("highlighter", "Highlight"),
    ERASER("eraser", "Eraser"),
    STAMP("stamp", "Stamp"),
    ;

    val isInkStrokeTool: Boolean
        get() = this == PENCIL || this == PEN || this == HIGHLIGHTER

    companion object {
        fun fromWire(raw: String?): SheetInkTool =
            entries.firstOrNull { it.wireValue == raw } ?: PENCIL
    }
}

data class SheetInkStroke(
    val id: String,
    val tool: SheetInkTool,
    val colorArgb: Long,
    val widthNorm: Float,
    val alpha: Float,
    val points: List<NormalizedPoint>,
    val createdAtMs: Long = System.currentTimeMillis(),
)

data class SheetTextStamp(
    val id: String,
    val text: String,
    val labelPrefix: String = "",
    val x: Float,
    val y: Float,
    val colorArgb: Long = 0xFF1D4ED8L,
    val fontSizeNorm: Float = 0.024f,
    val createdAtMs: Long = System.currentTimeMillis(),
) {
    fun displayText(): String {
        val cleanPrefix = labelPrefix.trim()
        val cleanText = text.trim()
        return when {
            cleanPrefix.isBlank() -> cleanText
            cleanText.isBlank() -> cleanPrefix
            else -> "$cleanPrefix: $cleanText"
        }
    }
}

/**
 * Non-destructive vector markup layer persisted alongside a flattened character sheet PNG
 * (`<pageId>.ink.json`). Printed background pixels are never altered.
 */
data class SheetInkPage(
    val pageId: String,
    val strokes: List<SheetInkStroke> = emptyList(),
    val stamps: List<SheetTextStamp> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis(),
)

data class SheetCanvasToolbarState(
    val activeTool: SheetInkTool = SheetInkTool.PENCIL,
    val penColorArgb: Long = SheetInkPalette.PEN_SWATCHES[0].first,
    val highlighterColorArgb: Long = SheetInkPalette.HIGHLIGHTER_SWATCHES[0].first,
    val stampPreset: String = "HP",
    val stampText: String = "42",
    val stylusOnlyDraw: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
)

object SheetInkPalette {
    const val PENCIL_COLOR: Long = 0xFF374151L
    const val PENCIL_ALPHA: Float = 0.80f
    const val PENCIL_WIDTH_NORM: Float = 0.0026f

    const val PEN_WIDTH_NORM: Float = 0.0036f
    val PEN_SWATCHES: List<Pair<Long, String>> = listOf(
        0xFF111827L to "Black",
        0xFF1D4ED8L to "Blue",
        0xFFDC2626L to "Red",
    )

    const val HIGHLIGHTER_ALPHA: Float = 0.34f
    const val HIGHLIGHTER_WIDTH_NORM: Float = 0.018f
    val HIGHLIGHTER_SWATCHES: List<Pair<Long, String>> = listOf(
        0xFFFACC15L to "Yellow",
        0xFF4ADE80L to "Green",
        0xFF22D3EEL to "Cyan",
        0xFFF472B6L to "Pink",
    )

    val STAMP_PRESETS: List<String> = listOf("HP", "AC", "XP", "Init", "DC", "")
}
