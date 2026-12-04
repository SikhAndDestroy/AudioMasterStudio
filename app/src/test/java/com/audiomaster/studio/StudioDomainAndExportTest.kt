package com.audiomaster.studio

import com.audiomaster.studio.audio.AudioDeviceManager
import com.audiomaster.studio.audio.FFmpegExporter
import com.audiomaster.studio.domain.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class StudioDomainAndExportTest {

    @Test
    fun dspChainReorderAndJsonRoundTripPreserveParameters() {
        val initial = MasteringPresets.all["Streaming Master (-14 LUFS)"]!!
        val reordered = initial
            .moveModule(1, 3)
            .withModuleBypassed(DspModuleType.HARMONIC_SAT, true)

        assertEquals(DspModuleType.PARAMETRIC_EQ, reordered.moduleOrder[3])
        assertTrue(reordered.isModuleBypassed(DspModuleType.HARMONIC_SAT))

        val json = Json { encodeDefaults = true }
        val encoded = json.encodeToString(reordered)
        val decoded = json.decodeFromString<MasterDspChainState>(encoded)
        assertEquals(reordered, decoded)
    }

    @Test
    fun feedbackRiskDetectedOnlyForBuiltInMicPlusSpeaker() {
        val builtInMic = AudioDeviceOption(1, "Internal Mic", AudioDeviceCategory.BUILTIN_MIC, true, listOf(48000), listOf(1))
        val speaker = AudioDeviceOption(2, "Speaker", AudioDeviceCategory.BUILTIN_SPEAKER, false, listOf(48000), listOf(2))
        val wiredHeadphones = AudioDeviceOption(3, "Headphones", AudioDeviceCategory.WIRED_HEADSET, false, listOf(48000), listOf(2))
        val usbMic = AudioDeviceOption(4, "Focusrite", AudioDeviceCategory.USB_AUDIO, true, listOf(48000), listOf(2))

        assertTrue(AudioDeviceManager.detectFeedbackRisk(builtInMic, speaker))
        assertFalse(AudioDeviceManager.detectFeedbackRisk(builtInMic, wiredHeadphones))
        assertFalse(AudioDeviceManager.detectFeedbackRisk(usbMic, speaker))
    }

    @Test
    fun ffmpegArgumentBuilderEmbedsMetadataAndSquareCoverArtForMp3AndFlac() {
        val tempCover = File.createTempFile("cover_test", ".jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        try {
            val mp3Req = ExportRequest(
                format = ExportFormat.MP3,
                bitrateKbps = 320,
                sampleRate = 48000,
                title = "Midnight Master",
                artist = "Studio Engineer",
                album = "Sessions",
                year = "2026",
                genre = "Electronic",
                albumArtPath = tempCover.absolutePath
            )
            val mp3Args = FFmpegExporter.buildEncodeArguments(
                inputMasterWavPath = "/tmp/in.wav",
                outputPath = "/tmp/out.mp3",
                request = mp3Req,
                integratedLufs = -14.1f,
                truePeakDbtp = -1.0f
            )
            assertTrue(mp3Args.contains("libmp3lame"))
            assertTrue(mp3Args.contains("320k"))
            assertTrue(mp3Args.contains("attached_pic"))
            assertTrue(mp3Args.contains("title=Midnight Master"))
            assertTrue(mp3Args.contains("artist=Studio Engineer"))

            val flacArgs = FFmpegExporter.buildEncodeArguments(
                inputMasterWavPath = "/tmp/in.wav",
                outputPath = "/tmp/out.flac",
                request = mp3Req.copy(format = ExportFormat.FLAC),
                integratedLufs = -14.1f,
                truePeakDbtp = -1.0f
            )
            assertTrue(flacArgs.contains("flac"))
            assertTrue(flacArgs.contains("attached_pic"))

            val wav24Args = FFmpegExporter.buildEncodeArguments(
                inputMasterWavPath = "/tmp/in.wav",
                outputPath = "/tmp/out.wav",
                request = mp3Req.copy(format = ExportFormat.WAV_24)
            )
            assertTrue(wav24Args.contains("pcm_s24le"))
            assertFalse(wav24Args.contains("attached_pic"))
        } finally {
            tempCover.delete()
        }
    }
}
