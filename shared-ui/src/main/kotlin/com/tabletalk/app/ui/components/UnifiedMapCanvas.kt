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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.ChangeHistory
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Redo
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Undo
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas as ComposeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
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
import com.tabletalk.app.model.MapInkPalette
import com.tabletalk.app.model.MapTool
import com.tabletalk.app.model.MapViewportTransform
import com.tabletalk.app.model.MapWhiteboardEngine
import com.tabletalk.app.model.NormalizedPoint
import com.tabletalk.app.model.PeerColorPalette
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.StrokeKind
import com.tabletalk.app.model.VectorStroke
import com.tabletalk.app.network.MapSyncChannel
import com.tabletalk.app.ui.theme.LocalTableTonePalette
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.hypot
import kotlin.math.roundToInt

data class MapCanvasActions(
    val onSelectBackgroundMode: (MapBackgroundMode) -> Unit = {},
    val onOpenGridSetup: () -> Unit = {},
    val onToggleKeystone: () -> Unit = {},
    val onSelectCell: (GridCell?) -> Unit = {},
    val onSelectTool: (MapTool) -> Unit = {},
    val onSelectColor: (Long) -> Unit = {},
    val onCycleStrokeWidth: () -> Unit = {},
    val onToggleSnapToGrid: () -> Unit = {},
    val onCommitStroke: (VectorStroke) -> Unit = {},
    val onEraseStroke: (String) -> Unit = {},
    val onUndo: () -> Unit = {},
    val onRedo: () -> Unit = {},
    val onClearInk: () -> Unit = {},
    val onExportPng: () -> Unit = {},
    val onToggleAllowPlayersToDraw: (Boolean) -> Unit = {},
    val onLocalPointerMove: (NormalizedPoint, Boolean) -> Unit = { _, _ -> },
    val onEmitPing: (NormalizedPoint) -> Unit = {},
    val onPruneEphemeral: (Long) -> Unit = {},
)

/**
 * Unified Battlemap Canvas displaying either the live keystoned top-down `CAMERA_FEED` or a
 * crisp configurable `WHITEBOARD_GRID`, layered with an O(1) incremental offscreen cached vector
 * stroke surface (`60 fps` at `200+` strokes), compact whiteboard tools, PNG snapshot export,
 * and 1-tap GM draw permission lock.
 */
@Composable
fun UnifiedMapCanvas(
    canvasState: MapCanvasState,
    cameraBitmap: ImageBitmap?,
    calibratingKeystone: Boolean,
    showKeystoneButton: Boolean,
    inRoom: Boolean = false,
    localPeerId: String? = null,
    localRole: PeerRole = PeerRole.GM,
    allowPlayersToDraw: Boolean = false,
    spaceHoldToPoint: Boolean = false,
    expandedCanvas: Boolean = false,
    mapCamRunning: Boolean = false,
    mapCamError: String? = null,
    isViewingRemoteMapCam: Boolean = false,
    remoteBroadcasterName: String? = null,
    onLaunchMapCamera: () -> Unit = {},
    onRefreshCameras: () -> Unit = {},
    actions: MapCanvasActions = MapCanvasActions(),
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current

    var viewportTransform by remember { mutableStateOf(MapViewportTransform.FIT) }
    var viewportSize by remember { mutableStateOf(IntSize(640, 380)) }
    var draftStroke by remember { mutableStateOf<VectorStroke?>(null) }
    var draftReadout by remember { mutableStateOf<String?>(null) }
    var eraserCursorNorm by remember { mutableStateOf<NormalizedPoint?>(null) }
    var localPointerNorm by remember { mutableStateOf<NormalizedPoint?>(null) }
    var lastHoverNorm by remember { mutableStateOf<NormalizedPoint?>(null) }
    var animNowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val pointerScope = rememberCoroutineScope()

    val hasActivePings = canvasState.activePings.isNotEmpty()
    val hasRemotePointers = canvasState.remotePointers.isNotEmpty()
    LaunchedEffect(hasActivePings, hasRemotePointers) {
        while (hasActivePings) {
            withFrameMillis {
                val now = System.currentTimeMillis()
                animNowMs = now
                actions.onPruneEphemeral(now)
            }
        }
        while (hasRemotePointers) {
            delay(300L)
            val now = System.currentTimeMillis()
            animNowMs = now
            actions.onPruneEphemeral(now)
        }
    }

    val canDraw = remember(inRoom, localRole, allowPlayersToDraw) {
        MapWhiteboardEngine.canDraw(
            inRoom = inRoom,
            localRole = localRole,
            allowPlayersToDraw = allowPlayersToDraw,
        )
    }
    val effectiveTool = remember(canvasState.activeTool, canDraw, spaceHoldToPoint) {
        if (spaceHoldToPoint) {
            MapTool.POINTER
        } else {
            MapWhiteboardEngine.effectiveTool(canvasState.activeTool, canDraw)
        }
    }

    LaunchedEffect(spaceHoldToPoint) {
        if (!spaceHoldToPoint) {
            val activePt = localPointerNorm ?: lastHoverNorm
            if (activePt != null) {
                actions.onLocalPointerMove(activePt, false)
            }
            localPointerNorm = null
            lastHoverNorm = null
        }
    }

    val cameraAspect = if (cameraBitmap != null && cameraBitmap.height > 0) {
        cameraBitmap.width.toFloat() / cameraBitmap.height.toFloat()
    } else {
        16f / 9f
    }
    val boardAspect = remember(canvasState.gridSpec, canvasState.backgroundMode, cameraAspect) {
        MapGridEngine.boardAspectRatio(canvasState.gridSpec, canvasState.backgroundMode, cameraAspect)
    }

    // Offscreen cached vector ink bitmap scaled cleanly to board aspect (max edge 1280px)
    val (cacheW, cacheH) = remember(boardAspect) {
        if (boardAspect >= 1f) {
            1280 to (1280f / boardAspect).roundToInt().coerceAtLeast(128)
        } else {
            (1280f * boardAspect).roundToInt().coerceAtLeast(128) to 1280
        }
    }
    val inkCacheBitmap = remember(cacheW, cacheH) { ImageBitmap(cacheW, cacheH) }
    val inkDrawScope = remember { CanvasDrawScope() }
    val cachedStrokeIds = remember(cacheW, cacheH) { ArrayList<String>() }

    // Synchronize offscreen ink cache incrementally when strokes change (never runs on pan/zoom/draft)
    remember(canvasState.strokes, inkCacheBitmap) {
        val strokes = canvasState.strokes
        val prefixMatches = strokes.size >= cachedStrokeIds.size &&
            cachedStrokeIds.indices.all { strokes[it].id == cachedStrokeIds[it] }

        val targetRect = BoardRect(0f, 0f, cacheW.toFloat(), cacheH.toFloat())
        if (prefixMatches) {
            if (strokes.size > cachedStrokeIds.size) {
                inkDrawScope.draw(
                    density = density,
                    layoutDirection = layoutDirection,
                    canvas = ComposeCanvas(inkCacheBitmap),
                    size = Size(cacheW.toFloat(), cacheH.toFloat()),
                ) {
                    for (i in cachedStrokeIds.size until strokes.size) {
                        val s = strokes[i]
                        drawVectorStroke(targetRect, s)
                        cachedStrokeIds.add(s.id)
                    }
                }
            }
        } else {
            cachedStrokeIds.clear()
            inkDrawScope.draw(
                density = density,
                layoutDirection = layoutDirection,
                canvas = ComposeCanvas(inkCacheBitmap),
                size = Size(cacheW.toFloat(), cacheH.toFloat()),
            ) {
                drawRect(
                    color = Color.Transparent,
                    size = size,
                    blendMode = BlendMode.Clear,
                )
                for (s in strokes) {
                    drawVectorStroke(targetRect, s)
                    cachedStrokeIds.add(s.id)
                }
            }
        }
        strokes.size
    }

    // Keep latest immutable references for gesture handlers so mid-drag stroke updates don't cancel gestures
    val latestCanvasState by rememberUpdatedState(canvasState)
    val latestEffectiveTool by rememberUpdatedState(effectiveTool)
    val latestBoardAspect by rememberUpdatedState(boardAspect)
    val latestCameraAspect by rememberUpdatedState(cameraAspect)
    val latestInRoom by rememberUpdatedState(inRoom)
    val latestLocalPeerId by rememberUpdatedState(localPeerId)
    val latestLocalRole by rememberUpdatedState(localRole)
    val latestAllowPlayers by rememberUpdatedState(allowPlayersToDraw)
    val latestSpaceHold by rememberUpdatedState(spaceHoldToPoint)
    val latestActions by rememberUpdatedState(actions)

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
            // Top bar: Mode selector + Zoom/Cell readout + GM Lock pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    SegmentedSelector(
                        options = MapBackgroundMode.entries,
                        selected = canvasState.backgroundMode,
                        labelProvider = { it.label },
                        onSelect = {
                            viewportTransform = MapViewportTransform.FIT
                            actions.onSelectBackgroundMode(it)
                        },
                    )
                }

                if (inRoom && localRole == PeerRole.GM) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (allowPlayersToDraw) palette.emeraldBg else palette.cardBg,
                        border = BorderStroke(
                            1.dp,
                            if (allowPlayersToDraw) palette.emeraldText.copy(alpha = 0.55f) else palette.cardBorder,
                        ),
                        modifier = Modifier.clickable {
                            actions.onToggleAllowPlayersToDraw(!allowPlayersToDraw)
                        },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = if (allowPlayersToDraw) Icons.Rounded.LockOpen else Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = if (allowPlayersToDraw) palette.emeraldText else palette.textSecondary,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = if (allowPlayersToDraw) "Players Draw" else "Players View",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (allowPlayersToDraw) palette.emeraldText else palette.textPrimary,
                            )
                        }
                    }
                } else if (inRoom) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (canDraw) palette.emeraldBg else palette.roseBg,
                        border = BorderStroke(
                            1.dp,
                            if (canDraw) palette.emeraldText.copy(alpha = 0.4f) else palette.rosePrimary.copy(alpha = 0.4f),
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = if (canDraw) Icons.Rounded.LockOpen else Icons.Rounded.Lock,
                                contentDescription = null,
                                tint = if (canDraw) palette.emeraldText else palette.rosePrimary,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = if (canDraw) "Unlocked" else "Locked",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (canDraw) palette.emeraldText else palette.rosePrimary,
                            )
                        }
                    }
                }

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
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    )
                }
            }

            // Secondary config row: Grid Setup, Keystone, Snap, Export PNG
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = actions.onOpenGridSetup,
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
                        onClick = actions.onToggleKeystone,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Rounded.Crop, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (calibratingKeystone) "Hide Crop" else "Keystone", fontSize = 11.sp)
                    }
                }

                if (canDraw) {
                    FilterChip(
                        selected = canvasState.snapToGrid,
                        onClick = actions.onToggleSnapToGrid,
                        leadingIcon = {
                            Icon(Icons.Rounded.GridOn, contentDescription = null, modifier = Modifier.size(14.dp))
                        },
                        label = { Text("Snap", fontSize = 11.sp) },
                    )
                }

                OutlinedButton(
                    onClick = actions.onExportPng,
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("PNG", fontSize = 11.sp)
                }
            }

            // Compact Drawing Toolkit (shown when unlocked or GM)
            if (canDraw) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (tool in MapTool.entries) {
                        val selected = effectiveTool == tool
                        FilterChip(
                            selected = selected,
                            onClick = { actions.onSelectTool(tool) },
                            leadingIcon = {
                                Icon(
                                    imageVector = toolIcon(tool),
                                    contentDescription = tool.label,
                                    modifier = Modifier.size(14.dp),
                                )
                            },
                            label = { Text(tool.label, fontSize = 11.sp) },
                        )
                    }
                }

                // 6 High-contrast swatches + Stroke Weight + Undo/Redo/Clear
                val swatches = MapInkPalette.swatchesFor(canvasState.gridSpec.canvasTheme)
                val weightIndex = MapInkPalette.WIDTH_PRESETS.indexOfFirst {
                    kotlin.math.abs(it - canvasState.strokeWidthNorm) < 0.001f
                }.let { if (it < 0) 1 else it }
                val weightLabel = when (weightIndex) {
                    0 -> "S"
                    2 -> "L"
                    else -> "M"
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (swatch in swatches) {
                        val selected = canvasState.selectedColorArgb == swatch.argb
                        Box(
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(Color(swatch.argb))
                                .border(
                                    width = if (selected) 2.5.dp else 1.dp,
                                    color = if (selected) palette.accentBlue else palette.cardBorder,
                                    shape = CircleShape,
                                )
                                .clickable { actions.onSelectColor(swatch.argb) },
                        )
                    }

                    Spacer(modifier = Modifier.width(2.dp))

                    OutlinedButton(
                        onClick = actions.onCycleStrokeWidth,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text("Tip $weightLabel", fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                    }

                    IconButton(
                        onClick = actions.onUndo,
                        enabled = canvasState.undoStack.isNotEmpty(),
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(Icons.Rounded.Undo, contentDescription = "Undo", modifier = Modifier.size(17.dp))
                    }
                    IconButton(
                        onClick = actions.onRedo,
                        enabled = canvasState.redoStack.isNotEmpty(),
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(Icons.Rounded.Redo, contentDescription = "Redo", modifier = Modifier.size(17.dp))
                    }
                    IconButton(
                        onClick = actions.onClearInk,
                        enabled = canvasState.strokes.any {
                            MapWhiteboardEngine.canEraseStroke(
                                stroke = it,
                                inRoom = inRoom,
                                localPeerId = localPeerId,
                                localRole = localRole,
                                allowPlayersToDraw = allowPlayersToDraw,
                            )
                        },
                        modifier = Modifier.size(30.dp),
                    ) {
                        Icon(Icons.Rounded.DeleteSweep, contentDescription = "Clear ink", modifier = Modifier.size(17.dp))
                    }
                }
            } else {
                Text(
                    text = if (localRole == PeerRole.MAP_CAM) {
                        "Map Cam view only · Audio & drawing disabled on dedicated camera device."
                    } else {
                        "Pointer Mode · Drag to point laser, double-tap or hold to ping, 2-finger to zoom/pan."
                    },
                    fontSize = 11.sp,
                    color = palette.textSecondary,
                )
            }

            // Battlemap Viewport Canvas
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(
                        min = if (expandedCanvas) 320.dp else 250.dp,
                        max = if (expandedCanvas) 560.dp else 380.dp,
                    )
                    .clip(RoundedCornerShape(12.dp))
                    .clipToBounds()
                    .background(Color(0xFF0B1220))
                    .onSizeChanged { viewportSize = it }
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            var prevMiddlePos: Offset? = null
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val vw = viewportSize.width.toFloat().coerceAtLeast(1f)
                                val vh = viewportSize.height.toFloat().coerceAtLeast(1f)
                                val ar = latestBoardAspect
                                val firstChange = event.changes.firstOrNull()
                                if (latestSpaceHold && firstChange != null &&
                                    (event.type == PointerEventType.Enter || event.type == PointerEventType.Move)
                                ) {
                                    val norm = MapGridEngine.screenToBoard(
                                        sx = firstChange.position.x,
                                        sy = firstChange.position.y,
                                        viewportW = vw,
                                        viewportH = vh,
                                        boardAspect = ar,
                                        transform = viewportTransform,
                                    )
                                    lastHoverNorm = norm
                                    localPointerNorm = norm
                                    latestActions.onLocalPointerMove(norm, true)
                                } else if (event.type == PointerEventType.Exit && latestSpaceHold) {
                                    val activePt = localPointerNorm ?: lastHoverNorm
                                    if (activePt != null) {
                                        latestActions.onLocalPointerMove(activePt, false)
                                    }
                                    localPointerNorm = null
                                    lastHoverNorm = null
                                }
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
                    .pointerInput(Unit) {
                        var lastTapMs = 0L
                        var lastTapPos = Offset.Zero
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val activeToolAtStart = latestEffectiveTool
                            val stateAtStart = latestCanvasState
                            val vw = viewportSize.width.toFloat().coerceAtLeast(1f)
                            val vh = viewportSize.height.toFloat().coerceAtLeast(1f)
                            val ar = latestBoardAspect
                            val camAr = latestCameraAspect

                            var multiTouchStarted = false
                            var movedPastSlop = false
                            var longPressFired = false
                            var longPressJob: Job? = null
                            var totalSinglePanPx = 0f
                            val startNorm = MapGridEngine.screenToBoard(
                                sx = down.position.x,
                                sy = down.position.y,
                                viewportW = vw,
                                viewportH = vh,
                                boardAspect = ar,
                                transform = viewportTransform,
                            )

                            val erasedDuringDrag = HashSet<String>()
                            var workingStroke: VectorStroke? = null
                            if (activeToolAtStart == MapTool.POINTER) {
                                localPointerNorm = startNorm
                                latestActions.onLocalPointerMove(startNorm, true)
                                longPressJob = pointerScope.launch {
                                    delay(420L)
                                    if (!multiTouchStarted && !movedPastSlop) {
                                        longPressFired = true
                                        latestActions.onEmitPing(startNorm)
                                    }
                                }
                            } else if (activeToolAtStart.isDrawingTool) {
                                val kind = when (activeToolAtStart) {
                                    MapTool.FREEHAND -> StrokeKind.FREEHAND
                                    MapTool.LINE -> StrokeKind.LINE
                                    MapTool.CIRCLE_AOE -> StrokeKind.CIRCLE_AOE
                                    MapTool.CONE_AOE -> StrokeKind.CONE_AOE
                                    else -> StrokeKind.FREEHAND
                                }
                                val initialPt = if ((kind == StrokeKind.LINE || kind == StrokeKind.CIRCLE_AOE || kind == StrokeKind.CONE_AOE) &&
                                    stateAtStart.snapToGrid
                                ) {
                                    MapGridEngine.snapToGridPoint(startNorm, stateAtStart.gridSpec)
                                } else {
                                    NormalizedPoint(startNorm.x.coerceIn(0f, 1f), startNorm.y.coerceIn(0f, 1f))
                                }
                                workingStroke = VectorStroke(
                                    id = UUID.randomUUID().toString(),
                                    authorPeerId = latestLocalPeerId ?: "local",
                                    kind = kind,
                                    colorArgb = stateAtStart.selectedColorArgb,
                                    widthNorm = stateAtStart.strokeWidthNorm,
                                    points = listOf(initialPt),
                                    createdAtMs = System.currentTimeMillis(),
                                )
                                draftStroke = workingStroke
                                draftReadout = null
                            } else if (activeToolAtStart == MapTool.ERASER) {
                                eraserCursorNorm = startNorm
                                val hit = MapWhiteboardEngine.hitTestStroke(
                                    pt = startNorm,
                                    strokes = stateAtStart.strokes,
                                    boardAspect = ar,
                                    filter = { s ->
                                        MapWhiteboardEngine.canEraseStroke(
                                            stroke = s,
                                            inRoom = latestInRoom,
                                            localPeerId = latestLocalPeerId,
                                            localRole = latestLocalRole,
                                            allowPlayersToDraw = latestAllowPlayers,
                                        )
                                    },
                                )
                                if (hit != null && erasedDuringDrag.add(hit.id)) {
                                    latestActions.onEraseStroke(hit.id)
                                }
                            }

                            var lastPos = down.position
                            while (true) {
                                val event = awaitPointerEvent()
                                val pressed = event.changes.filter { it.pressed }
                                if (pressed.isEmpty()) break

                                if (pressed.size >= 2) {
                                    multiTouchStarted = true
                                    longPressJob?.cancel()
                                    workingStroke = null
                                    draftStroke = null
                                    draftReadout = null
                                    eraserCursorNorm = null
                                    if (localPointerNorm != null) {
                                        localPointerNorm = null
                                        latestActions.onLocalPointerMove(startNorm, false)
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
                                        boardAspect = latestBoardAspect,
                                    )
                                    event.changes.forEach { it.consume() }
                                } else if (!multiTouchStarted) {
                                    val change = pressed.first()
                                    val delta = change.position - lastPos
                                    totalSinglePanPx += hypot(delta.x.toDouble(), delta.y.toDouble()).toFloat()
                                    if (totalSinglePanPx >= 14f && !movedPastSlop) {
                                        movedPastSlop = true
                                        longPressJob?.cancel()
                                    }
                                    lastPos = change.position

                                    val curVw = viewportSize.width.toFloat().coerceAtLeast(1f)
                                    val curVh = viewportSize.height.toFloat().coerceAtLeast(1f)
                                    val curAr = latestBoardAspect
                                    val curNorm = MapGridEngine.screenToBoard(
                                        sx = change.position.x,
                                        sy = change.position.y,
                                        viewportW = curVw,
                                        viewportH = curVh,
                                        boardAspect = curAr,
                                        transform = viewportTransform,
                                    )

                                    when (activeToolAtStart) {
                                        MapTool.POINTER -> {
                                            localPointerNorm = curNorm
                                            latestActions.onLocalPointerMove(curNorm, true)
                                            change.consume()
                                        }
                                        MapTool.FREEHAND -> {
                                            val curStroke = workingStroke
                                            if (curStroke != null) {
                                                val updatedPts = MapWhiteboardEngine.appendFreehandPoint(curStroke.points, curNorm)
                                                if (updatedPts !== curStroke.points) {
                                                    val nextStroke = curStroke.copy(points = updatedPts)
                                                    workingStroke = nextStroke
                                                    draftStroke = nextStroke
                                                }
                                            }
                                            change.consume()
                                        }
                                        MapTool.LINE -> {
                                            val curStroke = workingStroke
                                            if (curStroke != null && curStroke.points.isNotEmpty()) {
                                                val anchor = curStroke.points.first()
                                                val snappedPts = MapWhiteboardEngine.buildWallLinePoints(
                                                    start = anchor,
                                                    end = curNorm,
                                                    spec = latestCanvasState.gridSpec,
                                                    snapToGrid = latestCanvasState.snapToGrid,
                                                )
                                                val nextStroke = curStroke.copy(points = snappedPts)
                                                workingStroke = nextStroke
                                                draftStroke = nextStroke
                                                val cells = MapWhiteboardEngine.distanceInCells(
                                                    snappedPts.first(),
                                                    snappedPts.last(),
                                                    latestCanvasState.gridSpec,
                                                    latestCanvasState.backgroundMode,
                                                    camAr,
                                                )
                                                draftReadout = "Wall · ${MapWhiteboardEngine.formatDistanceReadout(cells, latestCanvasState.gridSpec)}"
                                            }
                                            change.consume()
                                        }
                                        MapTool.CIRCLE_AOE -> {
                                            val curStroke = workingStroke
                                            if (curStroke != null && curStroke.points.isNotEmpty()) {
                                                val center = curStroke.points.first()
                                                val edge = if (latestCanvasState.snapToGrid) {
                                                    MapGridEngine.snapToGridPoint(curNorm, latestCanvasState.gridSpec)
                                                } else {
                                                    NormalizedPoint(curNorm.x.coerceIn(0f, 1f), curNorm.y.coerceIn(0f, 1f))
                                                }
                                                val nextStroke = curStroke.copy(points = listOf(center, edge))
                                                workingStroke = nextStroke
                                                draftStroke = nextStroke
                                                val cells = MapWhiteboardEngine.circleRadiusCells(
                                                    center,
                                                    edge,
                                                    latestCanvasState.gridSpec,
                                                    latestCanvasState.backgroundMode,
                                                    camAr,
                                                )
                                                draftReadout = "Radius · ${MapWhiteboardEngine.formatDistanceReadout(cells, latestCanvasState.gridSpec)}"
                                            }
                                            change.consume()
                                        }
                                        MapTool.CONE_AOE -> {
                                            val curStroke = workingStroke
                                            if (curStroke != null && curStroke.points.isNotEmpty()) {
                                                val apex = curStroke.points.first()
                                                val aim = if (latestCanvasState.snapToGrid) {
                                                    MapGridEngine.snapToGridPoint(curNorm, latestCanvasState.gridSpec)
                                                } else {
                                                    NormalizedPoint(curNorm.x.coerceIn(0f, 1f), curNorm.y.coerceIn(0f, 1f))
                                                }
                                                val coneVerts = MapWhiteboardEngine.buildConeVertices(
                                                    apex = apex,
                                                    aim = aim,
                                                    boardAspect = curAr,
                                                )
                                                val nextStroke = curStroke.copy(points = coneVerts)
                                                workingStroke = nextStroke
                                                draftStroke = nextStroke
                                                val cells = MapWhiteboardEngine.coneLengthCells(
                                                    apex,
                                                    aim,
                                                    latestCanvasState.gridSpec,
                                                    latestCanvasState.backgroundMode,
                                                    camAr,
                                                )
                                                draftReadout = "Cone · ${MapWhiteboardEngine.formatDistanceReadout(cells, latestCanvasState.gridSpec)}"
                                            }
                                            change.consume()
                                        }
                                        MapTool.ERASER -> {
                                            eraserCursorNorm = curNorm
                                            val curState = latestCanvasState
                                            val hit = MapWhiteboardEngine.hitTestStroke(
                                                pt = curNorm,
                                                strokes = curState.strokes,
                                                boardAspect = curAr,
                                                filter = { s ->
                                                    s.id !in erasedDuringDrag && MapWhiteboardEngine.canEraseStroke(
                                                        stroke = s,
                                                        inRoom = latestInRoom,
                                                        localPeerId = latestLocalPeerId,
                                                        localRole = latestLocalRole,
                                                        allowPlayersToDraw = latestAllowPlayers,
                                                    )
                                                },
                                            )
                                            if (hit != null && erasedDuringDrag.add(hit.id)) {
                                                latestActions.onEraseStroke(hit.id)
                                            }
                                            change.consume()
                                        }
                                    }
                                }
                            }

                            longPressJob?.cancel()
                            if (!multiTouchStarted) {
                                if (activeToolAtStart == MapTool.POINTER) {
                                    if (latestSpaceHold) {
                                        latestActions.onLocalPointerMove(startNorm, true)
                                    } else {
                                        latestActions.onLocalPointerMove(startNorm, false)
                                    }
                                    if (totalSinglePanPx < 12f && !longPressFired) {
                                        if (latestSpaceHold) {
                                            latestActions.onEmitPing(startNorm)
                                        } else {
                                            val now = System.currentTimeMillis()
                                            val distFromPrevTap = hypot(
                                                (down.position.x - lastTapPos.x).toDouble(),
                                                (down.position.y - lastTapPos.y).toDouble(),
                                            ).toFloat()
                                            if ((now - lastTapMs) <= 320L && distFromPrevTap <= 40f) {
                                                lastTapMs = 0L
                                                latestActions.onEmitPing(startNorm)
                                            } else {
                                                lastTapMs = now
                                                lastTapPos = down.position
                                                latestActions.onSelectCell(
                                                    MapGridEngine.hitTestCell(startNorm, latestCanvasState.gridSpec),
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    val completed = workingStroke
                                    if (completed != null) {
                                        val valid = when (completed.kind) {
                                            StrokeKind.FREEHAND -> completed.points.isNotEmpty()
                                            StrokeKind.LINE -> completed.points.size >= 2 &&
                                                hypot(
                                                    (completed.points.last().x - completed.points.first().x).toDouble(),
                                                    (completed.points.last().y - completed.points.first().y).toDouble(),
                                                ) > 0.004
                                            StrokeKind.CIRCLE_AOE -> completed.points.size >= 2 &&
                                                hypot(
                                                    (completed.points.last().x - completed.points.first().x).toDouble(),
                                                    (completed.points.last().y - completed.points.first().y).toDouble(),
                                                ) > 0.004
                                            StrokeKind.CONE_AOE -> completed.points.size >= 3 &&
                                                hypot(
                                                    (completed.points[1].x - completed.points[0].x).toDouble(),
                                                    (completed.points[1].y - completed.points[0].y).toDouble(),
                                                ) > 0.004
                                        }
                                        if (valid) {
                                            latestActions.onCommitStroke(completed)
                                        }
                                    }
                                }
                            }
                            draftStroke = null
                            draftReadout = null
                            eraserCursorNorm = null
                            if (!latestSpaceHold) {
                                localPointerNorm = null
                            }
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

                    // Single cached offscreen blit for all committed vector strokes
                    drawImage(
                        image = inkCacheBitmap,
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(cacheW, cacheH),
                        dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
                        dstSize = IntSize(rect.width.roundToInt().coerceAtLeast(1), rect.height.roundToInt().coerceAtLeast(1)),
                    )

                    // Live draft stroke overlay
                    draftStroke?.let { drawVectorStroke(rect, it) }

                    // Translucent eraser reticle when dragging with Eraser
                    eraserCursorNorm?.let { pt ->
                        val cPx = Offset(rect.left + pt.x * rect.width, rect.top + pt.y * rect.height)
                        val rPx = (0.02f * rect.height).coerceIn(10f, 28f)
                        drawCircle(
                            color = Color.White.copy(alpha = 0.28f),
                            radius = rPx,
                            center = cPx,
                        )
                        drawCircle(
                            color = Color(0xFFEF4444),
                            radius = rPx,
                            center = cPx,
                            style = Stroke(width = 1.5.dp.toPx()),
                        )
                    }

                    // Active 1.8 s expanding ping ripples
                    for (ping in canvasState.activePings) {
                        val age = (animNowMs - ping.createdAtMs).coerceIn(0L, MapSyncChannel.PING_DURATION_MS)
                        val p = age.toFloat() / MapSyncChannel.PING_DURATION_MS.toFloat()
                        val cPx = Offset(rect.left + ping.x * rect.width, rect.top + ping.y * rect.height)
                        val pingColor = Color(ping.colorArgb)
                        val outerR = (8.dp + 44.dp * p).toPx()
                        drawCircle(
                            color = pingColor.copy(alpha = (1f - p) * 0.85f),
                            radius = outerR,
                            center = cPx,
                            style = Stroke(width = 2.8.dp.toPx()),
                        )
                        if (p > 0.15f) {
                            val p2 = ((p - 0.15f) / 0.85f).coerceIn(0f, 1f)
                            drawCircle(
                                color = pingColor.copy(alpha = (1f - p2) * 0.55f),
                                radius = (6.dp + 32.dp * p2).toPx(),
                                center = cPx,
                                style = Stroke(width = 2.dp.toPx()),
                            )
                        }
                        drawCircle(
                            color = pingColor.copy(alpha = (1f - p * 0.7f)),
                            radius = 5.dp.toPx(),
                            center = cPx,
                        )
                    }

                    // Local + remote live colored laser pointers
                    localPointerNorm?.let { pt ->
                        val cPx = Offset(rect.left + pt.x * rect.width, rect.top + pt.y * rect.height)
                        val c = Color(PeerColorPalette.colorForPeer(localPeerId ?: "local"))
                        drawCircle(color = c.copy(alpha = 0.28f), radius = 15.dp.toPx(), center = cPx)
                        drawCircle(color = c, radius = 6.dp.toPx(), center = cPx)
                        drawCircle(color = Color.White, radius = 2.5.dp.toPx(), center = cPx)
                    }
                    for (remote in canvasState.remotePointers.values) {
                        val cPx = Offset(rect.left + remote.x * rect.width, rect.top + remote.y * rect.height)
                        val c = Color(remote.colorArgb)
                        drawCircle(color = c.copy(alpha = 0.28f), radius = 16.dp.toPx(), center = cPx)
                        drawCircle(color = c, radius = 6.5.dp.toPx(), center = cPx)
                        drawCircle(color = Color.White, radius = 2.5.dp.toPx(), center = cPx)
                    }
                }

                // Floating player name labels next to remote pointers and active pings
                val labelBoardRect = MapGridEngine.transformedBoardRect(
                    viewportW = viewportSize.width.toFloat().coerceAtLeast(1f),
                    viewportH = viewportSize.height.toFloat().coerceAtLeast(1f),
                    boardAspect = boardAspect,
                    transform = viewportTransform,
                )
                for (remote in canvasState.remotePointers.values) {
                    val lx = (labelBoardRect.left + remote.x * labelBoardRect.width + 12f)
                        .roundToInt()
                        .coerceIn(4, (viewportSize.width - 96).coerceAtLeast(4))
                    val ly = (labelBoardRect.top + remote.y * labelBoardRect.height - 24f)
                        .roundToInt()
                        .coerceIn(4, (viewportSize.height - 24).coerceAtLeast(4))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color(remote.colorArgb).copy(alpha = 0.92f),
                        modifier = Modifier.offset { IntOffset(lx, ly) },
                    ) {
                        Text(
                            text = remote.displayName,
                            color = Color.White,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                for (ping in canvasState.activePings) {
                    val lx = (labelBoardRect.left + ping.x * labelBoardRect.width + 12f)
                        .roundToInt()
                        .coerceIn(4, (viewportSize.width - 96).coerceAtLeast(4))
                    val ly = (labelBoardRect.top + ping.y * labelBoardRect.height + 6f)
                        .roundToInt()
                        .coerceIn(4, (viewportSize.height - 24).coerceAtLeast(4))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color.Black.copy(alpha = 0.78f),
                        border = BorderStroke(1.dp, Color(ping.colorArgb)),
                        modifier = Modifier.offset { IntOffset(lx, ly) },
                    ) {
                        Text(
                            text = "${ping.displayName} ping",
                            color = Color.White,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }

                if (canvasState.backgroundMode == MapBackgroundMode.CAMERA_FEED && cameraBitmap == null) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = mapCamError ?: when {
                                isViewingRemoteMapCam -> "Connecting to ${remoteBroadcasterName ?: "Room"}'s Map Cam…"
                                mapCamRunning -> "Starting overhead Map Camera…"
                                inRoom -> "No Map Cam Shared Yet"
                                else -> "Map Camera Off"
                            },
                            color = if (mapCamError != null) Color(0xFFFCA5A5) else Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = when {
                                isViewingRemoteMapCam -> "Waiting for live overhead video stream from the broadcaster."
                                mapCamRunning -> "Waiting for first video frame — pick a different camera or tap Refresh."
                                inRoom -> "Share your camera as the room's shared tabletop feed."
                                else -> "Open your Map Camera to view your tabletop and calibrate keystone corners."
                            },
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 11.sp,
                        )
                        if (!isViewingRemoteMapCam) {
                            Button(
                                onClick = if (mapCamRunning) onRefreshCameras else onLaunchMapCamera,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = palette.accentBlue,
                                    contentColor = Color.White,
                                ),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                Icon(
                                    imageVector = if (mapCamRunning) Icons.Rounded.Refresh else Icons.Rounded.Videocam,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = when {
                                        mapCamRunning -> "Refresh Cameras"
                                        inRoom -> "Share Map Cam"
                                        else -> "Open Map Camera"
                                    },
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }

                if (spaceHoldToPoint) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = palette.accentBlue.copy(alpha = 0.92f),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 8.dp),
                    ) {
                        Text(
                            text = "Space · Laser Pointer Active",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }

                // Live AoE / Wall distance readout HUD
                draftReadout?.let { readout ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color.Black.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp),
                    ) {
                        Text(
                            text = readout,
                            color = Color.White,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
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

            canvasState.lastExportStatus?.let { status ->
                Text(
                    text = status,
                    fontSize = 11.sp,
                    color = palette.emeraldText,
                )
            }
        }
    }
}

private fun toolIcon(tool: MapTool): ImageVector = when (tool) {
    MapTool.POINTER -> Icons.Rounded.TouchApp
    MapTool.FREEHAND -> Icons.Rounded.Edit
    MapTool.LINE -> Icons.Rounded.Straighten
    MapTool.CIRCLE_AOE -> Icons.Rounded.RadioButtonUnchecked
    MapTool.CONE_AOE -> Icons.Rounded.ChangeHistory
    MapTool.ERASER -> Icons.Rounded.CleaningServices
}

private fun DrawScope.drawVectorStroke(rect: BoardRect, stroke: VectorStroke) {
    if (stroke.points.isEmpty()) return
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
