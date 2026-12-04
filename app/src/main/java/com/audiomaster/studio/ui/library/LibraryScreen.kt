package com.audiomaster.studio.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.audiomaster.studio.data.StudioProject
import com.audiomaster.studio.ui.components.formatFrames
import com.audiomaster.studio.ui.theme.StudioColors
import com.audiomaster.studio.ui.theme.StudioMonoStyle
import com.audiomaster.studio.viewmodel.StudioUiState
import java.io.File

/**
 * Dedicated Library & Playback View:
 * - Square album art display with CameraX Capture & Photo Picker shortcuts
 * - Real PCM waveform preview with direct touch scrubbing
 * - Instant Loudness-Matched A/B Bypass button
 * - Project metadata editor, audio file import, and Export trigger
 */
@Composable
fun LibraryScreen(
    state: StudioUiState,
    onSelectProject: (String) -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekFraction: (Float) -> Unit,
    onToggleAbBypass: () -> Unit,
    onToggleAbMatch: () -> Unit,
    onCaptureAlbumArt: (projectId: String) -> Unit,
    onPickAlbumArt: (projectId: String) -> Unit,
    onUpdateMetadata: (projectId: String, title: String, artist: String, album: String) -> Unit,
    onDeleteProject: (String) -> Unit,
    onImportAudio: () -> Unit,
    onOpenExport: () -> Unit,
    modifier: Modifier = Modifier
) {
    var editingMetadataProject by remember { mutableStateOf<StudioProject?>(null) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Active Master Playback Deck with Album Art, Waveform Scrubbing & Loudness-Matched A/B
        state.activeProject?.let { active ->
            ActivePlaybackDeckCard(
                project = active,
                state = state,
                onTogglePlayPause = onTogglePlayPause,
                onSeekFraction = onSeekFraction,
                onToggleAbBypass = onToggleAbBypass,
                onToggleAbMatch = onToggleAbMatch,
                onCaptureArt = { onCaptureAlbumArt(active.id) },
                onPickArt = { onPickAlbumArt(active.id) },
                onEditMeta = { editingMetadataProject = active },
                onExport = onOpenExport
            )
        }

        // Library Header + Import Button
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "STUDIO PROJECTS (${state.projects.size})",
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = StudioColors.TextSecondary
            )
            OutlinedButton(
                onClick = onImportAudio,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                modifier = Modifier.height(30.dp)
            ) {
                Icon(Icons.Default.LibraryMusic, null, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text("Import Audio", fontSize = 11.sp)
            }
        }

        if (state.projects.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(StudioColors.CardSurface)
                    .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.Album, null, tint = StudioColors.TextMuted, modifier = Modifier.size(36.dp))
                    Text("No recordings or imported projects yet", color = StudioColors.TextSecondary, fontSize = 13.sp)
                    Text("Press REC in the top bar or Import Audio to begin mastering", color = StudioColors.TextMuted, fontSize = 11.sp)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(state.projects, key = { it.id }) { proj ->
                    val isActive = proj.id == state.activeProject?.id
                    ProjectLibraryItem(
                        project = proj,
                        isActive = isActive,
                        onSelect = { onSelectProject(proj.id) },
                        onEditMeta = { editingMetadataProject = proj },
                        onDelete = { onDeleteProject(proj.id) }
                    )
                }
            }
        }
    }

    editingMetadataProject?.let { proj ->
        MetadataEditDialog(
            project = proj,
            onDismiss = { editingMetadataProject = null },
            onSave = { title, artist, album ->
                onUpdateMetadata(proj.id, title, artist, album)
                editingMetadataProject = null
            }
        )
    }
}

@Composable
private fun ActivePlaybackDeckCard(
    project: StudioProject,
    state: StudioUiState,
    onTogglePlayPause: () -> Unit,
    onSeekFraction: (Float) -> Unit,
    onToggleAbBypass: () -> Unit,
    onToggleAbMatch: () -> Unit,
    onCaptureArt: () -> Unit,
    onPickArt: () -> Unit,
    onEditMeta: () -> Unit,
    onExport: () -> Unit
) {
    val totalFrames = state.timeline.totalFrames.coerceAtLeast(1L)
    val playFrac = (state.playheadFrame.toFloat() / totalFrames.toFloat()).coerceIn(0f, 1f)
    val abBypass = state.dspChain.abBypassActive

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(StudioColors.CardSurface)
            .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            // 1:1 Square Album Artwork Thumbnail
            Box(
                modifier = Modifier
                    .size(92.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0E131B))
                    .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                if (!project.albumArtPath.isNullOrBlank() && File(project.albumArtPath).exists()) {
                    AsyncImage(
                        model = File(project.albumArtPath),
                        contentDescription = "Album Art",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(Icons.Default.Album, null, tint = StudioColors.TextMuted, modifier = Modifier.size(40.dp))
                }
            }

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = project.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onEditMeta, modifier = Modifier.size(26.dp)) {
                        Icon(Icons.Default.Edit, "Edit Metadata", tint = StudioColors.TextSecondary, modifier = Modifier.size(16.dp))
                    }
                }
                Text(
                    text = "${project.artist} • ${project.album}",
                    fontSize = 11.sp,
                    color = StudioColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${project.bitDepth}-bit / ${project.sampleRate / 1000} kHz • ${
                        if (project.integratedLufs > -69f) "%.1f LUFS".format(project.integratedLufs) else "Unbounced"
                    }",
                    style = StudioMonoStyle,
                    fontSize = 10.sp,
                    color = StudioColors.SpectrumCyan
                )
                Spacer(Modifier.height(2.dp))
                // CameraX Capture + Photo Picker Album Art Buttons
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = onCaptureArt,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Icon(Icons.Default.PhotoCamera, null, modifier = Modifier.size(13.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Camera", fontSize = 10.sp)
                    }
                    OutlinedButton(
                        onClick = onPickArt,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Icon(Icons.Default.PhotoLibrary, null, modifier = Modifier.size(13.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Photo", fontSize = 10.sp)
                    }
                }
            }
        }

        // Scrubbable Real PCM Waveform Preview
        WaveformPreviewScrubber(
            peaks = state.waveformPeaks.ifEmpty { project.waveformPeaks },
            progressFraction = playFrac,
            onSeekFraction = onSeekFraction,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        )

        // Playback Controls + Instant Loudness-Matched A/B Bypass + Export
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onTogglePlayPause,
                colors = ButtonDefaults.buttonColors(
                    containerColor = StudioColors.SpectrumCyan,
                    contentColor = StudioColors.ChassisBg
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier = Modifier.height(34.dp)
            ) {
                Icon(if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (state.isPlaying) "Pause" else "Play", fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }

            // Instant A/B Bypass Button at Matched Loudness
            Button(
                onClick = onToggleAbBypass,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (abBypass) StudioColors.BypassPurple else StudioColors.WarmthAmber,
                    contentColor = StudioColors.ChassisBg
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                modifier = Modifier
                    .height(34.dp)
                    .weight(1f)
            ) {
                Text(
                    text = if (abBypass) {
                        "A: ORIGINAL (%+.1f dB)".format(state.telemetry.abMatchGainDb)
                    } else {
                        "B: MASTERED"
                    },
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }

            FilterChip(
                selected = state.dspChain.abLoudnessMatch,
                onClick = onToggleAbMatch,
                label = { Text("Match", fontSize = 10.sp) }
            )

            IconButton(onClick = onExport, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.FileUpload, "Export", tint = StudioColors.SpectrumCyan)
            }
        }
    }
}

@Composable
private fun ProjectLibraryItem(
    project: StudioProject,
    isActive: Boolean,
    onSelect: () -> Unit,
    onEditMeta: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (isActive) StudioColors.SpectrumCyan.copy(alpha = 0.1f) else StudioColors.CardSurface)
            .border(
                1.dp,
                if (isActive) StudioColors.SpectrumCyan else StudioColors.PanelBorder,
                RoundedCornerShape(8.dp)
            )
            .clickable(onClick = onSelect)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color(0xFF0E131B)),
            contentAlignment = Alignment.Center
        ) {
            if (!project.albumArtPath.isNullOrBlank() && File(project.albumArtPath).exists()) {
                AsyncImage(
                    model = File(project.albumArtPath),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Icon(Icons.Default.MusicNote, null, tint = StudioColors.TextMuted, modifier = Modifier.size(22.dp))
            }
        }

        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(project.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = "${project.artist} • ${formatFrames((project.durationMs * project.sampleRate) / 1000L, project.sampleRate)}",
                fontSize = 10.sp,
                color = StudioColors.TextSecondary,
                maxLines = 1
            )
            // Mini static waveform preview bar
            WaveformPreviewScrubber(
                peaks = project.waveformPeaks,
                progressFraction = 0f,
                onSeekFraction = null,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(16.dp)
            )
        }

        IconButton(onClick = onEditMeta, modifier = Modifier.size(28.dp)) {
            Icon(Icons.Default.Edit, "Edit", tint = StudioColors.TextSecondary, modifier = Modifier.size(16.dp))
        }
        IconButton(onClick = onDelete, modifier = Modifier.size(28.dp)) {
            Icon(Icons.Default.DeleteOutline, "Delete", tint = StudioColors.MeterRed.copy(alpha = 0.8f), modifier = Modifier.size(16.dp))
        }
    }
}

@Composable
fun WaveformPreviewScrubber(
    peaks: List<Float>,
    progressFraction: Float,
    onSeekFraction: ((Float) -> Unit)?,
    modifier: Modifier = Modifier
) {
    val curSeek by rememberUpdatedState(onSeekFraction)
    Canvas(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Color(0xFF0A0D11))
            .then(
                if (onSeekFraction != null) {
                    Modifier.pointerInput(Unit) {
                        detectTapGestures { offset ->
                            curSeek?.invoke((offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f))
                        }
                    }
                } else {
                    Modifier
                }
            )
    ) {
        val w = size.width
        val h = size.height
        val cy = h / 2f
        if (peaks.isEmpty()) return@Canvas

        val count = peaks.size
        val step = w / count.toFloat()
        val splitX = w * progressFraction.coerceIn(0f, 1f)

        for (i in 0 until count) {
            val x = i * step
            val amp = peaks[i].coerceIn(0f, 1f)
            val bh = (amp * h * 0.45f).coerceAtLeast(1.2f)
            val color = if (x <= splitX && onSeekFraction != null) StudioColors.SpectrumCyan else StudioColors.TextMuted.copy(alpha = 0.65f)
            drawLine(color, Offset(x, cy - bh), Offset(x, cy + bh), strokeWidth = step.coerceIn(1.2f, 3f))
        }
        if (onSeekFraction != null) {
            drawLine(StudioColors.RecordRed, Offset(splitX, 0f), Offset(splitX, h), strokeWidth = 2.dp.toPx())
        }
    }
}

@Composable
private fun MetadataEditDialog(
    project: StudioProject,
    onDismiss: () -> Unit,
    onSave: (title: String, artist: String, album: String) -> Unit
) {
    var title by remember { mutableStateOf(project.title) }
    var artist by remember { mutableStateOf(project.artist) }
    var album by remember { mutableStateOf(project.album) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = StudioColors.CardSurface,
        title = { Text("Edit Track Metadata", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Track Title") }, singleLine = true)
                OutlinedTextField(value = artist, onValueChange = { artist = it }, label = { Text("Artist") }, singleLine = true)
                OutlinedTextField(value = album, onValueChange = { album = it }, label = { Text("Album") }, singleLine = true)
            }
        },
        confirmButton = {
            Button(onClick = { onSave(title.trim(), artist.trim(), album.trim()) }) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
