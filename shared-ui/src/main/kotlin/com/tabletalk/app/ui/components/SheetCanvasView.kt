package com.tabletalk.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BorderColor
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Create
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material.icons.rounded.ZoomOut
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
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
import com.tabletalk.app.model.MapGridEngine
import com.tabletalk.app.model.MapViewportTransform
import com.tabletalk.app.model.NormalizedPoint
import com.tabletalk.app.model.SavedZoomCrop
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

/**
 * Callbacks for non-destructive drawing, erasing, stamping, and undo/redo on a character sheet page.
 */
data class SheetCanvasActions(
    val onSelectTool: (SheetInkTool) -> Unit = {},
    val onSelectPenColor: (Long) -> Unit = {},
    val onSelectHighlighterColor: (Long) -> Unit = {},
    val onToggleStylusOnly: (Boolean) -> Unit = {},
    val onUpdateStampConfig: (preset: String, text: String) -> Unit = { _, _ -> },
    val onCommitStroke: (SheetInkStroke) -> Unit = {},
    val onBeginEraseSession: () -> Unit = {},
    val onEraseAt: (point: NormalizedPoint, radiusNorm: Float, pageAspect: Float) -> Unit = { _, _, _ -> },
    val onEndEraseSession: () -> Unit = {},
    val onPlaceStamp: (SheetTextStamp) -> Unit = {},
    val onUndo: () -> Unit = {},
    val onRedo: () -> Unit = {},
    val onClearInk: () -> Unit = {},
)

/**
 * Non-destructive drawing-app character sheet viewer & annotator:
 * - Locked flattened PNG sheet underneath a resolution-independent vector stroke & stamp layer (`1x..6x` zoom)
 * - Toolbar: Pan, Pencil, Pen (Black/Blue/Red), Highlighter, Precision Eraser, Number/Text Stamps (HP/AC/XP/Init/DC)
 * - Multi-touch pinch-zoom/pan, mouse wheel / middle-drag support, and Stylus-Only / Palm Rejection toggle
 * - Quick bottom page switcher & "+ Add Page" bar (`Page 1 · Page 2 · + Camera · + Photo/PDF`)
 */
@Composable
fun SheetCanvasView(
    page: CharacterSheetPage,
    pages: List<CharacterSheetPage>,
    pageBitmap: ImageBitmap?,
    inkPage: SheetInkPage,
    toolbarState: SheetCanvasToolbarState,
    actions: SheetCanvasActions,
    onSelectPage: (String) -> Unit,
    onReorderPage: (fromIndex: Int, toIndex: Int) -> Unit,
    onDeletePage: (String) -> Unit,
    onAddPageCamera: () -> Unit,
    onAddPageImport: () -> Unit,
    onPinMiniSheet: ((SavedZoomCrop) -> Unit)? = null,
    restoredZoomCrop: SavedZoomCrop? = null,
    restoredZoomCropSeq: Int = 0,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    val textMeasurer = rememberTextMeasurer()

    var viewportTransform by remember(page.id) { mutableStateOf(MapViewportTransform.FIT) }
    var viewportSize by remember { mutableStateOf(IntSize(640, 820)) }
    var draftStroke by remember(page.id) { mutableStateOf<SheetInkStroke?>(null) }
    var eraserCursorNorm by remember(page.id) { mutableStateOf<NormalizedPoint?>(null) }

    val pageAspect = remember(page.id, page.width, page.height, pageBitmap) {
        when {
            page.width > 0 && page.height > 0 -> (page.width.toFloat() / page.height.toFloat()).coerceIn(0.45f, 2.2f)
            pageBitmap != null && pageBitmap.height > 0 -> (pageBitmap.width.toFloat() / pageBitmap.height.toFloat()).coerceIn(0.45f, 2.2f)
            else -> 8.5f / 11f
        }
    }

    val latestToolbar by rememberUpdatedState(toolbarState)
    val latestActions by rememberUpdatedState(actions)
    val latestPageAspect by rememberUpdatedState(pageAspect)

    androidx.compose.runtime.LaunchedEffect(restoredZoomCropSeq, page.id) {
        if (restoredZoomCrop != null && restoredZoomCropSeq > 0) {
            viewportTransform = FloatingMiniSheetEngine.transformForZoomCrop(
                crop = restoredZoomCrop,
                viewportW = viewportSize.width.toFloat().coerceAtLeast(1f),
                viewportH = viewportSize.height.toFloat().coerceAtLeast(1f),
                pageAspect = pageAspect,
            )
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Drawing-app primary toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SheetInkTool.entries.forEach { tool ->
                val icon = when (tool) {
                    SheetInkTool.PAN_ZOOM -> Icons.Rounded.OpenWith
                    SheetInkTool.PENCIL -> Icons.Rounded.Edit
                    SheetInkTool.PEN -> Icons.Rounded.Create
                    SheetInkTool.HIGHLIGHTER -> Icons.Rounded.BorderColor
                    SheetInkTool.ERASER -> Icons.Rounded.CleaningServices
                    SheetInkTool.STAMP -> Icons.Rounded.TextFields
                }
                FilterChip(
                    selected = toolbarState.activeTool == tool,
                    onClick = { actions.onSelectTool(tool) },
                    leadingIcon = {
                        Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(15.dp))
                    },
                    label = { Text(tool.label, fontSize = 11.sp) },
                )
            }

            FilterChip(
                selected = toolbarState.stylusOnlyDraw,
                onClick = { actions.onToggleStylusOnly(!toolbarState.stylusOnlyDraw) },
                label = {
                    Text(
                        text = if (toolbarState.stylusOnlyDraw) "Stylus Only" else "Touch + Stylus",
                        fontSize = 11.sp,
                    )
                },
            )

            IconButton(
                onClick = actions.onUndo,
                enabled = toolbarState.canUndo,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo ink", modifier = Modifier.size(18.dp))
            }

            IconButton(
                onClick = actions.onRedo,
                enabled = toolbarState.canRedo,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = "Redo ink", modifier = Modifier.size(18.dp))
            }

            IconButton(
                onClick = actions.onClearInk,
                enabled = inkPage.strokes.isNotEmpty() || inkPage.stamps.isNotEmpty(),
                modifier = Modifier.size(34.dp),
            ) {
                Icon(
                    Icons.Rounded.DeleteSweep,
                    contentDescription = "Clear ink layer",
                    tint = if (inkPage.strokes.isNotEmpty() || inkPage.stamps.isNotEmpty()) {
                        palette.rosePrimary
                    } else {
                        palette.textSecondary.copy(alpha = 0.4f)
                    },
                    modifier = Modifier.size(18.dp),
                )
            }

            if (onPinMiniSheet != null) {
                FilterChip(
                    selected = false,
                    onClick = {
                        val crop = FloatingMiniSheetEngine.captureZoomCrop(
                            transform = viewportTransform,
                            viewportW = viewportSize.width.toFloat().coerceAtLeast(1f),
                            viewportH = viewportSize.height.toFloat().coerceAtLeast(1f),
                            pageAspect = pageAspect,
                        )
                        onPinMiniSheet(crop)
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.PushPin,
                            contentDescription = null,
                            tint = palette.accentBlue,
                            modifier = Modifier.size(14.dp),
                        )
                    },
                    label = { Text("Pin Mini-Sheet", fontSize = 11.sp) },
                )
            }
        }

        // Contextual color / stamp options + Zoom HUD row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (toolbarState.activeTool) {
                    SheetInkTool.PEN -> {
                        Text("Pen:", fontSize = 11.sp, color = palette.textSecondary)
                        SheetInkPalette.PEN_SWATCHES.forEach { (argb, label) ->
                            ColorSwatchDot(
                                colorArgb = argb,
                                selected = toolbarState.penColorArgb == argb,
                                contentDescription = label,
                                onClick = { actions.onSelectPenColor(argb) },
                            )
                        }
                    }
                    SheetInkTool.HIGHLIGHTER -> {
                        Text("Highlight:", fontSize = 11.sp, color = palette.textSecondary)
                        SheetInkPalette.HIGHLIGHTER_SWATCHES.forEach { (argb, label) ->
                            ColorSwatchDot(
                                colorArgb = argb,
                                selected = toolbarState.highlighterColorArgb == argb,
                                contentDescription = label,
                                onClick = { actions.onSelectHighlighterColor(argb) },
                            )
                        }
                    }
                    SheetInkTool.PENCIL -> {
                        Text(
                            text = "Graphite Pencil · Erasable without altering sheet",
                            fontSize = 11.sp,
                            color = palette.textSecondary,
                        )
                    }
                    SheetInkTool.ERASER -> {
                        Text(
                            text = "Precision Eraser · Erases ink & stamps only",
                            fontSize = 11.sp,
                            color = palette.rosePrimary,
                        )
                    }
                    SheetInkTool.PAN_ZOOM -> {
                        Text(
                            text = "Drag to pan · Pinch or wheel to zoom",
                            fontSize = 11.sp,
                            color = palette.textSecondary,
                        )
                    }
                    SheetInkTool.STAMP -> {
                        SheetInkPalette.STAMP_PRESETS.forEach { preset ->
                            FilterChip(
                                selected = toolbarState.stampPreset == preset,
                                onClick = { actions.onUpdateStampConfig(preset, toolbarState.stampText) },
                                label = { Text(if (preset.isBlank()) "Text" else preset, fontSize = 11.sp) },
                            )
                        }
                        SheetInkPalette.PEN_SWATCHES.forEach { (argb, label) ->
                            ColorSwatchDot(
                                colorArgb = argb,
                                selected = toolbarState.penColorArgb == argb,
                                contentDescription = label,
                                onClick = { actions.onSelectPenColor(argb) },
                            )
                        }
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = {
                        val vw = viewportSize.width.toFloat().coerceAtLeast(1f)
                        val vh = viewportSize.height.toFloat().coerceAtLeast(1f)
                        viewportTransform = MapGridEngine.applyZoomAtPivot(
                            current = viewportTransform,
                            zoomFactor = 0.72f,
                            pivotX = vw * 0.5f,
                            pivotY = vh * 0.5f,
                            panDeltaX = 0f,
                            panDeltaY = 0f,
                            viewportW = vw,
                            viewportH = vh,
                            boardAspect = pageAspect,
                        )
                    },
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(Icons.Rounded.ZoomOut, contentDescription = "Zoom out", modifier = Modifier.size(16.dp))
                }

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = palette.surfaceMuted,
                    border = BorderStroke(1.dp, palette.cardBorder),
                    modifier = Modifier.clickable { viewportTransform = MapViewportTransform.FIT },
                ) {
                    Text(
                        text = "${(viewportTransform.scale * 100f).roundToInt()}%",
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.textPrimary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }

                IconButton(
                    onClick = {
                        val vw = viewportSize.width.toFloat().coerceAtLeast(1f)
                        val vh = viewportSize.height.toFloat().coerceAtLeast(1f)
                        viewportTransform = MapGridEngine.applyZoomAtPivot(
                            current = viewportTransform,
                            zoomFactor = 1.4f,
                            pivotX = vw * 0.5f,
                            pivotY = vh * 0.5f,
                            panDeltaX = 0f,
                            panDeltaY = 0f,
                            viewportW = vw,
                            viewportH = vh,
                            boardAspect = pageAspect,
                        )
                    },
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(Icons.Rounded.ZoomIn, contentDescription = "Zoom in", modifier = Modifier.size(16.dp))
                }

                if (viewportTransform.scale > 1.02f) {
                    IconButton(
                        onClick = { viewportTransform = MapViewportTransform.FIT },
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(Icons.Rounded.CenterFocusStrong, contentDescription = "Reset zoom", modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        if (toolbarState.activeTool == SheetInkTool.STAMP) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = toolbarState.stampText,
                    onValueChange = { actions.onUpdateStampConfig(toolbarState.stampPreset, it) },
                    label = {
                        Text(
                            if (toolbarState.stampPreset.isBlank()) "Stamp text" else "${toolbarState.stampPreset} value",
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "Tap sheet to stamp",
                    fontSize = 11.sp,
                    color = palette.accentBlue,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        // Main interactive vector ink sheet viewport
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 280.dp, max = 560.dp)
                .aspectRatio(pageAspect.coerceIn(0.6f, 1.5f))
                .clip(RoundedCornerShape(12.dp))
                .clipToBounds()
                .background(Color(0xFF0F172A))
                .onSizeChanged { viewportSize = it }
                .pointerInput(page.id) {
                    awaitPointerEventScope {
                        var prevMiddlePos: Offset? = null
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val vw = viewportSize.width.toFloat().coerceAtLeast(1f)
                            val vh = viewportSize.height.toFloat().coerceAtLeast(1f)
                            val ar = latestPageAspect
                            val firstChange = event.changes.firstOrNull()

                            if (event.type == PointerEventType.Scroll && firstChange != null) {
                                val scrollY = firstChange.scrollDelta.y
                                if (scrollY != 0f) {
                                    val factor = if (scrollY < 0f) 1.16f else 0.86f
                                    viewportTransform = MapGridEngine.applyZoomAtPivot(
                                        current = viewportTransform,
                                        zoomFactor = factor,
                                        pivotX = firstChange.position.x,
                                        pivotY = firstChange.position.y,
                                        panDeltaX = 0f,
                                        panDeltaY = 0f,
                                        viewportW = vw,
                                        viewportH = vh,
                                        boardAspect = ar,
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
                                            boardAspect = ar,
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
                .pointerInput(page.id) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val tb = latestToolbar
                        val vw = viewportSize.width.toFloat().coerceAtLeast(1f)
                        val vh = viewportSize.height.toFloat().coerceAtLeast(1f)
                        val ar = latestPageAspect
                        val isStylusDown = down.type == PointerType.Stylus
                        val isFingerPalmRejected = tb.stylusOnlyDraw && down.type == PointerType.Touch

                        val effectiveTool = if (isFingerPalmRejected) {
                            SheetInkTool.PAN_ZOOM
                        } else {
                            tb.activeTool
                        }

                        var multiTouchStarted = false
                        var movedPastSlop = false
                        var totalPanPx = 0f
                        var workingStroke: SheetInkStroke? = null
                        var eraseBegun = false
                        var lastPos = down.position

                        val startNorm = MapGridEngine.screenToBoard(
                            sx = down.position.x,
                            sy = down.position.y,
                            viewportW = vw,
                            viewportH = vh,
                            boardAspect = ar,
                            transform = viewportTransform,
                        )
                        val clampedStart = NormalizedPoint(
                            startNorm.x.coerceIn(0f, 1f),
                            startNorm.y.coerceIn(0f, 1f),
                        )

                        if (effectiveTool.isInkStrokeTool && !isFingerPalmRejected) {
                            val (colorArgb, widthNorm, alpha) = strokeStyleFor(effectiveTool, tb)
                            workingStroke = SheetInkStroke(
                                id = UUID.randomUUID().toString(),
                                tool = effectiveTool,
                                colorArgb = colorArgb,
                                widthNorm = widthNorm,
                                alpha = alpha,
                                points = listOf(clampedStart),
                                createdAtMs = System.currentTimeMillis(),
                            )
                            draftStroke = workingStroke
                        } else if (effectiveTool == SheetInkTool.ERASER && !isFingerPalmRejected) {
                            eraserCursorNorm = clampedStart
                            latestActions.onBeginEraseSession()
                            eraseBegun = true
                            val radiusNorm = (0.022f / viewportTransform.scale).coerceIn(0.006f, 0.03f)
                            latestActions.onEraseAt(clampedStart, radiusNorm, ar)
                        }

                        while (true) {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.filter { it.pressed }
                            if (pressed.isEmpty()) break

                            // Palm rejection during active stylus contact: ignore simultaneous Touch palms.
                            val activeStylus = pressed.firstOrNull { it.type == PointerType.Stylus }
                            val relevant = if (activeStylus != null || isStylusDown) {
                                listOfNotNull(activeStylus)
                            } else {
                                pressed
                            }

                            if (relevant.isEmpty()) {
                                continue
                            }

                            if (relevant.size >= 2) {
                                multiTouchStarted = true
                                workingStroke = null
                                draftStroke = null
                                eraserCursorNorm = null
                                if (eraseBegun) {
                                    latestActions.onEndEraseSession()
                                    eraseBegun = false
                                }

                                val zoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                val centroid = event.calculateCentroid(useCurrent = true)
                                viewportTransform = MapGridEngine.applyZoomAtPivot(
                                    current = viewportTransform,
                                    zoomFactor = zoom,
                                    pivotX = centroid.x,
                                    pivotY = centroid.y,
                                    panDeltaX = pan.x,
                                    panDeltaY = pan.y,
                                    viewportW = viewportSize.width.toFloat().coerceAtLeast(1f),
                                    viewportH = viewportSize.height.toFloat().coerceAtLeast(1f),
                                    boardAspect = latestPageAspect,
                                )
                                event.changes.forEach { it.consume() }
                            } else if (!multiTouchStarted) {
                                val change = relevant.first()
                                val delta = change.position - lastPos
                                totalPanPx += hypot(delta.x.toDouble(), delta.y.toDouble()).toFloat()
                                if (totalPanPx >= 12f) {
                                    movedPastSlop = true
                                }
                                lastPos = change.position

                                val curVw = viewportSize.width.toFloat().coerceAtLeast(1f)
                                val curVh = viewportSize.height.toFloat().coerceAtLeast(1f)
                                val curAr = latestPageAspect
                                val curNorm = MapGridEngine.screenToBoard(
                                    sx = change.position.x,
                                    sy = change.position.y,
                                    viewportW = curVw,
                                    viewportH = curVh,
                                    boardAspect = curAr,
                                    transform = viewportTransform,
                                )
                                val curClamped = NormalizedPoint(
                                    curNorm.x.coerceIn(0f, 1f),
                                    curNorm.y.coerceIn(0f, 1f),
                                )

                                when {
                                    effectiveTool == SheetInkTool.PAN_ZOOM -> {
                                        viewportTransform = MapGridEngine.clampTransform(
                                            transform = viewportTransform.copy(
                                                panX = viewportTransform.panX + delta.x,
                                                panY = viewportTransform.panY + delta.y,
                                            ),
                                            viewportW = curVw,
                                            viewportH = curVh,
                                            boardAspect = curAr,
                                        )
                                        change.consume()
                                    }
                                    effectiveTool.isInkStrokeTool -> {
                                        val cur = workingStroke
                                        if (cur != null) {
                                            val updatedPts = SheetInkEngine.appendPointFiltered(cur.points, curClamped)
                                            if (updatedPts !== cur.points) {
                                                val nextStroke = cur.copy(points = updatedPts)
                                                workingStroke = nextStroke
                                                draftStroke = nextStroke
                                            }
                                        }
                                        change.consume()
                                    }
                                    effectiveTool == SheetInkTool.ERASER -> {
                                        eraserCursorNorm = curClamped
                                        val radiusNorm = (0.022f / viewportTransform.scale).coerceIn(0.006f, 0.03f)
                                        latestActions.onEraseAt(curClamped, radiusNorm, curAr)
                                        change.consume()
                                    }
                                }
                            }
                        }

                        if (!multiTouchStarted) {
                            when {
                                effectiveTool.isInkStrokeTool && workingStroke != null -> {
                                    latestActions.onCommitStroke(workingStroke!!)
                                }
                                effectiveTool == SheetInkTool.ERASER && eraseBegun -> {
                                    latestActions.onEndEraseSession()
                                }
                                effectiveTool == SheetInkTool.STAMP && !movedPastSlop -> {
                                    val stampValue = latestToolbar.stampText.ifBlank {
                                        if (latestToolbar.stampPreset.isBlank()) "Note" else "0"
                                    }
                                    latestActions.onPlaceStamp(
                                        SheetTextStamp(
                                            id = UUID.randomUUID().toString(),
                                            text = stampValue,
                                            labelPrefix = latestToolbar.stampPreset,
                                            x = clampedStart.x,
                                            y = clampedStart.y,
                                            colorArgb = latestToolbar.penColorArgb,
                                            fontSizeNorm = 0.024f,
                                            createdAtMs = System.currentTimeMillis(),
                                        ),
                                    )
                                }
                            }
                        }
                        draftStroke = null
                        eraserCursorNorm = null
                    }
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val rect = MapGridEngine.transformedBoardRect(
                    viewportW = size.width,
                    viewportH = size.height,
                    boardAspect = pageAspect,
                    transform = viewportTransform,
                )

                // Layer 1 (Locked): Flattened upright sheet PNG
                if (pageBitmap != null) {
                    drawImage(
                        image = pageBitmap,
                        dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
                        dstSize = IntSize(rect.width.roundToInt().coerceAtLeast(1), rect.height.roundToInt().coerceAtLeast(1)),
                    )
                } else {
                    drawRect(
                        color = Color.White,
                        topLeft = Offset(rect.left, rect.top),
                        size = Size(rect.width, rect.height),
                    )
                }

                // Layer 2: Translucent Highlighter vector strokes first
                inkPage.strokes.forEach { stroke ->
                    if (stroke.tool == SheetInkTool.HIGHLIGHTER) {
                        drawSheetVectorStroke(rect, stroke)
                    }
                }
                draftStroke?.let { ds ->
                    if (ds.tool == SheetInkTool.HIGHLIGHTER) {
                        drawSheetVectorStroke(rect, ds)
                    }
                }

                // Layer 3: Crisp Pencil & Pen vector strokes above highlighters
                inkPage.strokes.forEach { stroke ->
                    if (stroke.tool != SheetInkTool.HIGHLIGHTER) {
                        drawSheetVectorStroke(rect, stroke)
                    }
                }
                draftStroke?.let { ds ->
                    if (ds.tool != SheetInkTool.HIGHLIGHTER) {
                        drawSheetVectorStroke(rect, ds)
                    }
                }

                // Layer 4: Vector Number/Text Stamps (remain sharp at 4x+ zoom)
                inkPage.stamps.forEach { stamp ->
                    val label = stamp.displayText()
                    if (label.isNotBlank()) {
                        val cx = rect.left + stamp.x * rect.width
                        val cy = rect.top + stamp.y * rect.height
                        val fontSp = (rect.height * stamp.fontSizeNorm).toSp()
                        val layoutResult = textMeasurer.measure(
                            text = label,
                            style = TextStyle(
                                color = Color(stamp.colorArgb),
                                fontSize = fontSp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace,
                            ),
                        )
                        val padX = (rect.height * 0.008f).coerceAtLeast(4f)
                        val padY = (rect.height * 0.004f).coerceAtLeast(2f)
                        val boxW = layoutResult.size.width + padX * 2f
                        val boxH = layoutResult.size.height + padY * 2f
                        val left = cx - boxW * 0.5f
                        val top = cy - boxH * 0.5f

                        drawRoundRect(
                            color = Color.White.copy(alpha = 0.90f),
                            topLeft = Offset(left, top),
                            size = Size(boxW, boxH),
                            cornerRadius = CornerRadius(padX, padX),
                        )
                        drawRoundRect(
                            color = Color(stamp.colorArgb).copy(alpha = 0.65f),
                            topLeft = Offset(left, top),
                            size = Size(boxW, boxH),
                            cornerRadius = CornerRadius(padX, padX),
                            style = Stroke(width = 1.2.dp.toPx()),
                        )
                        drawText(
                            textLayoutResult = layoutResult,
                            topLeft = Offset(left + padX, top + padY),
                        )
                    }
                }

                // Layer 5: Precision Eraser ring feedback
                val eNorm = eraserCursorNorm
                if (eNorm != null) {
                    val ex = rect.left + eNorm.x * rect.width
                    val ey = rect.top + eNorm.y * rect.height
                    val radiusPx = (0.022f / viewportTransform.scale).coerceIn(0.006f, 0.03f) * rect.height
                    drawCircle(
                        color = Color(0xFFEF4444).copy(alpha = 0.22f),
                        radius = radiusPx,
                        center = Offset(ex, ey),
                    )
                    drawCircle(
                        color = Color(0xFFEF4444),
                        radius = radiusPx,
                        center = Offset(ex, ey),
                        style = Stroke(width = 1.5.dp.toPx()),
                    )
                }
            }

            if (pageBitmap == null) {
                Text(
                    text = "Unable to decode PNG (${page.pngFileName})",
                    color = Color.DarkGray,
                    fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }

        // Quick bottom page strip: Page 1 · Page 2 · Reorder/Delete · + Add Page
        val activeIdx = pages.indexOfFirst { it.id == page.id }.coerceAtLeast(0)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            pages.forEachIndexed { idx, p ->
                FilterChip(
                    selected = p.id == page.id,
                    onClick = { onSelectPage(p.id) },
                    label = {
                        Text(
                            text = "Page ${idx + 1}",
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }

            OutlinedButton(
                onClick = onAddPageCamera,
                shape = RoundedCornerShape(999.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Icon(Icons.Rounded.CameraAlt, contentDescription = null, modifier = Modifier.size(13.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("+ Cam", fontSize = 11.sp)
            }

            OutlinedButton(
                onClick = onAddPageImport,
                shape = RoundedCornerShape(999.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(13.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("+ PDF/Photo", fontSize = 11.sp)
            }

            IconButton(
                onClick = { onReorderPage(activeIdx, activeIdx - 1) },
                enabled = activeIdx > 0,
                modifier = Modifier.size(30.dp),
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Move page earlier", modifier = Modifier.size(16.dp))
            }

            IconButton(
                onClick = { onReorderPage(activeIdx, activeIdx + 1) },
                enabled = activeIdx < pages.lastIndex,
                modifier = Modifier.size(30.dp),
            ) {
                Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = "Move page later", modifier = Modifier.size(16.dp))
            }

            IconButton(
                onClick = { onDeletePage(page.id) },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    Icons.Rounded.DeleteOutline,
                    contentDescription = "Delete page",
                    tint = palette.rosePrimary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun ColorSwatchDot(
    colorArgb: Long,
    selected: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val palette = LocalTableTonePalette.current
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(Color(colorArgb))
            .border(
                width = if (selected) 2.5.dp else 1.dp,
                color = if (selected) palette.accentBlue else palette.cardBorder,
                shape = CircleShape,
            )
            .clickable(onClick = onClick),
    )
}

private fun strokeStyleFor(tool: SheetInkTool, tb: SheetCanvasToolbarState): Triple<Long, Float, Float> =
    when (tool) {
        SheetInkTool.PENCIL -> Triple(
            SheetInkPalette.PENCIL_COLOR,
            SheetInkPalette.PENCIL_WIDTH_NORM,
            SheetInkPalette.PENCIL_ALPHA,
        )
        SheetInkTool.PEN -> Triple(
            tb.penColorArgb,
            SheetInkPalette.PEN_WIDTH_NORM,
            1.0f,
        )
        SheetInkTool.HIGHLIGHTER -> Triple(
            tb.highlighterColorArgb,
            SheetInkPalette.HIGHLIGHTER_WIDTH_NORM,
            SheetInkPalette.HIGHLIGHTER_ALPHA,
        )
        else -> Triple(tb.penColorArgb, SheetInkPalette.PEN_WIDTH_NORM, 1f)
    }

private fun DrawScope.drawSheetVectorStroke(rect: BoardRect, stroke: SheetInkStroke) {
    if (stroke.points.isEmpty()) return
    val baseColor = Color(stroke.colorArgb).copy(alpha = stroke.alpha.coerceIn(0.05f, 1f))
    val widthPx = max(1.2f, stroke.widthNorm * rect.height)

    fun toPx(p: NormalizedPoint) = Offset(rect.left + p.x * rect.width, rect.top + p.y * rect.height)

    if (stroke.points.size == 1) {
        drawCircle(
            color = baseColor,
            radius = widthPx * 0.55f,
            center = toPx(stroke.points[0]),
        )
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
            val mid = Offset((cur.x + next.x) * 0.5f, (cur.y + next.y) * 0.5f)
            path.quadraticTo(cur.x, cur.y, mid.x, mid.y)
        }
        val last = toPx(stroke.points.last())
        path.lineTo(last.x, last.y)
    }

    drawPath(
        path = path,
        color = baseColor,
        style = Stroke(
            width = widthPx,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        ),
    )
}
