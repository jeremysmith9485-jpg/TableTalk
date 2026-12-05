package com.tabletalk.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tabletalk.app.model.BoardRect
import com.tabletalk.app.model.GridCell
import com.tabletalk.app.model.GridSpec
import com.tabletalk.app.model.GridType
import com.tabletalk.app.model.MapBackgroundMode
import com.tabletalk.app.model.MapCanvasState
import com.tabletalk.app.model.MapGridEngine
import com.tabletalk.app.model.MapViewportTransform
import com.tabletalk.app.model.NormalizedPoint
import com.tabletalk.app.model.StrokeKind
import com.tabletalk.app.ui.theme.LocalTableTonePalette
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Unified Battlemap Canvas displaying either the live keystoned top-down `CAMERA_FEED` or a
 * crisp configurable `WHITEBOARD_GRID` (`Square` / `Hex Pointy` / `Hex Flat`) with pinch-to-zoom,
 * 2-finger/middle-mouse pan, scroll-wheel zoom, tap cell hit-testing, and fit-to-screen reset.
 */
@Composable
fun UnifiedMapCanvas(
    canvasState: MapCanvasState,
    cameraBitmap: ImageBitmap?,
    calibratingKeystone: Boolean,
    showKeystoneButton: Boolean,
    onSelectBackgroundMode: (MapBackgroundMode) -> Unit,
    onOpenGridSetup: () -> Unit,
    onToggleKeystone: () -> Unit,
    onSelectCell: (GridCell?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    var viewportTransform by remember { mutableStateOf(MapViewportTransform.FIT) }
    var viewportSize by remember { mutableStateOf(IntSize(640, 380)) }

    val cameraAspect = if (cameraBitmap != null && cameraBitmap.height > 0) {
        cameraBitmap.width.toFloat() / cameraBitmap.height.toFloat()
    } else {
        16f / 9f
    }
    val boardAspect = remember(canvasState.gridSpec, canvasState.backgroundMode, cameraAspect) {
        MapGridEngine.boardAspectRatio(canvasState.gridSpec, canvasState.backgroundMode, cameraAspect)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.surfaceMuted,
        border = BorderStroke(1.dp, palette.cardBorder),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    SegmentedSelector(
                        options = MapBackgroundMode.entries,
                        selected = canvasState.backgroundMode,
                        labelProvider = { it.label },
                        onSelect = {
                            viewportTransform = MapViewportTransform.FIT
                            onSelectBackgroundMode(it)
                        },
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = palette.cardBg,
                    border = BorderStroke(1.dp, palette.cardBorder),
                ) {
                    val cellText = canvasState.highlightedCell?.let { " · ${it.label()}" } ?: ""
                    Text(
                        text = "${(viewportTransform.scale * 100f).roundToInt()}%$cellText",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = onOpenGridSetup,
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "${canvasState.gridSpec.type.label} ${canvasState.gridSpec.columns}×${canvasState.gridSpec.rows}",
                        fontSize = 11.sp,
                    )
                }

                if (showKeystoneButton) {
                    OutlinedButton(
                        onClick = onToggleKeystone,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Rounded.Crop, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (calibratingKeystone) "Hide Crop" else "Keystone", fontSize = 11.sp)
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 240.dp, max = 420.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clipToBounds()
                    .background(Color(0xFF0B1220))
                    .onSizeChanged { viewportSize = it }
                    .pointerInput(boardAspect, viewportSize) {
                        awaitPointerEventScope {
                            var prevMiddlePos: Offset? = null
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val vw = viewportSize.width.toFloat().coerceAtLeast(1f)
                                val vh = viewportSize.height.toFloat().coerceAtLeast(1f)
                                val firstChange = event.changes.firstOrNull()
                                if (event.type == PointerEventType.Scroll && firstChange != null) {
                                    val scrollY = firstChange.scrollDelta.y
                                    if (scrollY != 0f) {
                                        val zoomFactor = if (scrollY < 0f) 1.12f else 0.89f
                                        viewportTransform = MapGridEngine.applyZoomAtPivot(
                                            current = viewportTransform,
                                            zoomFactor = zoomFactor,
                                            pivotX = firstChange.position.x,
                                            pivotY = firstChange.position.y,
                                            panDeltaX = 0f,
                                            panDeltaY = 0f,
                                            viewportW = vw,
                                            viewportH = vh,
                                            boardAspect = boardAspect,
                                        )
                                        firstChange.consume()
                                    }
                                } else if (event.buttons.isTertiaryPressed && firstChange != null) {
                                    val pos = firstChange.position
                                    val prev = prevMiddlePos
                                    if (prev != null) {
                                        val dx = pos.x - prev.x
                                        val dy = pos.y - prev.y
                                        if (dx != 0f || dy != 0f) {
                                            viewportTransform = MapGridEngine.clampTransform(
                                                transform = viewportTransform.copy(
                                                    panX = viewportTransform.panX + dx,
                                                    panY = viewportTransform.panY + dy,
                                                ),
                                                viewportW = vw,
                                                viewportH = vh,
                                                boardAspect = boardAspect,
                                            )
                                            firstChange.consume()
                                        }
                                    }
                                    prevMiddlePos = pos
                                } else {
                                    prevMiddlePos = null
                                }
                            }
                        }
                    }
                    .pointerInput(boardAspect, viewportSize) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            val vw = viewportSize.width.toFloat().coerceAtLeast(1f)
                            val vh = viewportSize.height.toFloat().coerceAtLeast(1f)
                            viewportTransform = MapGridEngine.applyZoomAtPivot(
                                current = viewportTransform,
                                zoomFactor = zoom,
                                pivotX = centroid.x,
                                pivotY = centroid.y,
                                panDeltaX = pan.x,
                                panDeltaY = pan.y,
                                viewportW = vw,
                                viewportH = vh,
                                boardAspect = boardAspect,
                            )
                        }
                    }
                    .pointerInput(boardAspect, viewportSize, canvasState.gridSpec) {
                        detectTapGestures { tapOffset ->
                            val vw = viewportSize.width.toFloat().coerceAtLeast(1f)
                            val vh = viewportSize.height.toFloat().coerceAtLeast(1f)
                            val norm = MapGridEngine.screenToBoard(
                                sx = tapOffset.x,
                                sy = tapOffset.y,
                                viewportW = vw,
                                viewportH = vh,
                                boardAspect = boardAspect,
                                transform = viewportTransform,
                            )
                            onSelectCell(MapGridEngine.hitTestCell(norm, canvasState.gridSpec))
                        }
                    },
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val rect = MapGridEngine.transformedBoardRect(
                        viewportW = size.width,
                        viewportH = size.height,
                        boardAspect = boardAspect,
                        transform = viewportTransform,
                    )

                    if (canvasState.backgroundMode == MapBackgroundMode.CAMERA_FEED) {
                        if (cameraBitmap != null) {
                            drawImage(
                                image = cameraBitmap,
                                srcOffset = IntOffset.Zero,
                                srcSize = IntSize(cameraBitmap.width, cameraBitmap.height),
                                dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
                                dstSize = IntSize(rect.width.roundToInt().coerceAtLeast(1), rect.height.roundToInt().coerceAtLeast(1)),
                            )
                        } else {
                            drawRect(
                                color = Color(0xFF111827),
                                topLeft = Offset(rect.left, rect.top),
                                size = Size(rect.width, rect.height),
                            )
                        }
                        if (canvasState.gridSpec.showOverCamera) {
                            drawGridAndHighlight(rect, canvasState.gridSpec, canvasState.highlightedCell)
                        }
                    } else {
                        drawRect(
                            color = Color(canvasState.gridSpec.canvasTheme.backgroundArgb),
                            topLeft = Offset(rect.left, rect.top),
                            size = Size(rect.width, rect.height),
                        )
                        drawGridAndHighlight(rect, canvasState.gridSpec, canvasState.highlightedCell)
                    }

                    // Render normalized 0..1 vector strokes cleanly in board coordinates
                    for (stroke in canvasState.strokes) {
                        if (stroke.points.isEmpty()) continue
                        val strokeColor = Color(stroke.colorArgb)
                        val strokePx = (stroke.widthNorm * minOf(rect.width, rect.height)).coerceAtLeast(1.5f)
                        when (stroke.kind) {
                            StrokeKind.FREEHAND -> {
                                if (stroke.points.size == 1) {
                                    val p = stroke.points[0]
                                    drawCircle(
                                        color = strokeColor,
                                        radius = strokePx * 0.5f,
                                        center = Offset(rect.left + p.x * rect.width, rect.top + p.y * rect.height),
                                    )
                                } else {
                                    val path = Path().apply {
                                        val p0 = stroke.points[0]
                                        moveTo(rect.left + p0.x * rect.width, rect.top + p0.y * rect.height)
                                        for (i in 1 until stroke.points.size) {
                                            val pi = stroke.points[i]
                                            lineTo(rect.left + pi.x * rect.width, rect.top + pi.y * rect.height)
                                        }
                                    }
                                    drawPath(
                                        path = path,
                                        color = strokeColor,
                                        style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round),
                                    )
                                }
                            }
                            StrokeKind.LINE -> {
                                val a = stroke.points.first()
                                val b = stroke.points.last()
                                drawLine(
                                    color = strokeColor,
                                    start = Offset(rect.left + a.x * rect.width, rect.top + a.y * rect.height),
                                    end = Offset(rect.left + b.x * rect.width, rect.top + b.y * rect.height),
                                    strokeWidth = strokePx,
                                    cap = StrokeCap.Round,
                                )
                            }
                            StrokeKind.CIRCLE_AOE -> {
                                val center = stroke.points.first()
                                val edge = stroke.points.last()
                                val cPx = Offset(rect.left + center.x * rect.width, rect.top + center.y * rect.height)
                                val ePx = Offset(rect.left + edge.x * rect.width, rect.top + edge.y * rect.height)
                                val radius = hypot((ePx.x - cPx.x).toDouble(), (ePx.y - cPx.y).toDouble()).toFloat()
                                drawCircle(color = strokeColor.copy(alpha = 0.2f), radius = radius, center = cPx)
                                drawCircle(color = strokeColor, radius = radius, center = cPx, style = Stroke(width = strokePx))
                            }
                            StrokeKind.CONE_AOE -> {
                                if (stroke.points.size >= 3) {
                                    val path = Path().apply {
                                        val p0 = stroke.points[0]
                                        moveTo(rect.left + p0.x * rect.width, rect.top + p0.y * rect.height)
                                        for (i in 1 until stroke.points.size) {
                                            val pi = stroke.points[i]
                                            lineTo(rect.left + pi.x * rect.width, rect.top + pi.y * rect.height)
                                        }
                                        close()
                                    }
                                    drawPath(path, color = strokeColor.copy(alpha = 0.22f))
                                    drawPath(path, color = strokeColor, style = Stroke(width = strokePx, join = StrokeJoin.Round))
                                }
                            }
                        }
                    }
                }

                if (canvasState.backgroundMode == MapBackgroundMode.CAMERA_FEED && cameraBitmap == null) {
                    Text(
                        text = "Waiting for overhead map feed — or switch to Quick Map to draw on a Square/Hex grid",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 11.sp,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(20.dp),
                    )
                }

                // Floating Zoom + Fit HUD
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color.Black.copy(alpha = 0.58f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                    ) {
                        IconButton(
                            onClick = {
                                val vw = viewportSize.width.toFloat().coerceAtLeast(1f)
                                val vh = viewportSize.height.toFloat().coerceAtLeast(1f)
                                viewportTransform = MapGridEngine.applyZoomAtPivot(
                                    current = viewportTransform,
                                    zoomFactor = 0.8f,
                                    pivotX = vw * 0.5f,
                                    pivotY = vh * 0.5f,
                                    panDeltaX = 0f,
                                    panDeltaY = 0f,
                                    viewportW = vw,
                                    viewportH = vh,
                                    boardAspect = boardAspect,
                                )
                            },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(Icons.Rounded.Remove, contentDescription = "Zoom out", tint = Color.White, modifier = Modifier.size(16.dp))
                        }
                        IconButton(
                            onClick = { viewportTransform = MapViewportTransform.FIT },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(Icons.Rounded.CenterFocusStrong, contentDescription = "Fit to screen", tint = Color.White, modifier = Modifier.size(16.dp))
                        }
                        IconButton(
                            onClick = {
                                val vw = viewportSize.width.toFloat().coerceAtLeast(1f)
                                val vh = viewportSize.height.toFloat().coerceAtLeast(1f)
                                viewportTransform = MapGridEngine.applyZoomAtPivot(
                                    current = viewportTransform,
                                    zoomFactor = 1.25f,
                                    pivotX = vw * 0.5f,
                                    pivotY = vh * 0.5f,
                                    panDeltaX = 0f,
                                    panDeltaY = 0f,
                                    viewportW = vw,
                                    viewportH = vh,
                                    boardAspect = boardAspect,
                                )
                            },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = "Zoom in", tint = Color.White, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawGridAndHighlight(
    rect: BoardRect,
    rawSpec: GridSpec,
    highlightedCell: GridCell?,
) {
    val s = rawSpec.clamped()
    val lineColor = Color(s.lineColorArgb).copy(alpha = s.opacity.coerceIn(0f, 1f))
    val strokeW = 1.dp.toPx()

    if (s.type == GridType.SQUARE) {
        if (highlightedCell != null && highlightedCell.col in 0 until s.columns && highlightedCell.row in 0 until s.rows) {
            val cw = rect.width / s.columns.toFloat()
            val ch = rect.height / s.rows.toFloat()
            drawRect(
                color = Color(0xFF14B8A6).copy(alpha = 0.24f),
                topLeft = Offset(rect.left + highlightedCell.col * cw, rect.top + highlightedCell.row * ch),
                size = Size(cw, ch),
            )
        }
        for (c in 0..s.columns) {
            val x = rect.left + (c.toFloat() / s.columns.toFloat()) * rect.width
            drawLine(lineColor, start = Offset(x, rect.top), end = Offset(x, rect.top + rect.height), strokeWidth = strokeW)
        }
        for (r in 0..s.rows) {
            val y = rect.top + (r.toFloat() / s.rows.toFloat()) * rect.height
            drawLine(lineColor, start = Offset(rect.left, y), end = Offset(rect.left + rect.width, y), strokeWidth = strokeW)
        }
        return
    }

    for (r in 0 until s.rows) {
        for (c in 0 until s.columns) {
            val cell = GridCell(c, r)
            val verts = MapGridEngine.hexVerticesNormalized(cell, s)
            val path = Path().apply {
                moveTo(rect.left + verts[0].x * rect.width, rect.top + verts[0].y * rect.height)
                for (i in 1 until verts.size) {
                    lineTo(rect.left + verts[i].x * rect.width, rect.top + verts[i].y * rect.height)
                }
                close()
            }
            if (highlightedCell == cell) {
                drawPath(path, color = Color(0xFF14B8A6).copy(alpha = 0.26f))
            }
            drawPath(path, color = lineColor, style = Stroke(width = strokeW))
        }
    }
}
