package com.audiomaster.studio.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.audiomaster.studio.domain.model.EqBandState
import com.audiomaster.studio.domain.model.LiveTelemetry
import com.audiomaster.studio.ui.theme.StudioColors
import com.audiomaster.studio.ui.theme.StudioMonoStyle
import kotlin.math.*

/**
 * Tactile Studio Rotary Knob:
 * - Vertical drag adjusts value smoothly (supports linear & logarithmic scaling)
 * - Double-tap resets to defaultValue with haptic confirmation
 */
@Composable
fun RotaryKnob(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    defaultValue: Float,
    valueText: String,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    accentColor: Color = StudioColors.SpectrumCyan,
    logarithmic: Boolean = false
) {
    val haptic = LocalHapticFeedback.current
    val currentVal by rememberUpdatedState(value)
    val currentCallback by rememberUpdatedState(onValueChange)

    fun toNormalized(v: Float): Float {
        val clamped = v.coerceIn(valueRange.start, valueRange.endInclusive)
        return if (logarithmic && valueRange.start > 0f) {
            (ln(clamped / valueRange.start) / ln(valueRange.endInclusive / valueRange.start)).coerceIn(0f, 1f)
        } else {
            ((clamped - valueRange.start) / (valueRange.endInclusive - valueRange.start).coerceAtLeast(1e-6f))
                .coerceIn(0f, 1f)
        }
    }

    fun fromNormalized(norm: Float): Float {
        val n = norm.coerceIn(0f, 1f)
        return if (logarithmic && valueRange.start > 0f) {
            valueRange.start * (valueRange.endInclusive / valueRange.start).pow(n)
        } else {
            valueRange.start + n * (valueRange.endInclusive - valueRange.start)
        }
    }

    val normalized = toNormalized(value)

    Column(
        modifier = modifier.widthIn(min = size + 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            color = StudioColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(3.dp))
        Canvas(
            modifier = Modifier
                .size(size)
                .pointerInput(valueRange, logarithmic) {
                    detectTapGestures(
                        onDoubleTap = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            currentCallback(defaultValue)
                        }
                    )
                }
                .pointerInput(valueRange, logarithmic) {
                    var dragNorm = toNormalized(currentVal)
                    detectDragGestures(
                        onDragStart = {
                            dragNorm = toNormalized(currentVal)
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            // Vertical upward drag increases value; 240 px full sweep
                            dragNorm = (dragNorm - dragAmount.y / 240f).coerceIn(0f, 1f)
                            currentCallback(fromNormalized(dragNorm))
                        }
                    )
                }
        ) {
            val strokeW = 3.5.dp.toPx()
            val pad = strokeW * 1.3f
            val arcSize = Size(this.size.width - pad * 2, this.size.height - pad * 2)
            val topLeft = Offset(pad, pad)

            // Track arc (270 deg sweep from 135 deg)
            drawArc(
                color = StudioColors.PanelBorder,
                startAngle = 135f,
                sweepAngle = 270f,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeW, cap = StrokeCap.Round)
            )
            // Value arc
            drawArc(
                color = accentColor,
                startAngle = 135f,
                sweepAngle = 270f * normalized,
                useCenter = false,
                topLeft = topLeft,
                size = arcSize,
                style = Stroke(width = strokeW, cap = StrokeCap.Round)
            )

            // Machined metallic knob cap
            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val capRadius = this.size.minDimension * 0.34f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF2D3646), Color(0xFF151921)),
                    center = Offset(center.x - capRadius * 0.25f, center.y - capRadius * 0.25f),
                    radius = capRadius * 1.4f
                ),
                radius = capRadius,
                center = center
            )
            drawCircle(
                color = Color(0xFF3E4B60),
                radius = capRadius,
                center = center,
                style = Stroke(width = 1.dp.toPx())
            )

            // Pointer needle
            val angleDeg = 135f + 270f * normalized
            val angleRad = Math.toRadians(angleDeg.toDouble())
            val innerR = capRadius * 0.25f
            val outerR = capRadius * 0.85f
            drawLine(
                color = accentColor,
                start = Offset(
                    center.x + (cos(angleRad) * innerR).toFloat(),
                    center.y + (sin(angleRad) * innerR).toFloat()
                ),
                end = Offset(
                    center.x + (cos(angleRad) * outerR).toFloat(),
                    center.y + (sin(angleRad) * outerR).toFloat()
                ),
                strokeWidth = 2.2.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = valueText,
            style = StudioMonoStyle,
            fontSize = 10.sp,
            color = StudioColors.TextPrimary,
            maxLines = 1
        )
    }
}

/**
 * Compact dual-channel Peak + RMS level meter (-60 to 0 dBFS).
 */
@Composable
fun StereoLevelMeter(
    peakLeftDb: Float,
    peakRightDb: Float,
    rmsLeftDb: Float = -96f,
    rmsRightDb: Float = -96f,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Color(0xFF0A0D11))
            .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(4.dp))
    ) {
        val pad = 3.dp.toPx()
        val barH = ((size.height - pad * 3f) / 2f).coerceAtLeast(2f)
        val availW = (size.width - pad * 2f).coerceAtLeast(1f)

        fun dbToFrac(db: Float): Float = ((db + 60f) / 60f).coerceIn(0f, 1f)

        val meterBrush = Brush.horizontalGradient(
            0.0f to StudioColors.MeterGreen,
            0.72f to StudioColors.MeterGreen,
            0.88f to StudioColors.MeterYellow,
            1.0f to StudioColors.MeterRed
        )

        listOf(peakLeftDb to rmsLeftDb, peakRightDb to rmsRightDb).forEachIndexed { idx, (pk, rms) ->
            val y = pad + idx * (barH + pad)
            // Background slot
            drawRoundRect(
                color = Color(0xFF171D26),
                topLeft = Offset(pad, y),
                size = Size(availW, barH),
                cornerRadius = CornerRadius(2f, 2f)
            )
            // RMS bar
            val rmsW = availW * dbToFrac(rms)
            if (rmsW > 1f) {
                drawRoundRect(
                    brush = meterBrush,
                    topLeft = Offset(pad, y),
                    size = Size(rmsW, barH),
                    cornerRadius = CornerRadius(2f, 2f),
                    alpha = 0.45f
                )
            }
            // Peak bar
            val pkW = availW * dbToFrac(pk)
            if (pkW > 1f) {
                drawRoundRect(
                    brush = meterBrush,
                    topLeft = Offset(pad, y),
                    size = Size(pkW, barH),
                    cornerRadius = CornerRadius(2f, 2f)
                )
            }
        }
    }
}

/**
 * Downward Gain Reduction Meter (0 dB to -24 dB) for Compressor Bands & Limiter.
 */
@Composable
fun GainReductionBar(
    label: String,
    gainReductionDb: Float,
    modifier: Modifier = Modifier
) {
    val grAbs = (-gainReductionDb).coerceIn(0f, 24f)
    val frac = grAbs / 24f

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(label, fontSize = 9.sp, color = StudioColors.TextSecondary, maxLines = 1)
        Spacer(Modifier.height(2.dp))
        Canvas(
            modifier = Modifier
                .width(18.dp)
                .height(64.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(Color(0xFF0A0D11))
                .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(3.dp))
        ) {
            val h = size.height * frac
            if (h > 1f) {
                drawRect(
                    brush = Brush.verticalGradient(
                        listOf(StudioColors.WarmthAmber, StudioColors.MeterRed)
                    ),
                    topLeft = Offset(0f, 0f),
                    size = Size(size.width, h)
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = if (grAbs < 0.05f) "0.0" else "-%.1f".format(grAbs),
            style = StudioMonoStyle,
            fontSize = 9.sp,
            color = if (grAbs > 0.2f) StudioColors.WarmthAmber else StudioColors.TextMuted
        )
    }
}

/**
 * Real-time ITU-R BS.1770-4 Loudness & True-Peak Meter Bridge.
 */
@Composable
fun LufsMeterBridge(
    telemetry: LiveTelemetry,
    abBypassActive: Boolean,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(StudioColors.CardSurface)
            .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        MeterReadout("INT LUFS", formatLufs(telemetry.integratedLufs), StudioColors.SpectrumCyan)
        MeterReadout("SHORT", formatLufs(telemetry.shortTermLufs), StudioColors.TextPrimary)
        MeterReadout("MOMENT", formatLufs(telemetry.momentaryLufs), StudioColors.TextSecondary)
        val tpColor = if (telemetry.truePeakDbtp > -0.5f) StudioColors.MeterRed else StudioColors.MeterGreen
        MeterReadout("TRUE PK", formatDb(telemetry.truePeakDbtp, "dBTP"), tpColor)
        val abLabel = if (abBypassActive) "DRY %+.1f".format(telemetry.abMatchGainDb) else "MASTER"
        MeterReadout("A/B", abLabel, if (abBypassActive) StudioColors.BypassPurple else StudioColors.WarmthAmber)
    }
}

@Composable
private fun MeterReadout(title: String, value: String, valueColor: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontSize = 9.sp, color = StudioColors.TextMuted, fontWeight = FontWeight.Bold)
        Text(
            text = value,
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = valueColor
        )
    }
}

private fun formatLufs(v: Float): String = if (v <= -69.5f) "-inf" else "%.1f".format(v)
private fun formatDb(v: Float, unit: String): String = if (v <= -90f) "-inf" else "%.1f %s".format(v, unit)

/**
 * Real-Time Lissajous Stereo Vectorscope (Goniometer) + Pearson Phase Correlation Meter (-1 .. +1).
 */
@Composable
fun PhaseCorrelationAndGoniometer(
    phaseCorrelation: Float,
    vectorscope: List<Float>,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF0A0D11))
            .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(8.dp))
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Goniometer / Vectorscope
        Canvas(modifier = Modifier.size(112.dp)) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val r = size.minDimension * 0.46f

            // Graticule rings and L/R/M/S axes
            drawCircle(StudioColors.PanelBorder, r, Offset(cx, cy), style = Stroke(1.dp.toPx()))
            drawCircle(StudioColors.PanelBorder.copy(alpha = 0.5f), r * 0.5f, Offset(cx, cy), style = Stroke(1.dp.toPx()))
            drawLine(StudioColors.PanelBorder, Offset(cx, cy - r), Offset(cx, cy + r), strokeWidth = 1f)
            drawLine(StudioColors.PanelBorder, Offset(cx - r, cy), Offset(cx + r, cy), strokeWidth = 1f)
            val diag = r * 0.7071f
            drawLine(StudioColors.PanelBorder.copy(alpha = 0.5f), Offset(cx - diag, cy - diag), Offset(cx + diag, cy + diag), 1f)
            drawLine(StudioColors.PanelBorder.copy(alpha = 0.5f), Offset(cx + diag, cy - diag), Offset(cx - diag, cy + diag), 1f)

            // Plot real L/R audio samples rotated into M (vertical) / S (horizontal) plane
            val pts = vectorscope.size / 2
            val path = Path()
            for (i in 0 until pts) {
                val l = vectorscope[i * 2].coerceIn(-1f, 1f)
                val rv = vectorscope[i * 2 + 1].coerceIn(-1f, 1f)
                val side = (l - rv) * 0.7071f
                val mid = (l + rv) * 0.7071f
                val px = cx + side * r
                val py = cy - mid * r
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            drawPath(path, StudioColors.SpectrumCyan.copy(alpha = 0.85f), style = Stroke(width = 1.4.dp.toPx()))
        }

        // Phase Correlation Meter (-1 to +1)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("PHASE CORRELATION", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = StudioColors.TextSecondary)
                val corrColor = when {
                    phaseCorrelation < 0f -> StudioColors.MeterRed
                    phaseCorrelation < 0.3f -> StudioColors.WarmthAmber
                    else -> StudioColors.MeterGreen
                }
                Text(
                    text = "%+.2f".format(phaseCorrelation),
                    style = StudioMonoStyle,
                    color = corrColor
                )
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(20.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(StudioColors.RackSurface)
                    .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(4.dp))
            ) {
                val midX = size.width / 2f
                val norm = ((phaseCorrelation.coerceIn(-1f, 1f) + 1f) * 0.5f)
                val markerX = norm * size.width
                val barColor = when {
                    phaseCorrelation < 0f -> StudioColors.MeterRed
                    phaseCorrelation < 0.3f -> StudioColors.WarmthAmber
                    else -> StudioColors.MeterGreen
                }

                // Draw bar from center 0 toward marker
                val leftX = min(midX, markerX)
                val barW = abs(markerX - midX)
                drawRect(
                    color = barColor.copy(alpha = 0.75f),
                    topLeft = Offset(leftX, 2.dp.toPx()),
                    size = Size(barW, size.height - 4.dp.toPx())
                )
                // Center tick (0.0)
                drawLine(Color.White.copy(alpha = 0.5f), Offset(midX, 0f), Offset(midX, size.height), 1.5.dp.toPx())
                // Indicator cursor
                drawLine(Color.White, Offset(markerX, 0f), Offset(markerX, size.height), 2.5.dp.toPx())
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("-1 OUT", fontSize = 9.sp, color = StudioColors.MeterRed)
                Text("0 WIDE", fontSize = 9.sp, color = StudioColors.TextMuted)
                Text("+1 MONO", fontSize = 9.sp, color = StudioColors.MeterGreen)
            }

            Text(
                text = when {
                    phaseCorrelation < 0f -> "Warning: Phase cancellation risk in mono playback"
                    phaseCorrelation < 0.25f -> "Very wide stereo image — check mono compatibility"
                    else -> "Phase coherent — safe for mono & club systems"
                },
                fontSize = 10.sp,
                color = StudioColors.TextSecondary
            )
        }
    }
}

/**
 * Interactive 8-Band Parametric EQ Graph with Real-Time Pre/Post 2048-pt FFT Spectrum Overlay
 * and Draggable Frequency/Gain Nodes.
 */
@Composable
fun EqSpectrumGraph(
    bands: List<EqBandState>,
    selectedBandIndex: Int,
    eqCurveDb: List<Float>,
    preSpectrum: List<Float>,
    postSpectrum: List<Float>,
    onSelectBand: (Int) -> Unit,
    onDragBand: (index: Int, newFreqHz: Float, newGainDb: Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val curBands by rememberUpdatedState(bands)
    val curSelected by rememberUpdatedState(selectedBandIndex)
    val curSelectCb by rememberUpdatedState(onSelectBand)
    val curDragCb by rememberUpdatedState(onDragBand)

    fun freqToX(freqHz: Float, width: Float): Float {
        val norm = (ln(freqHz.coerceIn(20f, 20000f) / 20f) / ln(20000f / 20f)).coerceIn(0f, 1f)
        return norm * width
    }

    fun xToFreq(x: Float, width: Float): Float {
        val norm = (x / width.coerceAtLeast(1f)).coerceIn(0f, 1f)
        return (20f * (20000f / 20f).pow(norm)).coerceIn(20f, 20000f)
    }

    fun gainToY(gainDb: Float, height: Float): Float {
        val norm = ((18f - gainDb.coerceIn(-18f, 18f)) / 36f).coerceIn(0f, 1f)
        return norm * height
    }

    fun yToGain(y: Float, height: Float): Float {
        val norm = (y / height.coerceAtLeast(1f)).coerceIn(0f, 1f)
        return (18f - norm * 36f).coerceIn(-18f, 18f)
    }

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(190.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF0A0D11))
            .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(8.dp))
            .pointerInput(Unit) {
                var activeDragIdx = -1
                detectDragGestures(
                    onDragStart = { offset ->
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        var bestIdx = curSelected
                        var bestDist = Float.MAX_VALUE
                        curBands.forEachIndexed { idx, b ->
                            val bx = freqToX(b.frequencyHz, w)
                            val by = gainToY(b.gainDb, h)
                            val d = hypot(offset.x - bx, offset.y - by)
                            if (d < bestDist) {
                                bestDist = d
                                bestIdx = idx
                            }
                        }
                        activeDragIdx = bestIdx
                        curSelectCb(bestIdx)
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        if (activeDragIdx in curBands.indices) {
                            val newFreq = xToFreq(change.position.x, size.width.toFloat())
                            val newGain = yToGain(change.position.y, size.height.toFloat())
                            curDragCb(activeDragIdx, newFreq, newGain)
                        }
                    },
                    onDragEnd = { activeDragIdx = -1 }
                )
            }
    ) {
        val w = size.width
        val h = size.height

        // Frequency grid lines (50, 100, 200, 500, 1k, 2k, 5k, 10k Hz)
        val gridFreqs = listOf(50f, 100f, 200f, 500f, 1000f, 2000f, 5000f, 10000f)
        for (f in gridFreqs) {
            val gx = freqToX(f, w)
            drawLine(StudioColors.PanelBorder.copy(alpha = 0.55f), Offset(gx, 0f), Offset(gx, h), 1f)
        }
        // dB grid lines (+12, +6, 0, -6, -12 dB)
        for (db in listOf(12f, 6f, 0f, -6f, -12f)) {
            val gy = gainToY(db, h)
            val color = if (db == 0f) StudioColors.TextMuted.copy(alpha = 0.6f) else StudioColors.PanelBorder.copy(alpha = 0.4f)
            drawLine(color, Offset(0f, gy), Offset(w, gy), if (db == 0f) 1.5f else 1f)
        }

        // Pre-EQ FFT Spectrum (subtle gray fill)
        if (preSpectrum.size >= 2) {
            val prePath = Path()
            preSpectrum.forEachIndexed { idx, db ->
                val x = (idx.toFloat() / (preSpectrum.size - 1)) * w
                val y = h * (1f - ((db + 96f) / 96f).coerceIn(0f, 1f))
                if (idx == 0) prePath.moveTo(x, h)
                prePath.lineTo(x, y)
            }
            prePath.lineTo(w, h)
            prePath.close()
            drawPath(prePath, color = StudioColors.TextMuted.copy(alpha = 0.18f))
        }

        // Post-EQ FFT Spectrum (cyan studio analyzer overlay)
        if (postSpectrum.size >= 2) {
            val postFill = Path()
            val postLine = Path()
            postSpectrum.forEachIndexed { idx, db ->
                val x = (idx.toFloat() / (postSpectrum.size - 1)) * w
                val y = h * (1f - ((db + 96f) / 96f).coerceIn(0f, 1f))
                if (idx == 0) {
                    postFill.moveTo(x, h)
                    postFill.lineTo(x, y)
                    postLine.moveTo(x, y)
                } else {
                    postFill.lineTo(x, y)
                    postLine.lineTo(x, y)
                }
            }
            postFill.lineTo(w, h)
            postFill.close()
            drawPath(
                postFill,
                brush = Brush.verticalGradient(
                    listOf(StudioColors.SpectrumCyan.copy(alpha = 0.28f), Color.Transparent)
                )
            )
            drawPath(postLine, StudioColors.SpectrumCyan.copy(alpha = 0.55f), style = Stroke(1.2.dp.toPx()))
        }

        // Exact Analytical Combined EQ Magnitude Curve
        if (eqCurveDb.size >= 2) {
            val eqPath = Path()
            eqCurveDb.forEachIndexed { idx, db ->
                val x = (idx.toFloat() / (eqCurveDb.size - 1)) * w
                val y = gainToY(db, h)
                if (idx == 0) eqPath.moveTo(x, y) else eqPath.lineTo(x, y)
            }
            drawPath(eqPath, StudioColors.WarmthAmber, style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round))
        }

        // Interactive 8-band nodes
        bands.forEachIndexed { idx, b ->
            val bx = freqToX(b.frequencyHz, w)
            val by = gainToY(b.gainDb, h)
            val isSel = idx == selectedBandIndex
            val nodeColor = when {
                !b.enabled -> StudioColors.TextMuted
                isSel -> StudioColors.SpectrumCyan
                else -> StudioColors.WarmthAmber
            }
            if (isSel) {
                drawCircle(nodeColor.copy(alpha = 0.25f), 14.dp.toPx(), Offset(bx, by))
            }
            drawCircle(StudioColors.ChassisBg, 7.dp.toPx(), Offset(bx, by))
            drawCircle(nodeColor, 7.dp.toPx(), Offset(bx, by), style = Stroke(width = 2.dp.toPx()))
        }
    }
}
