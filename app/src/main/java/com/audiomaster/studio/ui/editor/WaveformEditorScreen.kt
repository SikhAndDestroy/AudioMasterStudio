package com.audiomaster.studio.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.audiomaster.studio.domain.model.AudioClip
import com.audiomaster.studio.domain.model.FadeCurve
import com.audiomaster.studio.domain.model.TimeSelection
import com.audiomaster.studio.ui.components.LufsMeterBridge
import com.audiomaster.studio.ui.components.RotaryKnob
import com.audiomaster.studio.ui.components.formatFrames
import com.audiomaster.studio.ui.theme.StudioColors
import com.audiomaster.studio.ui.theme.StudioMonoStyle
import com.audiomaster.studio.viewmodel.StudioUiState
import kotlin.math.pow

/**
 * Interactive Multi-Touch Non-Destructive Waveform Editor:
 * - Pinch-to-zoom & horizontal pan across the timeline
 * - Tap/drag playhead scrubbing
 * - Interactive IN/OUT selection range handles
 * - Clip boundaries, per-clip gain, and Linear/Logarithmic fade-in/fade-out curve overlays
 * - Full Trim, Split, Cut, Copy, Paste, and Undo/Redo toolbar
 */
@Composable
fun WaveformEditorScreen(
    state: StudioUiState,
    onSeekFrame: (Long) -> Unit,
    onSelectionChange: (TimeSelection?) -> Unit,
    onSelectClip: (String) -> Unit,
    onSplit: () -> Unit,
    onTrimToSelection: () -> Unit,
    onCut: () -> Unit,
    onCopy: () -> Unit,
    onPaste: () -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onUpdateClipGain: (Float) -> Unit,
    onUpdateClipFades: (Long, FadeCurve, Long, FadeCurve) -> Unit,
    onImportAudio: () -> Unit,
    modifier: Modifier = Modifier
) {
    var zoomLevel by remember { mutableFloatStateOf(1f) }
    var scrollOffsetFraction by remember { mutableFloatStateOf(0f) }

    val timeline = state.timeline
    val totalFrames = timeline.totalFrames
    val selectedClip = timeline.clips.firstOrNull { it.id == timeline.selectedClipId }
        ?: timeline.clips.firstOrNull()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Project header strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = state.activeProject?.title ?: "No Track Loaded",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1
                )
                Text(
                    text = if (totalFrames > 0L) {
                        "${timeline.clips.size} clip(s) • ${formatFrames(totalFrames, timeline.sampleRate)} • Zoom ${"%.1fx".format(zoomLevel)}"
                    } else {
                        "Press REC above for 24-bit/48kHz capture or import audio"
                    },
                    fontSize = 11.sp,
                    color = StudioColors.TextSecondary
                )
            }
            OutlinedButton(
                onClick = onImportAudio,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(32.dp)
            ) {
                Icon(Icons.Default.AudioFile, null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("Import", fontSize = 11.sp)
            }
        }

        // Real-time ITU-R BS.1770-4 Loudness Bridge
        LufsMeterBridge(
            telemetry = state.telemetry,
            abBypassActive = state.dspChain.abBypassActive
        )

        // Multi-Touch Interactive Waveform Timeline Canvas
        WaveformTimelineCanvas(
            peaks = state.waveformPeaks,
            clips = timeline.clips,
            selectedClipId = selectedClip?.id,
            totalFrames = totalFrames,
            sampleRate = timeline.sampleRate,
            playheadFrame = state.playheadFrame,
            selection = timeline.selection,
            zoomLevel = zoomLevel,
            scrollOffsetFraction = scrollOffsetFraction,
            onZoomAndPan = { zoomDelta, panFraction ->
                val newZoom = (zoomLevel * zoomDelta).coerceIn(1f, 24f)
                val maxScroll = (1f - 1f / newZoom).coerceAtLeast(0f)
                zoomLevel = newZoom
                scrollOffsetFraction = (scrollOffsetFraction - panFraction).coerceIn(0f, maxScroll)
            },
            onScrubToFrame = onSeekFrame,
            onSelectClip = onSelectClip,
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
        )

        // Interactive IN / OUT Range Selection Sliders
        if (totalFrames > 0L) {
            val sel = timeline.selection
            val startFrac = ((sel?.startFrame ?: 0L).toFloat() / totalFrames.toFloat()).coerceIn(0f, 1f)
            val endFrac = ((sel?.endFrame ?: totalFrames).toFloat() / totalFrames.toFloat()).coerceIn(0f, 1f)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(StudioColors.CardSurface)
                    .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("RANGE SELECTION", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = StudioColors.TextSecondary)
                    Text(
                        text = if (sel != null) {
                            "${formatFrames(sel.startFrame, timeline.sampleRate)} -> ${formatFrames(sel.endFrame, timeline.sampleRate)}"
                        } else {
                            "Full Track (Drag handles to select)"
                        },
                        style = StudioMonoStyle,
                        fontSize = 10.sp,
                        color = StudioColors.SpectrumCyan
                    )
                    if (sel != null) {
                        Text(
                            text = "Clear",
                            fontSize = 10.sp,
                            color = StudioColors.WarmthAmber,
                            modifier = Modifier.clickable { onSelectionChange(null) }
                        )
                    }
                }
                RangeSlider(
                    value = startFrac..endFrac,
                    onValueChange = { range ->
                        val s = (range.start * totalFrames).toLong()
                        val e = (range.endInclusive * totalFrames).toLong()
                        if (e > s + 480L) {
                            onSelectionChange(TimeSelection(s, e))
                        }
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = StudioColors.SpectrumCyan,
                        activeTrackColor = StudioColors.SpectrumCyan
                    )
                )
            }
        }

        // Non-Destructive Edit Toolbar (Undo, Redo, Split, Trim, Cut, Copy, Paste, Zoom Reset)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            EditorActionChip("Undo", Icons.AutoMirrored.Filled.Undo, enabled = state.canUndo, onClick = onUndo)
            EditorActionChip("Redo", Icons.AutoMirrored.Filled.Redo, enabled = state.canRedo, onClick = onRedo)
            EditorActionChip("Split", Icons.Default.ContentCut, enabled = totalFrames > 0L, onClick = onSplit)
            EditorActionChip("Trim", Icons.Default.Crop, enabled = timeline.selection != null, onClick = onTrimToSelection)
            EditorActionChip("Cut", Icons.Default.DeleteSweep, enabled = timeline.selection != null, onClick = onCut)
            EditorActionChip("Copy", Icons.Default.ContentCopy, enabled = timeline.selection != null, onClick = onCopy)
            EditorActionChip("Paste", Icons.Default.ContentPaste, enabled = state.hasClipboard, onClick = onPaste)
            EditorActionChip("1x Zoom", Icons.Default.ZoomOutMap, enabled = zoomLevel > 1.05f) {
                zoomLevel = 1f
                scrollOffsetFraction = 0f
            }
        }

        // Selected Clip Gain & Linear/Logarithmic Fade-In / Fade-Out Inspector
        if (selectedClip != null) {
            ClipPropertiesPanel(
                clip = selectedClip,
                sampleRate = timeline.sampleRate,
                onUpdateGain = onUpdateClipGain,
                onUpdateFades = onUpdateClipFades
            )
        }
    }
}

@Composable
private fun WaveformTimelineCanvas(
    peaks: List<Float>,
    clips: List<AudioClip>,
    selectedClipId: String?,
    totalFrames: Long,
    sampleRate: Int,
    playheadFrame: Long,
    selection: TimeSelection?,
    zoomLevel: Float,
    scrollOffsetFraction: Float,
    onZoomAndPan: (zoomDelta: Float, panFraction: Float) -> Unit,
    onScrubToFrame: (Long) -> Unit,
    onSelectClip: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val curTotal by rememberUpdatedState(totalFrames)
    val curZoom by rememberUpdatedState(zoomLevel)
    val curScroll by rememberUpdatedState(scrollOffsetFraction)
    val curClips by rememberUpdatedState(clips)
    val curZoomPan by rememberUpdatedState(onZoomAndPan)
    val curScrub by rememberUpdatedState(onScrubToFrame)
    val curSelClip by rememberUpdatedState(onSelectClip)

    fun frameToX(frame: Long, width: Float): Float {
        if (curTotal <= 0L) return 0f
        val visibleSpan = 1f / curZoom
        val norm = (frame.toFloat() / curTotal.toFloat() - curScroll) / visibleSpan
        return norm * width
    }

    fun xToFrame(x: Float, width: Float): Long {
        if (curTotal <= 0L || width <= 0f) return 0L
        val visibleSpan = 1f / curZoom
        val norm = (curScroll + (x / width) * visibleSpan).coerceIn(0f, 1f)
        return (norm * curTotal).toLong()
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF0A0D11))
            .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(10.dp))
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val panFrac = (pan.x / size.width.coerceAtLeast(1)) / curZoom
                        curZoomPan(zoom, panFrac)
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val f = xToFrame(offset.x, size.width.toFloat())
                        curScrub(f)
                        curClips.firstOrNull { f in it.timelineStartFrame..it.timelineEndFrame }?.let {
                            curSelClip(it.id)
                        }
                    }
                }
        ) {
            val w = size.width
            val h = size.height
            val rulerH = 22.dp.toPx()
            val waveTop = rulerH + 4.dp.toPx()
            val waveH = (h - waveTop - 6.dp.toPx()).coerceAtLeast(10f)
            val centerY = waveTop + waveH / 2f

            // Ruler background
            drawRect(Color(0xFF121720), Offset.Zero, Size(w, rulerH))
            drawLine(StudioColors.PanelBorder, Offset(0f, rulerH), Offset(w, rulerH), 1f)

            // Center zero-crossing axis
            drawLine(StudioColors.PanelBorder.copy(alpha = 0.6f), Offset(0f, centerY), Offset(w, centerY), 1f)

            if (totalFrames <= 0L) return@Canvas

            // Time ruler ticks
            val numTicks = 8
            for (i in 0..numTicks) {
                val tx = (i.toFloat() / numTicks) * w
                drawLine(StudioColors.TextMuted.copy(alpha = 0.5f), Offset(tx, rulerH - 8f), Offset(tx, rulerH), 1f)
                drawLine(StudioColors.PanelBorder.copy(alpha = 0.25f), Offset(tx, rulerH), Offset(tx, h), 1f)
            }

            // Draw Clips (backgrounds, fade curves, boundaries)
            for (clip in clips) {
                val x0 = frameToX(clip.timelineStartFrame, w)
                val x1 = frameToX(clip.timelineEndFrame, w)
                if (x1 < 0f || x0 > w) continue
                val clippedLeft = x0.coerceIn(0f, w)
                val clippedRight = x1.coerceIn(0f, w)
                val isSelected = clip.id == selectedClipId

                drawRect(
                    color = if (isSelected) StudioColors.SpectrumCyan.copy(alpha = 0.08f) else Color(0xFF141B24),
                    topLeft = Offset(clippedLeft, waveTop),
                    size = Size((clippedRight - clippedLeft).coerceAtLeast(1f), waveH)
                )
                drawRect(
                    color = if (isSelected) StudioColors.SpectrumCyan.copy(alpha = 0.5f) else StudioColors.PanelBorder,
                    topLeft = Offset(clippedLeft, waveTop),
                    size = Size((clippedRight - clippedLeft).coerceAtLeast(1f), waveH),
                    style = Stroke(width = if (isSelected) 1.5.dp.toPx() else 1.dp.toPx())
                )

                // Draw Fade-In Envelope Overlay
                if (clip.fadeInFrames > 0L) {
                    val fxEnd = frameToX(clip.timelineStartFrame + clip.fadeInFrames, w)
                    val path = Path()
                    val steps = 20
                    for (s in 0..steps) {
                        val t = s.toFloat() / steps
                        val env = if (clip.fadeInCurve == FadeCurve.LINEAR) t else t.pow(2.2f)
                        val px = x0 + (fxEnd - x0) * t
                        val py = waveTop + waveH * (1f - env)
                        if (s == 0) path.moveTo(px, py) else path.lineTo(px, py)
                    }
                    drawPath(path, StudioColors.WarmthAmber, style = Stroke(width = 2.dp.toPx()))
                }

                // Draw Fade-Out Envelope Overlay
                if (clip.fadeOutFrames > 0L) {
                    val fxStart = frameToX(clip.timelineEndFrame - clip.fadeOutFrames, w)
                    val path = Path()
                    val steps = 20
                    for (s in 0..steps) {
                        val t = s.toFloat() / steps
                        val invT = 1f - t
                        val env = if (clip.fadeOutCurve == FadeCurve.LINEAR) invT else invT.pow(2.2f)
                        val px = fxStart + (x1 - fxStart) * t
                        val py = waveTop + waveH * (1f - env)
                        if (s == 0) path.moveTo(px, py) else path.lineTo(px, py)
                    }
                    drawPath(path, StudioColors.WarmthAmber, style = Stroke(width = 2.dp.toPx()))
                }
            }

            // Draw Real PCM Waveform Peaks across visible viewport
            if (peaks.isNotEmpty()) {
                val visibleSpan = 1f / zoomLevel
                val startBin = (scrollOffsetFraction * peaks.size).toInt().coerceIn(0, peaks.lastIndex)
                val endBin = ((scrollOffsetFraction + visibleSpan) * peaks.size).toInt().coerceIn(startBin + 1, peaks.size)
                val visibleBins = (endBin - startBin).coerceAtLeast(1)
                val barStep = w / visibleBins.toFloat()

                for (i in 0 until visibleBins) {
                    val amp = peaks[(startBin + i).coerceIn(0, peaks.lastIndex)].coerceIn(0f, 1f)
                    val barH = (amp * waveH * 0.46f).coerceAtLeast(1.5f)
                    val bx = i * barStep
                    drawLine(
                        color = StudioColors.SpectrumCyan,
                        start = Offset(bx, centerY - barH),
                        end = Offset(bx, centerY + barH),
                        strokeWidth = barStep.coerceIn(1.2f, 4.5f)
                    )
                }
            }

            // Selection Range Overlay
            if (selection != null && selection.isValid) {
                val sx0 = frameToX(selection.startFrame, w).coerceIn(0f, w)
                val sx1 = frameToX(selection.endFrame, w).coerceIn(0f, w)
                if (sx1 > sx0) {
                    drawRect(
                        color = StudioColors.SelectionOverlay,
                        topLeft = Offset(sx0, waveTop),
                        size = Size(sx1 - sx0, waveH)
                    )
                    drawLine(StudioColors.SpectrumCyan, Offset(sx0, rulerH), Offset(sx0, h), 2.dp.toPx())
                    drawLine(StudioColors.SpectrumCyan, Offset(sx1, rulerH), Offset(sx1, h), 2.dp.toPx())
                }
            }

            // Playhead Scrub Cursor
            val phX = frameToX(playheadFrame, w)
            if (phX in 0f..w) {
                drawLine(StudioColors.RecordRed, Offset(phX, 0f), Offset(phX, h), 2.dp.toPx())
                val headPath = Path().apply {
                    moveTo(phX - 6.dp.toPx(), 0f)
                    lineTo(phX + 6.dp.toPx(), 0f)
                    lineTo(phX, 10.dp.toPx())
                    close()
                }
                drawPath(headPath, StudioColors.RecordRed)
            }
        }

        if (totalFrames <= 0L) {
            Text(
                text = "Tap REC to capture 24-bit/48kHz audio or Import a track",
                fontSize = 12.sp,
                color = StudioColors.TextMuted,
                modifier = Modifier.align(Alignment.Center)
            )
        } else {
            Text(
                text = "Pinch to zoom • Tap to scrub • ${formatFrames(playheadFrame, sampleRate)}",
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp,
                color = StudioColors.TextSecondary,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 4.dp, end = 8.dp)
            )
        }
    }
}

@Composable
private fun ClipPropertiesPanel(
    clip: AudioClip,
    sampleRate: Int,
    onUpdateGain: (Float) -> Unit,
    onUpdateFades: (Long, FadeCurve, Long, FadeCurve) -> Unit
) {
    val sr = sampleRate.coerceAtLeast(1)
    val maxFadeMs = ((clip.frameCount / 2) * 1000L / sr).coerceIn(10L, 10000L)
    val fadeInMs = (clip.fadeInFrames * 1000L) / sr
    val fadeOutMs = (clip.fadeOutFrames * 1000L) / sr

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(StudioColors.CardSurface)
            .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(10.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("SELECTED CLIP INSPECTOR", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = StudioColors.SpectrumCyan)
            Text(
                text = "Len ${formatFrames(clip.frameCount, sampleRate)}",
                style = StudioMonoStyle,
                color = StudioColors.TextSecondary
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            RotaryKnob(
                label = "CLIP GAIN",
                value = clip.gainDb,
                valueRange = -24f..24f,
                defaultValue = 0f,
                valueText = "%+.1f dB".format(clip.gainDb),
                onValueChange = onUpdateGain,
                accentColor = StudioColors.SpectrumCyan
            )
            RotaryKnob(
                label = "FADE IN",
                value = fadeInMs.toFloat(),
                valueRange = 0f..maxFadeMs.toFloat(),
                defaultValue = 0f,
                valueText = "${fadeInMs} ms",
                onValueChange = { ms ->
                    onUpdateFades(ms.toLong(), clip.fadeInCurve, fadeOutMs, clip.fadeOutCurve)
                },
                accentColor = StudioColors.WarmthAmber
            )
            RotaryKnob(
                label = "FADE OUT",
                value = fadeOutMs.toFloat(),
                valueRange = 0f..maxFadeMs.toFloat(),
                defaultValue = 0f,
                valueText = "${fadeOutMs} ms",
                onValueChange = { ms ->
                    onUpdateFades(fadeInMs, clip.fadeInCurve, ms.toLong(), clip.fadeOutCurve)
                },
                accentColor = StudioColors.WarmthAmber
            )
        }

        // Linear / Logarithmic Fade Curve Toggles
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            FadeCurveToggle(
                title = "In Curve",
                selected = clip.fadeInCurve,
                onSelect = { c -> onUpdateFades(fadeInMs, c, fadeOutMs, clip.fadeOutCurve) }
            )
            FadeCurveToggle(
                title = "Out Curve",
                selected = clip.fadeOutCurve,
                onSelect = { c -> onUpdateFades(fadeInMs, clip.fadeInCurve, fadeOutMs, c) }
            )
        }
    }
}

@Composable
private fun FadeCurveToggle(
    title: String,
    selected: FadeCurve,
    onSelect: (FadeCurve) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, fontSize = 10.sp, color = StudioColors.TextSecondary)
        FadeCurve.entries.forEach { curve ->
            val active = curve == selected
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(if (active) StudioColors.WarmthAmber.copy(alpha = 0.22f) else StudioColors.RackSurface)
                    .border(1.dp, if (active) StudioColors.WarmthAmber else StudioColors.PanelBorder, RoundedCornerShape(4.dp))
                    .clickable { onSelect(curve) }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    curve.label,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (active) StudioColors.WarmthAmber else StudioColors.TextMuted
                )
            }
        }
    }
}

@Composable
private fun EditorActionChip(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val bg = if (enabled) StudioColors.CardSurface else StudioColors.RackSurface
    val content = if (enabled) StudioColors.TextPrimary else StudioColors.TextMuted
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .border(1.dp, if (enabled) StudioColors.PanelBorder else Color(0xFF1A1F28), RoundedCornerShape(6.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(icon, label, tint = content, modifier = Modifier.size(14.dp))
        Text(label, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = content)
    }
}
