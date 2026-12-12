package com.tabletalk.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Rotate90DegreesCw
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tabletalk.app.model.PeerRole
import com.tabletalk.app.model.VoipMeshUiState
import com.tabletalk.app.network.VideoFrameSnapshot
import com.tabletalk.app.ui.theme.LocalTableTonePalette
import com.tabletalk.app.vision.AspectRatioPreset
import com.tabletalk.app.vision.CameraDeviceOption
import com.tabletalk.app.vision.HomographySolver
import com.tabletalk.app.vision.MapCamCalibrationConfig
import com.tabletalk.app.vision.Point2f
import com.tabletalk.app.vision.QuadCorners
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Interactive 4-corner Crop + Keystone Calibration UI with `2.5x` draggable corner loupe,
 * projective alignment grid preview, aspect-ratio presets, 90 deg rotation, AE/AF lock,
 * FPS selector, and per-camera preset save.
 */
@Composable
fun MapCamCalibrationOverlay(
    config: MapCamCalibrationConfig,
    availableCameras: List<CameraDeviceOption>,
    savedPresetKeys: Set<String>,
    rawSnapshot: VideoFrameSnapshot?,
    deskewedSnapshot: VideoFrameSnapshot?,
    frameToImageBitmap: (VideoFrameSnapshot) -> ImageBitmap?,
    onUpdateConfig: (MapCamCalibrationConfig) -> Unit,
    onSelectCamera: (String) -> Unit,
    onSavePreset: () -> Unit,
    onDone: () -> Unit,
    onRefreshCameras: () -> Unit = {},
    onPreviewBounds: ((Float, Float, Float, Float) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    var previewDeskewed by remember { mutableStateOf(false) }
    var activeCornerIdx by remember { mutableIntStateOf(-1) }
    var justSaved by remember(config.cameraId) { mutableStateOf(false) }
    var canvasSizePx by remember { mutableStateOf(IntSize(640, 360)) }

    val activeSnap = if (previewDeskewed) deskewedSnapshot ?: rawSnapshot else rawSnapshot
    val activeBitmap = remember(activeSnap) { activeSnap?.let(frameToImageBitmap) }
    val clampedQuad = remember(config.corners) {
        HomographySolver.orderAndClampConvex(config.corners, minMargin = 0.01f)
    }
    val latestConfig by rememberUpdatedState(config)
    val latestQuad by rememberUpdatedState(clampedQuad)
    val latestOnUpdateConfig by rememberUpdatedState(onUpdateConfig)

    val aspectOptions = remember {
        listOf(
            AspectRatioPreset.FREE,
            AspectRatioPreset.WIDESCREEN_16_9,
            AspectRatioPreset.TABLE_4_3,
            AspectRatioPreset.SQUARE_1_1,
        )
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = palette.cardBg,
        border = BorderStroke(1.5.dp, palette.accentBlue.copy(alpha = 0.45f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Crop,
                        contentDescription = null,
                        tint = palette.accentBlue,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Top-Down Map Keystone",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                    )
                }
                SegmentedSelector(
                    options = listOf(false, true),
                    selected = previewDeskewed,
                    labelProvider = { if (it) "Deskewed" else "Calibrate Raw" },
                    onSelect = { previewDeskewed = it },
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Cameraswitch,
                            contentDescription = null,
                            tint = palette.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Detected Cameras (${availableCameras.size})",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textSecondary,
                        )
                    }
                    OutlinedButton(
                        onClick = onRefreshCameras,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(13.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Refresh", fontSize = 10.sp)
                    }
                }
                if (availableCameras.isEmpty()) {
                    Text(
                        text = "No cameras detected — connect a webcam and tap Refresh.",
                        fontSize = 11.sp,
                        color = palette.rosePrimary,
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        for (cam in availableCameras) {
                            FilterChip(
                                selected = cam.id == config.cameraId,
                                onClick = { onSelectCamera(cam.id) },
                                label = {
                                    val hasPreset = savedPresetKeys.contains(cam.id)
                                    val virtualSuffix = if (cam.isVirtual) " · Virtual" else ""
                                    val presetSuffix = if (hasPreset) " ★" else ""
                                    Text(
                                        text = "${cam.label}$virtualSuffix$presetSuffix",
                                        fontSize = 11.sp,
                                    )
                                },
                            )
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color(0xFF0B1220), RoundedCornerShape(12.dp))
                    .onGloballyPositioned { coords ->
                        val b = coords.boundsInRoot()
                        onPreviewBounds?.invoke(b.left, b.top, b.right, b.bottom)
                    }
                    .onSizeChanged { canvasSizePx = it },
            ) {
                if (activeBitmap != null) {
                    Image(
                        bitmap = activeBitmap,
                        contentDescription = if (previewDeskewed) "Deskewed map preview" else "Raw overhead camera",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val cols = 8
                        val rows = 5
                        val dash = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
                        for (c in 1 until cols) {
                            val x = size.width * c / cols
                            drawLine(
                                color = Color.White.copy(alpha = 0.14f),
                                start = Offset(x, 0f),
                                end = Offset(x, size.height),
                                strokeWidth = 1f,
                                pathEffect = dash,
                            )
                        }
                        for (r in 1 until rows) {
                            val y = size.height * r / rows
                            drawLine(
                                color = Color.White.copy(alpha = 0.14f),
                                start = Offset(0f, y),
                                end = Offset(size.width, y),
                                strokeWidth = 1f,
                                pathEffect = dash,
                            )
                        }
                    }
                    Text(
                        text = "Waiting for camera frame · Drag the 4 corners onto mat edges",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 11.sp,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 16.dp),
                    )
                }

                if (!previewDeskewed) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val w = size.width.toFloat().coerceAtLeast(1f)
                                    val h = size.height.toFloat().coerceAtLeast(1f)
                                    val pts = latestQuad.asList().map { Offset(it.x * w, it.y * h) }
                                    val hitRadiusPx = max(44.dp.toPx(), 48f)
                                    var bestIdx = -1
                                    var bestDist = hitRadiusPx
                                    for (idx in pts.indices) {
                                        val d = hypot(
                                            (pts[idx].x - down.position.x).toDouble(),
                                            (pts[idx].y - down.position.y).toDouble(),
                                        ).toFloat()
                                        if (d < bestDist) {
                                            bestDist = d
                                            bestIdx = idx
                                        }
                                    }
                                    if (bestIdx !in 0..3) return@awaitEachGesture

                                    down.consume()
                                    activeCornerIdx = bestIdx
                                    val grabOffset = pts[bestIdx] - down.position
                                    val pointerId = down.id
                                    try {
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                            if (!change.pressed) {
                                                change.consume()
                                                break
                                            }
                                            if (change.position != change.previousPosition) {
                                                val cw = size.width.toFloat().coerceAtLeast(1f)
                                                val ch = size.height.toFloat().coerceAtLeast(1f)
                                                val desiredPx = change.position + grabOffset
                                                val targetPt = Point2f(
                                                    x = (desiredPx.x / cw).coerceIn(0.01f, 0.99f),
                                                    y = (desiredPx.y / ch).coerceIn(0.01f, 0.99f),
                                                )
                                                val nextQuad = HomographySolver.moveCornerKeepingConvex(
                                                    quad = latestQuad,
                                                    cornerIndex = bestIdx,
                                                    target = targetPt,
                                                    minMargin = 0.01f,
                                                )
                                                justSaved = false
                                                latestOnUpdateConfig(latestConfig.copy(corners = nextQuad))
                                                change.consume()
                                            }
                                        }
                                    } finally {
                                        activeCornerIdx = -1
                                    }
                                }
                            },
                    ) {
                        val ptsPx = clampedQuad.asList().map { Offset(it.x * size.width, it.y * size.height) }

                        // Projective inner 3x3 grid inside selected quad
                        val unitToQuad = HomographySolver.solve(
                            src = listOf(Point2f(0f, 0f), Point2f(1f, 0f), Point2f(1f, 1f), Point2f(0f, 1f)),
                            dst = clampedQuad.asList(),
                        )
                        if (unitToQuad != null) {
                            for (step in 1..2) {
                                val t = step / 3f
                                val topP = unitToQuad.mapPoint(Point2f(t, 0f))
                                val botP = unitToQuad.mapPoint(Point2f(t, 1f))
                                drawLine(
                                    color = Color(0xFF2DD4BF).copy(alpha = 0.45f),
                                    start = Offset(topP.x * size.width, topP.y * size.height),
                                    end = Offset(botP.x * size.width, botP.y * size.height),
                                    strokeWidth = 1.5f,
                                )
                                val leftP = unitToQuad.mapPoint(Point2f(0f, t))
                                val rightP = unitToQuad.mapPoint(Point2f(1f, t))
                                drawLine(
                                    color = Color(0xFF2DD4BF).copy(alpha = 0.45f),
                                    start = Offset(leftP.x * size.width, leftP.y * size.height),
                                    end = Offset(rightP.x * size.width, rightP.y * size.height),
                                    strokeWidth = 1.5f,
                                )
                            }
                        }

                        // Outer quad perimeter
                        val quadPath = Path().apply {
                            moveTo(ptsPx[0].x, ptsPx[0].y)
                            lineTo(ptsPx[1].x, ptsPx[1].y)
                            lineTo(ptsPx[2].x, ptsPx[2].y)
                            lineTo(ptsPx[3].x, ptsPx[3].y)
                            close()
                        }
                        drawPath(
                            path = quadPath,
                            color = Color(0xFF14B8A6),
                            style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round),
                        )

                        // Corner handles with translucent touch-target ring
                        for (idx in ptsPx.indices) {
                            val isSelected = idx == activeCornerIdx
                            val radius = if (isSelected) 13.dp.toPx() else 10.dp.toPx()
                            drawCircle(
                                color = if (isSelected) {
                                    Color(0xFFF59E0B).copy(alpha = 0.28f)
                                } else {
                                    Color(0xFF14B8A6).copy(alpha = 0.22f)
                                },
                                radius = 22.dp.toPx(),
                                center = ptsPx[idx],
                            )
                            drawCircle(
                                color = if (isSelected) Color(0xFFF59E0B) else Color(0xFF14B8A6),
                                radius = radius,
                                center = ptsPx[idx],
                            )
                            drawCircle(
                                color = Color.White,
                                radius = radius,
                                center = ptsPx[idx],
                                style = Stroke(width = 2.dp.toPx()),
                            )
                        }

                        // 2.5x Loupe magnifier over active dragged corner
                        if (activeCornerIdx in 0..3) {
                            val cornerNorm = clampedQuad.asList()[activeCornerIdx]
                            val cornerPx = ptsPx[activeCornerIdx]
                            val loupeRadius = 44.dp.toPx()
                            val centerY = if (cornerPx.y > loupeRadius * 2.5f) {
                                cornerPx.y - loupeRadius * 1.9f
                            } else {
                                cornerPx.y + loupeRadius * 1.9f
                            }.coerceIn(loupeRadius + 8f, size.height - loupeRadius - 8f)
                            val centerX = cornerPx.x.coerceIn(loupeRadius + 8f, size.width - loupeRadius - 8f)
                            val loupeCenter = Offset(centerX, centerY)

                            val loupeClip = Path().apply {
                                addOval(Rect(center = loupeCenter, radius = loupeRadius))
                            }
                            clipPath(loupeClip) {
                                drawCircle(color = Color(0xFF0F172A), radius = loupeRadius, center = loupeCenter)
                                if (activeBitmap != null) {
                                    val srcW = (activeBitmap.width / 2.5f).roundToInt().coerceIn(8, activeBitmap.width)
                                    val srcH = (activeBitmap.height / 2.5f).roundToInt().coerceIn(8, activeBitmap.height)
                                    val cx = (cornerNorm.x * activeBitmap.width).roundToInt()
                                    val cy = (cornerNorm.y * activeBitmap.height).roundToInt()
                                    val srcLeft = (cx - srcW / 2).coerceIn(0, (activeBitmap.width - srcW).coerceAtLeast(0))
                                    val srcTop = (cy - srcH / 2).coerceIn(0, (activeBitmap.height - srcH).coerceAtLeast(0))
                                    val dstLeft = (loupeCenter.x - loupeRadius).roundToInt()
                                    val dstTop = (loupeCenter.y - loupeRadius).roundToInt()
                                    val dstDim = (loupeRadius * 2f).roundToInt().coerceAtLeast(1)
                                    drawImage(
                                        image = activeBitmap,
                                        srcOffset = IntOffset(srcLeft, srcTop),
                                        srcSize = IntSize(srcW, srcH),
                                        dstOffset = IntOffset(dstLeft, dstTop),
                                        dstSize = IntSize(dstDim, dstDim),
                                    )
                                }
                                drawLine(
                                    color = Color(0xFF2DD4BF),
                                    start = Offset(loupeCenter.x - loupeRadius, loupeCenter.y),
                                    end = Offset(loupeCenter.x + loupeRadius, loupeCenter.y),
                                    strokeWidth = 1.5f,
                                )
                                drawLine(
                                    color = Color(0xFF2DD4BF),
                                    start = Offset(loupeCenter.x, loupeCenter.y - loupeRadius),
                                    end = Offset(loupeCenter.x, loupeCenter.y + loupeRadius),
                                    strokeWidth = 1.5f,
                                )
                            }
                            drawCircle(
                                color = Color.White,
                                radius = loupeRadius,
                                center = loupeCenter,
                                style = Stroke(width = 2.5.dp.toPx()),
                            )
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Output Aspect Lock",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textSecondary,
                )
                SegmentedSelector(
                    options = aspectOptions,
                    selected = config.aspectPreset,
                    labelProvider = { it.label },
                    onSelect = { preset ->
                        justSaved = false
                        onUpdateConfig(config.copy(aspectPreset = preset))
                    },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = {
                        justSaved = false
                        onUpdateConfig(config.copy(quarterTurns = (config.quarterTurns + 1) % 4))
                    },
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Rounded.Rotate90DegreesCw, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(5.dp))
                    Text("${config.quarterTurns * 90}°", fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }

                Box(modifier = Modifier.weight(1f)) {
                    SegmentedSelector(
                        options = listOf(15, 20, 24),
                        selected = when {
                            config.targetFps <= 17 -> 15
                            config.targetFps >= 22 -> 24
                            else -> 20
                        },
                        labelProvider = { "$it fps" },
                        onSelect = { fps ->
                            justSaved = false
                            onUpdateConfig(config.copy(targetFps = fps))
                        },
                    )
                }

                OutlinedButton(
                    onClick = {
                        justSaved = false
                        onUpdateConfig(
                            config.copy(
                                corners = QuadCorners(),
                                quarterTurns = 0,
                                aspectPreset = AspectRatioPreset.WIDESCREEN_16_9,
                            ),
                        )
                    },
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Reset", fontSize = 11.sp)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Lock Focus & Exposure",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = palette.textPrimary,
                    )
                    Switch(
                        checked = config.focusExposureLocked,
                        onCheckedChange = { locked ->
                            justSaved = false
                            onUpdateConfig(config.copy(focusExposureLocked = locked))
                        },
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = {
                            onSavePreset()
                            justSaved = true
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = if (justSaved) Icons.Rounded.Check else Icons.Rounded.BookmarkAdded,
                            contentDescription = null,
                            tint = if (justSaved) palette.emeraldText else palette.accentBlue,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (justSaved) "Saved" else "Save Preset", fontSize = 11.sp)
                    }

                    Button(
                        onClick = onDone,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.accentBlue,
                            contentColor = Color.White,
                        ),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    ) {
                        Text("Done", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

/**
 * Live top-down deskewed `1080p` overhead Battlemap viewport + Dedicated Map-Cam tripod controls.
 */
@Composable
fun MapCamFeedCard(
    voipState: VoipMeshUiState,
    config: MapCamCalibrationConfig,
    calibrating: Boolean,
    videoFrames: Map<String, VideoFrameSnapshot>,
    frameToImageBitmap: (VideoFrameSnapshot) -> ImageBitmap?,
    onSetCalibrating: (Boolean) -> Unit,
    onToggleMapCamSharing: () -> Unit,
    onUpdateConfig: (MapCamCalibrationConfig) -> Unit,
    onLeaveDedicatedMapCam: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    val isDedicated = voipState.localRole == PeerRole.MAP_CAM
    val activeSnap = videoFrames["map_local"] ?: videoFrames["map"]
    val bitmap = remember(activeSnap) { activeSnap?.let(frameToImageBitmap) }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.surfaceMuted,
        border = BorderStroke(
            width = 1.dp,
            color = if (voipState.mapCamStreaming || bitmap != null) palette.accentBlue.copy(alpha = 0.45f) else palette.cardBorder,
        ),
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = if (isDedicated) "Overhead Map Cam (Tx)" else "Tabletop Map Camera",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                    )
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = palette.cardBg,
                        border = BorderStroke(1.dp, palette.cardBorder),
                    ) {
                        Text(
                            text = if (activeSnap != null) {
                                "${config.aspectPreset.label} · ${config.targetFps} fps"
                            } else {
                                "Standby"
                            },
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = palette.textSecondary,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = { onSetCalibrating(!calibrating) },
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Rounded.Crop, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (calibrating) "Hide Crop" else "Keystone", fontSize = 11.sp)
                    }

                    if (!isDedicated) {
                        OutlinedButton(
                            onClick = onToggleMapCamSharing,
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Icon(
                                imageVector = if (voipState.mapCamStreaming) Icons.Rounded.Videocam else Icons.Rounded.VideocamOff,
                                contentDescription = null,
                                tint = if (voipState.mapCamStreaming) palette.emeraldText else palette.textSecondary,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(if (voipState.mapCamStreaming) "Stop Map" else "Share Map", fontSize = 11.sp)
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color(0xFF0B1220), RoundedCornerShape(10.dp)),
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = "Live top-down Battlemap",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        text = if (isDedicated) {
                            "Streaming audio-muted 1080p overhead feed… Tap Keystone to align corners"
                        } else {
                            "Waiting for peer overhead map feed (up to 1080p @ 24 fps)"
                        },
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 11.sp,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(16.dp),
                    )
                }
            }

            if (isDedicated) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Dim", fontSize = 11.sp, color = palette.textSecondary)
                            Spacer(modifier = Modifier.width(4.dp))
                            Switch(
                                checked = config.dimScreenWhenDedicated,
                                onCheckedChange = { onUpdateConfig(config.copy(dimScreenWhenDedicated = it)) },
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Landscape", fontSize = 11.sp, color = palette.textSecondary)
                            Spacer(modifier = Modifier.width(4.dp))
                            Switch(
                                checked = config.lockLandscape,
                                onCheckedChange = { onUpdateConfig(config.copy(lockLandscape = it)) },
                            )
                        }
                    }

                    OutlinedButton(
                        onClick = onLeaveDedicatedMapCam,
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text("Exit Map Cam", fontSize = 11.sp, color = palette.rosePrimary)
                    }
                }
            }
        }
    }
}
