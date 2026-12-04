package com.audiomaster.studio.ui.export

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import coil.compose.AsyncImage
import com.audiomaster.studio.data.StudioProject
import com.audiomaster.studio.domain.model.ExportFormat
import com.audiomaster.studio.domain.model.ExportProgress
import com.audiomaster.studio.domain.model.ExportRequest
import com.audiomaster.studio.ui.theme.StudioColors
import com.audiomaster.studio.ui.theme.StudioMonoStyle
import java.io.File

/**
 * Multi-format FFmpeg Master Export & Metadata / Album Art Embedding Dialog.
 */
@Composable
fun ExportMasterDialog(
    project: StudioProject?,
    exportProgress: ExportProgress,
    onStartExport: (ExportRequest, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var format by remember { mutableStateOf(ExportFormat.MP3) }
    var bitrateKbps by remember { mutableIntStateOf(320) }
    var title by remember(project?.id) { mutableStateOf(project?.title ?: "Mastered Track") }
    var artist by remember(project?.id) { mutableStateOf(project?.artist ?: "Studio Artist") }
    var album by remember(project?.id) { mutableStateOf(project?.album ?: "AudioMaster Studio") }
    var year by remember { mutableStateOf("2026") }
    var genre by remember { mutableStateOf("Mastered") }
    var saveToMusic by remember { mutableStateOf(true) }

    Dialog(onDismissRequest = { if (!exportProgress.isRunning) onDismiss() }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(StudioColors.CardSurface)
                .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(14.dp))
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("EXPORT MASTER (FFMPEG)", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = StudioColors.SpectrumCyan)

            // Format Selector
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ExportFormat.entries.forEach { fmt ->
                    FilterChip(
                        selected = format == fmt,
                        onClick = { format = fmt },
                        label = { Text(fmt.label, fontSize = 10.sp) }
                    )
                }
            }

            if (format.supportsBitrate) {
                val bitrates = if (format == ExportFormat.OPUS) listOf(128, 192, 256) else listOf(192, 256, 320)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("Bitrate:", fontSize = 11.sp, color = StudioColors.TextSecondary)
                    bitrates.forEach { br ->
                        FilterChip(
                            selected = bitrateKbps == br,
                            onClick = { bitrateKbps = br },
                            label = { Text("${br} kbps", fontSize = 10.sp) }
                        )
                    }
                }
            }

            // Embedded Album Art Preview + Metadata Tags
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!project?.albumArtPath.isNullOrBlank() && File(project!!.albumArtPath!!).exists()) {
                    AsyncImage(
                        model = File(project.albumArtPath!!),
                        contentDescription = "Cover Art",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(56.dp)
                            .clip(RoundedCornerShape(6.dp))
                    )
                }
                Text(
                    text = if (format.supportsCoverArt && !project?.albumArtPath.isNullOrBlank()) {
                        "Square album art & ID3/MP4/FLAC metadata tags will be embedded."
                    } else if (!format.supportsCoverArt) {
                        "Metadata tags embedded (${format.extension.uppercase()} container does not embed cover art)."
                    } else {
                        "No album art attached yet (capture or pick one in Library)."
                    },
                    fontSize = 10.sp,
                    color = StudioColors.TextSecondary
                )
            }

            OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = artist, onValueChange = { artist = it }, label = { Text("Artist") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = album, onValueChange = { album = it }, label = { Text("Album") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = year, onValueChange = { year = it }, label = { Text("Year") }, singleLine = true, modifier = Modifier.width(84.dp))
            }
            OutlinedTextField(value = genre, onValueChange = { genre = it }, label = { Text("Genre") }, singleLine = true, modifier = Modifier.fillMaxWidth())

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("Save copy to Music/AudioMasterStudio", fontSize = 11.sp, color = StudioColors.TextSecondary)
                Switch(checked = saveToMusic, onCheckedChange = { saveToMusic = it })
            }

            // Real DSP Bounce + FFmpeg Encoding Progress Readout
            if (exportProgress.isRunning) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(exportProgress.stage, fontSize = 11.sp, color = StudioColors.WarmthAmber)
                    LinearProgressIndicator(
                        progress = { exportProgress.progress },
                        modifier = Modifier.fillMaxWidth(),
                        color = StudioColors.SpectrumCyan
                    )
                }
            }

            exportProgress.errorMessage?.let { err ->
                Text(err, fontSize = 11.sp, color = StudioColors.MeterRed)
            }

            exportProgress.outputPath?.let { outPath ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(StudioColors.MeterGreen.copy(alpha = 0.14f))
                        .border(1.dp, StudioColors.MeterGreen.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.CheckCircle, null, tint = StudioColors.MeterGreen)
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Master Exported", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = StudioColors.MeterGreen)
                        if (exportProgress.integratedLufs != null && exportProgress.truePeakDbtp != null) {
                            Text(
                                "Integrated %.1f LUFS • True Peak %.1f dBTP".format(
                                    exportProgress.integratedLufs, exportProgress.truePeakDbtp
                                ),
                                style = StudioMonoStyle,
                                fontSize = 10.sp
                            )
                        }
                    }
                    IconButton(onClick = {
                        val f = File(outPath)
                        if (f.exists()) {
                            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
                            val share = Intent(Intent.ACTION_SEND).apply {
                                type = format.mimeType
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            context.startActivity(Intent.createChooser(share, "Share Mastered Audio"))
                        }
                    }) {
                        Icon(Icons.Default.Share, "Share", tint = StudioColors.SpectrumCyan)
                    }
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(enabled = !exportProgress.isRunning, onClick = onDismiss) {
                    Text("Close")
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    enabled = !exportProgress.isRunning && project != null,
                    onClick = {
                        onStartExport(
                            ExportRequest(
                                format = format,
                                bitrateKbps = bitrateKbps,
                                sampleRate = project?.sampleRate ?: 48000,
                                title = title.trim(),
                                artist = artist.trim(),
                                album = album.trim(),
                                year = year.trim(),
                                genre = genre.trim(),
                                albumArtPath = project?.albumArtPath
                            ),
                            saveToMusic
                        )
                    }
                ) {
                    Text("Render & Encode")
                }
            }
        }
    }
}
