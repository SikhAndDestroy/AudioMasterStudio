package com.audiomaster.studio.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class DspModuleType(val id: Int, val shortName: String, val displayName: String) {
    RESTORER(0, "RESTORE", "Audio Restoration"),
    PARAMETRIC_EQ(1, "EQ-8", "8-Band Parametric EQ"),
    MULTIBAND_COMP(2, "COMP", "Multiband Compressor"),
    HARMONIC_SAT(3, "SAT", "Harmonic Saturation"),
    STEREO_IMAGER(4, "IMAGE", "Stereo Imager"),
    TRUE_PEAK_LIMITER(5, "LIMIT", "True-Peak Limiter")
}

@Serializable
enum class EqFilterType(val nativeId: Int, val label: String) {
    BELL(0, "Bell"),
    LOW_SHELF(1, "Low Shelf"),
    HIGH_SHELF(2, "High Shelf"),
    HIGH_PASS(3, "HPF"),
    LOW_PASS(4, "LPF"),
    NOTCH(5, "Notch")
}

@Serializable
data class EqBandState(
    val enabled: Boolean = true,
    val type: EqFilterType = EqFilterType.BELL,
    val frequencyHz: Float = 1000f,
    val gainDb: Float = 0f,
    val q: Float = 1.0f
)

@Serializable
data class ParametricEqState(
    val bypassed: Boolean = false,
    val outputGainDb: Float = 0f,
    val bands: List<EqBandState> = listOf(
        EqBandState(true, EqFilterType.HIGH_PASS, 30f, 0f, 0.707f),
        EqBandState(true, EqFilterType.LOW_SHELF, 85f, 0f, 0.707f),
        EqBandState(true, EqFilterType.BELL, 250f, 0f, 1.2f),
        EqBandState(true, EqFilterType.BELL, 800f, 0f, 1.2f),
        EqBandState(true, EqFilterType.BELL, 2400f, 0f, 1.4f),
        EqBandState(true, EqFilterType.BELL, 6000f, 0f, 1.4f),
        EqBandState(true, EqFilterType.HIGH_SHELF, 12000f, 0f, 0.707f),
        EqBandState(false, EqFilterType.LOW_PASS, 19500f, 0f, 0.707f)
    )
)

@Serializable
data class CompressorBandState(
    val bypassed: Boolean = false,
    val solo: Boolean = false,
    val muted: Boolean = false,
    val thresholdDb: Float = -18f,
    val ratio: Float = 3.0f,
    val attackMs: Float = 12f,
    val releaseMs: Float = 120f,
    val kneeDb: Float = 6f,
    val makeupGainDb: Float = 0f
)

@Serializable
data class MultibandCompressorState(
    val bypassed: Boolean = false,
    val multibandMode: Boolean = true,
    val crossoverHz: List<Float> = listOf(120f, 1200f, 6500f),
    val bands: List<CompressorBandState> = listOf(
        CompressorBandState(thresholdDb = -18f, ratio = 3.0f, attackMs = 20f, releaseMs = 160f, kneeDb = 6f),
        CompressorBandState(thresholdDb = -18f, ratio = 2.8f, attackMs = 12f, releaseMs = 130f, kneeDb = 6f),
        CompressorBandState(thresholdDb = -16f, ratio = 2.5f, attackMs = 8f, releaseMs = 100f, kneeDb = 5f),
        CompressorBandState(thresholdDb = -15f, ratio = 2.2f, attackMs = 5f, releaseMs = 80f, kneeDb = 4f)
    )
)

@Serializable
enum class SaturationType(val nativeId: Int, val label: String) {
    ANALOG_TAPE(0, "Analog Tape"),
    VACUUM_TUBE(1, "Vacuum Tube")
}

@Serializable
data class HarmonicSaturatorState(
    val bypassed: Boolean = false,
    val mode: SaturationType = SaturationType.ANALOG_TAPE,
    val driveDb: Float = 2.5f,
    val warmth: Float = 0.35f,
    val exciterAmount: Float = 0.15f,
    val exciterFreqHz: Float = 4500f,
    val mix: Float = 0.85f,
    val outputTrimDb: Float = 0f
)

@Serializable
data class StereoImagerState(
    val bypassed: Boolean = false,
    val width: Float = 1.0f,
    val balance: Float = 0.0f,
    val bassMonoEnabled: Boolean = true,
    val bassMonoFreqHz: Float = 120f
)

@Serializable
data class AudioRestorerState(
    val bypassed: Boolean = true,
    val denoiseEnabled: Boolean = true,
    val denoiseStrength: Float = 0.65f,
    val denoiseSensitivity: Float = 1.5f,
    val deHumEnabled: Boolean = false,
    val humFreqHz: Float = 60f,
    val deHumQ: Float = 18f,
    val rumbleFilterEnabled: Boolean = true,
    val rumbleFreqHz: Float = 35f,
    val deClickEnabled: Boolean = false,
    val deClickThreshold: Float = 0.35f
)

@Serializable
data class TruePeakLimiterState(
    val bypassed: Boolean = false,
    val inputGainDb: Float = 0f,
    val ceilingDb: Float = -1.0f,
    val releaseMs: Float = 60f
)

@Serializable
data class MasterDspChainState(
    val moduleOrder: List<DspModuleType> = listOf(
        DspModuleType.RESTORER,
        DspModuleType.PARAMETRIC_EQ,
        DspModuleType.MULTIBAND_COMP,
        DspModuleType.HARMONIC_SAT,
        DspModuleType.STEREO_IMAGER,
        DspModuleType.TRUE_PEAK_LIMITER
    ),
    val abBypassActive: Boolean = false,
    val abLoudnessMatch: Boolean = true,
    val masterOutputGainDb: Float = 0f,
    val restorer: AudioRestorerState = AudioRestorerState(),
    val eq: ParametricEqState = ParametricEqState(),
    val compressor: MultibandCompressorState = MultibandCompressorState(),
    val saturator: HarmonicSaturatorState = HarmonicSaturatorState(),
    val imager: StereoImagerState = StereoImagerState(),
    val limiter: TruePeakLimiterState = TruePeakLimiterState()
) {
    fun isModuleBypassed(module: DspModuleType): Boolean = when (module) {
        DspModuleType.RESTORER -> restorer.bypassed
        DspModuleType.PARAMETRIC_EQ -> eq.bypassed
        DspModuleType.MULTIBAND_COMP -> compressor.bypassed
        DspModuleType.HARMONIC_SAT -> saturator.bypassed
        DspModuleType.STEREO_IMAGER -> imager.bypassed
        DspModuleType.TRUE_PEAK_LIMITER -> limiter.bypassed
    }

    fun withModuleBypassed(module: DspModuleType, bypassed: Boolean): MasterDspChainState = when (module) {
        DspModuleType.RESTORER -> copy(restorer = restorer.copy(bypassed = bypassed))
        DspModuleType.PARAMETRIC_EQ -> copy(eq = eq.copy(bypassed = bypassed))
        DspModuleType.MULTIBAND_COMP -> copy(compressor = compressor.copy(bypassed = bypassed))
        DspModuleType.HARMONIC_SAT -> copy(saturator = saturator.copy(bypassed = bypassed))
        DspModuleType.STEREO_IMAGER -> copy(imager = imager.copy(bypassed = bypassed))
        DspModuleType.TRUE_PEAK_LIMITER -> copy(limiter = limiter.copy(bypassed = bypassed))
    }

    fun moveModule(fromIndex: Int, toIndex: Int): MasterDspChainState {
        if (fromIndex !in moduleOrder.indices || toIndex !in moduleOrder.indices || fromIndex == toIndex) {
            return this
        }
        val mutable = moduleOrder.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        return copy(moduleOrder = mutable)
    }
}

data class LiveTelemetry(
    val momentaryLufs: Float = -70f,
    val shortTermLufs: Float = -70f,
    val integratedLufs: Float = -70f,
    val truePeakDbtp: Float = -96f,
    val peakLeftDb: Float = -96f,
    val peakRightDb: Float = -96f,
    val rmsLeftDb: Float = -96f,
    val rmsRightDb: Float = -96f,
    val dryShortTermLufs: Float = -70f,
    val abMatchGainDb: Float = 0f,
    val phaseCorrelation: Float = 1f,
    val compGainReductionDb: List<Float> = listOf(0f, 0f, 0f, 0f),
    val limiterGainReductionDb: Float = 0f,
    val inputLevelDb: Float = -96f,
    val preEqSpectrum: List<Float> = List(64) { -96f },
    val postEqSpectrum: List<Float> = List(64) { -96f },
    val vectorscope: List<Float> = List(256) { 0f }
)

object MasteringPresets {
    val all: Map<String, MasterDspChainState> = linkedMapOf(
        "Neutral Reference" to MasterDspChainState(),
        "Streaming Master (-14 LUFS)" to MasterDspChainState(
            eq = ParametricEqState(
                bands = listOf(
                    EqBandState(true, EqFilterType.HIGH_PASS, 28f, 0f, 0.707f),
                    EqBandState(true, EqFilterType.LOW_SHELF, 75f, 1.5f, 0.707f),
                    EqBandState(true, EqFilterType.BELL, 260f, -1.2f, 1.4f),
                    EqBandState(true, EqFilterType.BELL, 1000f, 0.5f, 1.2f),
                    EqBandState(true, EqFilterType.BELL, 3200f, 1.4f, 1.3f),
                    EqBandState(true, EqFilterType.BELL, 6800f, 0.8f, 1.5f),
                    EqBandState(true, EqFilterType.HIGH_SHELF, 12500f, 1.8f, 0.707f),
                    EqBandState(false, EqFilterType.LOW_PASS, 19500f, 0f, 0.707f)
                )
            ),
            compressor = MultibandCompressorState(
                multibandMode = true,
                bands = listOf(
                    CompressorBandState(thresholdDb = -16f, ratio = 2.8f, attackMs = 22f, releaseMs = 150f, kneeDb = 6f, makeupGainDb = 1.0f),
                    CompressorBandState(thresholdDb = -17f, ratio = 2.5f, attackMs = 14f, releaseMs = 120f, kneeDb = 6f, makeupGainDb = 1.0f),
                    CompressorBandState(thresholdDb = -16f, ratio = 2.4f, attackMs = 9f, releaseMs = 95f, kneeDb = 5f, makeupGainDb = 1.2f),
                    CompressorBandState(thresholdDb = -15f, ratio = 2.2f, attackMs = 5f, releaseMs = 75f, kneeDb = 4f, makeupGainDb = 1.0f)
                )
            ),
            saturator = HarmonicSaturatorState(
                mode = SaturationType.ANALOG_TAPE,
                driveDb = 3.5f,
                warmth = 0.4f,
                exciterAmount = 0.22f,
                mix = 0.75f
            ),
            imager = StereoImagerState(width = 1.15f, bassMonoEnabled = true, bassMonoFreqHz = 115f),
            limiter = TruePeakLimiterState(inputGainDb = 3.5f, ceilingDb = -1.0f, releaseMs = 55f)
        ),
        "Warm Analog Vinyl" to MasterDspChainState(
            eq = ParametricEqState(
                bands = listOf(
                    EqBandState(true, EqFilterType.HIGH_PASS, 32f, 0f, 0.707f),
                    EqBandState(true, EqFilterType.LOW_SHELF, 95f, 2.2f, 0.65f),
                    EqBandState(true, EqFilterType.BELL, 320f, 0.8f, 1.0f),
                    EqBandState(true, EqFilterType.BELL, 1100f, -0.5f, 1.2f),
                    EqBandState(true, EqFilterType.BELL, 2800f, 0.6f, 1.2f),
                    EqBandState(true, EqFilterType.BELL, 6500f, -0.8f, 1.3f),
                    EqBandState(true, EqFilterType.HIGH_SHELF, 11000f, 1.2f, 0.707f),
                    EqBandState(true, EqFilterType.LOW_PASS, 18000f, 0f, 0.707f)
                )
            ),
            saturator = HarmonicSaturatorState(
                mode = SaturationType.VACUUM_TUBE,
                driveDb = 6.5f,
                warmth = 0.65f,
                exciterAmount = 0.12f,
                mix = 0.8f
            ),
            imager = StereoImagerState(width = 1.05f, bassMonoEnabled = true, bassMonoFreqHz = 150f),
            limiter = TruePeakLimiterState(inputGainDb = 2.0f, ceilingDb = -1.0f, releaseMs = 85f)
        ),
        "Podcast & Vocal Broadcast (-16 LUFS)" to MasterDspChainState(
            restorer = AudioRestorerState(
                bypassed = false,
                denoiseEnabled = true,
                denoiseStrength = 0.6f,
                deHumEnabled = true,
                humFreqHz = 60f,
                rumbleFilterEnabled = true,
                rumbleFreqHz = 75f
            ),
            eq = ParametricEqState(
                bands = listOf(
                    EqBandState(true, EqFilterType.HIGH_PASS, 80f, 0f, 0.707f),
                    EqBandState(true, EqFilterType.LOW_SHELF, 140f, 1.5f, 0.707f),
                    EqBandState(true, EqFilterType.BELL, 320f, -2.5f, 1.8f),
                    EqBandState(true, EqFilterType.BELL, 950f, 0.0f, 1.2f),
                    EqBandState(true, EqFilterType.BELL, 3000f, 2.5f, 1.3f),
                    EqBandState(true, EqFilterType.BELL, 6500f, -1.5f, 2.4f),
                    EqBandState(true, EqFilterType.HIGH_SHELF, 10500f, 2.0f, 0.707f),
                    EqBandState(false, EqFilterType.LOW_PASS, 18500f, 0f, 0.707f)
                )
            ),
            compressor = MultibandCompressorState(
                multibandMode = false,
                bands = listOf(
                    CompressorBandState(thresholdDb = -20f, ratio = 3.5f, attackMs = 8f, releaseMs = 90f, kneeDb = 6f, makeupGainDb = 3.5f),
                    CompressorBandState(),
                    CompressorBandState(),
                    CompressorBandState()
                )
            ),
            imager = StereoImagerState(width = 0.85f, bassMonoEnabled = true, bassMonoFreqHz = 160f),
            limiter = TruePeakLimiterState(inputGainDb = 2.5f, ceilingDb = -1.5f, releaseMs = 60f)
        )
    )
}
