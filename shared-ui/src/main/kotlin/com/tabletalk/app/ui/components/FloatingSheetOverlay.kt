package com.tabletalk.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Create
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tabletalk.app.model.BoardRect
import com.tabletalk.app.model.CharacterSheetPage
import com.tabletalk.app.model.FloatingMiniSheetEngine
import com.tabletalk.app.model.FloatingMiniSheetState
import com.tabletalk.app.model.MapGridEngine
import com.tabletalk.app.model.NormalizedPoint
import com.tabletalk.app.model.SheetCanvasToolbarState
import com.tabletalk.app.model.SheetInkEngine
import com.tabletalk.app.model.SheetInkPage
import com.tabletalk.app.model.SheetInkPalette
import com.tabletalk.app.model.SheetInkStroke
import com.tabletalk.app.model.SheetInkTool
import com.tabletalk.app.model.SheetTextStamp
import com.tabletalk.app.ui.theme.LocalTableTonePalette
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

data class FloatingMiniSheetActions(
    val onToggleCollapse: (Boolean) -> Unit = {},
    val onToggleQuickEdit: (Boolean) -> Unit = {},
    val onUpdateState: (FloatingMiniSheetState) -> Unit = {},
    val onExpandFullScreen: () -> Unit = {},
    val onUnpin: () -> Unit = {},
    val onCommitStroke: (SheetInkStroke) -> Unit = {},
    val onBeginEraseSession: () -> Unit = {},
    val onEraseAt: (point: NormalizedPoint, radiusNorm: Float, pageAspect: Float) -> Unit = { _, _, _ -> },
    val onEndEraseSession: () -> Unit = {},
    val onPlaceStamp: (SheetTextStamp) -> Unit = {},
    val onUndo: () -> Unit = {},
    val onRedo: () -> Unit = {},
    val onSelectTool: (SheetInkTool) -> Unit = {},
    val onSelectPenColor: (Long) -> Unit = {},
    val onUpdateStampConfig: (String, String) -> Unit = { _, _ -> },
)

/**
 * Root-mounted Floating Quick-Reference Mini-Sheet overlay floating cleanly over any tab
 * (`Battlemap`, `Amplifier`, `Notes`, `Setup`):
 * - Draggable card with automatic Left/Right edge snapping
 * - Corner resize grip preserving exact Saved Zoom Crop
 * - Quick-Edit Ink toggle (Pencil, Pen, Precision Eraser, Stamp, Undo/Redo) synced live
 * - 1-tap collapse-to-pill and 1-tap full-screen expand
 */
@Composable
fun FloatingSheetOverlay(
    miniState: FloatingMiniSheetState,
    pinnedPage: CharacterSheetPage?,
    pinnedBitmap: ImageBitmap?,
    pinnedInk: SheetInkPage,
    toolbarState: SheetCanvasToolbarState,
    containerWidthPx: Float,
    containerHeightPx: Float,
    actions: FloatingMiniSheetActions,
    modifier: Modifier = Modifier,
) {
    if (!miniState.isPinned || pinnedPage == null) return

    val palette = LocalTableTonePalette.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    val marginPx = with(density) { 10.dp.toPx() }
    val latestMini by rememberUpdatedState(miniState)
    val latestActions by rememberUpdatedState(actions)

    val cardWdp = miniState.widthDp.dp
    val cardHdp = miniState.heightDp.dp
    val pillWdp = 178.dp
    val pillHdp = 44.dp

    val cardWPx = with(density) { (if (miniState.isCollapsed) pillWdp else cardWdp).toPx() }
    val cardHPx = with(density) { (if (miniState.isCollapsed) pillHdp else cardHdp).toPx() }
    val (offsetX, offsetY) = FloatingMiniSheetEngine.cardOffsetPx(
        state = miniState,
        containerW = containerWidthPx,
        containerH = containerHeightPx,
        cardW = cardWPx,
        cardH = cardHPx,
        margin = marginPx,
    )

    if (miniState.isCollapsed) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = palette.cardBg,
            shadowElevation = 8.dp,
            border = BorderStroke(1.5.dp, palette.accentBlue),
            modifier = modifier
                .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
                .width(pillWdp)
                .height(pillHdp)
                .pointerInput(containerWidthPx, containerHeightPx) {
                    detectDragGestures(
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val next = FloatingMiniSheetEngine.dragCard(
                                state = latestMini,
                                deltaX = dragAmount.x,
                                deltaY = dragAmount.y,
                                containerW = containerWidthPx,
                                containerH = containerHeightPx,
                                cardW = cardWPx,
                                cardH = cardHPx,
                                margin = marginPx,
                            )
                            latestActions.onUpdateState(next)
                        },
                        onDragEnd = {
                            latestActions.onUpdateState(
                                FloatingMiniSheetEngine.snapToNearestEdge(
                                    state = latestMini,
                                    containerW = containerWidthPx,
                                    cardW = cardWPx,
                                    margin = marginPx,
                                ),
                            )
                        },
                    )
                },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { actions.onToggleCollapse(false) }
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PushPin,
                    contentDescription = null,
                    tint = palette.accentBlue,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = miniState.pageTitle.ifBlank { pinnedPage.title },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = actions.onUnpin,
                    modifier = Modifier.size(26.dp),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close mini-sheet", modifier = Modifier.size(14.dp))
                }
            }
        }
        return
    }

    var canvasSizePx by remember { mutableStateOf(IntSize(260, 180)) }
    var draftStroke by remember(pinnedPage.id) { mutableStateOf<SheetInkStroke?>(null) }
    var eraserCursorNorm by remember(pinnedPage.id) { mutableStateOf<NormalizedPoint?>(null) }

    val pageAspect = remember(pinnedPage.id, pinnedPage.width, pinnedPage.height) {
        if (pinnedPage.width > 0 && pinnedPage.height > 0) {
            (pinnedPage.width.toFloat() / pinnedPage.height.toFloat()).coerceIn(0.45f, 2.2f)
        } else {
            8.5f / 11f
        }
    }
    val latestPageAspect by rememberUpdatedState(pageAspect)
    val latestToolbar by rememberUpdatedState(toolbarState)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.cardBg,
        shadowElevation = 12.dp,
        border = BorderStroke(1.5.dp, palette.accentBlue.copy(alpha = 0.75f)),
        modifier = modifier
            .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
            .width(cardWdp)
            .height(cardHdp),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Draggable header bar with edge-snap on release
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(palette.surfaceMuted)
                    .pointerInput(containerWidthPx, containerHeightPx, cardWPx, cardHPx) {
                        detectDragGestures(
                            onDrag = { change, dragAmount ->
                                change.consume()
                                val next = FloatingMiniSheetEngine.dragCard(
                                    state = latestMini,
                                    deltaX = dragAmount.x,
                                    deltaY = dragAmount.y,
                                    containerW = containerWidthPx,
                                    containerH = containerHeightPx,
                                    cardW = cardWPx,
                                    cardH = cardHPx,
                                    margin = marginPx,
                                )
                                latestActions.onUpdateState(next)
                            },
                            onDragEnd = {
                                latestActions.onUpdateState(
                                    FloatingMiniSheetEngine.snapToNearestEdge(
                                        state = latestMini,
                                        containerW = containerWidthPx,
                                        cardW = cardWPx,
                                        margin = marginPx,
                                    ),
                                )
                            },
                        )
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DragIndicator,
                    contentDescription = "Drag mini-sheet",
                    tint = palette.textSecondary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = miniState.pageTitle.ifBlank { pinnedPage.title },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(
                    onClick = { actions.onToggleQuickEdit(!miniState.quickEditInk) },
                    modifier = Modifier.size(26.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = "Toggle quick-edit ink",
                        tint = if (miniState.quickEditInk) palette.accentBlue else palette.textSecondary,
                        modifier = Modifier.size(15.dp),
                    )
                }
                IconButton(
                    onClick = { actions.onToggleCollapse(true) },
                    modifier = Modifier.size(26.dp),
                ) {
                    Icon(Icons.Rounded.Remove, contentDescription = "Collapse to pill", modifier = Modifier.size(15.dp))
                }
                IconButton(
                    onClick = actions.onExpandFullScreen,
                    modifier = Modifier.size(26.dp),
                ) {
                    Icon(Icons.Rounded.OpenInFull, contentDescription = "Open full sheet", modifier = Modifier.size(14.dp))
                }
                IconButton(
                    onClick = actions.onUnpin,
                    modifier = Modifier.size(26.dp),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = "Close mini-sheet", modifier = Modifier.size(15.dp))
                }
            }

            if (miniState.quickEditInk) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val quickTools = remember {
                        listOf(SheetInkTool.PENCIL, SheetInkTool.PEN, SheetInkTool.ERASER, SheetInkTool.STAMP)
                    }
                    quickTools.forEach { t ->
                        val icon = when (t) {
                            SheetInkTool.PENCIL -> Icons.Rounded.Edit
                            SheetInkTool.PEN -> Icons.Rounded.Create
                            SheetInkTool.ERASER -> Icons.Rounded.CleaningServices
                            else -> Icons.Rounded.TextFields
                        }
                        FilterChip(
                            selected = toolbarState.activeTool == t,
                            onClick = { actions.onSelectTool(t) },
                            leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(12.dp)) },
                            label = { Text(t.label, fontSize = 10.sp) },
                        )
                    }
                    SheetInkPalette.PEN_SWATCHES.forEach { (argb, _) ->
                        Box(
                            modifier = Modifier
                                .size(16.dp)
                                .clip(CircleShape)
                                .background(Color(argb))
                                .border(
                                    width = if (toolbarState.penColorArgb == argb) 2.dp else 1.dp,
                                    color = if (toolbarState.penColorArgb == argb) palette.accentBlue else palette.cardBorder,
                                    shape = CircleShape,
                                )
                                .clickable { actions.onSelectPenColor(argb) },
                        )
                    }
                    IconButton(
                        onClick = actions.onUndo,
                        enabled = toolbarState.canUndo,
                        modifier = Modifier.size(24.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo", modifier = Modifier.size(14.dp))
                    }
                    IconButton(
                        onClick = actions.onRedo,
                        enabled = toolbarState.canRedo,
                        modifier = Modifier.size(24.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = "Redo", modifier = Modifier.size(14.dp))
                    }
                }
            }

            // Interactive Saved Zoom Crop sheet canvas
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clipToBounds()
                    .background(Color(0xFF0F172A))
                    .onSizeChanged { canvasSizePx = it }
                    .pointerInput(pinnedPage.id, miniState.quickEditInk) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val vw = canvasSizePx.width.toFloat().coerceAtLeast(1f)
                            val vh = canvasSizePx.height.toFloat().coerceAtLeast(1f)
                            val ar = latestPageAspect
                            val tb = latestToolbar
                            val curMini = latestMini
                            var transform = FloatingMiniSheetEngine.transformForZoomCrop(curMini.savedCrop, vw, vh, ar)
                            val startNormRaw = MapGridEngine.screenToBoard(down.position.x, down.position.y, vw, vh, ar, transform)
                            val startNorm = NormalizedPoint(startNormRaw.x.coerceIn(0f, 1f), startNormRaw.y.coerceIn(0f, 1f))

                            var working: SheetInkStroke? = null
                            var erasing = false
                            var movedPx = 0f
                            var lastPos = down.position

                            if (curMini.quickEditInk) {
                                if (tb.activeTool == SheetInkTool.ERASER) {
                                    erasing = true
                                    eraserCursorNorm = startNorm
                                    latestActions.onBeginEraseSession()
                                    val rad = (0.022f / transform.scale).coerceIn(0.006f, 0.03f)
                                    latestActions.onEraseAt(startNorm, rad, ar)
                                } else if (tb.activeTool.isInkStrokeTool || tb.activeTool == SheetInkTool.PAN_ZOOM) {
                                    val tool = if (tb.activeTool == SheetInkTool.PAN_ZOOM) SheetInkTool.PENCIL else tb.activeTool
                                    val (cArgb, wNorm, alpha) = miniStrokeStyle(tool, tb)
                                    working = SheetInkStroke(
                                        id = UUID.randomUUID().toString(),
                                        tool = tool,
                                        colorArgb = cArgb,
                                        widthNorm = wNorm,
                                        alpha = alpha,
                                        points = listOf(startNorm),
                                    )
                                    draftStroke = working
                                }
                            }

                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.pressed } ?: break
                                val delta = ch.position - lastPos
                                movedPx += hypot(delta.x.toDouble(), delta.y.toDouble()).toFloat()
                                lastPos = ch.position
                                ch.consume()

                                if (!latestMini.quickEditInk) {
                                    transform = MapGridEngine.clampTransform(
                                        transform = transform.copy(
                                            panX = transform.panX + delta.x,
                                            panY = transform.panY + delta.y,
                                        ),
                                        viewportW = vw,
                                        viewportH = vh,
                                        boardAspect = ar,
                                    )
                                    val updatedCrop = FloatingMiniSheetEngine.captureZoomCrop(transform, vw, vh, ar)
                                    latestActions.onUpdateState(latestMini.copy(savedCrop = updatedCrop))
                                } else if (erasing) {
                                    val n = MapGridEngine.screenToBoard(ch.position.x, ch.position.y, vw, vh, ar, transform)
                                    val nc = NormalizedPoint(n.x.coerceIn(0f, 1f), n.y.coerceIn(0f, 1f))
                                    eraserCursorNorm = nc
                                    val rad = (0.022f / transform.scale).coerceIn(0.006f, 0.03f)
                                    latestActions.onEraseAt(nc, rad, ar)
                                } else if (working != null) {
                                    val n = MapGridEngine.screenToBoard(ch.position.x, ch.position.y, vw, vh, ar, transform)
                                    val nc = NormalizedPoint(n.x.coerceIn(0f, 1f), n.y.coerceIn(0f, 1f))
                                    val nextPts = SheetInkEngine.appendPointFiltered(working!!.points, nc)
                                    if (nextPts !== working!!.points) {
                                        working = working!!.copy(points = nextPts)
                                        draftStroke = working
                                    }
                                }
                            }

                            if (latestMini.quickEditInk) {
                                if (erasing) {
                                    latestActions.onEndEraseSession()
                                } else if (working != null) {
                                    latestActions.onCommitStroke(working!!)
                                } else if (tb.activeTool == SheetInkTool.STAMP && movedPx < 12f) {
                                    val valText = tb.stampText.ifBlank { if (tb.stampPreset.isBlank()) "Note" else "0" }
                                    latestActions.onPlaceStamp(
                                        SheetTextStamp(
                                            id = UUID.randomUUID().toString(),
                                            text = valText,
                                            labelPrefix = tb.stampPreset,
                                            x = startNorm.x,
                                            y = startNorm.y,
                                            colorArgb = tb.penColorArgb,
                                        ),
                                    )
                                }
                            }
                            draftStroke = null
                            eraserCursorNorm = null
                        }
                    },
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val t = FloatingMiniSheetEngine.transformForZoomCrop(
                        crop = miniState.savedCrop,
                        viewportW = size.width,
                        viewportH = size.height,
                        pageAspect = pageAspect,
                    )
                    val rect = MapGridEngine.transformedBoardRect(size.width, size.height, pageAspect, t)

                    if (pinnedBitmap != null) {
                        drawImage(
                            image = pinnedBitmap,
                            dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
                            dstSize = IntSize(rect.width.roundToInt().coerceAtLeast(1), rect.height.roundToInt().coerceAtLeast(1)),
                        )
                    } else {
                        drawRect(Color.White, Offset(rect.left, rect.top), Size(rect.width, rect.height))
                    }

                    pinnedInk.strokes.forEach { s -> if (s.tool == SheetInkTool.HIGHLIGHTER) drawMiniStroke(rect, s) }
                    draftStroke?.let { ds -> if (ds.tool == SheetInkTool.HIGHLIGHTER) drawMiniStroke(rect, ds) }
                    pinnedInk.strokes.forEach { s -> if (s.tool != SheetInkTool.HIGHLIGHTER) drawMiniStroke(rect, s) }
                    draftStroke?.let { ds -> if (ds.tool != SheetInkTool.HIGHLIGHTER) drawMiniStroke(rect, ds) }

                    pinnedInk.stamps.forEach { stamp ->
                        val label = stamp.displayText()
                        if (label.isNotBlank()) {
                            val cx = rect.left + stamp.x * rect.width
                            val cy = rect.top + stamp.y * rect.height
                            val fontSp = (rect.height * stamp.fontSizeNorm).toSp()
                            val res = textMeasurer.measure(
                                text = label,
                                style = TextStyle(
                                    color = Color(stamp.colorArgb),
                                    fontSize = fontSp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                ),
                            )
                            val padX = (rect.height * 0.008f).coerceAtLeast(3f)
                            val padY = (rect.height * 0.004f).coerceAtLeast(2f)
                            val boxW = res.size.width + padX * 2f
                            val boxH = res.size.height + padY * 2f
                            drawRoundRect(
                                color = Color.White.copy(alpha = 0.90f),
                                topLeft = Offset(cx - boxW * 0.5f, cy - boxH * 0.5f),
                                size = Size(boxW, boxH),
                                cornerRadius = CornerRadius(padX, padX),
                            )
                            drawText(res, topLeft = Offset(cx - boxW * 0.5f + padX, cy - boxH * 0.5f + padY))
                        }
                    }

                    eraserCursorNorm?.let { e ->
                        val ex = rect.left + e.x * rect.width
                        val ey = rect.top + e.y * rect.height
                        val radPx = (0.022f / t.scale).coerceIn(0.006f, 0.03f) * rect.height
                        drawCircle(Color(0xFFEF4444), radius = radPx, center = Offset(ex, ey), style = Stroke(width = 1.5.dp.toPx()))
                    }
                }

                // Bottom-left mini zoom +/- HUD
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .background(Color.Black.copy(alpha = 0.58f), RoundedCornerShape(999.dp))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = {
                            val nextScale = (miniState.savedCrop.scale / 1.3f).coerceIn(1f, 6f)
                            actions.onUpdateState(miniState.copy(savedCrop = miniState.savedCrop.copy(scale = nextScale)))
                        },
                        modifier = Modifier.size(22.dp),
                    ) {
                        Icon(Icons.Rounded.ZoomOut, contentDescription = "Zoom out", tint = Color.White, modifier = Modifier.size(13.dp))
                    }
                    Text(
                        text = "${(miniState.savedCrop.scale * 100f).roundToInt()}%",
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = Color.White,
                    )
                    IconButton(
                        onClick = {
                            val nextScale = (miniState.savedCrop.scale * 1.3f).coerceIn(1f, 6f)
                            actions.onUpdateState(miniState.copy(savedCrop = miniState.savedCrop.copy(scale = nextScale)))
                        },
                        modifier = Modifier.size(22.dp),
                    ) {
                        Icon(Icons.Rounded.ZoomIn, contentDescription = "Zoom in", tint = Color.White, modifier = Modifier.size(13.dp))
                    }
                }

                // Bottom-right corner resize grip
                Surface(
                    shape = RoundedCornerShape(topStart = 8.dp),
                    color = palette.cardBg.copy(alpha = 0.9f),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(24.dp)
                        .pointerInput(containerWidthPx, containerHeightPx) {
                            detectDragGestures { change, dragAmount ->
                                change.consume()
                                val dW = dragAmount.x / density.density
                                val dH = dragAmount.y / density.density
                                val cWdp = containerWidthPx / density.density
                                val cHdp = containerHeightPx / density.density
                                latestActions.onUpdateState(
                                    FloatingMiniSheetEngine.resizeCard(latestMini, dW, dH, cWdp, cHdp),
                                )
                            }
                        },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("⌟", fontSize = 14.sp, color = palette.textPrimary, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

private fun miniStrokeStyle(tool: SheetInkTool, tb: SheetCanvasToolbarState): Triple<Long, Float, Float> =
    when (tool) {
        SheetInkTool.PENCIL -> Triple(SheetInkPalette.PENCIL_COLOR, SheetInkPalette.PENCIL_WIDTH_NORM, SheetInkPalette.PENCIL_ALPHA)
        SheetInkTool.HIGHLIGHTER -> Triple(tb.highlighterColorArgb, SheetInkPalette.HIGHLIGHTER_WIDTH_NORM, SheetInkPalette.HIGHLIGHTER_ALPHA)
        else -> Triple(tb.penColorArgb, SheetInkPalette.PEN_WIDTH_NORM, 1f)
    }

private fun DrawScope.drawMiniStroke(rect: BoardRect, stroke: SheetInkStroke) {
    if (stroke.points.isEmpty()) return
    val color = Color(stroke.colorArgb).copy(alpha = stroke.alpha.coerceIn(0.05f, 1f))
    val widthPx = max(1.1f, stroke.widthNorm * rect.height)
    fun toPx(p: NormalizedPoint) = Offset(rect.left + p.x * rect.width, rect.top + p.y * rect.height)
    if (stroke.points.size == 1) {
        drawCircle(color = color, radius = widthPx * 0.55f, center = toPx(stroke.points[0]))
        return
    }
    val path = Path()
    val p0 = toPx(stroke.points[0])
    path.moveTo(p0.x, p0.y)
    if (stroke.points.size == 2) {
        val p1 = toPx(stroke.points[1])
        path.lineTo(p1.x, p1.y)
    } else {
        for (i in 1 until stroke.points.lastIndex) {
            val cur = toPx(stroke.points[i])
            val next = toPx(stroke.points[i + 1])
            path.quadraticTo(cur.x, cur.y, (cur.x + next.x) * 0.5f, (cur.y + next.y) * 0.5f)
        }
        val last = toPx(stroke.points.last())
        path.lineTo(last.x, last.y)
    }
    drawPath(path = path, color = color, style = Stroke(width = widthPx, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
