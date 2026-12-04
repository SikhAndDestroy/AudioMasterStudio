package com.audiomaster.studio.domain.model

enum class AudioDeviceCategory(val displayTag: String) {
    BUILTIN_MIC("Built-in Mic"),
    BUILTIN_SPEAKER("Speaker"),
    WIRED_HEADSET("Wired"),
    USB_AUDIO("USB Audio"),
    BLUETOOTH_SCO("BT Voice"),
    BLUETOOTH_A2DP("BT Stereo"),
    BLUETOOTH_BLE("BLE Audio"),
    HDMI_LINE("Line/HDMI"),
    OTHER("Audio Device")
}

data class AudioDeviceOption(
    val id: Int,
    val name: String,
    val category: AudioDeviceCategory,
    val isInput: Boolean,
    val sampleRates: List<Int>,
    val channelCounts: List<Int>,
    val isDefault: Boolean = false
) {
    val label: String
        get() = if (id == 0) name else "$name (${category.displayTag})"
}

data class AudioRoutingState(
    val inputDevices: List<AudioDeviceOption> = emptyList(),
    val outputDevices: List<AudioDeviceOption> = emptyList(),
    val selectedInputId: Int = 0,
    val selectedOutputId: Int = 0,
    val isBluetoothScoActive: Boolean = false,
    val hasFeedbackRisk: Boolean = false,
    val routingWarning: String? = null
) {
    val selectedInput: AudioDeviceOption?
        get() = inputDevices.firstOrNull { it.id == selectedInputId } ?: inputDevices.firstOrNull()

    val selectedOutput: AudioDeviceOption?
        get() = outputDevices.firstOrNull { it.id == selectedOutputId } ?: outputDevices.firstOrNull()
}
