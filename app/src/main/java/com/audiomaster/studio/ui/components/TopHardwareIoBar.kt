package com.audiomaster.studio.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.audiomaster.studio.domain.model.AudioDeviceCategory
import com.audiomaster.studio.domain.model.AudioDeviceOption
import com.audiomaster.studio.ui.theme.StudioColors
import com.audiomaster.studio.ui.theme.StudioMonoStyle
import com.audiomaster.studio.viewmodel.StudioUiState

@Composable
fun TopHardwareIoBar(
    state: StudioUiState,
    onSelectInput: (Int) -> Unit,
    onSelectOutput: (Int) -> Unit,
    onToggleMonitoring: () -> Unit,
    onToggleRecord: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onStop: () -> Unit,
    onToggleAbBypass: () -> Unit,
    onOpenExport: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(StudioColors.RackSurface)
            .border(1.dp, StudioColors.PanelBorder)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Row 1: Hardware Input & Output Device Dropdown Selectors
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HardwareDeviceDropdown(
                label = "INPUT",
                selected = state.routing.selectedInput,
                options = state.routing.inputDevices,
                onSelect = onSelectInput,
                accentColor = StudioColors.RecordRed,
                modifier = Modifier.weight(1f)
            )
            HardwareDeviceDropdown(
                label = "OUTPUT",
                selected = state.routing.selectedOutput,
                options = state.routing.outputDevices,
                onSelect = onSelectOutput,
                accentColor = StudioColors.SpectrumCyan,
                modifier = Modifier.weight(1f)
            )
        }

        // Optional Bluetooth SCO / Acoustic Feedback Warning Banner
        state.routing.routingWarning?.let { warning ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(StudioColors.WarmthAmber.copy(alpha = 0.14f))
                    .border(1.dp, StudioColors.WarmthAmber.copy(alpha = 0.4f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Default.Warning, null, tint = StudioColors.WarmthAmber, modifier = Modifier.size(14.dp))
                Text(warning, fontSize = 10.sp, color = StudioColors.WarmthAmber, maxLines = 2)
            }
        }

        // Row 2: Transport Controls, Live Monitor, 24-bit/48kHz Readout, A/B Bypass, Export
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Record Button
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(
                        if (state.isRecording) StudioColors.RecordRed
                        else StudioColors.CardSurface
                    )
                    .border(1.5.dp, StudioColors.RecordRed, CircleShape)
                    .clickable(onClick = onToggleRecord),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (state.isRecording) Icons.Default.Stop else Icons.Default.FiberManualRecord,
                    contentDescription = "Record 24-bit WAV",
                    tint = if (state.isRecording) Color.White else StudioColors.RecordRed,
                    modifier = Modifier.size(18.dp)
                )
            }

            // Play / Pause Button
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (state.isPlaying) StudioColors.SpectrumCyan else StudioColors.CardSurface)
                    .border(1.dp, StudioColors.SpectrumCyan, CircleShape)
                    .clickable(onClick = onTogglePlayPause),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = "Play or Pause",
                    tint = if (state.isPlaying) StudioColors.ChassisBg else StudioColors.SpectrumCyan,
                    modifier = Modifier.size(20.dp)
                )
            }

            // Stop Button
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(StudioColors.CardSurface)
                    .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(6.dp))
                    .clickable(onClick = onStop),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Stop, "Stop", tint = StudioColors.TextPrimary, modifier = Modifier.size(16.dp))
            }

            // Live Latency-Safe Input Monitor Toggle
            val monBg = if (state.isMonitoring) StudioColors.MeterGreen.copy(alpha = 0.22f) else StudioColors.CardSurface
            val monBorder = if (state.isMonitoring) StudioColors.MeterGreen else StudioColors.PanelBorder
            Row(
                modifier = Modifier
                    .height(32.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(monBg)
                    .border(1.dp, monBorder, RoundedCornerShape(6.dp))
                    .clickable(onClick = onToggleMonitoring)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    Icons.Default.Headphones,
                    contentDescription = "Input Monitor",
                    tint = if (state.isMonitoring) StudioColors.MeterGreen else StudioColors.TextSecondary,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "MON",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (state.isMonitoring) StudioColors.MeterGreen else StudioColors.TextSecondary
                )
            }

            // Instant A/B Bypass Toggle (Loudness-Matched)
            val abBypass = state.dspChain.abBypassActive
            Row(
                modifier = Modifier
                    .height(32.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(
                        if (abBypass) StudioColors.BypassPurple.copy(alpha = 0.25f)
                        else StudioColors.WarmthAmber.copy(alpha = 0.16f)
                    )
                    .border(
                        1.dp,
                        if (abBypass) StudioColors.BypassPurple else StudioColors.WarmthAmber,
                        RoundedCornerShape(6.dp)
                    )
                    .clickable(onClick = onToggleAbBypass)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (abBypass) "A: ORIG" else "B: MSTR",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (abBypass) StudioColors.BypassPurple else StudioColors.WarmthAmber
                )
            }

            Spacer(Modifier.weight(1f))

            // 24-bit / 48 kHz Clock + Timecode
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = if (state.isRecording) {
                        "REC ${formatFrames(state.recordedFrames, state.sampleRate)}"
                    } else {
                        formatFrames(state.playheadFrame, state.sampleRate)
                    },
                    style = StudioMonoStyle,
                    fontSize = 11.sp,
                    color = if (state.isRecording) StudioColors.RecordRed else StudioColors.SpectrumCyan
                )
                Text(
                    text = "24b/${state.sampleRate / 1000}kHz",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    color = StudioColors.TextMuted
                )
            }

            // Export Master Button
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(StudioColors.SpectrumCyan.copy(alpha = 0.16f))
                    .border(1.dp, StudioColors.SpectrumCyan.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                    .clickable(onClick = onOpenExport),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.FileUpload, "Export Master", tint = StudioColors.SpectrumCyan, modifier = Modifier.size(16.dp))
            }
        }

        // Row 3: Live Input / Output Stereo Meter Strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = if (state.isRecording || state.isMonitoring) "IN" else "OUT",
                fontFamily = FontFamily.Monospace,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                color = StudioColors.TextMuted
            )
            val pkL = if (state.isRecording) state.telemetry.inputLevelDb else state.telemetry.peakLeftDb
            val pkR = if (state.isRecording) state.telemetry.inputLevelDb else state.telemetry.peakRightDb
            StereoLevelMeter(
                peakLeftDb = pkL,
                peakRightDb = pkR,
                rmsLeftDb = if (state.isRecording) pkL - 4f else state.telemetry.rmsLeftDb,
                rmsRightDb = if (state.isRecording) pkR - 4f else state.telemetry.rmsRightDb,
                modifier = Modifier
                    .weight(1f)
                    .height(14.dp)
            )
            Text(
                text = if (pkL <= -90f) "-inf" else "%+.1f".format(maxOf(pkL, pkR)),
                style = StudioMonoStyle,
                fontSize = 9.sp,
                color = if (maxOf(pkL, pkR) > -0.5f) StudioColors.MeterRed else StudioColors.TextSecondary
            )
        }
    }
}

@Composable
private fun HardwareDeviceDropdown(
    label: String,
    selected: AudioDeviceOption?,
    options: List<AudioDeviceOption>,
    onSelect: (Int) -> Unit,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(StudioColors.CardSurface)
                .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(6.dp))
                .clickable { expanded = true }
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = iconForCategory(selected?.category),
                contentDescription = label,
                tint = accentColor,
                modifier = Modifier.size(15.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(label, fontSize = 8.sp, fontWeight = FontWeight.Bold, color = StudioColors.TextMuted)
                Text(
                    text = selected?.label ?: "Detecting...",
                    fontSize = 11.sp,
                    color = StudioColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(Icons.Default.ArrowDropDown, null, tint = StudioColors.TextSecondary, modifier = Modifier.size(16.dp))
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(StudioColors.CardSurface)
        ) {
            options.forEach { dev ->
                DropdownMenuItem(
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(iconForCategory(dev.category), null, tint = accentColor, modifier = Modifier.size(16.dp))
                            Column {
                                Text(dev.name, fontSize = 12.sp, color = StudioColors.TextPrimary)
                                Text(
                                    "${dev.category.displayTag} • ${dev.sampleRates.maxOrNull() ?: 48000} Hz",
                                    fontSize = 10.sp,
                                    color = StudioColors.TextSecondary
                                )
                            }
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelect(dev.id)
                    }
                )
            }
        }
    }
}

private fun iconForCategory(cat: AudioDeviceCategory?): ImageVector = when (cat) {
    AudioDeviceCategory.USB_AUDIO -> Icons.Default.Usb
    AudioDeviceCategory.WIRED_HEADSET -> Icons.Default.HeadsetMic
    AudioDeviceCategory.BLUETOOTH_SCO,
    AudioDeviceCategory.BLUETOOTH_A2DP,
    AudioDeviceCategory.BLUETOOTH_BLE -> Icons.Default.BluetoothAudio
    AudioDeviceCategory.BUILTIN_SPEAKER -> Icons.Default.Speaker
    AudioDeviceCategory.HDMI_LINE -> Icons.Default.SettingsInputComponent
    else -> Icons.Default.Mic
}

fun formatFrames(frames: Long, sampleRate: Int): String {
    val sr = sampleRate.coerceAtLeast(1)
    val totalMs = (frames * 1000L) / sr
    val minutes = totalMs / 60000L
    val seconds = (totalMs % 60000L) / 1000L
    val millis = totalMs % 1000L
    return "%02d:%02d.%03d".format(minutes, seconds, millis)
}
