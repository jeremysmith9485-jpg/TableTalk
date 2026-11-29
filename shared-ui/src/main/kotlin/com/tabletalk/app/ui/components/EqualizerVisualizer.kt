package com.tabletalk.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tabletalk.app.audio.computeStaticEqCurveDb
import com.tabletalk.app.model.DspSettings
import com.tabletalk.app.model.EQ_BAND_SPECS
import com.tabletalk.app.model.ProcessingMode
import com.tabletalk.app.ui.theme.LocalTableTonePalette
import kotlin.math.ln

/**
 * Slate-950 EQ frequency response + live 44-band FFT spectrum visualizer matching tabletone.ai.studio.
 */
@Composable
fun EqualizerVisualizer(
    settings: DspSettings,
    spectrumBars: List<Float>,
    sampleRate: Int,
    modifier: Modifier = Modifier,
) {
    val palette = LocalTableTonePalette.current
    val isUnprocessed = settings.processingMode == ProcessingMode.UNPROCESSED
    val curveDb = remember(settings.eqGains, settings.processingMode, sampleRate) {
        computeStaticEqCurveDb(settings, sampleRate)
    }
    val rightCurveDb = remember(settings.rightEqGains, settings.perEarEqEnabled, settings.processingMode, sampleRate) {
        if (settings.perEarEqEnabled && !isUnprocessed) {
            computeStaticEqCurveDb(settings.copy(eqGains = settings.rightEqGains, perEarEqEnabled = false), sampleRate)
        } else {
            null
        }
    }
    val textMeasurer = rememberTextMeasurer()
    val axisLabelStyle = remember {
        TextStyle(
            color = Color(0xFF94A3B8),
            fontSize = 9.sp,
            fontFamily = FontFamily.Monospace,
        )
    }
    val zeroLabelStyle = remember {
        TextStyle(
            color = Color(0xFFCBD5E1),
            fontSize = 9.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
        )
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(196.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(palette.visualizerBg)
            .border(1.dp, palette.visualizerBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 10.dp),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val leftPad = 32.dp.toPx()
            val rightPad = 14.dp.toPx()
            val topPad = 18.dp.toPx()
            val bottomPad = 20.dp.toPx()
            val plotW = (size.width - leftPad - rightPad).coerceAtLeast(10f)
            val plotH = (size.height - topPad - bottomPad).coerceAtLeast(10f)

            val minHz = 70f
            val maxHz = 8500f
            val logSpan = ln(maxHz / minHz)
            fun freqToX(freq: Float): Float {
                val t = (ln(freq.coerceIn(minHz, maxHz) / minHz) / logSpan).coerceIn(0f, 1f)
                return leftPad + t * plotW
            }

            fun dbToY(db: Float): Float {
                val norm = ((16f - db.coerceIn(-16f, 16f)) / 32f)
                return topPad + norm * plotH
            }

            // 1. Speech Clarity Zone (1–4 kHz)
            val zoneLeft = freqToX(1000f)
            val zoneRight = freqToX(4000f)
            drawRect(
                color = Color(0xFF38BDF8).copy(alpha = 0.08f),
                topLeft = Offset(zoneLeft, topPad),
                size = Size(zoneRight - zoneLeft, plotH),
            )

            // 2. Live 44-band FFT spectrum bars behind EQ curve
            val barCount = spectrumBars.size.coerceAtLeast(1)
            val slotW = plotW / barCount
            val barW = (slotW * 0.72f).coerceAtLeast(2f)
            for (i in 0 until barCount) {
                val amp = spectrumBars[i].coerceIn(0f, 1f)
                if (amp > 0.01f) {
                    val h = amp * plotH
                    drawRoundRect(
                        color = Color(0xFF2563EB).copy(alpha = 0.30f),
                        topLeft = Offset(leftPad + i * slotW, topPad + plotH - h),
                        size = Size(barW, h),
                        cornerRadius = CornerRadius(2f, 2f),
                    )
                }
            }

            // 3. Horizontal dB gridlines (-12, -6, 0, +6, +12)
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
            for (db in listOf(-12f, -6f, 0f, 6f, 12f)) {
                val y = dbToY(db)
                drawLine(
                    color = if (db == 0f) {
                        Color(0xFF94A3B8).copy(alpha = 0.45f)
                    } else {
                        Color(0xFF94A3B8).copy(alpha = 0.16f)
                    },
                    start = Offset(leftPad, y),
                    end = Offset(leftPad + plotW, y),
                    strokeWidth = if (db == 0f) 1.4f else 1f,
                    pathEffect = if (db == 0f) null else dashEffect,
                )
            }

            // Left dB axis labels aligned to exact gridlines
            for ((db, text) in listOf(12f to "+12", 0f to "0 dB", -12f to "-12")) {
                val style = if (db == 0f) zeroLabelStyle else axisLabelStyle
                val layout = textMeasurer.measure(text, style)
                val y = (dbToY(db) - layout.size.height / 2f).coerceIn(0f, size.height - layout.size.height)
                drawText(
                    textLayoutResult = layout,
                    topLeft = Offset(2f, y),
                )
            }

            // 4. 64-point cascade EQ curve + translucent area fill
            val strokePath = Path()
            val fillPath = Path()
            val zeroY = dbToY(0f)

            for (i in curveDb.indices) {
                val t = i.toFloat() / (curveDb.size - 1).coerceAtLeast(1)
                val x = leftPad + t * plotW
                val y = dbToY(curveDb[i])
                if (i == 0) {
                    strokePath.moveTo(x, y)
                    fillPath.moveTo(x, zeroY)
                    fillPath.lineTo(x, y)
                } else {
                    strokePath.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
            }
            fillPath.lineTo(leftPad + plotW, zeroY)
            fillPath.close()

            val curveColor = if (isUnprocessed) Color(0xFF94A3B8) else palette.curveCyan
            val fillColor = if (isUnprocessed) {
                Color(0xFF94A3B8).copy(alpha = 0.08f)
            } else {
                Color(0xFF3B82F6).copy(alpha = 0.20f)
            }
            drawPath(path = fillPath, color = fillColor)
            drawPath(
                path = strokePath,
                color = curveColor,
                style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )

            if (rightCurveDb != null) {
                val rPath = Path()
                for (i in rightCurveDb.indices) {
                    val t = i.toFloat() / (rightCurveDb.size - 1).coerceAtLeast(1)
                    val x = leftPad + t * plotW
                    val y = dbToY(rightCurveDb[i])
                    if (i == 0) rPath.moveTo(x, y) else rPath.lineTo(x, y)
                }
                drawPath(
                    path = rPath,
                    color = Color(0xFF34D399),
                    style = Stroke(
                        width = 2.0.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f),
                        cap = StrokeCap.Round,
                    ),
                )
            }

            // 5. 6 band control handle nodes + centered frequency labels on one clean bottom row
            val shortFreqLabels = listOf("125 Hz", "250", "500", "1 kHz", "2.5k", "5 kHz")
            for (spec in EQ_BAND_SPECS) {
                val g = if (isUnprocessed) 0f else settings.eqGains.getOrElse(spec.index) { 0f }
                val cx = freqToX(spec.frequencyHz)
                val cy = dbToY(g)
                drawCircle(
                    color = Color(0xFF0F172A),
                    radius = 4.8.dp.toPx(),
                    center = Offset(cx, cy),
                )
                drawCircle(
                    color = curveColor,
                    radius = 4.8.dp.toPx(),
                    center = Offset(cx, cy),
                    style = Stroke(width = 2.dp.toPx()),
                )

                val freqLayout = textMeasurer.measure(shortFreqLabels[spec.index], axisLabelStyle)
                val labelX = (cx - freqLayout.size.width / 2f)
                    .coerceIn(leftPad, size.width - freqLayout.size.width)
                val labelY = topPad + plotH + 5.dp.toPx()
                drawText(
                    textLayoutResult = freqLayout,
                    topLeft = Offset(labelX, labelY),
                )
            }
        }

        // Clarity Zone header badge
        Text(
            text = if (isUnprocessed) "EQ Bypassed (Unprocessed)" else "Speech Clarity Zone (1–4 kHz)",
            color = if (isUnprocessed) Color(0xFF94A3B8) else Color(0xFF7DD3FC),
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = 6.dp),
        )
    }
}
