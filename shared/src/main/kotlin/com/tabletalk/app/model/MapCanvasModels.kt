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
) {
    PARCHMENT("parchment", "Parchment", 0xFFF4EAD5L, 0xFF786246L),
    DARK_SLATE("dark_slate", "Dark Slate", 0xFF18202CL, 0xFF94A3B8L),
    WHITEBOARD("whiteboard", "White", 0xFFFAFAFAL, 0xFF64748BL),
    ;

    companion object {
        fun fromWire(value: String?): CanvasTheme =
            entries.firstOrNull { it.wireValue == value } ?: PARCHMENT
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

data class MapCanvasState(
    val backgroundMode: MapBackgroundMode = MapBackgroundMode.WHITEBOARD_GRID,
    val gridSpec: GridSpec = GridSpec(),
    val strokes: List<VectorStroke> = emptyList(),
    val highlightedCell: GridCell? = null,
    val quickMapInitialized: Boolean = false,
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
