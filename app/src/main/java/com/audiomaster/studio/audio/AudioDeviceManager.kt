package com.audiomaster.studio.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.audiomaster.studio.domain.model.AudioDeviceCategory
import com.audiomaster.studio.domain.model.AudioDeviceOption
import com.audiomaster.studio.domain.model.AudioRoutingState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Hardware Audio I/O & Routing manager built on Android AudioManager & AudioDeviceInfo.
 * - Real-time enumeration of Built-in Mics, Wired Headsets, USB Audio Interfaces,
 *   Bluetooth SCO/A2DP/BLE devices, and Device Speakers.
 * - Graceful hot-plugging via AudioDeviceCallback.
 * - Bluetooth SCO / Communication device management (API 31+ & legacy API 26-30).
 * - Acoustic feedback-loop risk detection for safe real-time input monitoring.
 */
class AudioDeviceManager(context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _routingState = MutableStateFlow(AudioRoutingState())
    val routingState: StateFlow<AudioRoutingState> = _routingState.asStateFlow()

    private var onDevicesChangedCallback: ((inputId: Int, outputId: Int) -> Unit)? = null

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshDevices(autoSwitchToNewExternal = true, addedDevices = addedDevices)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshDevices(autoSwitchToNewExternal = false, addedDevices = null)
        }
    }

    fun startMonitoring(onDevicesChanged: (inputId: Int, outputId: Int) -> Unit) {
        onDevicesChangedCallback = onDevicesChanged
        audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler)
        refreshDevices(autoSwitchToNewExternal = false, addedDevices = null)
    }

    fun stopMonitoring() {
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
        releaseBluetoothScoIfActive()
        onDevicesChangedCallback = null
    }

    fun selectInputDevice(deviceId: Int) {
        val current = _routingState.value
        val target = current.inputDevices.firstOrNull { it.id == deviceId } ?: return
        applyBluetoothRoutingForInput(target)
        updateRoutingState(
            inputs = current.inputDevices,
            outputs = current.outputDevices,
            selectedInputId = target.id,
            selectedOutputId = current.selectedOutputId
        )
        onDevicesChangedCallback?.invoke(target.id, current.selectedOutputId)
    }

    fun selectOutputDevice(deviceId: Int) {
        val current = _routingState.value
        val target = current.outputDevices.firstOrNull { it.id == deviceId } ?: return
        if (target.category == AudioDeviceCategory.BLUETOOTH_A2DP && current.isBluetoothScoActive) {
            releaseBluetoothScoIfActive()
        }
        updateRoutingState(
            inputs = current.inputDevices,
            outputs = current.outputDevices,
            selectedInputId = current.selectedInputId,
            selectedOutputId = target.id
        )
        onDevicesChangedCallback?.invoke(current.selectedInputId, target.id)
    }

    private fun refreshDevices(
        autoSwitchToNewExternal: Boolean,
        addedDevices: Array<out AudioDeviceInfo>?
    ) {
        val rawInputs = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        val rawOutputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)

        val inputList = buildDeviceList(rawInputs, isInput = true)
        val outputList = buildDeviceList(rawOutputs, isInput = false)

        val prev = _routingState.value
        var nextIn = if (inputList.any { it.id == prev.selectedInputId }) prev.selectedInputId else 0
        var nextOut = if (outputList.any { it.id == prev.selectedOutputId }) prev.selectedOutputId else 0

        // Gracefully route to newly plugged USB audio interface or wired headset
        if (autoSwitchToNewExternal && !addedDevices.isNullOrEmpty()) {
            val newExternalIn = addedDevices.firstOrNull {
                it.isSource && isExternalPriorityDevice(it.type)
            }
            val newExternalOut = addedDevices.firstOrNull {
                it.isSink && isExternalPriorityDevice(it.type)
            }
            if (newExternalIn != null) nextIn = newExternalIn.id
            if (newExternalOut != null) nextOut = newExternalOut.id
        }

        val chosenIn = inputList.firstOrNull { it.id == nextIn }
        if (chosenIn != null) {
            applyBluetoothRoutingForInput(chosenIn)
        }

        updateRoutingState(inputList, outputList, nextIn, nextOut)
        if (nextIn != prev.selectedInputId || nextOut != prev.selectedOutputId) {
            onDevicesChangedCallback?.invoke(nextIn, nextOut)
        }
    }

    private fun updateRoutingState(
        inputs: List<AudioDeviceOption>,
        outputs: List<AudioDeviceOption>,
        selectedInputId: Int,
        selectedOutputId: Int
    ) {
        val inDev = inputs.firstOrNull { it.id == selectedInputId } ?: inputs.firstOrNull()
        val outDev = outputs.firstOrNull { it.id == selectedOutputId } ?: outputs.firstOrNull()

        val btScoActive = inDev?.category == AudioDeviceCategory.BLUETOOTH_SCO
        val feedbackRisk = detectFeedbackRisk(inDev, outDev)
        val warning = when {
            btScoActive && outDev?.category == AudioDeviceCategory.BLUETOOTH_A2DP ->
                "Bluetooth Mic uses SCO voice mode (16 kHz mono); A2DP stereo output may switch to HFP."
            feedbackRisk ->
                "Built-in Mic + Built-in Speaker selected: wear headphones before enabling live monitoring to avoid acoustic feedback."
            else -> null
        }

        _routingState.value = AudioRoutingState(
            inputDevices = inputs,
            outputDevices = outputs,
            selectedInputId = selectedInputId,
            selectedOutputId = selectedOutputId,
            isBluetoothScoActive = btScoActive,
            hasFeedbackRisk = feedbackRisk,
            routingWarning = warning
        )
    }

    private fun applyBluetoothRoutingForInput(device: AudioDeviceOption) {
        if (device.category == AudioDeviceCategory.BLUETOOTH_SCO ||
            device.category == AudioDeviceCategory.BLUETOOTH_BLE
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val commDev = audioManager.availableCommunicationDevices
                    .firstOrNull { it.id == device.id || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                if (commDev != null) {
                    runCatching { audioManager.setCommunicationDevice(commDev) }
                }
            } else {
                @Suppress("DEPRECATION")
                runCatching {
                    audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                    audioManager.startBluetoothSco()
                    audioManager.isBluetoothScoOn = true
                }
            }
        } else {
            releaseBluetoothScoIfActive()
        }
    }

    private fun releaseBluetoothScoIfActive() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { audioManager.clearCommunicationDevice() }
        } else {
            @Suppress("DEPRECATION")
            runCatching {
                if (audioManager.isBluetoothScoOn) {
                    audioManager.stopBluetoothSco()
                    audioManager.isBluetoothScoOn = false
                }
                audioManager.mode = AudioManager.MODE_NORMAL
            }
        }
    }

    private fun buildDeviceList(devices: Array<AudioDeviceInfo>, isInput: Boolean): List<AudioDeviceOption> {
        val result = mutableListOf(
            AudioDeviceOption(
                id = 0,
                name = if (isInput) "System Default Input" else "System Default Output",
                category = if (isInput) AudioDeviceCategory.BUILTIN_MIC else AudioDeviceCategory.BUILTIN_SPEAKER,
                isInput = isInput,
                sampleRates = listOf(48000),
                channelCounts = listOf(if (isInput) 1 else 2),
                isDefault = true
            )
        )

        val filtered = devices.filter { isSupportedUserDevice(it.type, isInput) }
            .distinctBy { it.id }

        for (info in filtered) {
            val cat = mapCategory(info.type)
            val rawName = info.productName?.toString()?.trim().orEmpty()
            val cleanName = if (rawName.isNotBlank() && !rawName.equals(Build.MODEL, ignoreCase = true)) {
                rawName
            } else {
                defaultNameForType(info.type)
            }
            result.add(
                AudioDeviceOption(
                    id = info.id,
                    name = cleanName,
                    category = cat,
                    isInput = isInput,
                    sampleRates = info.sampleRates.toList().ifEmpty { listOf(48000) },
                    channelCounts = info.channelCounts.toList().ifEmpty { listOf(if (isInput) 1 else 2) }
                )
            )
        }
        return result
    }

    companion object {
        fun detectFeedbackRisk(input: AudioDeviceOption?, output: AudioDeviceOption?): Boolean {
            if (input == null || output == null) return false
            val inIsBuiltIn = input.category == AudioDeviceCategory.BUILTIN_MIC
            val outIsSpeaker = output.category == AudioDeviceCategory.BUILTIN_SPEAKER
            return inIsBuiltIn && outIsSpeaker
        }

        private fun isExternalPriorityDevice(type: Int): Boolean = when (type) {
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> true
            else -> false
        }

        private fun isSupportedUserDevice(type: Int, isInput: Boolean): Boolean = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> isInput
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> !isInput
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> !isInput
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> true
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> !isInput
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> true
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> true
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> !isInput
            AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_HDMI -> true
            else -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER
                } else {
                    false
                }
            }
        }

        private fun mapCategory(type: Int): AudioDeviceCategory = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> AudioDeviceCategory.BUILTIN_MIC
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> AudioDeviceCategory.BUILTIN_SPEAKER
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> AudioDeviceCategory.WIRED_HEADSET
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> AudioDeviceCategory.USB_AUDIO
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> AudioDeviceCategory.BLUETOOTH_SCO
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> AudioDeviceCategory.BLUETOOTH_A2DP
            AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_HDMI -> AudioDeviceCategory.HDMI_LINE
            else -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    (type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER)
                ) {
                    AudioDeviceCategory.BLUETOOTH_BLE
                } else {
                    AudioDeviceCategory.OTHER
                }
            }
        }

        private fun defaultNameForType(type: Int): String = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> "Internal Microphone"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Device Speaker"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headset"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired Headphones"
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Audio Interface"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth Headset (SCO)"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth Audio (A2DP)"
            AudioDeviceInfo.TYPE_LINE_ANALOG -> "Line Audio"
            else -> "Audio Device"
        }
    }
}
