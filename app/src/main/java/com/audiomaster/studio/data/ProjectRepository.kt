package com.audiomaster.studio.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.audiomaster.studio.audio.FFmpegExporter
import com.audiomaster.studio.audio.NativeAudioEngine
import com.audiomaster.studio.data.db.EditHistoryEntity
import com.audiomaster.studio.data.db.ProjectDao
import com.audiomaster.studio.data.db.ProjectEntity
import com.audiomaster.studio.domain.editor.StudioSnapshot
import com.audiomaster.studio.domain.model.AudioClip
import com.audiomaster.studio.domain.model.MasterDspChainState
import com.audiomaster.studio.domain.model.TimelineState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class StudioProject(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val durationMs: Long,
    val sampleRate: Int,
    val bitDepth: Int,
    val channels: Int,
    val sourceWavPath: String,
    val albumArtPath: String?,
    val integratedLufs: Float,
    val truePeakDbtp: Float,
    val waveformPeaks: List<Float>,
    val timeline: TimelineState,
    val dspChain: MasterDspChainState
)

/**
 * Manages app-scoped audio project storage, Room database persistence,
 * album art square cropping/storage, and audio file importing via FFmpeg.
 */
class ProjectRepository(
    private val context: Context,
    private val dao: ProjectDao,
    private val nativeEngine: NativeAudioEngine
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val projectsRoot: File
        get() = File(context.filesDir, "projects").apply { mkdirs() }

    val exportsRoot: File
        get() = File(context.filesDir, "exports").apply { mkdirs() }

    fun observeProjects(): Flow<List<StudioProject>> =
        dao.observeAllProjects().map { list -> list.map { it.toDomain() } }

    fun allocateProjectDir(projectId: String): File =
        File(projectsRoot, projectId).apply { mkdirs() }

    fun allocateRecordingWavFile(projectId: String): File {
        val dir = allocateProjectDir(projectId)
        return File(dir, "take_${System.currentTimeMillis()}.wav")
    }

    suspend fun getProject(projectId: String): StudioProject? = withContext(Dispatchers.IO) {
        dao.getProjectById(projectId)?.toDomain()
    }

    suspend fun createProjectFromRecordedWav(
        projectId: String,
        wavFile: File,
        title: String,
        artist: String = "Studio Session",
        dspChain: MasterDspChainState = MasterDspChainState()
    ): StudioProject = withContext(Dispatchers.IO) {
        val wavInfo = nativeEngine.readWavInfo(wavFile.absolutePath)
        val peaks = nativeEngine.extractWavPeaks(wavFile.absolutePath, 256)
        val now = System.currentTimeMillis()
        val initialClip = AudioClip(
            sourcePath = wavFile.absolutePath,
            sourceStartFrame = 0L,
            frameCount = wavInfo.totalFrames,
            timelineStartFrame = 0L
        )
        val timeline = TimelineState(
            sampleRate = wavInfo.sampleRate,
            clips = listOf(initialClip),
            selectedClipId = initialClip.id
        )
        val project = StudioProject(
            id = projectId,
            title = title,
            artist = artist,
            album = "AudioMaster Studio",
            createdAtMs = now,
            updatedAtMs = now,
            durationMs = wavInfo.durationMs,
            sampleRate = wavInfo.sampleRate,
            bitDepth = wavInfo.bitsPerSample,
            channels = wavInfo.channels,
            sourceWavPath = wavFile.absolutePath,
            albumArtPath = null,
            integratedLufs = -70f,
            truePeakDbtp = -96f,
            waveformPeaks = peaks,
            timeline = timeline,
            dspChain = dspChain
        )
        saveProject(project)
        project
    }

    /**
     * Import any user audio file (WAV/MP3/M4A/FLAC/OGG) from a Content URI,
     * decoding cleanly to 24-bit / 48 kHz studio PCM WAV via FFmpeg.
     */
    suspend fun importAudioFromUri(uri: Uri, displayName: String?): StudioProject? = withContext(Dispatchers.IO) {
        val projectId = UUID.randomUUID().toString()
        val dir = allocateProjectDir(projectId)
        val tempRaw = File(dir, "import_src.bin")
        val targetWav = File(dir, "source_24bit_48k.wav")

        val copied = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempRaw).use { out -> input.copyTo(out) }
            } != null
        }.getOrDefault(false)
        if (!copied || tempRaw.length() == 0L) {
            dir.deleteRecursively()
            return@withContext null
        }

        val decodeRes = FFmpegExporter.decodeToStudioWav24(tempRaw.absolutePath, targetWav.absolutePath)
        tempRaw.delete()
        if (!decodeRes.success || !targetWav.exists()) {
            dir.deleteRecursively()
            return@withContext null
        }

        val cleanTitle = displayName
            ?.substringBeforeLast('.')
            ?.takeIf { it.isNotBlank() }
            ?: "Imported Track"

        createProjectFromRecordedWav(
            projectId = projectId,
            wavFile = targetWav,
            title = cleanTitle,
            artist = "Imported Audio"
        )
    }

    suspend fun saveProject(project: StudioProject) = withContext(Dispatchers.IO) {
        dao.upsertProject(project.copy(updatedAtMs = System.currentTimeMillis()).toEntity())
    }

    suspend fun deleteProject(projectId: String) = withContext(Dispatchers.IO) {
        dao.deleteProjectById(projectId)
        File(projectsRoot, projectId).deleteRecursively()
    }

    suspend fun saveEditHistory(projectId: String, entries: List<StudioSnapshot>) = withContext(Dispatchers.IO) {
        val entities = entries.mapIndexed { idx, snap ->
            EditHistoryEntity(
                projectId = projectId,
                sequenceIndex = idx,
                actionLabel = snap.actionLabel,
                timelineJson = json.encodeToString(snap.timeline),
                dspChainJson = json.encodeToString(snap.dspChain),
                timestampMs = snap.timestampMs
            )
        }
        dao.replaceHistoryForProject(projectId, entities)
    }

    suspend fun loadEditHistory(projectId: String): List<StudioSnapshot> = withContext(Dispatchers.IO) {
        dao.getHistoryForProject(projectId).mapNotNull { entity ->
            runCatching {
                StudioSnapshot(
                    actionLabel = entity.actionLabel,
                    timeline = json.decodeFromString<TimelineState>(entity.timelineJson),
                    dspChain = json.decodeFromString<MasterDspChainState>(entity.dspChainJson),
                    timestampMs = entity.timestampMs
                )
            }.getOrNull()
        }
    }

    /**
     * Save a 1:1 square-cropped 1024x1024 JPEG album art image from a captured file or Photo Picker URI.
     * Supports optional user pan/zoom crop parameters.
     */
    suspend fun saveSquareAlbumArt(
        projectId: String,
        sourceFile: File? = null,
        sourceUri: Uri? = null,
        cropScale: Float = 1f,
        cropOffsetXFraction: Float = 0f,
        cropOffsetYFraction: Float = 0f
    ): String? = withContext(Dispatchers.IO) {
        val rawBitmap = when {
            sourceFile != null -> decodeOrientedBitmap(sourceFile.absolutePath, null)
            sourceUri != null -> decodeOrientedBitmap(null, sourceUri)
            else -> null
        } ?: return@withContext null

        val w = rawBitmap.width
        val h = rawBitmap.height
        val baseSide = minOf(w, h)
        val zoomedSide = (baseSide / cropScale.coerceIn(1f, 4f)).toInt().coerceIn(64, baseSide)
        val maxShiftX = (w - zoomedSide) / 2f
        val maxShiftY = (h - zoomedSide) / 2f
        val left = ((w - zoomedSide) / 2f - cropOffsetXFraction * maxShiftX).toInt().coerceIn(0, w - zoomedSide)
        val top = ((h - zoomedSide) / 2f - cropOffsetYFraction * maxShiftY).toInt().coerceIn(0, h - zoomedSide)

        val cropped = Bitmap.createBitmap(rawBitmap, left, top, zoomedSide, zoomedSide)
        val scaled = Bitmap.createScaledBitmap(cropped, 1024, 1024, true)

        val artFile = File(allocateProjectDir(projectId), "cover_${System.currentTimeMillis()}.jpg")
        FileOutputStream(artFile).use { out ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }
        if (cropped != rawBitmap) cropped.recycle()
        if (scaled != cropped) scaled.recycle()
        rawBitmap.recycle()

        artFile.absolutePath
    }

    private fun decodeOrientedBitmap(filePath: String?, uri: Uri?): Bitmap? {
        val orientation = runCatching {
            val exif = when {
                filePath != null -> ExifInterface(filePath)
                uri != null -> context.contentResolver.openInputStream(uri)?.use { ExifInterface(it) }
                else -> null
            }
            exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val bmp = when {
            filePath != null -> BitmapFactory.decodeFile(filePath)
            uri != null -> context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            else -> null
        } ?: return null

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bmp
        }
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
        if (rotated != bmp) bmp.recycle()
        return rotated
    }

    private fun ProjectEntity.toDomain(): StudioProject {
        val peaks = if (waveformPeaksCsv.isBlank()) {
            emptyList()
        } else {
            waveformPeaksCsv.split(',').mapNotNull { it.toFloatOrNull() }
        }
        val timeline = runCatching { json.decodeFromString<TimelineState>(timelineJson) }
            .getOrDefault(TimelineState(sampleRate = sampleRate))
        val dsp = runCatching { json.decodeFromString<MasterDspChainState>(dspChainJson) }
            .getOrDefault(MasterDspChainState())
        return StudioProject(
            id = id,
            title = title,
            artist = artist,
            album = album,
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs,
            durationMs = durationMs,
            sampleRate = sampleRate,
            bitDepth = bitDepth,
            channels = channels,
            sourceWavPath = sourceWavPath,
            albumArtPath = albumArtPath,
            integratedLufs = integratedLufs,
            truePeakDbtp = truePeakDbtp,
            waveformPeaks = peaks,
            timeline = timeline,
            dspChain = dsp
        )
    }

    private fun StudioProject.toEntity(): ProjectEntity {
        return ProjectEntity(
            id = id,
            title = title,
            artist = artist,
            album = album,
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs,
            durationMs = durationMs,
            sampleRate = sampleRate,
            bitDepth = bitDepth,
            channels = channels,
            sourceWavPath = sourceWavPath,
            albumArtPath = albumArtPath,
            integratedLufs = integratedLufs,
            truePeakDbtp = truePeakDbtp,
            waveformPeaksCsv = waveformPeaks.joinToString(",") { "%.4f".format(it) },
            timelineJson = json.encodeToString(timeline),
            dspChainJson = json.encodeToString(dspChain)
        )
    }
}
