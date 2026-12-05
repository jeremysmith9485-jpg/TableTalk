package com.tabletalk.app.model

import com.tabletalk.app.network.TableJsonArr
import com.tabletalk.app.network.TableJsonObj

enum class MapBackgroundMode(val wireValue: String, val label: String) {
    CAMERA_FEED("camera_feed", "Camera Feed"),
    WHITEBOARD_GRID("whiteboard_grid", "Quick Map"),
    ;

    companion object {
        fun fromWire(value: String?): MapBackgroundMode =
            entries.firstOrNull { it.wireValue == value } ?: WHITEBOARD_GRID
    }
}

enum class GridType(val wireValue: String, val label: String) {
    SQUARE("square", "Square"),
    HEX_POINTY("hex_pointy", "Hex Pointy"),
    HEX_FLAT("hex_flat", "Hex Flat"),
    ;

    companion object {
        fun fromWire(value: String?): GridType =
            entries.firstOrNull { it.wireValue == value } ?: SQUARE
    }
}

enum class CanvasTheme(
    val wireValue: String,
    val label: String,
    val backgroundArgb: Long,
    val defaultGridArgb: Long,
    val primaryInkArgb: Long,
) {
    PARCHMENT("parchment", "Parchment", 0xFFF4EAD5L, 0xFF786246L, 0xFF111827L),
    DARK_SLATE("dark_slate", "Dark Slate", 0xFF18202CL, 0xFF94A3B8L, 0xFFF8FAFCL),
    WHITEBOARD("whiteboard", "White", 0xFFFAFAFAL, 0xFF64748BL, 0xFF111827L),
    ;

    companion object {
        fun fromWire(value: String?): CanvasTheme =
            entries.firstOrNull { it.wireValue == value } ?: PARCHMENT
    }
}

enum class MapTool(val wireValue: String, val label: String) {
    POINTER("pointer", "Pointer"),
    FREEHAND("freehand", "Pen"),
    LINE("line", "Wall"),
    CIRCLE_AOE("circle_aoe", "Circle"),
    CONE_AOE("cone_aoe", "Cone"),
    ERASER("eraser", "Eraser"),
    ;

    val isDrawingTool: Boolean
        get() = this == FREEHAND || this == LINE || this == CIRCLE_AOE || this == CONE_AOE

    companion object {
        fun fromWire(value: String?): MapTool =
            entries.firstOrNull { it.wireValue == value } ?: POINTER
    }
}

data class MapInkSwatch(
    val label: String,
    val argb: Long,
)

object MapInkPalette {
    val WIDTH_PRESETS: List<Float> = listOf(0.0028f, 0.0048f, 0.0085f)

    fun swatchesFor(theme: CanvasTheme): List<MapInkSwatch> {
        val primaryLabel = if (theme == CanvasTheme.DARK_SLATE) "Chalk" else "Ink"
        return listOf(
            MapInkSwatch(primaryLabel, theme.primaryInkArgb),
            MapInkSwatch("Crimson", 0xFFEF4444L),
            MapInkSwatch("Cobalt", 0xFF2563EBL),
            MapInkSwatch("Emerald", 0xFF10B981L),
            MapInkSwatch("Amber", 0xFFF59E0BL),
            MapInkSwatch("Arcane", 0xFFA855F7L),
        )
    }
}

data class GridSpec(
    val type: GridType = GridType.SQUARE,
    val columns: Int = 20,
    val rows: Int = 14,
    val opacity: Float = 0.45f,
    val lineColorArgb: Long = CanvasTheme.PARCHMENT.defaultGridArgb,
    val showOverCamera: Boolean = false,
    val canvasTheme: CanvasTheme = CanvasTheme.PARCHMENT,
) {
    fun clamped(): GridSpec = copy(
        columns = columns.coerceIn(8, 40),
        rows = rows.coerceIn(8, 40),
        opacity = (if (opacity.isFinite()) opacity else 0.45f).coerceIn(0f, 1f),
    )
}

enum class StrokeKind(val wireValue: String) {
    FREEHAND("freehand"),
    LINE("line"),
    CIRCLE_AOE("circle_aoe"),
    CONE_AOE("cone_aoe"),
    ;

    companion object {
        fun fromWire(value: String?): StrokeKind =
            entries.firstOrNull { it.wireValue == value } ?: FREEHAND
    }
}

data class NormalizedPoint(
    val x: Float,
    val y: Float,
)

data class VectorStroke(
    val id: String,
    val authorPeerId: String,
    val kind: StrokeKind = StrokeKind.FREEHAND,
    val colorArgb: Long = 0xFFEF4444L,
    val widthNorm: Float = 0.004f,
    val points: List<NormalizedPoint> = emptyList(),
    val createdAtMs: Long = 0L,
)

data class GridCell(
    val col: Int,
    val row: Int,
) {
    fun label(): String {
        val c = col.coerceAtLeast(0)
        val colName = if (c < 26) {
            ('A' + c).toString()
        } else {
            val first = 'A' + (c / 26 - 1)
            val second = 'A' + (c % 26)
            "$first$second"
        }
        return "$colName${row + 1}"
    }
}

data class MapViewportTransform(
    val scale: Float = 1f,
    val panX: Float = 0f,
    val panY: Float = 0f,
) {
    companion object {
        val FIT = MapViewportTransform()
    }
}

data class BoardRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
)

object PeerColorPalette {
    private val COLORS = listOf(
        0xFFEF4444L,
        0xFF3B82F6L,
        0xFF10B981L,
        0xFFF59E0BL,
        0xFFA855F7L,
        0xFF06B6D4L,
        0xFFF43F5EL,
        0xFF84CC16L,
    )

    fun colorForPeer(peerId: String): Long {
        if (peerId.isEmpty()) return COLORS[0]
        val hash = peerId.fold(17) { acc, ch -> acc * 31 + ch.code }
        val idx = ((hash % COLORS.size) + COLORS.size) % COLORS.size
        return COLORS[idx]
    }
}

data class RemotePointer(
    val peerId: String,
    val displayName: String,
    val x: Float,
    val y: Float,
    val colorArgb: Long,
    val active: Boolean = true,
    val updatedAtMs: Long = 0L,
    val seq: Long = 0L,
)

data class MapPingRipple(
    val id: String,
    val peerId: String,
    val displayName: String,
    val x: Float,
    val y: Float,
    val colorArgb: Long,
    val createdAtMs: Long = 0L,
)

data class StrokeBounds(
    val minX: Float,
    val minY: Float,
    val maxX: Float,
    val maxY: Float,
)

sealed interface MapHistoryAction {
    data class AddStroke(val stroke: VectorStroke) : MapHistoryAction
    data class RemoveStrokes(val strokes: List<VectorStroke>) : MapHistoryAction
}

data class MapCanvasState(
    val backgroundMode: MapBackgroundMode = MapBackgroundMode.WHITEBOARD_GRID,
    val gridSpec: GridSpec = GridSpec(),
    val strokes: List<VectorStroke> = emptyList(),
    val highlightedCell: GridCell? = null,
    val quickMapInitialized: Boolean = false,
    val activeTool: MapTool = MapTool.POINTER,
    val selectedColorArgb: Long = 0xFFEF4444L,
    val strokeWidthNorm: Float = 0.0048f,
    val snapToGrid: Boolean = true,
    val undoStack: List<MapHistoryAction> = emptyList(),
    val redoStack: List<MapHistoryAction> = emptyList(),
    val remotePointers: Map<String, RemotePointer> = emptyMap(),
    val activePings: List<MapPingRipple> = emptyList(),
    val stateVersion: Long = 0L,
    val lastExportStatus: String? = null,
)

object MapCanvasCodec {

    fun encodeGridSpec(spec: GridSpec): TableJsonObj {
        val s = spec.clamped()
        return TableJsonObj()
            .put("type", s.type.wireValue)
            .put("columns", s.columns)
            .put("rows", s.rows)
            .put("opacity", s.opacity.toDouble())
            .put("lineColorArgb", s.lineColorArgb)
            .put("showOverCamera", s.showOverCamera)
            .put("canvasTheme", s.canvasTheme.wireValue)
    }

    fun decodeGridSpec(obj: TableJsonObj?): GridSpec {
        if (obj == null) return GridSpec()
        val theme = CanvasTheme.fromWire(obj.optString("canvasTheme", CanvasTheme.PARCHMENT.wireValue))
        return GridSpec(
            type = GridType.fromWire(obj.optString("type", GridType.SQUARE.wireValue)),
            columns = obj.optInt("columns", 20),
            rows = obj.optInt("rows", 14),
            opacity = obj.optDouble("opacity", 0.45).toFloat(),
            lineColorArgb = obj.optLong("lineColorArgb", theme.defaultGridArgb),
            showOverCamera = obj.optBoolean("showOverCamera", false),
            canvasTheme = theme,
        ).clamped()
    }

    fun encodeStroke(stroke: VectorStroke): TableJsonObj {
        val ptsArr = TableJsonArr()
        for (p in stroke.points) {
            ptsArr.add(
                TableJsonObj()
                    .put("x", p.x.toDouble())
                    .put("y", p.y.toDouble()),
            )
        }
        return TableJsonObj()
            .put("id", stroke.id)
            .put("authorPeerId", stroke.authorPeerId)
            .put("kind", stroke.kind.wireValue)
            .put("colorArgb", stroke.colorArgb)
            .put("widthNorm", stroke.widthNorm.toDouble())
            .put("points", ptsArr)
            .put("createdAtMs", stroke.createdAtMs)
    }

    fun decodeStroke(obj: TableJsonObj?): VectorStroke? {
        if (obj == null) return null
        val id = obj.optString("id", "")
        if (id.isBlank()) return null
        val ptsArr = obj.optArr("points") ?: return null
        val points = ArrayList<NormalizedPoint>(ptsArr.length())
        for (i in 0 until ptsArr.length()) {
            val pObj = ptsArr.getRaw(i) as? TableJsonObj ?: continue
            points.add(
                NormalizedPoint(
                    x = pObj.optDouble("x", 0.0).toFloat(),
                    y = pObj.optDouble("y", 0.0).toFloat(),
                ),
            )
        }
        return VectorStroke(
            id = id,
            authorPeerId = obj.optString("authorPeerId", ""),
            kind = StrokeKind.fromWire(obj.optString("kind", StrokeKind.FREEHAND.wireValue)),
            colorArgb = obj.optLong("colorArgb", 0xFFEF4444L),
            widthNorm = obj.optDouble("widthNorm", 0.004).toFloat().coerceIn(0.0005f, 0.05f),
            points = points,
            createdAtMs = obj.optLong("createdAtMs", 0L),
        )
    }
}
