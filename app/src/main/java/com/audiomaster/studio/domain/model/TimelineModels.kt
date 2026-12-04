package com.audiomaster.studio.domain.model

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class FadeCurve(val nativeId: Int, val label: String) {
    LINEAR(0, "Linear"),
    LOGARITHMIC(1, "Log")
}

@Serializable
data class AudioClip(
    val id: String = UUID.randomUUID().toString(),
    val sourcePath: String,
    val sourceStartFrame: Long = 0L,
    val frameCount: Long,
    val timelineStartFrame: Long = 0L,
    val gainDb: Float = 0f,
    val fadeInFrames: Long = 0L,
    val fadeInCurve: FadeCurve = FadeCurve.LINEAR,
    val fadeOutFrames: Long = 0L,
    val fadeOutCurve: FadeCurve = FadeCurve.LINEAR
) {
    val timelineEndFrame: Long
        get() = timelineStartFrame + frameCount
}

@Serializable
data class TimeSelection(
    val startFrame: Long,
    val endFrame: Long
) {
    val isValid: Boolean get() = endFrame > startFrame
    val lengthFrames: Long get() = (endFrame - startFrame).coerceAtLeast(0L)
}

@Serializable
data class TimelineState(
    val sampleRate: Int = 48000,
    val clips: List<AudioClip> = emptyList(),
    val selectedClipId: String? = null,
    val selection: TimeSelection? = null
) {
    val totalFrames: Long
        get() = clips.maxOfOrNull { it.timelineEndFrame } ?: 0L

    val durationMs: Long
        get() = if (sampleRate > 0) (totalFrames * 1000L) / sampleRate else 0L
}

enum class ExportFormat(
    val extension: String,
    val mimeType: String,
    val label: String,
    val supportsBitrate: Boolean,
    val supportsCoverArt: Boolean
) {
    WAV_24("wav", "audio/wav", "WAV 24-bit PCM", false, false),
    WAV_16("wav", "audio/wav", "WAV 16-bit CD", false, false),
    FLAC("flac", "audio/flac", "FLAC Lossless", false, true),
    MP3("mp3", "audio/mpeg", "MP3 (LAME)", true, true),
    M4A_AAC("m4a", "audio/mp4", "AAC / M4A", true, true),
    OPUS("opus", "audio/ogg", "Opus", true, false)
}

data class ExportRequest(
    val format: ExportFormat = ExportFormat.MP3,
    val bitrateKbps: Int = 320,
    val sampleRate: Int = 48000,
    val title: String = "Untitled Master",
    val artist: String = "Unknown Artist",
    val album: String = "AudioMaster Studio",
    val year: String = "2026",
    val genre: String = "Mastered",
    val albumArtPath: String? = null
)

data class ExportProgress(
    val isRunning: Boolean = false,
    val stage: String = "",
    val progress: Float = 0f,
    val outputPath: String? = null,
    val integratedLufs: Float? = null,
    val truePeakDbtp: Float? = null,
    val errorMessage: String? = null
)
