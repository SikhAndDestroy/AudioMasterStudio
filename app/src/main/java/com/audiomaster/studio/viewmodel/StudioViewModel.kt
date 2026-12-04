package com.audiomaster.studio.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.audiomaster.studio.audio.AudioDeviceManager
import com.audiomaster.studio.audio.FFmpegExporter
import com.audiomaster.studio.audio.NativeAudioEngine
import com.audiomaster.studio.data.ProjectRepository
import com.audiomaster.studio.data.StudioProject
import com.audiomaster.studio.data.db.StudioDatabase
import com.audiomaster.studio.domain.editor.EditHistoryManager
import com.audiomaster.studio.domain.editor.StudioSnapshot
import com.audiomaster.studio.domain.editor.TimelineEngine
import com.audiomaster.studio.domain.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

enum class StudioTab(val label: String) {
    EDITOR("Editor"),
    RACK("FX & Master"),
    LIBRARY("Library")
}

data class StudioUiState(
    val activeTab: StudioTab = StudioTab.EDITOR,
    val projects: List<StudioProject> = emptyList(),
    val activeProject: StudioProject? = null,
    val timeline: TimelineState = TimelineState(),
    val dspChain: MasterDspChainState = MasterDspChainState(),
    val eqCurveDb: List<Float> = List(128) { 0f },
    val waveformPeaks: List<Float> = emptyList(),
    val telemetry: LiveTelemetry = LiveTelemetry(),
    val routing: AudioRoutingState = AudioRoutingState(),
    val isEngineReady: Boolean = false,
    val isPlaying: Boolean = false,
    val isRecording: Boolean = false,
    val isMonitoring: Boolean = false,
    val showFeedbackWarningDialog: Boolean = false,
    val playheadFrame: Long = 0L,
    val recordedFrames: Long = 0L,
    val sampleRate: Int = 48000,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val hasClipboard: Boolean = false,
    val selectedModule: DspModuleType = DspModuleType.PARAMETRIC_EQ,
    val hasNoiseProfile: Boolean = false,
    val isCapturingNoiseLive: Boolean = false,
    val exportProgress: ExportProgress = ExportProgress(),
    val statusMessage: String? = null
)

class StudioViewModel(application: Application) : AndroidViewModel(application) {

    private val nativeEngine = NativeAudioEngine()
    private val deviceManager = AudioDeviceManager(application)
    private val repository = ProjectRepository(
        context = application,
        dao = StudioDatabase.getInstance(application).projectDao(),
        nativeEngine = nativeEngine
    )
    private val historyManager = EditHistoryManager()
    private var clipboardClips: List<AudioClip> = emptyList()

    private var activeRecordingFile: File? = null
    private var activeRecordingProjectId: String? = null
    private var telemetryJob: Job? = null
    private var saveJob: Job? = null

    private val _uiState = MutableStateFlow(StudioUiState())
    val uiState: StateFlow<StudioUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            repository.observeProjects().collect { projects ->
                val currentActive = _uiState.value.activeProject
                val refreshedActive = currentActive?.let { act -> projects.firstOrNull { it.id == act.id } }
                    ?: projects.firstOrNull()
                _uiState.update { it.copy(projects = projects) }
                if (currentActive == null && refreshedActive != null) {
                    loadProject(refreshedActive.id)
                } else if (refreshedActive != null && refreshedActive != currentActive) {
                    _uiState.update { it.copy(activeProject = refreshedActive) }
                }
            }
        }

        viewModelScope.launch {
            deviceManager.routingState.collect { routing ->
                _uiState.update { it.copy(routing = routing) }
                // Auto-disable live monitoring if feedback risk appears during hot-plug
                if (routing.hasFeedbackRisk && _uiState.value.isMonitoring) {
                    setInputMonitoring(false)
                    postStatus("Live monitoring paused: headphones disconnected (feedback guard).")
                }
            }
        }
    }

    fun startAudioEngine() {
        deviceManager.startMonitoring { inId, outId ->
            val ok = nativeEngine.setDevices(inId, outId)
            _uiState.update {
                it.copy(
                    isEngineReady = ok,
                    sampleRate = nativeEngine.getSampleRate()
                )
            }
        }

        val routing = deviceManager.routingState.value
        val started = nativeEngine.startEngine(routing.selectedInputId, routing.selectedOutputId, 48000)
        nativeEngine.updateDspChain(_uiState.value.dspChain)
        nativeEngine.setTimelineClips(_uiState.value.timeline.clips)
        _uiState.update {
            it.copy(
                isEngineReady = started,
                sampleRate = nativeEngine.getSampleRate(),
                eqCurveDb = nativeEngine.computeEqCurve(128)
            )
        }
        startTelemetryLoop()
    }

    fun stopAudioEngine() {
        telemetryJob?.cancel()
        if (_uiState.value.isRecording) {
            stopRecording()
        }
        nativeEngine.stopEngine()
        deviceManager.stopMonitoring()
        _uiState.update { it.copy(isEngineReady = false, isPlaying = false, isRecording = false) }
    }

    private fun startTelemetryLoop() {
        telemetryJob?.cancel()
        telemetryJob = viewModelScope.launch {
            while (isActive) {
                val tel = nativeEngine.readTelemetry()
                val mode = nativeEngine.getEngineMode()
                val playhead = nativeEngine.getPlayheadFrame()
                val recFrames = nativeEngine.getRecordedFrames()
                _uiState.update { state ->
                    state.copy(
                        telemetry = tel,
                        isPlaying = (mode == 1),
                        isRecording = (mode == 2),
                        playheadFrame = playhead,
                        recordedFrames = recFrames
                    )
                }
                delay(33L) // ~30 fps studio metering
            }
        }
    }

    // region Hardware Audio I/O & Transport

    fun selectInputDevice(deviceId: Int) {
        deviceManager.selectInputDevice(deviceId)
    }

    fun selectOutputDevice(deviceId: Int) {
        deviceManager.selectOutputDevice(deviceId)
    }

    fun toggleMonitoringRequested() {
        val state = _uiState.value
        if (state.isMonitoring) {
            setInputMonitoring(false)
        } else if (state.routing.hasFeedbackRisk) {
            _uiState.update { it.copy(showFeedbackWarningDialog = true) }
        } else {
            setInputMonitoring(true)
        }
    }

    fun confirmEnableMonitoringWithSpeaker() {
        _uiState.update { it.copy(showFeedbackWarningDialog = false) }
        setInputMonitoring(true)
    }

    fun dismissFeedbackWarningDialog() {
        _uiState.update { it.copy(showFeedbackWarningDialog = false) }
    }

    private fun setInputMonitoring(enabled: Boolean) {
        nativeEngine.setMonitoring(enabled)
        _uiState.update { it.copy(isMonitoring = enabled) }
    }

    fun toggleRecord() {
        if (_uiState.value.isRecording) {
            stopRecording()
        } else {
            startRecording()
        }
    }

    private fun startRecording() {
        val projectId = UUID.randomUUID().toString()
        val wavFile = repository.allocateRecordingWavFile(projectId)
        val ok = nativeEngine.startRecording(wavFile.absolutePath)
        if (ok) {
            activeRecordingFile = wavFile
            activeRecordingProjectId = projectId
            _uiState.update { it.copy(isRecording = true, isPlaying = false, recordedFrames = 0L) }
            postStatus("Recording 24-bit / ${nativeEngine.getSampleRate() / 1000} kHz PCM WAV...")
        } else {
            postStatus("Unable to start recording. Check microphone permission & input device.")
        }
    }

    private fun stopRecording() {
        val frames = nativeEngine.stopRecording()
        val wavFile = activeRecordingFile
        val projectId = activeRecordingProjectId
        activeRecordingFile = null
        activeRecordingProjectId = null
        _uiState.update { it.copy(isRecording = false) }

        if (wavFile != null && projectId != null && wavFile.exists() && frames > 480L) {
            viewModelScope.launch {
                val stamp = SimpleDateFormat("MMM dd HH:mm", Locale.US).format(Date())
                val created = repository.createProjectFromRecordedWav(
                    projectId = projectId,
                    wavFile = wavFile,
                    title = "Take $stamp",
                    artist = "Studio Recording",
                    dspChain = _uiState.value.dspChain
                )
                loadProject(created.id)
                postStatus("Saved 24-bit/48kHz recording (${created.durationMs / 1000.0}s).")
            }
        } else {
            wavFile?.delete()
            postStatus("Recording discarded (too short).")
        }
    }

    fun togglePlayPause() {
        val state = _uiState.value
        if (state.isRecording) return
        if (state.timeline.clips.isEmpty()) {
            postStatus("Record or import an audio track first.")
            return
        }
        if (state.isPlaying) {
            nativeEngine.pausePlayback()
            _uiState.update { it.copy(isPlaying = false) }
        } else {
            nativeEngine.startPlayback()
            _uiState.update { it.copy(isPlaying = true) }
        }
    }

    fun stopPlayback() {
        nativeEngine.stopPlayback()
        _uiState.update { it.copy(isPlaying = false, playheadFrame = 0L) }
    }

    fun seekToFrame(frame: Long) {
        val maxFrame = _uiState.value.timeline.totalFrames.coerceAtLeast(0L)
        val clamped = frame.coerceIn(0L, maxFrame)
        nativeEngine.seekToFrame(clamped)
        _uiState.update { it.copy(playheadFrame = clamped) }
    }

    fun seekToFraction(fraction: Float) {
        val total = _uiState.value.timeline.totalFrames
        if (total <= 0L) return
        seekToFrame((total * fraction.coerceIn(0f, 1f)).toLong())
    }

    // endregion

    // region Navigation & Project Library

    fun selectTab(tab: StudioTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun selectModule(module: DspModuleType) {
        _uiState.update { it.copy(selectedModule = module) }
    }

    fun loadProject(projectId: String) {
        viewModelScope.launch {
            nativeEngine.stopPlayback()
            val project = repository.getProject(projectId) ?: return@launch
            val savedHistory = repository.loadEditHistory(projectId)
            if (savedHistory.isNotEmpty()) {
                historyManager.restore(savedHistory, savedHistory.lastIndex)
            } else {
                historyManager.reset(StudioSnapshot("Loaded Project", project.timeline, project.dspChain))
            }

            nativeEngine.setTimelineClips(project.timeline.clips)
            nativeEngine.updateDspChain(project.dspChain)
            val peaks = if (project.waveformPeaks.isNotEmpty()) {
                project.waveformPeaks
            } else {
                withContext(Dispatchers.IO) { nativeEngine.extractWavPeaks(project.sourceWavPath, 256) }
            }

            _uiState.update {
                it.copy(
                    activeProject = project,
                    timeline = project.timeline,
                    dspChain = project.dspChain,
                    waveformPeaks = peaks,
                    eqCurveDb = nativeEngine.computeEqCurve(128),
                    playheadFrame = 0L,
                    isPlaying = false,
                    canUndo = historyManager.canUndo,
                    canRedo = historyManager.canRedo
                )
            }
        }
    }

    fun importAudioFile(uri: Uri, displayName: String?) {
        viewModelScope.launch {
            postStatus("Decoding audio to 24-bit/48kHz studio PCM...")
            val imported = repository.importAudioFromUri(uri, displayName)
            if (imported != null) {
                loadProject(imported.id)
                postStatus("Imported '${imported.title}' successfully.")
            } else {
                postStatus("Failed to import audio file.")
            }
        }
    }

    fun updateProjectMetadata(projectId: String, title: String, artist: String, album: String) {
        viewModelScope.launch {
            val existing = repository.getProject(projectId) ?: return@launch
            val updated = existing.copy(
                title = title.ifBlank { existing.title },
                artist = artist.ifBlank { existing.artist },
                album = album.ifBlank { existing.album }
            )
            repository.saveProject(updated)
            if (_uiState.value.activeProject?.id == projectId) {
                _uiState.update { it.copy(activeProject = updated) }
            }
            postStatus("Updated project metadata.")
        }
    }

    fun deleteProject(projectId: String) {
        viewModelScope.launch {
            if (_uiState.value.activeProject?.id == projectId) {
                nativeEngine.stopPlayback()
                nativeEngine.setTimelineClips(emptyList())
                _uiState.update {
                    it.copy(activeProject = null, timeline = TimelineState(), waveformPeaks = emptyList())
                }
            }
            repository.deleteProject(projectId)
            postStatus("Project deleted.")
        }
    }

    fun updateAlbumArtFromCapturedFile(projectId: String, file: File) {
        viewModelScope.launch {
            val savedPath = repository.saveSquareAlbumArt(projectId = projectId, sourceFile = file)
            file.delete()
            applySavedAlbumArt(projectId, savedPath)
        }
    }

    fun updateAlbumArtFromPhotoPicker(
        projectId: String,
        uri: Uri,
        cropScale: Float,
        offsetXFraction: Float,
        offsetYFraction: Float
    ) {
        viewModelScope.launch {
            val savedPath = repository.saveSquareAlbumArt(
                projectId = projectId,
                sourceUri = uri,
                cropScale = cropScale,
                cropOffsetXFraction = offsetXFraction,
                cropOffsetYFraction = offsetYFraction
            )
            applySavedAlbumArt(projectId, savedPath)
        }
    }

    private suspend fun applySavedAlbumArt(projectId: String, savedPath: String?) {
        if (savedPath == null) {
            postStatus("Failed to process square album artwork.")
            return
        }
        val project = repository.getProject(projectId) ?: return
        val updated = project.copy(albumArtPath = savedPath)
        repository.saveProject(updated)
        if (_uiState.value.activeProject?.id == projectId) {
            _uiState.update { it.copy(activeProject = updated) }
        }
        postStatus("Square album art saved.")
    }

    // endregion

    // region Non-Destructive Timeline Editing & Undo/Redo

    fun setSelection(selection: TimeSelection?) {
        _uiState.update { it.copy(timeline = it.timeline.copy(selection = selection)) }
    }

    fun selectClip(clipId: String) {
        _uiState.update { it.copy(timeline = it.timeline.copy(selectedClipId = clipId)) }
    }

    fun splitAtPlayhead() {
        val state = _uiState.value
        val updated = TimelineEngine.splitAtFrame(state.timeline, state.playheadFrame)
        if (updated != state.timeline) {
            commitTimelineEdit("Split Clip", updated)
        } else {
            postStatus("Move playhead inside a clip to split.")
        }
    }

    fun trimToSelection() {
        val state = _uiState.value
        val sel = state.timeline.selection ?: run {
            postStatus("Drag selection handles to choose a range to trim.")
            return
        }
        val updated = TimelineEngine.trimToSelection(state.timeline, sel)
        commitTimelineEdit("Trim to Selection", updated)
        seekToFrame(0L)
    }

    fun copySelection() {
        val state = _uiState.value
        val sel = state.timeline.selection ?: run {
            postStatus("Select a range first to copy.")
            return
        }
        val copied = TimelineEngine.copySelection(state.timeline, sel)
        if (copied.isNotEmpty()) {
            clipboardClips = copied
            _uiState.update { it.copy(hasClipboard = true) }
            postStatus("Copied selection (${sel.lengthFrames * 1000 / state.sampleRate} ms).")
        }
    }

    fun cutSelection() {
        val state = _uiState.value
        val sel = state.timeline.selection ?: run {
            postStatus("Select a range first to cut.")
            return
        }
        val copied = TimelineEngine.copySelection(state.timeline, sel)
        if (copied.isNotEmpty()) {
            clipboardClips = copied
            val updated = TimelineEngine.deleteSelection(state.timeline, sel)
            _uiState.update { it.copy(hasClipboard = true) }
            commitTimelineEdit("Cut Selection", updated)
        }
    }

    fun pasteAtPlayhead() {
        if (clipboardClips.isEmpty()) {
            postStatus("Clipboard is empty.")
            return
        }
        val state = _uiState.value
        val updated = TimelineEngine.pasteAtFrame(state.timeline, clipboardClips, state.playheadFrame)
        commitTimelineEdit("Paste Clip", updated)
    }

    fun updateSelectedClipGain(gainDb: Float) {
        val state = _uiState.value
        val clipId = state.timeline.selectedClipId ?: state.timeline.clips.firstOrNull()?.id ?: return
        val updated = TimelineEngine.updateClipGain(state.timeline, clipId, gainDb)
        commitTimelineEdit("Clip Gain ${"%+.1f".format(gainDb)} dB", updated)
    }

    fun updateSelectedClipFades(
        fadeInMs: Long,
        fadeInCurve: FadeCurve,
        fadeOutMs: Long,
        fadeOutCurve: FadeCurve
    ) {
        val state = _uiState.value
        val clipId = state.timeline.selectedClipId ?: state.timeline.clips.firstOrNull()?.id ?: return
        val sr = state.timeline.sampleRate.toLong()
        val updated = TimelineEngine.updateClipFades(
            state = state.timeline,
            clipId = clipId,
            fadeInFrames = (fadeInMs * sr) / 1000L,
            fadeInCurve = fadeInCurve,
            fadeOutFrames = (fadeOutMs * sr) / 1000L,
            fadeOutCurve = fadeOutCurve
        )
        commitTimelineEdit("Update Clip Fades", updated)
    }

    fun undo() {
        val snap = historyManager.undo() ?: return
        applySnapshot(snap)
    }

    fun redo() {
        val snap = historyManager.redo() ?: return
        applySnapshot(snap)
    }

    private fun commitTimelineEdit(label: String, newTimeline: TimelineState) {
        val dsp = _uiState.value.dspChain
        historyManager.push(StudioSnapshot(label, newTimeline, dsp))
        nativeEngine.setTimelineClips(newTimeline.clips)
        _uiState.update {
            it.copy(
                timeline = newTimeline,
                canUndo = historyManager.canUndo,
                canRedo = historyManager.canRedo
            )
        }
        scheduleProjectSave()
    }

    private fun applySnapshot(snapshot: StudioSnapshot) {
        nativeEngine.setTimelineClips(snapshot.timeline.clips)
        nativeEngine.updateDspChain(snapshot.dspChain)
        _uiState.update {
            it.copy(
                timeline = snapshot.timeline,
                dspChain = snapshot.dspChain,
                eqCurveDb = nativeEngine.computeEqCurve(128),
                canUndo = historyManager.canUndo,
                canRedo = historyManager.canRedo
            )
        }
        scheduleProjectSave()
    }

    // endregion

    // region Modular DSP Rack & Restoration

    fun updateDspChain(
        recordUndoLabel: String? = null,
        transform: (MasterDspChainState) -> MasterDspChainState
    ) {
        val next = transform(_uiState.value.dspChain)
        nativeEngine.updateDspChain(next)
        if (recordUndoLabel != null) {
            historyManager.push(StudioSnapshot(recordUndoLabel, _uiState.value.timeline, next))
        }
        _uiState.update {
            it.copy(
                dspChain = next,
                eqCurveDb = nativeEngine.computeEqCurve(128),
                canUndo = historyManager.canUndo,
                canRedo = historyManager.canRedo
            )
        }
        scheduleProjectSave()
    }

    fun toggleAbBypass() {
        updateDspChain { it.copy(abBypassActive = !it.abBypassActive) }
    }

    fun toggleAbLoudnessMatch() {
        updateDspChain { it.copy(abLoudnessMatch = !it.abLoudnessMatch) }
    }

    fun moveModuleOrder(fromIndex: Int, toIndex: Int) {
        updateDspChain("Reorder FX Chain") { it.moveModule(fromIndex, toIndex) }
    }

    fun applyMasteringPreset(presetName: String) {
        val preset = MasteringPresets.all[presetName] ?: return
        updateDspChain("Preset: $presetName") { current ->
            preset.copy(
                abBypassActive = current.abBypassActive,
                abLoudnessMatch = current.abLoudnessMatch
            )
        }
        postStatus("Applied mastering preset '$presetName'.")
    }

    fun captureNoiseProfileFromSelection() {
        val state = _uiState.value
        val sel = state.timeline.selection
        val start = sel?.startFrame ?: 0L
        val length = sel?.lengthFrames?.takeIf { it >= 2048L } ?: minOf(state.timeline.totalFrames, 48000L * 2L)
        if (length < 1024L) {
            postStatus("Need at least 25 ms of audio to learn noise profile.")
            return
        }
        viewModelScope.launch(Dispatchers.Default) {
            val ok = nativeEngine.learnNoiseProfile(start, length)
            _uiState.update { it.copy(hasNoiseProfile = ok) }
            postStatus(if (ok) "Learned spectral noise print from selection." else "Could not learn noise profile.")
        }
    }

    fun toggleLiveNoiseCapture() {
        val next = !_uiState.value.isCapturingNoiseLive
        nativeEngine.setLiveNoiseCapture(next)
        _uiState.update {
            it.copy(
                isCapturingNoiseLive = next,
                hasNoiseProfile = if (!next) true else it.hasNoiseProfile
            )
        }
        postStatus(if (next) "Capturing live room-tone noise print..." else "Noise print captured.")
    }

    // endregion

    // region Offline Bounce & FFmpeg Multi-Format Export

    fun exportProject(request: ExportRequest, saveToPublicMusic: Boolean = true) {
        val project = _uiState.value.activeProject ?: run {
            postStatus("No active project to export.")
            return
        }
        if (_uiState.value.timeline.clips.isEmpty()) {
            postStatus("Timeline has no audio clips.")
            return
        }

        viewModelScope.launch {
            nativeEngine.pausePlayback()
            _uiState.update {
                it.copy(
                    isPlaying = false,
                    exportProgress = ExportProgress(
                        isRunning = true,
                        stage = "Rendering 24-bit DSP Master...",
                        progress = 0f
                    )
                )
            }

            val exportsDir = repository.exportsRoot
            val tempMasterWav = File(exportsDir, "bounce_${project.id}.wav")
            val safeName = request.title.replace(Regex("[^a-zA-Z0-9._ -]"), "_").ifBlank { "Master" }
            val finalFile = File(exportsDir, "${safeName}_${System.currentTimeMillis()}.${request.format.extension}")

            val bounceResult = withContext(Dispatchers.Default) {
                nativeEngine.renderOfflineMaster(tempMasterWav.absolutePath) { p ->
                    _uiState.update { st ->
                        st.copy(
                            exportProgress = st.exportProgress.copy(
                                stage = "Rendering 24-bit DSP Master (${(p * 100).toInt()}%)...",
                                progress = p * 0.5f
                            )
                        )
                    }
                }
            }

            if (!bounceResult.success || !tempMasterWav.exists()) {
                tempMasterWav.delete()
                _uiState.update {
                    it.copy(
                        exportProgress = ExportProgress(
                            isRunning = false,
                            errorMessage = "Native offline DSP render failed."
                        )
                    )
                }
                return@launch
            }

            // Update measured loudness metrics on project entity
            val updatedProject = project.copy(
                integratedLufs = bounceResult.integratedLufs,
                truePeakDbtp = bounceResult.truePeakDbtp
            )
            repository.saveProject(updatedProject)
            _uiState.update { it.copy(activeProject = updatedProject) }

            _uiState.update { st ->
                st.copy(
                    exportProgress = st.exportProgress.copy(
                        stage = "Encoding ${request.format.label} via FFmpeg...",
                        progress = 0.5f,
                        integratedLufs = bounceResult.integratedLufs,
                        truePeakDbtp = bounceResult.truePeakDbtp
                    )
                )
            }

            val durationMs = _uiState.value.timeline.durationMs
            val encodeRes = FFmpegExporter.encodeMasterAudio(
                inputMasterWavPath = tempMasterWav.absolutePath,
                outputPath = finalFile.absolutePath,
                durationMs = durationMs,
                request = request,
                integratedLufs = bounceResult.integratedLufs,
                truePeakDbtp = bounceResult.truePeakDbtp,
                onProgress = { encProg ->
                    _uiState.update { st ->
                        st.copy(
                            exportProgress = st.exportProgress.copy(
                                stage = "Encoding ${request.format.label} (${(encProg * 100).toInt()}%)...",
                                progress = 0.5f + encProg * 0.5f
                            )
                        )
                    }
                }
            )
            tempMasterWav.delete()

            if (encodeRes.success && finalFile.exists()) {
                if (saveToPublicMusic) {
                    FFmpegExporter.saveToMediaStore(
                        context = getApplication(),
                        exportedFile = finalFile,
                        format = request.format,
                        displayTitle = request.title
                    )
                }
                _uiState.update {
                    it.copy(
                        exportProgress = ExportProgress(
                            isRunning = false,
                            stage = "Export Complete",
                            progress = 1f,
                            outputPath = finalFile.absolutePath,
                            integratedLufs = bounceResult.integratedLufs,
                            truePeakDbtp = bounceResult.truePeakDbtp
                        )
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        exportProgress = ExportProgress(
                            isRunning = false,
                            errorMessage = encodeRes.errorLog ?: "FFmpeg encoding failed."
                        )
                    )
                }
            }
        }
    }

    fun resetExportState() {
        _uiState.update { it.copy(exportProgress = ExportProgress()) }
    }

    // endregion

    private fun scheduleProjectSave() {
        val project = _uiState.value.activeProject ?: return
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(400L)
            val state = _uiState.value
            val updated = project.copy(
                durationMs = state.timeline.durationMs,
                timeline = state.timeline,
                dspChain = state.dspChain
            )
            repository.saveProject(updated)
            repository.saveEditHistory(project.id, historyManager.entries)
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    private fun postStatus(msg: String) {
        _uiState.update { it.copy(statusMessage = msg) }
    }

    override fun onCleared() {
        super.onCleared()
        stopAudioEngine()
        nativeEngine.release()
    }
}
