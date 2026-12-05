package com.tabletalk.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tabletalk.app.model.CanvasTheme
import com.tabletalk.app.model.GridSpec
import com.tabletalk.app.model.GridType
import com.tabletalk.app.ui.theme.LocalTableTonePalette
import kotlin.math.roundToInt

/**
 * 2-tap Quick-Map Setup card allowing the GM/Host to choose Square or Hex grids (`10x10..40x40`),
 * pick Parchment / Dark Slate / White surfaces, adjust grid opacity, and launch immediately.
 */
@Composable
fun QuickMapSetupSheet(
    initialSpec: GridSpec,
    onLaunchQuickMap: (GridSpec) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    var draft by remember(initialSpec) { mutableStateOf(initialSpec.clamped()) }
    val sizePresets = remember {
        listOf(
            Pair(12, 8),
            Pair(20, 14),
            Pair(28, 18),
            Pair(40, 28),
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
                        imageVector = Icons.Rounded.GridOn,
                        contentDescription = null,
                        tint = palette.accentBlue,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = "Quick Map Setup",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary,
                    )
                }
                Text(
                    text = "${draft.columns} × ${draft.rows}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.accentBlue,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Grid Geometry",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textSecondary,
                )
                SegmentedSelector(
                    options = GridType.entries,
                    selected = draft.type,
                    labelProvider = { it.label },
                    onSelect = { draft = draft.copy(type = it) },
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for ((cols, rows) in sizePresets) {
                    val selected = draft.columns == cols && draft.rows == rows
                    FilterChip(
                        selected = selected,
                        onClick = { draft = draft.copy(columns = cols, rows = rows) },
                        label = { Text("${cols}×$rows", fontFamily = FontFamily.Monospace, fontSize = 11.sp) },
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Columns", fontSize = 11.sp, color = palette.textSecondary)
                    Text("${draft.columns}", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = palette.textPrimary)
                }
                Slider(
                    value = draft.columns.toFloat(),
                    onValueChange = { draft = draft.copy(columns = it.roundToInt().coerceIn(8, 40)) },
                    valueRange = 8f..40f,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Rows", fontSize = 11.sp, color = palette.textSecondary)
                    Text("${draft.rows}", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = palette.textPrimary)
                }
                Slider(
                    value = draft.rows.toFloat(),
                    onValueChange = { draft = draft.copy(rows = it.roundToInt().coerceIn(8, 40)) },
                    valueRange = 8f..40f,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Canvas Surface",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (theme in CanvasTheme.entries) {
                        val selected = draft.canvasTheme == theme
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (selected) palette.accentBlueTint else palette.surfaceMuted,
                            border = BorderStroke(
                                width = if (selected) 1.5.dp else 1.dp,
                                color = if (selected) palette.accentBlue else palette.cardBorder,
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    draft = draft.copy(
                                        canvasTheme = theme,
                                        lineColorArgb = theme.defaultGridArgb,
                                    )
                                },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clip(CircleShape)
                                        .background(Color(theme.backgroundArgb))
                                        .border(1.dp, palette.cardBorder, CircleShape),
                                )
                                Text(
                                    text = theme.label,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = palette.textPrimary,
                                )
                            }
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Grid Line Opacity", fontSize = 11.sp, color = palette.textSecondary)
                    Text("${(draft.opacity * 100).roundToInt()}%", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = palette.textPrimary)
                }
                Slider(
                    value = draft.opacity,
                    onValueChange = { draft = draft.copy(opacity = it.coerceIn(0.1f, 1f)) },
                    valueRange = 0.1f..0.95f,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Overlay Virtual Grid on Map Camera",
                    fontSize = 12.sp,
                    color = palette.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = draft.showOverCamera,
                    onCheckedChange = { draft = draft.copy(showOverCamera = it) },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Cancel", fontSize = 12.sp)
                }
                Button(
                    onClick = { onLaunchQuickMap(draft.clamped()) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accentBlue,
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1.4f),
                ) {
                    Text("Launch Quick Map", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
