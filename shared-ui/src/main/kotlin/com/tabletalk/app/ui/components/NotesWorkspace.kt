package com.tabletalk.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BorderColor
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Create
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tabletalk.app.model.NormalizedPoint
import com.tabletalk.app.model.NoteTabDoc
import com.tabletalk.app.model.NotesWorkspaceState
import com.tabletalk.app.model.SheetInkEngine
import com.tabletalk.app.model.SheetInkPalette
import com.tabletalk.app.model.SheetInkStroke
import com.tabletalk.app.model.SheetInkTool
import com.tabletalk.app.ui.theme.LocalTableTonePalette
import java.util.UUID
import kotlin.math.max

data class NotesWorkspaceActions(
    val onSelectNote: (String) -> Unit = {},
    val onCreateNote: (String) -> Unit = {},
    val onRenameNote: (String, String) -> Unit = { _, _ -> },
    val onDeleteNote: (String) -> Unit = {},
    val onUpdateBody: (String, String) -> Unit = { _, _ -> },
    val onUpdateSearch: (String) -> Unit = {},
    val onSetSketchMode: (String, Boolean) -> Unit = { _, _ -> },
    val onSelectSketchTool: (SheetInkTool) -> Unit = {},
    val onSelectSketchPenColor: (Long) -> Unit = {},
    val onSelectSketchHighlighterColor: (Long) -> Unit = {},
    val onCommitSketchStroke: (String, SheetInkStroke) -> Unit = { _, _ -> },
    val onBeginSketchErase: (String) -> Unit = {},
    val onEraseSketchAt: (String, NormalizedPoint, Float, Float) -> Unit = { _, _, _, _ -> },
    val onEndSketchErase: (String) -> Unit = {},
    val onUndoSketch: (String) -> Unit = {},
    val onRedoSketch: (String) -> Unit = {},
    val onClearSketch: (String) -> Unit = {},
)

/**
 * Multi-tab Campaign Notebook (`Session Log`, `NPCs`, `Quests`, `Scratchpad`, `+ New Note`)
 * with live search, auto-saved text editor, and per-note vector Sketch Mode.
 */
@Composable
fun NotesWorkspace(
    state: NotesWorkspaceState,
    actions: NotesWorkspaceActions,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    val active = state.activeNote
    var showCreateDialog by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<NoteTabDoc?>(null) }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = palette.cardBg,
        border = BorderStroke(1.dp, palette.cardBorder),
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Description,
                        contentDescription = null,
                        tint = palette.accentBlue,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Table Notes",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                    )
                }

                OutlinedButton(
                    onClick = { showCreateDialog = true },
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("New Note", fontSize = 12.sp)
                }
            }

            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = actions.onUpdateSearch,
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    if (state.searchQuery.isNotEmpty()) {
                        IconButton(onClick = { actions.onUpdateSearch("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Clear search", modifier = Modifier.size(16.dp))
                        }
                    }
                },
                placeholder = { Text("Search notes & campaign logs…", fontSize = 12.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            val visibleTabs = state.filteredNotes
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (note in visibleTabs) {
                    FilterChip(
                        selected = note.id == active?.id,
                        onClick = { actions.onSelectNote(note.id) },
                        label = {
                            Text(
                                text = if (note.sketchMode) "${note.title} ✎" else note.title,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
                if (visibleTabs.isEmpty()) {
                    Text(
                        text = "No notes match \"${state.searchQuery}\"",
                        fontSize = 11.sp,
                        color = palette.textSecondary,
                    )
                }
            }

            if (active != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = active.title,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary,
                        )
                        IconButton(
                            onClick = { renameTarget = active },
                            modifier = Modifier.size(30.dp),
                        ) {
                            Icon(Icons.Rounded.Edit, contentDescription = "Rename note", modifier = Modifier.size(15.dp))
                        }
                        if (state.notes.size > 1) {
                            IconButton(
                                onClick = { actions.onDeleteNote(active.id) },
                                modifier = Modifier.size(30.dp),
                            ) {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = "Delete note",
                                    tint = palette.rosePrimary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }

                    SegmentedSelector(
                        options = listOf(false, true),
                        selected = active.sketchMode,
                        labelProvider = { if (it) "Sketch Mode" else "Text" },
                        onSelect = { sketch -> actions.onSetSketchMode(active.id, sketch) },
                    )
                }

                if (!active.sketchMode) {
                    OutlinedTextField(
                        value = active.bodyText,
                        onValueChange = { text -> actions.onUpdateBody(active.id, text) },
                        placeholder = {
                            Text(
                                "Type session recaps, NPC names, quest clues, loot, or spell slots…",
                                fontSize = 12.sp,
                            )
                        },
                        minLines = 9,
                        maxLines = 18,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    val words = remember(active.bodyText) {
                        active.bodyText.trim().split(Regex("\\s+")).count { it.isNotBlank() }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "$words words · Auto-saved locally",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = palette.textSecondary,
                        )
                    }
                } else {
                    NoteSketchPad(
                        note = active,
                        state = state,
                        actions = actions,
                    )
                }
            }
        }
    }

    if (showCreateDialog) {
        var titleInput by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("New Note Tab") },
            text = {
                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { titleInput = it },
                    label = { Text("Tab Title") },
                    placeholder = { Text("e.g., Waterdeep Leads") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        actions.onCreateNote(titleInput)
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

    val editingNote = renameTarget
    if (editingNote != null) {
        var titleInput by remember(editingNote.id) { mutableStateOf(editingNote.title) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Note") },
            text = {
                OutlinedTextField(
                    value = titleInput,
                    onValueChange = { titleInput = it },
                    label = { Text("Tab Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        actions.onRenameNote(editingNote.id, titleInput)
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
}

@Composable
private fun NoteSketchPad(
    note: NoteTabDoc,
    state: NotesWorkspaceState,
    actions: NotesWorkspaceActions,
) {
    val palette = LocalTableTonePalette.current
    var draftStroke by remember(note.id) { mutableStateOf<SheetInkStroke?>(null) }
    var eraserNorm by remember(note.id) { mutableStateOf<NormalizedPoint?>(null) }

    val latestState by rememberUpdatedState(state)
    val latestNote by rememberUpdatedState(note)
    val latestActions by rememberUpdatedState(actions)

    val sketchTools = remember {
        listOf(SheetInkTool.PENCIL, SheetInkTool.PEN, SheetInkTool.HIGHLIGHTER, SheetInkTool.ERASER)
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            sketchTools.forEach { tool ->
                val icon = when (tool) {
                    SheetInkTool.PENCIL -> Icons.Rounded.Edit
                    SheetInkTool.PEN -> Icons.Rounded.Create
                    SheetInkTool.HIGHLIGHTER -> Icons.Rounded.BorderColor
                    else -> Icons.Rounded.CleaningServices
                }
                FilterChip(
                    selected = state.sketchTool == tool,
                    onClick = { actions.onSelectSketchTool(tool) },
                    leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp)) },
                    label = { Text(tool.label, fontSize = 11.sp) },
                )
            }

            IconButton(
                onClick = { actions.onUndoSketch(note.id) },
                enabled = state.canUndoSketch,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = "Undo sketch", modifier = Modifier.size(17.dp))
            }

            IconButton(
                onClick = { actions.onRedoSketch(note.id) },
                enabled = state.canRedoSketch,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = "Redo sketch", modifier = Modifier.size(17.dp))
            }

            IconButton(
                onClick = { actions.onClearSketch(note.id) },
                enabled = note.sketchInk.strokes.isNotEmpty(),
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    Icons.Rounded.DeleteSweep,
                    contentDescription = "Clear sketch",
                    tint = palette.rosePrimary,
                    modifier = Modifier.size(17.dp),
                )
            }
        }

        if (state.sketchTool == SheetInkTool.PEN || state.sketchTool == SheetInkTool.HIGHLIGHTER) {
            val swatches = if (state.sketchTool == SheetInkTool.PEN) {
                SheetInkPalette.PEN_SWATCHES
            } else {
                SheetInkPalette.HIGHLIGHTER_SWATCHES
            }
            val selectedArgb = if (state.sketchTool == SheetInkTool.PEN) {
                state.sketchPenColorArgb
            } else {
                state.sketchHighlighterColorArgb
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Color:", fontSize = 11.sp, color = palette.textSecondary)
                swatches.forEach { (argb, _) ->
                    Box(
                        modifier = Modifier
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(Color(argb))
                            .border(
                                width = if (selectedArgb == argb) 2.5.dp else 1.dp,
                                color = if (selectedArgb == argb) palette.accentBlue else palette.cardBorder,
                                shape = CircleShape,
                            )
                            .clickable {
                                if (state.sketchTool == SheetInkTool.PEN) {
                                    actions.onSelectSketchPenColor(argb)
                                } else {
                                    actions.onSelectSketchHighlighterColor(argb)
                                }
                            },
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 280.dp, max = 420.dp)
                .height(320.dp)
                .clip(RoundedCornerShape(12.dp))
                .clipToBounds()
                .background(Color(0xFFFAF6EB))
                .border(1.dp, palette.cardBorder, RoundedCornerShape(12.dp))
                .pointerInput(note.id) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val st = latestState
                        val currentNote = latestNote
                        val vw = size.width.toFloat().coerceAtLeast(1f)
                        val vh = size.height.toFloat().coerceAtLeast(1f)
                        val aspect = vw / vh
                        val startNorm = NormalizedPoint(
                            (down.position.x / vw).coerceIn(0f, 1f),
                            (down.position.y / vh).coerceIn(0f, 1f),
                        )

                        var working: SheetInkStroke? = null
                        var erasing = false
                        if (st.sketchTool == SheetInkTool.ERASER) {
                            eraserNorm = startNorm
                            erasing = true
                            latestActions.onBeginSketchErase(currentNote.id)
                            latestActions.onEraseSketchAt(currentNote.id, startNorm, 0.025f, aspect)
                        } else {
                            val (cArgb, wNorm, alpha) = when (st.sketchTool) {
                                SheetInkTool.PENCIL -> Triple(
                                    SheetInkPalette.PENCIL_COLOR,
                                    SheetInkPalette.PENCIL_WIDTH_NORM * 1.4f,
                                    SheetInkPalette.PENCIL_ALPHA,
                                )
                                SheetInkTool.HIGHLIGHTER -> Triple(
                                    st.sketchHighlighterColorArgb,
                                    SheetInkPalette.HIGHLIGHTER_WIDTH_NORM * 1.3f,
                                    SheetInkPalette.HIGHLIGHTER_ALPHA,
                                )
                                else -> Triple(
                                    st.sketchPenColorArgb,
                                    SheetInkPalette.PEN_WIDTH_NORM * 1.4f,
                                    1f,
                                )
                            }
                            working = SheetInkStroke(
                                id = UUID.randomUUID().toString(),
                                tool = st.sketchTool,
                                colorArgb = cArgb,
                                widthNorm = wNorm,
                                alpha = alpha,
                                points = listOf(startNorm),
                            )
                            draftStroke = working
                        }

                        while (true) {
                            val ev = awaitPointerEvent()
                            val first = ev.changes.firstOrNull { it.pressed } ?: break
                            val pt = NormalizedPoint(
                                (first.position.x / vw).coerceIn(0f, 1f),
                                (first.position.y / vh).coerceIn(0f, 1f),
                            )
                            if (erasing) {
                                eraserNorm = pt
                                latestActions.onEraseSketchAt(currentNote.id, pt, 0.025f, aspect)
                            } else {
                                val cur = working
                                if (cur != null) {
                                    val nextPts = SheetInkEngine.appendPointFiltered(cur.points, pt)
                                    if (nextPts !== cur.points) {
                                        working = cur.copy(points = nextPts)
                                        draftStroke = working
                                    }
                                }
                            }
                            first.consume()
                        }

                        if (erasing) {
                            latestActions.onEndSketchErase(currentNote.id)
                        } else if (working != null) {
                            latestActions.onCommitSketchStroke(currentNote.id, working!!)
                        }
                        draftStroke = null
                        eraserNorm = null
                    }
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                // Subtle notebook ruled lines
                val lines = 12
                for (i in 1 until lines) {
                    val y = size.height * i / lines.toFloat()
                    drawLine(
                        color = Color(0xFF94A3B8).copy(alpha = 0.25f),
                        start = Offset(0f, y),
                        end = Offset(size.width, y),
                        strokeWidth = 1f,
                    )
                }

                note.sketchInk.strokes.forEach { s ->
                    if (s.tool == SheetInkTool.HIGHLIGHTER) drawNoteStroke(s)
                }
                draftStroke?.let { ds -> if (ds.tool == SheetInkTool.HIGHLIGHTER) drawNoteStroke(ds) }
                note.sketchInk.strokes.forEach { s ->
                    if (s.tool != SheetInkTool.HIGHLIGHTER) drawNoteStroke(s)
                }
                draftStroke?.let { ds -> if (ds.tool != SheetInkTool.HIGHLIGHTER) drawNoteStroke(ds) }

                eraserNorm?.let { e ->
                    drawCircle(
                        color = Color(0xFFEF4444).copy(alpha = 0.22f),
                        radius = 0.025f * size.height,
                        center = Offset(e.x * size.width, e.y * size.height),
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawNoteStroke(stroke: SheetInkStroke) {
    if (stroke.points.isEmpty()) return
    val color = Color(stroke.colorArgb).copy(alpha = stroke.alpha.coerceIn(0.05f, 1f))
    val widthPx = max(1.5f, stroke.widthNorm * size.height)
    fun toPx(p: NormalizedPoint) = Offset(p.x * size.width, p.y * size.height)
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
    drawPath(
        path = path,
        color = color,
        style = Stroke(width = widthPx, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
}
