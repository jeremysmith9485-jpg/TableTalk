package com.tabletalk.app.ui.screens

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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Crop
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Rotate90DegreesCw
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tabletalk.app.model.CharacterSheetDoc
import com.tabletalk.app.model.CharacterSheetLibrary
import com.tabletalk.app.model.CharacterSheetPage
import com.tabletalk.app.model.NotesWorkspaceState
import com.tabletalk.app.model.SavedZoomCrop
import com.tabletalk.app.model.SheetCanvasToolbarState
import com.tabletalk.app.model.SheetInkPage
import com.tabletalk.app.model.SheetNotesPaneMode
import com.tabletalk.app.model.SheetQuadDefaults
import com.tabletalk.app.model.SheetScannerDraft
import com.tabletalk.app.network.VideoFrameSnapshot
import com.tabletalk.app.ui.components.NotesWorkspace
import com.tabletalk.app.ui.components.NotesWorkspaceActions
import com.tabletalk.app.ui.components.SegmentedSelector
import com.tabletalk.app.ui.components.SheetCanvasActions
import com.tabletalk.app.ui.components.SheetCanvasView
import com.tabletalk.app.ui.theme.LocalTableTonePalette
import com.tabletalk.app.vision.AspectRatioPreset
import com.tabletalk.app.vision.DocumentEnhanceMode
import com.tabletalk.app.vision.HomographySolver
import com.tabletalk.app.vision.Point2f
import com.tabletalk.app.vision.QuadCorners
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Callbacks bridging [SheetScannerSection] to platform storage, PDF/photo importers,
 * camera capture, and ARGB keystone flattening.
 */
data class SheetScannerActions(
    val onCreateCharacter: (name: String, subtitle: String) -> Unit = { _, _ -> },
    val onRenameCharacter: (characterId: String, name: String) -> Unit = { _, _ -> },
    val onDeleteCharacter: (characterId: String) -> Unit = {},
    val onSelectCharacter: (characterId: String) -> Unit = {},
    val onSelectPage: (characterId: String, pageId: String) -> Unit = { _, _ -> },
    val onReorderPage: (characterId: String, fromIndex: Int, toIndex: Int) -> Unit = { _, _, _ -> },
    val onDeletePage: (characterId: String, pageId: String) -> Unit = { _, _ -> },
    val onSetLiveCameraOpen: (Boolean) -> Unit = {},
    val onCaptureLiveCameraFrame: () -> Unit = {},
    val onRequestImportPhotoOrPdf: () -> Unit = {},
    val onUpdateDraft: (SheetScannerDraft) -> Unit = {},
    val onCommitDraftPage: () -> Unit = {},
    val onSkipDraftPage: () -> Unit = {},
    val onCancelDraft: () -> Unit = {},
)

/**
 * Multi-page Character Sheet Scanner & Dossier Vault:
 * - Multi-character manager + multi-page reordering & persistent flattened PNG pages
 * - Live camera viewfinder + multi-page PDF / photo import
 * - Interactive 4-corner keystone editor with 2.5x loupes, 90° rotation, and Document Enhance filters
 */
@Composable
fun SheetScannerSection(
    library: CharacterSheetLibrary,
    scannerDraft: SheetScannerDraft?,
    draftPreviewFrame: VideoFrameSnapshot?,
    liveCameraOpen: Boolean,
    liveCameraFrame: VideoFrameSnapshot?,
    isProcessing: Boolean,
    actions: SheetScannerActions,
    frameToImageBitmap: (VideoFrameSnapshot) -> ImageBitmap?,
    loadPageImageBitmap: (characterId: String, page: CharacterSheetPage) -> ImageBitmap?,
    activeInkPage: SheetInkPage = SheetInkPage(""),
    sheetToolbarState: SheetCanvasToolbarState = SheetCanvasToolbarState(),
    sheetCanvasActions: SheetCanvasActions = SheetCanvasActions(),
    useSplitView: Boolean = false,
    notesState: NotesWorkspaceState = NotesWorkspaceState(),
    notesActions: NotesWorkspaceActions = NotesWorkspaceActions(),
    onPinMiniSheet: (SavedZoomCrop) -> Unit = {},
    restoredZoomCrop: SavedZoomCrop? = null,
    restoredZoomCropSeq: Int = 0,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    var showCreateDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<CharacterSheetDoc?>(null) }
    var compactPaneMode by rememberSaveable { mutableStateOf(SheetNotesPaneMode.SHEET) }

    val sheetColumnContent: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (scannerDraft != null) {
                ScannerKeystoneEditorCard(
                    draft = scannerDraft,
                    previewFrame = draftPreviewFrame,
                    isProcessing = isProcessing,
                    frameToImageBitmap = frameToImageBitmap,
                    actions = actions,
                )
            } else {
                CharacterRosterCard(
                    library = library,
                    onSelectCharacter = actions.onSelectCharacter,
                    onOpenCreate = { showCreateDialog = true },
                    onOpenRename = { ch -> renameTarget = ch },
                    onDeleteCharacter = actions.onDeleteCharacter,
                )

                ImportActionsCard(
                    activeCharacter = library.activeCharacter,
                    liveCameraOpen = liveCameraOpen,
                    isProcessing = isProcessing,
                    statusMessage = library.statusMessage,
                    actions = actions,
                )

                if (liveCameraOpen) {
                    LiveSheetCameraCard(
                        liveCameraFrame = liveCameraFrame,
                        frameToImageBitmap = frameToImageBitmap,
                        onCapture = actions.onCaptureLiveCameraFrame,
                        onClose = { actions.onSetLiveCameraOpen(false) },
                    )
                }

                CharacterPagesCard(
                    activeCharacter = library.activeCharacter,
                    activePage = library.activePage,
                    activeInkPage = activeInkPage,
                    toolbarState = sheetToolbarState,
                    canvasActions = sheetCanvasActions,
                    loadPageImageBitmap = loadPageImageBitmap,
                    onSelectPage = actions.onSelectPage,
                    onReorderPage = actions.onReorderPage,
                    onDeletePage = actions.onDeletePage,
                    onAddPageCamera = { actions.onSetLiveCameraOpen(true) },
                    onAddPageImport = actions.onRequestImportPhotoOrPdf,
                    onPinMiniSheet = onPinMiniSheet,
                    restoredZoomCrop = restoredZoomCrop,
                    restoredZoomCropSeq = restoredZoomCropSeq,
                )
            }
        }
    }

    if (useSplitView) {
        Row(
            modifier = modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1.15f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
            ) {
                sheetColumnContent()
            }
            Column(
                modifier = Modifier
                    .weight(0.85f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState()),
            ) {
                NotesWorkspace(
                    state = notesState,
                    actions = notesActions,
                )
            }
        }
    } else {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Workspace",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textSecondary,
                )
                SegmentedSelector(
                    options = SheetNotesPaneMode.entries,
                    selected = compactPaneMode,
                    labelProvider = { it.label },
                    onSelect = { compactPaneMode = it },
                )
            }

            if (compactPaneMode == SheetNotesPaneMode.SHEET) {
                sheetColumnContent()
            } else {
                NotesWorkspace(
                    state = notesState,
                    actions = notesActions,
                )
            }
        }
    }

    if (showCreateDialog) {
        var nameInput by remember { mutableStateOf("") }
        var subtitleInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("New Character Sheet") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        label = { Text("Character Name") },
                        placeholder = { Text("e.g., Lyra Nightbreeze") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = subtitleInput,
                        onValueChange = { subtitleInput = it },
                        label = { Text("Class / Level / System (optional)") },
                        placeholder = { Text("e.g., Lv 7 Ranger · 5e") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        actions.onCreateCharacter(nameInput, subtitleInput)
                        showCreateDialog = false
                    },
                ) {
                    Text("Create")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    val editingChar = renameTarget
    if (editingChar != null) {
        var nameInput by remember(editingChar.id) { mutableStateOf(editingChar.characterName) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Character") },
            text = {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text("Character Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        actions.onRenameCharacter(editingChar.id, nameInput)
                        renameTarget = null
                    },
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    if (false) {
        // Guard against unused palette lint if conditional branches evolve.
        Spacer(modifier = Modifier.background(palette.cardBg))
    }
}

@Composable
private fun CharacterRosterCard(
    library: CharacterSheetLibrary,
    onSelectCharacter: (String) -> Unit,
    onOpenCreate: () -> Unit,
    onOpenRename: (CharacterSheetDoc) -> Unit,
    onDeleteCharacter: (String) -> Unit,
) {
    val palette = LocalTableTonePalette.current
    val active = library.activeCharacter

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = palette.cardBg,
        border = BorderStroke(1.dp, palette.cardBorder),
        modifier = Modifier.fillMaxWidth(),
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Description,
                        contentDescription = null,
                        tint = palette.accentBlue,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Character Sheets",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                    )
                }

                OutlinedButton(
                    onClick = onOpenCreate,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("New Character", fontSize = 12.sp)
                }
            }

            if (library.characters.isEmpty()) {
                Text(
                    text = "No characters yet. Create a character or scan/import a page to get started.",
                    fontSize = 12.sp,
                    color = palette.textSecondary,
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (ch in library.characters) {
                        val isSelected = ch.id == active?.id
                        FilterChip(
                            selected = isSelected,
                            onClick = { onSelectCharacter(ch.id) },
                            label = {
                                Text(
                                    text = "${ch.characterName} (${ch.pages.size}p)",
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        )
                    }
                }

                if (active != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = active.characterName,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = palette.textPrimary,
                            )
                            Text(
                                text = active.subtitle.ifBlank { "${active.pages.size} stored page(s)" },
                                fontSize = 11.sp,
                                color = palette.textSecondary,
                            )
                        }
                        Row {
                            IconButton(onClick = { onOpenRename(active) }) {
                                Icon(
                                    imageVector = Icons.Rounded.Edit,
                                    contentDescription = "Rename character",
                                    tint = palette.textSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            IconButton(onClick = { onDeleteCharacter(active.id) }) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Delete character",
                                    tint = palette.rosePrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ImportActionsCard(
    activeCharacter: CharacterSheetDoc?,
    liveCameraOpen: Boolean,
    isProcessing: Boolean,
    statusMessage: String?,
    actions: SheetScannerActions,
) {
    val palette = LocalTableTonePalette.current

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = palette.cardBg,
        border = BorderStroke(1.dp, palette.cardBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = if (activeCharacter != null) {
                    "Add Pages to ${activeCharacter.characterName}"
                } else {
                    "Scan or Import First Sheet"
                },
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = palette.textPrimary,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = { actions.onSetLiveCameraOpen(!liveCameraOpen) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (liveCameraOpen) palette.rosePrimary else palette.accentBlue,
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (liveCameraOpen) "Close Camera" else "Scan Camera", fontSize = 12.sp)
                }

                OutlinedButton(
                    onClick = actions.onRequestImportPhotoOrPdf,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Photo / PDF", fontSize = 12.sp)
                }
            }

            if (isProcessing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            if (!statusMessage.isNullOrBlank()) {
                Text(
                    text = statusMessage,
                    fontSize = 11.sp,
                    color = palette.emeraldText,
                )
            }
        }
    }
}

@Composable
private fun LiveSheetCameraCard(
    liveCameraFrame: VideoFrameSnapshot?,
    frameToImageBitmap: (VideoFrameSnapshot) -> ImageBitmap?,
    onCapture: () -> Unit,
    onClose: () -> Unit,
) {
    val palette = LocalTableTonePalette.current
    val camBitmap = remember(liveCameraFrame) { liveCameraFrame?.let(frameToImageBitmap) }
    val frameAspect = remember(liveCameraFrame) {
        if (liveCameraFrame != null && liveCameraFrame.height > 0) {
            (liveCameraFrame.width.toFloat() / liveCameraFrame.height.toFloat()).coerceIn(0.6f, 1.85f)
        } else {
            4f / 3f
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = palette.cardBg,
        border = BorderStroke(1.5.dp, palette.accentBlue.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Live Sheet Camera",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = palette.textPrimary,
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(frameAspect)
                    .background(Color(0xFF0B1220), RoundedCornerShape(12.dp)),
            ) {
                if (camBitmap != null) {
                    Image(
                        bitmap = camBitmap,
                        contentDescription = "Live character sheet camera viewfinder",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                    // Subtle page framing guide
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val padX = size.width * 0.06f
                        val padY = size.height * 0.06f
                        drawRect(
                            color = Color(0xFF2DD4BF).copy(alpha = 0.55f),
                            topLeft = Offset(padX, padY),
                            size = androidx.compose.ui.geometry.Size(
                                size.width - padX * 2f,
                                size.height - padY * 2f,
                            ),
                            style = Stroke(width = 2.dp.toPx()),
                        )
                    }
                } else {
                    Text(
                        text = "Waiting for camera frame… Ensure camera permission is granted, or use Photo / PDF.",
                        fontSize = 12.sp,
                        color = Color.White.copy(alpha = 0.78f),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(18.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onCapture,
                    enabled = liveCameraFrame != null,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accentBlue,
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Capture Page", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }

                OutlinedButton(
                    onClick = onClose,
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text("Cancel", fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun ScannerKeystoneEditorCard(
    draft: SheetScannerDraft,
    previewFrame: VideoFrameSnapshot?,
    isProcessing: Boolean,
    frameToImageBitmap: (VideoFrameSnapshot) -> ImageBitmap?,
    actions: SheetScannerActions,
) {
    val palette = LocalTableTonePalette.current
    var activeCornerIdx by remember { mutableIntStateOf(-1) }

    val activeSnap = if (draft.previewFlattened) (previewFrame ?: draft.sourceFrame) else draft.sourceFrame
    val activeBitmap = remember(activeSnap) { frameToImageBitmap(activeSnap) }
    val clampedQuad = remember(draft.corners) {
        HomographySolver.orderAndClampConvex(draft.corners, minMargin = 0.005f)
    }
    val latestDraft by rememberUpdatedState(draft)
    val latestQuad by rememberUpdatedState(clampedQuad)
    val latestOnUpdateDraft by rememberUpdatedState(actions.onUpdateDraft)

    val canvasAspect = remember(activeSnap) {
        if (activeSnap.height > 0) {
            (activeSnap.width.toFloat() / activeSnap.height.toFloat()).coerceIn(0.55f, 1.85f)
        } else {
            8.5f / 11f
        }
    }

    val aspectOptions = remember {
        listOf(
            AspectRatioPreset.LETTER_PORTRAIT,
            AspectRatioPreset.A4_PORTRAIT,
            AspectRatioPreset.FREE,
        )
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = palette.cardBg,
        border = BorderStroke(1.5.dp, palette.accentBlue.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth(),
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
                Column(modifier = Modifier.weight(1f)) {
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
                            text = draft.sourceLabel,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (draft.totalBatchCount > 1) {
                        Text(
                            text = "Import ${draft.batchIndex} of ${draft.totalBatchCount} · ${draft.pendingQueue.size} remaining",
                            fontSize = 11.sp,
                            color = palette.textSecondary,
                        )
                    }
                }

                SegmentedSelector(
                    options = listOf(false, true),
                    selected = draft.previewFlattened,
                    labelProvider = { if (it) "Flattened" else "Edit Corners" },
                    onSelect = { actions.onUpdateDraft(draft.copy(previewFlattened = it)) },
                )
            }

            if (isProcessing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .aspectRatio(canvasAspect)
                    .background(Color(0xFF0B1220), RoundedCornerShape(12.dp)),
            ) {
                if (activeBitmap != null) {
                    Image(
                        bitmap = activeBitmap,
                        contentDescription = if (draft.previewFlattened) "Flattened sheet preview" else "Raw sheet photo",
                        contentScale = if (draft.previewFlattened) ContentScale.Fit else ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                if (!draft.previewFlattened) {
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
                                                    x = (desiredPx.x / cw).coerceIn(0.005f, 0.995f),
                                                    y = (desiredPx.y / ch).coerceIn(0.005f, 0.995f),
                                                )
                                                val nextQuad = HomographySolver.moveCornerKeepingConvex(
                                                    quad = latestQuad,
                                                    cornerIndex = bestIdx,
                                                    target = targetPt,
                                                    minMargin = 0.005f,
                                                )
                                                latestOnUpdateDraft(latestDraft.copy(corners = nextQuad))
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

                        val unitToQuad = HomographySolver.solve(
                            src = listOf(Point2f(0f, 0f), Point2f(1f, 0f), Point2f(1f, 1f), Point2f(0f, 1f)),
                            dst = clampedQuad.asList(),
                        )
                        if (unitToQuad != null) {
                            for (step in 1..3) {
                                val t = step / 4f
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

                        for (idx in ptsPx.indices) {
                            val isSelected = idx == activeCornerIdx
                            val radius = if (isSelected) 13.dp.toPx() else 10.dp.toPx()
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

                        if (activeCornerIdx in 0..3) {
                            val cornerNorm = clampedQuad.asList()[activeCornerIdx]
                            val cornerPx = ptsPx[activeCornerIdx]
                            val loupeRadius = 46.dp.toPx()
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
                    text = "Document Enhance Filter",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textSecondary,
                )
                SegmentedSelector(
                    options = DocumentEnhanceMode.entries,
                    selected = draft.enhanceMode,
                    labelProvider = { it.label },
                    onSelect = { mode -> actions.onUpdateDraft(draft.copy(enhanceMode = mode)) },
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Page Aspect & Orientation",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        SegmentedSelector(
                            options = aspectOptions,
                            selected = draft.aspectPreset,
                            labelProvider = { it.label },
                            onSelect = { preset -> actions.onUpdateDraft(draft.copy(aspectPreset = preset)) },
                        )
                    }

                    OutlinedButton(
                        onClick = { actions.onUpdateDraft(draft.copy(quarterTurns = (draft.quarterTurns + 1) % 4)) },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.Rounded.Rotate90DegreesCw, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("${draft.quarterTurns * 90}°", fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }

                    OutlinedButton(
                        onClick = {
                            actions.onUpdateDraft(
                                draft.copy(
                                    corners = SheetQuadDefaults.FULL_FRAME,
                                    quarterTurns = 0,
                                ),
                            )
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Full", fontSize = 11.sp)
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = actions.onCancelDraft,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Cancel", fontSize = 12.sp)
                }

                if (draft.pendingQueue.isNotEmpty()) {
                    OutlinedButton(
                        onClick = actions.onSkipDraftPage,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Rounded.SkipNext, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Skip", fontSize = 12.sp)
                    }
                }

                Button(
                    onClick = actions.onCommitDraftPage,
                    enabled = !isProcessing,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accentBlue,
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (draft.pendingQueue.isNotEmpty()) {
                            "Save & Next (${draft.pendingQueue.size})"
                        } else {
                            "Flatten & Save Page"
                        },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun CharacterPagesCard(
    activeCharacter: CharacterSheetDoc?,
    activePage: CharacterSheetPage?,
    activeInkPage: SheetInkPage,
    toolbarState: SheetCanvasToolbarState,
    canvasActions: SheetCanvasActions,
    loadPageImageBitmap: (characterId: String, page: CharacterSheetPage) -> ImageBitmap?,
    onSelectPage: (characterId: String, pageId: String) -> Unit,
    onReorderPage: (characterId: String, fromIndex: Int, toIndex: Int) -> Unit,
    onDeletePage: (characterId: String, pageId: String) -> Unit,
    onAddPageCamera: () -> Unit,
    onAddPageImport: () -> Unit,
    onPinMiniSheet: (SavedZoomCrop) -> Unit,
    restoredZoomCrop: SavedZoomCrop?,
    restoredZoomCropSeq: Int,
) {
    val palette = LocalTableTonePalette.current

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = palette.cardBg,
        border = BorderStroke(1.dp, palette.cardBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (activeCharacter == null || activeCharacter.pages.isEmpty()) {
                Text(
                    text = "No Scanned Pages Yet",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                )
                Text(
                    text = "Use Scan Camera for paper sheets at the table, or Photo / PDF to import multi-page PDF sheets and photos. Drag the 4 corners, pick Clean Paper to remove shadows, and save crisp upright pages.",
                    fontSize = 12.sp,
                    color = palette.textSecondary,
                )
                return@Column
            }

            val page = activePage ?: activeCharacter.pages.first()
            val activeIdx = activeCharacter.pages.indexOfFirst { it.id == page.id }.coerceAtLeast(0)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${page.title} (${activeIdx + 1}/${activeCharacter.pages.size})",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "${page.width}×${page.height} · ${page.enhanceMode.label}",
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    color = palette.textSecondary,
                )
            }

            val pageBitmap = remember(activeCharacter.id, page.id, page.pngFileName) {
                loadPageImageBitmap(activeCharacter.id, page)
            }

            SheetCanvasView(
                page = page,
                pages = activeCharacter.pages,
                pageBitmap = pageBitmap,
                inkPage = activeInkPage,
                toolbarState = toolbarState,
                actions = canvasActions,
                onSelectPage = { pageId -> onSelectPage(activeCharacter.id, pageId) },
                onReorderPage = { fromIdx, toIdx -> onReorderPage(activeCharacter.id, fromIdx, toIdx) },
                onDeletePage = { pageId -> onDeletePage(activeCharacter.id, pageId) },
                onAddPageCamera = onAddPageCamera,
                onAddPageImport = onAddPageImport,
                onPinMiniSheet = onPinMiniSheet,
                restoredZoomCrop = restoredZoomCrop,
                restoredZoomCropSeq = restoredZoomCropSeq,
            )
        }
    }
}
