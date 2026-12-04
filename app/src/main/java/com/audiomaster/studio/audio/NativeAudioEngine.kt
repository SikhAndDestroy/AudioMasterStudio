package com.audiomaster.studio.audio

import com.audiomaster.studio.domain.model.AudioClip
import com.audiomaster.studio.domain.model.LiveTelemetry
import com.audiomaster.studio.domain.model.MasterDspChainState
import java.util.concurrent.atomic.AtomicLong

data class WavFileInfo(
    val sampleRate: Int,
    val bitsPerSample: Int,
    val channels: Int,
    val totalFrames: Long
) {
    val durationMs: Long
        get() = if (sampleRate > 0) (totalFrames * 1000L) / sampleRate else 0L
}

data class NativeBounceResult(
    val success: Boolean,
    val integratedLufs: Float,
    val truePeakDbtp: Float,
    val totalFrames: Long
)

/**
 * JNI wrapper over the C++20 OboeAudioEngine, MasterDspChain, TimelineRenderer, and WavFileIO.
 */
class NativeAudioEngine {

    companion object {
        init {
            System.loadLibrary("audiomaster_dsp")
        }
    }

    private val nativeHandle = AtomicLong(0L)
    @Volatile
    private var renderProgressListener: ((Float) -> Unit)? = null

    // Pre-allocated telemetry scratch buffers to avoid 30 Hz GC churn
    private val scalarBuf = FloatArray(17)
    private val preSpecBuf = FloatArray(64)
    private val postSpecBuf = FloatArray(64)
    private val vectorBuf = FloatArray(256)

    fun initialize() {
        if (nativeHandle.get() == 0L) {
            nativeHandle.set(nativeCreate())
        }
    }

    fun release() {
        val h = nativeHandle.getAndSet(0L)
        if (h != 0L) {
            nativeStopEngine(h)
            nativeDestroy(h)
        }
    }

    fun startEngine(inputDeviceId: Int, outputDeviceId: Int, sampleRate: Int = 48000): Boolean {
        initialize()
        val h = nativeHandle.get()
        return h != 0L && nativeStartEngine(h, inputDeviceId, outputDeviceId, sampleRate)
    }

    fun stopEngine() {
        val h = nativeHandle.get()
        if (h != 0L) nativeStopEngine(h)
    }

    fun setDevices(inputDeviceId: Int, outputDeviceId: Int): Boolean {
        val h = nativeHandle.get()
        return h != 0L && nativeSetDevices(h, inputDeviceId, outputDeviceId)
    }

    fun setMonitoring(enabled: Boolean) {
        val h = nativeHandle.get()
        if (h != 0L) nativeSetMonitoring(h, enabled)
    }

    fun startRecording(wavPath: String): Boolean {
        val h = nativeHandle.get()
        return h != 0L && nativeStartRecording(h, wavPath)
    }

    fun stopRecording(): Long {
        val h = nativeHandle.get()
        return if (h != 0L) nativeStopRecording(h) else 0L
    }

    fun setTimelineClips(clips: List<AudioClip>) {
        val h = nativeHandle.get()
        if (h == 0L) return
        val n = clips.size
        val paths = Array(n) { clips[it].sourcePath }
        val srcStarts = LongArray(n) { clips[it].sourceStartFrame }
        val counts = LongArray(n) { clips[it].frameCount }
        val tlStarts = LongArray(n) { clips[it].timelineStartFrame }
        val gains = FloatArray(n) { clips[it].gainDb }
        val fiFrames = LongArray(n) { clips[it].fadeInFrames }
        val fiCurves = IntArray(n) { clips[it].fadeInCurve.nativeId }
        val foFrames = LongArray(n) { clips[it].fadeOutFrames }
        val foCurves = IntArray(n) { clips[it].fadeOutCurve.nativeId }
        nativeSetTimelineClips(
            h, paths, srcStarts, counts, tlStarts, gains, fiFrames, fiCurves, foFrames, foCurves
        )
    }

    fun startPlayback() {
        val h = nativeHandle.get()
        if (h != 0L) nativeStartPlayback(h)
    }

    fun pausePlayback() {
        val h = nativeHandle.get()
        if (h != 0L) nativePausePlayback(h)
    }

    fun stopPlayback() {
        val h = nativeHandle.get()
        if (h != 0L) nativeStopPlayback(h)
    }

    fun seekToFrame(frame: Long) {
        val h = nativeHandle.get()
        if (h != 0L) nativeSeekToFrame(h, frame)
    }

    fun getPlayheadFrame(): Long {
        val h = nativeHandle.get()
        return if (h != 0L) nativeGetPlayheadFrame(h) else 0L
    }

    fun getRecordedFrames(): Long {
        val h = nativeHandle.get()
        return if (h != 0L) nativeGetRecordedFrames(h) else 0L
    }

    fun getSampleRate(): Int {
        val h = nativeHandle.get()
        return if (h != 0L) nativeGetSampleRate(h) else 48000
    }

    fun getEngineMode(): Int {
        val h = nativeHandle.get()
        return if (h != 0L) nativeGetEngineMode(h) else 0
    }

    fun updateDspChain(state: MasterDspChainState) {
        val h = nativeHandle.get()
        if (h == 0L) return

        val ints = IntArray(49)
        val floats = FloatArray(71)

        // [0..5] module order
        for (i in 0 until 6) {
            ints[i] = state.moduleOrder.getOrNull(i)?.id ?: i
        }
        ints[6] = if (state.abBypassActive) 1 else 0
        ints[7] = if (state.abLoudnessMatch) 1 else 0
        floats[0] = state.masterOutputGainDb

        // Restorer
        ints[8] = if (state.restorer.bypassed) 1 else 0
        ints[9] = if (state.restorer.denoiseEnabled) 1 else 0
        ints[10] = if (state.restorer.deHumEnabled) 1 else 0
        ints[11] = if (state.restorer.rumbleFilterEnabled) 1 else 0
        ints[12] = if (state.restorer.deClickEnabled) 1 else 0
        floats[1] = state.restorer.denoiseStrength
        floats[2] = state.restorer.denoiseSensitivity
        floats[3] = state.restorer.humFreqHz
        floats[4] = state.restorer.deHumQ
        floats[5] = state.restorer.rumbleFreqHz
        floats[6] = state.restorer.deClickThreshold

        // 8-Band Parametric EQ
        ints[13] = if (state.eq.bypassed) 1 else 0
        floats[7] = state.eq.outputGainDb
        for (b in 0 until 8) {
            val band = state.eq.bands.getOrNull(b) ?: continue
            ints[14 + b] = if (band.enabled) 1 else 0
            ints[22 + b] = band.type.nativeId
            floats[8 + b * 3 + 0] = band.frequencyHz
            floats[8 + b * 3 + 1] = band.gainDb
            floats[8 + b * 3 + 2] = band.q
        }

        // Single / 4-Band Multiband Compressor
        ints[30] = if (state.compressor.bypassed) 1 else 0
        ints[31] = if (state.compressor.multibandMode) 1 else 0
        floats[32] = state.compressor.crossoverHz.getOrElse(0) { 120f }
        floats[33] = state.compressor.crossoverHz.getOrElse(1) { 1200f }
        floats[34] = state.compressor.crossoverHz.getOrElse(2) { 6500f }
        for (b in 0 until 4) {
            val band = state.compressor.bands.getOrNull(b) ?: continue
            ints[32 + b] = if (band.bypassed) 1 else 0
            ints[36 + b] = if (band.solo) 1 else 0
            ints[40 + b] = if (band.muted) 1 else 0
            floats[35 + b * 6 + 0] = band.thresholdDb
            floats[35 + b * 6 + 1] = band.ratio
            floats[35 + b * 6 + 2] = band.attackMs
            floats[35 + b * 6 + 3] = band.releaseMs
            floats[35 + b * 6 + 4] = band.kneeDb
            floats[35 + b * 6 + 5] = band.makeupGainDb
        }

        // Harmonic Saturator & Exciter
        ints[44] = if (state.saturator.bypassed) 1 else 0
        ints[45] = state.saturator.mode.nativeId
        floats[59] = state.saturator.driveDb
        floats[60] = state.saturator.warmth
        floats[61] = state.saturator.exciterAmount
        floats[62] = state.saturator.exciterFreqHz
        floats[63] = state.saturator.mix
        floats[64] = state.saturator.outputTrimDb

        // Stereo Imager
        ints[46] = if (state.imager.bypassed) 1 else 0
        ints[47] = if (state.imager.bassMonoEnabled) 1 else 0
        floats[65] = state.imager.width
        floats[66] = state.imager.balance
        floats[67] = state.imager.bassMonoFreqHz

        // True-Peak Limiter
        ints[48] = if (state.limiter.bypassed) 1 else 0
        floats[68] = state.limiter.inputGainDb
        floats[69] = state.limiter.ceilingDb
        floats[70] = state.limiter.releaseMs

        nativeUpdateDspParams(h, ints, floats)
    }

    fun readTelemetry(): LiveTelemetry {
        val h = nativeHandle.get()
        if (h == 0L) return LiveTelemetry()
        nativeReadTelemetry(h, scalarBuf, preSpecBuf, postSpecBuf, vectorBuf)
        return LiveTelemetry(
            momentaryLufs = scalarBuf[0],
            shortTermLufs = scalarBuf[1],
            integratedLufs = scalarBuf[2],
            truePeakDbtp = scalarBuf[3],
            peakLeftDb = scalarBuf[4],
            peakRightDb = scalarBuf[5],
            rmsLeftDb = scalarBuf[6],
            rmsRightDb = scalarBuf[7],
            dryShortTermLufs = scalarBuf[8],
            abMatchGainDb = scalarBuf[9],
            phaseCorrelation = scalarBuf[10],
            compGainReductionDb = listOf(scalarBuf[11], scalarBuf[12], scalarBuf[13], scalarBuf[14]),
            limiterGainReductionDb = scalarBuf[15],
            inputLevelDb = scalarBuf[16],
            preEqSpectrum = preSpecBuf.toList(),
            postEqSpectrum = postSpecBuf.toList(),
            vectorscope = vectorBuf.toList()
        )
    }

    fun computeEqCurve(numPoints: Int = 128): List<Float> {
        val h = nativeHandle.get()
        return if (h != 0L) nativeComputeEqCurve(h, numPoints).toList() else List(numPoints) { 0f }
    }

    fun learnNoiseProfile(startFrame: Long, frameCount: Long): Boolean {
        val h = nativeHandle.get()
        return h != 0L && nativeLearnNoiseProfile(h, startFrame, frameCount)
    }

    fun setLiveNoiseCapture(capturing: Boolean) {
        val h = nativeHandle.get()
        if (h != 0L) nativeSetLiveNoiseCapture(h, capturing)
    }

    fun extractWavPeaks(wavPath: String, numBins: Int = 256): List<Float> {
        return nativeExtractWavPeaks(wavPath, numBins).toList()
    }

    fun readWavInfo(wavPath: String): WavFileInfo {
        val info = nativeReadWavInfo(wavPath)
        return WavFileInfo(
            sampleRate = info[0].toInt(),
            bitsPerSample = info[1].toInt(),
            channels = info[2].toInt(),
            totalFrames = info[3]
        )
    }

    fun renderOfflineMaster(
        outputWavPath: String,
        onProgress: (Float) -> Unit
    ): NativeBounceResult {
        val h = nativeHandle.get()
        if (h == 0L) return NativeBounceResult(false, -70f, -96f, 0L)
        renderProgressListener = onProgress
        return try {
            val res = nativeRenderOfflineMaster(h, outputWavPath)
            NativeBounceResult(
                success = res[0] > 0.5f,
                integratedLufs = res[1],
                truePeakDbtp = res[2],
                totalFrames = res[3].toLong()
            )
        } finally {
            renderProgressListener = null
        }
    }

    // Invoked by C++ JNI during offline master bounce
    @Suppress("unused")
    private fun onNativeRenderProgress(progress: Float) {
        renderProgressListener?.invoke(progress.coerceIn(0f, 1f))
    }

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeStartEngine(handle: Long, inputDeviceId: Int, outputDeviceId: Int, sampleRate: Int): Boolean
    private external fun nativeStopEngine(handle: Long)
    private external fun nativeSetDevices(handle: Long, inputDeviceId: Int, outputDeviceId: Int): Boolean
    private external fun nativeSetMonitoring(handle: Long, enabled: Boolean)
    private external fun nativeStartRecording(handle: Long, wavPath: String): Boolean
    private external fun nativeStopRecording(handle: Long): Long
    private external fun nativeSetTimelineClips(
        handle: Long,
        sourcePaths: Array<String>,
        sourceStarts: LongArray,
        frameCounts: LongArray,
        timelineStarts: LongArray,
        gainsDb: FloatArray,
        fadeInFrames: LongArray,
        fadeInCurves: IntArray,
        fadeOutFrames: LongArray,
        fadeOutCurves: IntArray
    )
    private external fun nativeStartPlayback(handle: Long)
    private external fun nativePausePlayback(handle: Long)
    private external fun nativeStopPlayback(handle: Long)
    private external fun nativeSeekToFrame(handle: Long, frame: Long)
    private external fun nativeGetPlayheadFrame(handle: Long): Long
    private external fun nativeGetRecordedFrames(handle: Long): Long
    private external fun nativeGetSampleRate(handle: Long): Int
    private external fun nativeGetEngineMode(handle: Long): Int
    private external fun nativeUpdateDspParams(handle: Long, ints: IntArray, floats: FloatArray)
    private external fun nativeReadTelemetry(
        handle: Long,
        scalarMeters: FloatArray,
        preSpectrum64: FloatArray,
        postSpectrum64: FloatArray,
        vectorscope256: FloatArray
    )
    private external fun nativeComputeEqCurve(handle: Long, numPoints: Int): FloatArray
    private external fun nativeLearnNoiseProfile(handle: Long, startFrame: Long, frameCount: Long): Boolean
    private external fun nativeSetLiveNoiseCapture(handle: Long, capturing: Boolean)
    private external fun nativeExtractWavPeaks(wavPath: String, numBins: Int): FloatArray
    private external fun nativeReadWavInfo(wavPath: String): LongArray
    private external fun nativeRenderOfflineMaster(handle: Long, outputWavPath: String): FloatArray
}
