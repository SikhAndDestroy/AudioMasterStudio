package com.audiomaster.studio.audio

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import com.audiomaster.studio.domain.model.ExportFormat
import com.audiomaster.studio.domain.model.ExportRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import kotlin.coroutines.resume

data class FFmpegEncodeResult(
    val success: Boolean,
    val outputPath: String,
    val errorLog: String? = null
)

/**
 * Multi-format Audio Encoder, Decoder, and Metadata/Album Art Embedder powered by FFmpegKit.
 * Drives real encoding progress from FFmpeg StatisticsCallback (zero simulated progress bars).
 */
object FFmpegExporter {

    /**
     * Pure deterministic FFmpeg argument builder for multi-format encoding with metadata & album art.
     */
    fun buildEncodeArguments(
        inputMasterWavPath: String,
        outputPath: String,
        request: ExportRequest,
        integratedLufs: Float? = null,
        truePeakDbtp: Float? = null
    ): List<String> {
        val args = mutableListOf("-y", "-i", inputMasterWavPath)
        val hasArt = request.format.supportsCoverArt &&
            !request.albumArtPath.isNullOrBlank() &&
            File(request.albumArtPath).exists()

        if (hasArt) {
            args += listOf("-i", request.albumArtPath!!)
            args += listOf("-map", "0:a:0", "-map", "1:v:0")
        } else {
            args += listOf("-map", "0:a:0")
        }

        // Sample rate
        args += listOf("-ar", request.sampleRate.toString())

        // Codec & container parameters
        when (request.format) {
            ExportFormat.WAV_24 -> {
                args += listOf("-c:a", "pcm_s24le")
            }
            ExportFormat.WAV_16 -> {
                args += listOf("-c:a", "pcm_s16le")
            }
            ExportFormat.FLAC -> {
                args += listOf("-c:a", "flac", "-compression_level", "8")
                if (hasArt) {
                    args += listOf("-c:v", "mjpeg", "-disposition:v:0", "attached_pic")
                }
            }
            ExportFormat.MP3 -> {
                args += listOf("-c:a", "libmp3lame", "-b:a", "${request.bitrateKbps}k", "-id3v2_version", "3")
                if (hasArt) {
                    args += listOf(
                        "-c:v", "mjpeg",
                        "-disposition:v:0", "attached_pic",
                        "-metadata:s:v", "title=Album cover",
                        "-metadata:s:v", "comment=Cover (front)"
                    )
                }
            }
            ExportFormat.M4A_AAC -> {
                args += listOf("-c:a", "aac", "-b:a", "${request.bitrateKbps}k", "-movflags", "+faststart")
                if (hasArt) {
                    args += listOf("-c:v", "mjpeg", "-disposition:v:0", "attached_pic")
                }
            }
            ExportFormat.OPUS -> {
                args += listOf("-c:a", "libopus", "-b:a", "${request.bitrateKbps}k")
            }
        }

        // Standard metadata tags
        if (request.title.isNotBlank()) args += listOf("-metadata", "title=${request.title}")
        if (request.artist.isNotBlank()) args += listOf("-metadata", "artist=${request.artist}")
        if (request.album.isNotBlank()) args += listOf("-metadata", "album=${request.album}")
        if (request.year.isNotBlank()) args += listOf("-metadata", "date=${request.year}")
        if (request.genre.isNotBlank()) args += listOf("-metadata", "genre=${request.genre}")

        val comment = buildString {
            append("Mastered in AudioMaster Studio")
            if (integratedLufs != null) append(" | %.1f LUFS".format(integratedLufs))
            if (truePeakDbtp != null) append(" | %.1f dBTP".format(truePeakDbtp))
        }
        args += listOf("-metadata", "comment=$comment")
        args += outputPath
        return args
    }

    /**
     * Encode rendered 24-bit WAV into target format with real progress callback from FFmpeg statistics.
     */
    suspend fun encodeMasterAudio(
        inputMasterWavPath: String,
        outputPath: String,
        durationMs: Long,
        request: ExportRequest,
        integratedLufs: Float?,
        truePeakDbtp: Float?,
        onProgress: (Float) -> Unit
    ): FFmpegEncodeResult = withContext(Dispatchers.IO) {
        val args = buildEncodeArguments(
            inputMasterWavPath = inputMasterWavPath,
            outputPath = outputPath,
            request = request,
            integratedLufs = integratedLufs,
            truePeakDbtp = truePeakDbtp
        )
        executeFfmpegAsync(args.toTypedArray(), durationMs, onProgress, outputPath)
    }

    /**
     * Decode any imported audio file (MP3, M4A, FLAC, OGG, WAV) into standard 24-bit / 48 kHz
     * stereo PCM WAV for zero-loss native editing and DSP processing.
     */
    suspend fun decodeToStudioWav24(
        inputPath: String,
        outputWavPath: String
    ): FFmpegEncodeResult = withContext(Dispatchers.IO) {
        val args = arrayOf(
            "-y",
            "-i", inputPath,
            "-vn",
            "-ar", "48000",
            "-ac", "2",
            "-c:a", "pcm_s24le",
            outputWavPath
        )
        executeFfmpegAsync(args, 0L, {}, outputWavPath)
    }

    /**
     * Copy exported audio file into Android public Music/AudioMasterStudio collection via MediaStore.
     */
    suspend fun saveToMediaStore(
        context: Context,
        exportedFile: File,
        format: ExportFormat,
        displayTitle: String
    ): Boolean = withContext(Dispatchers.IO) {
        if (!exportedFile.exists()) return@withContext false
        val safeName = displayTitle.replace(Regex("[^a-zA-Z0-9._ -]"), "_").ifBlank { "Master" }
        val fileName = "$safeName.${format.extension}"

        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Audio.Media.MIME_TYPE, format.mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/AudioMasterStudio")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
        }

        val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: return@withContext false
        try {
            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(exportedFile).use { input ->
                    input.copyTo(out)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }
            true
        } catch (_: Exception) {
            resolver.delete(uri, null, null)
            false
        }
    }

    private suspend fun executeFfmpegAsync(
        args: Array<String>,
        durationMs: Long,
        onProgress: (Float) -> Unit,
        outputPath: String
    ): FFmpegEncodeResult = suspendCancellableCoroutine { cont ->
        val session = FFmpegKit.executeWithArgumentsAsync(
            args,
            { finishedSession ->
                val ok = ReturnCode.isSuccess(finishedSession.returnCode)
                if (ok) onProgress(1f)
                if (cont.isActive) {
                    cont.resume(
                        FFmpegEncodeResult(
                            success = ok,
                            outputPath = outputPath,
                            errorLog = if (ok) null else finishedSession.allLogsAsString?.takeLast(600)
                        )
                    )
                }
            },
            { /* log callback */ },
            { stats ->
                if (durationMs > 0L && stats != null) {
                    val fraction = (stats.time.toFloat() / durationMs.toFloat()).coerceIn(0f, 0.99f)
                    onProgress(fraction)
                }
            }
        )
        cont.invokeOnCancellation {
            runCatching { FFmpegKit.cancel(session.sessionId) }
        }
    }
}
