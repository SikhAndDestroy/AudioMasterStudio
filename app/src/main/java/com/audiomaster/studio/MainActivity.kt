package com.audiomaster.studio

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.audiomaster.studio.ui.artwork.CameraXSquareCaptureDialog
import com.audiomaster.studio.ui.artwork.PhotoPickerSquareCropDialog
import com.audiomaster.studio.ui.components.TopHardwareIoBar
import com.audiomaster.studio.ui.editor.WaveformEditorScreen
import com.audiomaster.studio.ui.export.ExportMasterDialog
import com.audiomaster.studio.ui.library.LibraryScreen
import com.audiomaster.studio.ui.rack.EffectsRackScreen
import com.audiomaster.studio.ui.theme.AudioMasterStudioTheme
import com.audiomaster.studio.ui.theme.StudioColors
import com.audiomaster.studio.viewmodel.StudioTab
import com.audiomaster.studio.viewmodel.StudioViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: StudioViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            AudioMasterStudioTheme {
                StudioAppRoot(viewModel = viewModel)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        viewModel.startAudioEngine()
    }

    override fun onStop() {
        super.onStop()
        viewModel.stopAudioEngine()
    }
}

@Composable
private fun StudioAppRoot(viewModel: StudioViewModel) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var showExportDialog by remember { mutableStateOf(false) }
    var cameraTargetProjectId by remember { mutableStateOf<String?>(null) }
    var photoPickerTargetProjectId by remember { mutableStateOf<String?>(null) }
    var pendingCropUri by remember { mutableStateOf<Uri?>(null) }

    // Runtime permissions for Microphone, CameraX, and Bluetooth device enumeration
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted[Manifest.permission.RECORD_AUDIO] == true) {
            viewModel.startAudioEngine()
        }
    }

    LaunchedEffect(Unit) {
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            needed.add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        val missing = needed.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    // Android Photo Picker for existing Album Art
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null && photoPickerTargetProjectId != null) {
            pendingCropUri = uri
        }
    }

    // Audio Document Picker for importing tracks
    val audioImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            var displayName: String? = null
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) displayName = c.getString(0)
            }
            viewModel.importAudioFile(uri, displayName)
        }
    }

    LaunchedEffect(state.statusMessage) {
        state.statusMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
            viewModel.clearStatusMessage()
        }
    }

    Scaffold(
        containerColor = StudioColors.ChassisBg,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            Column(modifier = Modifier.statusBarsPadding()) {
                TopHardwareIoBar(
                    state = state,
                    onSelectInput = viewModel::selectInputDevice,
                    onSelectOutput = viewModel::selectOutputDevice,
                    onToggleMonitoring = viewModel::toggleMonitoringRequested,
                    onToggleRecord = viewModel::toggleRecord,
                    onTogglePlayPause = viewModel::togglePlayPause,
                    onStop = viewModel::stopPlayback,
                    onToggleAbBypass = viewModel::toggleAbBypass,
                    onOpenExport = {
                        viewModel.resetExportState()
                        showExportDialog = true
                    }
                )
            }
        },
        bottomBar = {
            NavigationBar(
                containerColor = StudioColors.RackSurface,
                tonalElevation = 0.dp
            ) {
                NavigationBarItem(
                    selected = state.activeTab == StudioTab.EDITOR,
                    onClick = { viewModel.selectTab(StudioTab.EDITOR) },
                    icon = { Icon(Icons.Default.GraphicEq, "Editor") },
                    label = { Text(StudioTab.EDITOR.label, fontSize = 11.sp) }
                )
                NavigationBarItem(
                    selected = state.activeTab == StudioTab.RACK,
                    onClick = { viewModel.selectTab(StudioTab.RACK) },
                    icon = { Icon(Icons.Default.Equalizer, "FX & Master") },
                    label = { Text(StudioTab.RACK.label, fontSize = 11.sp) }
                )
                NavigationBarItem(
                    selected = state.activeTab == StudioTab.LIBRARY,
                    onClick = { viewModel.selectTab(StudioTab.LIBRARY) },
                    icon = { Icon(Icons.Default.Album, "Library") },
                    label = { Text(StudioTab.LIBRARY.label, fontSize = 11.sp) }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (state.activeTab) {
                StudioTab.EDITOR -> WaveformEditorScreen(
                    state = state,
                    onSeekFrame = viewModel::seekToFrame,
                    onSelectionChange = viewModel::setSelection,
                    onSelectClip = viewModel::selectClip,
                    onSplit = viewModel::splitAtPlayhead,
                    onTrimToSelection = viewModel::trimToSelection,
                    onCut = viewModel::cutSelection,
                    onCopy = viewModel::copySelection,
                    onPaste = viewModel::pasteAtPlayhead,
                    onUndo = viewModel::undo,
                    onRedo = viewModel::redo,
                    onUpdateClipGain = viewModel::updateSelectedClipGain,
                    onUpdateClipFades = viewModel::updateSelectedClipFades,
                    onImportAudio = { audioImportLauncher.launch(arrayOf("audio/*")) }
                )
                StudioTab.RACK -> EffectsRackScreen(
                    state = state,
                    onSelectModule = viewModel::selectModule,
                    onMoveModule = viewModel::moveModuleOrder,
                    onUpdateDsp = viewModel::updateDspChain,
                    onApplyPreset = viewModel::applyMasteringPreset,
                    onToggleAbBypass = viewModel::toggleAbBypass,
                    onToggleAbMatch = viewModel::toggleAbLoudnessMatch,
                    onCaptureNoiseFromSelection = viewModel::captureNoiseProfileFromSelection,
                    onToggleLiveNoiseCapture = viewModel::toggleLiveNoiseCapture
                )
                StudioTab.LIBRARY -> LibraryScreen(
                    state = state,
                    onSelectProject = viewModel::loadProject,
                    onTogglePlayPause = viewModel::togglePlayPause,
                    onSeekFraction = viewModel::seekToFraction,
                    onToggleAbBypass = viewModel::toggleAbBypass,
                    onToggleAbMatch = viewModel::toggleAbLoudnessMatch,
                    onCaptureAlbumArt = { projectId -> cameraTargetProjectId = projectId },
                    onPickAlbumArt = { projectId ->
                        photoPickerTargetProjectId = projectId
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    },
                    onUpdateMetadata = viewModel::updateProjectMetadata,
                    onDeleteProject = viewModel::deleteProject,
                    onImportAudio = { audioImportLauncher.launch(arrayOf("audio/*")) },
                    onOpenExport = {
                        viewModel.resetExportState()
                        showExportDialog = true
                    }
                )
            }
        }
    }

    // Acoustic Feedback Safety Warning Dialog for Live Input Monitoring
    if (state.showFeedbackWarningDialog) {
        AlertDialog(
            onDismissRequest = viewModel::dismissFeedbackWarningDialog,
            containerColor = StudioColors.CardSurface,
            title = { Text("Acoustic Feedback Warning") },
            text = {
                Text(
                    "Built-in Microphone and Device Speaker are both active. Enabling live monitoring " +
                        "without headphones can cause loud acoustic feedback. Connect wired/USB/Bluetooth headphones or proceed at low volume."
                )
            },
            confirmButton = {
                Button(onClick = viewModel::confirmEnableMonitoringWithSpeaker) {
                    Text("Enable Anyway")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissFeedbackWarningDialog) {
                    Text("Cancel")
                }
            }
        )
    }

    // CameraX Square Album Art Capture Dialog
    cameraTargetProjectId?.let { pid ->
        CameraXSquareCaptureDialog(
            onCapturedFile = { file ->
                cameraTargetProjectId = null
                viewModel.updateAlbumArtFromCapturedFile(pid, file)
            },
            onDismiss = { cameraTargetProjectId = null }
        )
    }

    // Android Photo Picker Square Crop Dialog
    val cropUri = pendingCropUri
    val cropPid = photoPickerTargetProjectId
    if (cropUri != null && cropPid != null) {
        PhotoPickerSquareCropDialog(
            imageUri = cropUri,
            onConfirmCrop = { scale, ox, oy ->
                pendingCropUri = null
                photoPickerTargetProjectId = null
                viewModel.updateAlbumArtFromPhotoPicker(cropPid, cropUri, scale, ox, oy)
            },
            onDismiss = {
                pendingCropUri = null
                photoPickerTargetProjectId = null
            }
        )
    }

    // FFmpeg Multi-Format Master Export Dialog
    if (showExportDialog) {
        ExportMasterDialog(
            project = state.activeProject,
            exportProgress = state.exportProgress,
            onStartExport = viewModel::exportProject,
            onDismiss = {
                showExportDialog = false
                viewModel.resetExportState()
            }
        )
    }
}
