#include <jni.h>
#include "engine/OboeAudioEngine.h"
#include "io/WavFileIO.h"
#include <algorithm>
#include <memory>
#include <string>
#include <vector>

using namespace audiomaster::dsp;
using namespace audiomaster::engine;
using namespace audiomaster::io;

namespace {

OboeAudioEngine* fromHandle(jlong handle) {
    return reinterpret_cast<OboeAudioEngine*>(handle);
}

std::string jstringToString(JNIEnv* env, jstring s) {
    if (!s) return {};
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return out;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeCreate(JNIEnv*, jobject) {
    return reinterpret_cast<jlong>(new OboeAudioEngine());
}

JNIEXPORT void JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeDestroy(JNIEnv*, jobject, jlong handle) {
    delete fromHandle(handle);
}

JNIEXPORT jboolean JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeStartEngine(
    JNIEnv*, jobject, jlong handle, jint inputDeviceId, jint outputDeviceId, jint sampleRate
) {
    auto* eng = fromHandle(handle);
    return eng ? static_cast<jboolean>(eng->startEngine(inputDeviceId, outputDeviceId, sampleRate)) : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeStopEngine(JNIEnv*, jobject, jlong handle) {
    if (auto* eng = fromHandle(handle)) eng->stopEngine();
}

JNIEXPORT jboolean JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeSetDevices(
    JNIEnv*, jobject, jlong handle, jint inputDeviceId, jint outputDeviceId
) {
    auto* eng = fromHandle(handle);
    return eng ? static_cast<jboolean>(eng->setDevices(inputDeviceId, outputDeviceId)) : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeSetMonitoring(
    JNIEnv*, jobject, jlong handle, jboolean enabled
) {
    if (auto* eng = fromHandle(handle)) eng->setInputMonitoring(enabled == JNI_TRUE);
}

JNIEXPORT jboolean JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeStartRecording(
    JNIEnv* env, jobject, jlong handle, jstring wavPath
) {
    auto* eng = fromHandle(handle);
    if (!eng) return JNI_FALSE;
    return static_cast<jboolean>(eng->startRecording(jstringToString(env, wavPath)));
}

JNIEXPORT jlong JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeStopRecording(JNIEnv*, jobject, jlong handle) {
    auto* eng = fromHandle(handle);
    return eng ? static_cast<jlong>(eng->stopRecording()) : 0;
}

JNIEXPORT void JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeSetTimelineClips(
    JNIEnv* env, jobject, jlong handle,
    jobjectArray sourcePaths,
    jlongArray sourceStarts,
    jlongArray frameCounts,
    jlongArray timelineStarts,
    jfloatArray gainsDb,
    jlongArray fadeInFrames,
    jintArray fadeInCurves,
    jlongArray fadeOutFrames,
    jintArray fadeOutCurves
) {
    auto* eng = fromHandle(handle);
    if (!eng || !sourcePaths) return;

    const jsize count = env->GetArrayLength(sourcePaths);
    std::vector<AudioClipDesc> clips;
    clips.reserve(static_cast<size_t>(count));

    auto* srcStartPtr = env->GetLongArrayElements(sourceStarts, nullptr);
    auto* countPtr = env->GetLongArrayElements(frameCounts, nullptr);
    auto* tlStartPtr = env->GetLongArrayElements(timelineStarts, nullptr);
    auto* gainPtr = env->GetFloatArrayElements(gainsDb, nullptr);
    auto* fiFramesPtr = env->GetLongArrayElements(fadeInFrames, nullptr);
    auto* fiCurvePtr = env->GetIntArrayElements(fadeInCurves, nullptr);
    auto* foFramesPtr = env->GetLongArrayElements(fadeOutFrames, nullptr);
    auto* foCurvePtr = env->GetIntArrayElements(fadeOutCurves, nullptr);

    for (jsize i = 0; i < count; ++i) {
        auto jpath = static_cast<jstring>(env->GetObjectArrayElement(sourcePaths, i));
        AudioClipDesc desc;
        desc.sourcePath = jstringToString(env, jpath);
        env->DeleteLocalRef(jpath);
        desc.sourceStartFrame = srcStartPtr[i];
        desc.frameCount = countPtr[i];
        desc.timelineStartFrame = tlStartPtr[i];
        desc.gainDb = gainPtr[i];
        desc.fadeInFrames = fiFramesPtr[i];
        desc.fadeInCurve = static_cast<FadeCurveType>(fiCurvePtr[i]);
        desc.fadeOutFrames = foFramesPtr[i];
        desc.fadeOutCurve = static_cast<FadeCurveType>(foCurvePtr[i]);
        clips.push_back(std::move(desc));
    }

    env->ReleaseLongArrayElements(sourceStarts, srcStartPtr, JNI_ABORT);
    env->ReleaseLongArrayElements(frameCounts, countPtr, JNI_ABORT);
    env->ReleaseLongArrayElements(timelineStarts, tlStartPtr, JNI_ABORT);
    env->ReleaseFloatArrayElements(gainsDb, gainPtr, JNI_ABORT);
    env->ReleaseLongArrayElements(fadeInFrames, fiFramesPtr, JNI_ABORT);
    env->ReleaseIntArrayElements(fadeInCurves, fiCurvePtr, JNI_ABORT);
    env->ReleaseLongArrayElements(fadeOutFrames, foFramesPtr, JNI_ABORT);
    env->ReleaseIntArrayElements(fadeOutCurves, foCurvePtr, JNI_ABORT);

    eng->setTimelineClips(clips);
}

JNIEXPORT void JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeStartPlayback(JNIEnv*, jobject, jlong handle) {
    if (auto* eng = fromHandle(handle)) eng->startPlayback();
}

JNIEXPORT void JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativePausePlayback(JNIEnv*, jobject, jlong handle) {
    if (auto* eng = fromHandle(handle)) eng->pausePlayback();
}

JNIEXPORT void JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeStopPlayback(JNIEnv*, jobject, jlong handle) {
    if (auto* eng = fromHandle(handle)) eng->stopPlayback();
}

JNIEXPORT void JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeSeekToFrame(
    JNIEnv*, jobject, jlong handle, jlong frame
) {
    if (auto* eng = fromHandle(handle)) eng->seekToFrame(frame);
}

JNIEXPORT jlong JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeGetPlayheadFrame(JNIEnv*, jobject, jlong handle) {
    auto* eng = fromHandle(handle);
    return eng ? static_cast<jlong>(eng->playheadFrame()) : 0;
}

JNIEXPORT jlong JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeGetRecordedFrames(JNIEnv*, jobject, jlong handle) {
    auto* eng = fromHandle(handle);
    return eng ? static_cast<jlong>(eng->recordedFrames()) : 0;
}

JNIEXPORT jint JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeGetSampleRate(JNIEnv*, jobject, jlong handle) {
    auto* eng = fromHandle(handle);
    return eng ? eng->sampleRate() : 48000;
}

JNIEXPORT jint JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeGetEngineMode(JNIEnv*, jobject, jlong handle) {
    auto* eng = fromHandle(handle);
    return eng ? eng->engineMode() : 0;
}

/**
 * Packed atomic DSP chain parameter transfer from Kotlin to C++ MasterDspChain.
 * Format:
 *   intParams:
 *     [0..5]   moduleOrder (6 DspModuleId values)
 *     [6]      abBypassActive (0/1)
 *     [7]      abLoudnessMatch (0/1)
 *     [8]      restorer.bypassed
 *     [9]      restorer.denoiseEnabled
 *     [10]     restorer.deHumEnabled
 *     [11]     restorer.rumbleFilterEnabled
 *     [12]     restorer.deClickEnabled
 *     [13]     eq.bypassed
 *     [14..21] eq.bands[0..7].enabled
 *     [22..29] eq.bands[0..7].type
 *     [30]     compressor.bypassed
 *     [31]     compressor.multibandMode
 *     [32..35] compressor.bands[0..3].bypassed
 *     [36..39] compressor.bands[0..3].solo
 *     [40..43] compressor.bands[0..3].muted
 *     [44]     saturator.bypassed
 *     [45]     saturator.mode
 *     [46]     imager.bypassed
 *     [47]     imager.bassMonoEnabled
 *     [48]     limiter.bypassed
 *
 *   floatParams:
 *     [0]      masterOutputGainDb
 *     [1..5]   restorer: denoiseStrength, denoiseSensitivity, humFreqHz, deHumQ, rumbleFreqHz
 *     [6]      restorer.deClickThreshold
 *     [7]      eq.outputGainDb
 *     [8..31]  eq.bands[0..7]: (freq, gain, q) x 8 = 24 floats
 *     [32..34] compressor.crossoverHz[0..2]
 *     [35..58] compressor.bands[0..3]: (thresh, ratio, atk, rel, knee, makeup) x 4 = 24 floats
 *     [59..64] saturator: driveDb, warmth, exciterAmount, exciterFreqHz, mix, outputTrimDb
 *     [65..67] imager: width, balance, bassMonoFreqHz
 *     [68..70] limiter: inputGainDb, ceilingDb, releaseMs
 */
JNIEXPORT void JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeUpdateDspParams(
    JNIEnv* env, jobject, jlong handle, jintArray jInts, jfloatArray jFloats
) {
    auto* eng = fromHandle(handle);
    if (!eng || !jInts || !jFloats) return;
    if (env->GetArrayLength(jInts) < 49 || env->GetArrayLength(jFloats) < 71) return;

    auto* ip = env->GetIntArrayElements(jInts, nullptr);
    auto* fp = env->GetFloatArrayElements(jFloats, nullptr);

    MasterChainParams p{};
    for (size_t i = 0; i < kNumDspModules; ++i) {
        p.moduleOrder[i] = static_cast<DspModuleId>(std::clamp(ip[i], 0, 5));
    }
    p.abBypassActive = (ip[6] != 0);
    p.abLoudnessMatch = (ip[7] != 0);
    p.masterOutputGainDb = fp[0];

    p.restorer.bypassed = (ip[8] != 0);
    p.restorer.denoiseEnabled = (ip[9] != 0);
    p.restorer.deHumEnabled = (ip[10] != 0);
    p.restorer.rumbleFilterEnabled = (ip[11] != 0);
    p.restorer.deClickEnabled = (ip[12] != 0);
    p.restorer.denoiseStrength = fp[1];
    p.restorer.denoiseSensitivity = fp[2];
    p.restorer.humFreqHz = fp[3];
    p.restorer.deHumQ = fp[4];
    p.restorer.rumbleFreqHz = fp[5];
    p.restorer.deClickThreshold = fp[6];

    p.eq.bypassed = (ip[13] != 0);
    p.eq.outputGainDb = fp[7];
    for (size_t b = 0; b < ParametricEqParams::kNumBands; ++b) {
        p.eq.bands[b].enabled = (ip[14 + b] != 0);
        p.eq.bands[b].type = static_cast<FilterType>(ip[22 + b]);
        p.eq.bands[b].frequencyHz = fp[8 + b * 3 + 0];
        p.eq.bands[b].gainDb = fp[8 + b * 3 + 1];
        p.eq.bands[b].q = fp[8 + b * 3 + 2];
    }

    p.compressor.bypassed = (ip[30] != 0);
    p.compressor.multibandMode = (ip[31] != 0);
    p.compressor.crossoverHz[0] = fp[32];
    p.compressor.crossoverHz[1] = fp[33];
    p.compressor.crossoverHz[2] = fp[34];
    for (size_t b = 0; b < MultibandCompressorParams::kNumBands; ++b) {
        p.compressor.bands[b].bypassed = (ip[32 + b] != 0);
        p.compressor.bands[b].solo = (ip[36 + b] != 0);
        p.compressor.bands[b].muted = (ip[40 + b] != 0);
        p.compressor.bands[b].thresholdDb = fp[35 + b * 6 + 0];
        p.compressor.bands[b].ratio = fp[35 + b * 6 + 1];
        p.compressor.bands[b].attackMs = fp[35 + b * 6 + 2];
        p.compressor.bands[b].releaseMs = fp[35 + b * 6 + 3];
        p.compressor.bands[b].kneeDb = fp[35 + b * 6 + 4];
        p.compressor.bands[b].makeupGainDb = fp[35 + b * 6 + 5];
    }

    p.saturator.bypassed = (ip[44] != 0);
    p.saturator.mode = static_cast<SaturationMode>(ip[45]);
    p.saturator.driveDb = fp[59];
    p.saturator.warmth = fp[60];
    p.saturator.exciterAmount = fp[61];
    p.saturator.exciterFreqHz = fp[62];
    p.saturator.mix = fp[63];
    p.saturator.outputTrimDb = fp[64];

    p.imager.bypassed = (ip[46] != 0);
    p.imager.bassMonoEnabled = (ip[47] != 0);
    p.imager.width = fp[65];
    p.imager.balance = fp[66];
    p.imager.bassMonoFreqHz = fp[67];

    p.limiter.bypassed = (ip[48] != 0);
    p.limiter.inputGainDb = fp[68];
    p.limiter.ceilingDb = fp[69];
    p.limiter.releaseMs = fp[70];

    env->ReleaseIntArrayElements(jInts, ip, JNI_ABORT);
    env->ReleaseFloatArrayElements(jFloats, fp, JNI_ABORT);

    eng->updateDspParams(p);
}

/**
 * Read live telemetry snapshot into caller-provided preallocated float arrays (zero GC pressure).
 *   scalarMeters[17]:
 *     [0] momentaryLufs, [1] shortTermLufs, [2] integratedLufs, [3] truePeakDbtp,
 *     [4] peakLeftDb, [5] peakRightDb, [6] rmsLeftDb, [7] rmsRightDb,
 *     [8] dryShortTermLufs, [9] abMatchGainDb, [10] phaseCorrelation,
 *     [11..14] compGainReductionDb[0..3], [15] limiterGainReductionDb, [16] inputLevelDb
 */
JNIEXPORT void JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeReadTelemetry(
    JNIEnv* env, jobject, jlong handle,
    jfloatArray scalarMeters,
    jfloatArray preSpectrum64,
    jfloatArray postSpectrum64,
    jfloatArray vectorscope256
) {
    auto* eng = fromHandle(handle);
    if (!eng) return;
    const auto snap = eng->captureTelemetry();

    if (scalarMeters && env->GetArrayLength(scalarMeters) >= 17) {
        float scalars[17] = {
            snap.loudness.momentaryLufs,
            snap.loudness.shortTermLufs,
            snap.loudness.integratedLufs,
            snap.loudness.truePeakDbtp,
            snap.loudness.peakLeftDb,
            snap.loudness.peakRightDb,
            snap.loudness.rmsLeftDb,
            snap.loudness.rmsRightDb,
            snap.dryShortTermLufs,
            snap.abMatchGainDb,
            snap.phaseCorrelation,
            snap.compGainReductionDb[0],
            snap.compGainReductionDb[1],
            snap.compGainReductionDb[2],
            snap.compGainReductionDb[3],
            snap.limiterGainReductionDb,
            eng->inputLevelDb()
        };
        env->SetFloatArrayRegion(scalarMeters, 0, 17, scalars);
    }
    if (preSpectrum64 && env->GetArrayLength(preSpectrum64) >= 64) {
        env->SetFloatArrayRegion(preSpectrum64, 0, 64, snap.preEqSpectrum.data());
    }
    if (postSpectrum64 && env->GetArrayLength(postSpectrum64) >= 64) {
        env->SetFloatArrayRegion(postSpectrum64, 0, 64, snap.postEqSpectrum.data());
    }
    if (vectorscope256 && env->GetArrayLength(vectorscope256) >= 256) {
        env->SetFloatArrayRegion(vectorscope256, 0, 256, snap.vectorscope.data());
    }
}

JNIEXPORT jfloatArray JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeComputeEqCurve(
    JNIEnv* env, jobject, jlong handle, jint numPoints
) {
    auto* eng = fromHandle(handle);
    const int n = std::clamp(static_cast<int>(numPoints), 16, 512);
    std::vector<float> curve(static_cast<size_t>(n), 0.0f);
    if (eng) {
        const double minF = 20.0;
        const double maxF = 20000.0;
        const double ratio = maxF / minF;
        for (int i = 0; i < n; ++i) {
            const double t = static_cast<double>(i) / static_cast<double>(n - 1);
            const double freq = minF * std::pow(ratio, t);
            curve[static_cast<size_t>(i)] = eng->eqMagnitudeDbAt(freq);
        }
    }
    jfloatArray out = env->NewFloatArray(n);
    env->SetFloatArrayRegion(out, 0, n, curve.data());
    return out;
}

JNIEXPORT jboolean JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeLearnNoiseProfile(
    JNIEnv*, jobject, jlong handle, jlong startFrame, jlong frameCount
) {
    auto* eng = fromHandle(handle);
    return eng ? static_cast<jboolean>(eng->learnNoiseProfileFromTimelineRange(startFrame, frameCount)) : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeSetLiveNoiseCapture(
    JNIEnv*, jobject, jlong handle, jboolean capturing
) {
    if (auto* eng = fromHandle(handle)) eng->setLiveNoiseCapture(capturing == JNI_TRUE);
}

JNIEXPORT jfloatArray JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeExtractWavPeaks(
    JNIEnv* env, jobject, jstring wavPath, jint numBins
) {
    const auto peaks = WavReader::computeWaveformPeaks(
        jstringToString(env, wavPath),
        static_cast<size_t>(std::clamp(static_cast<int>(numBins), 16, 4096))
    );
    jfloatArray out = env->NewFloatArray(static_cast<jsize>(peaks.size()));
    env->SetFloatArrayRegion(out, 0, static_cast<jsize>(peaks.size()), peaks.data());
    return out;
}

JNIEXPORT jlongArray JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeReadWavInfo(
    JNIEnv* env, jobject, jstring wavPath
) {
    WavReader r;
    jlong info[4] = {48000, 24, 2, 0};
    if (r.open(jstringToString(env, wavPath))) {
        info[0] = r.info().sampleRate;
        info[1] = r.info().bitsPerSample;
        info[2] = r.info().numChannels;
        info[3] = static_cast<jlong>(r.info().totalFrames);
    }
    jlongArray out = env->NewLongArray(4);
    env->SetLongArrayRegion(out, 0, 4, info);
    return out;
}

JNIEXPORT jfloatArray JNICALL
Java_com_audiomaster_studio_audio_NativeAudioEngine_nativeRenderOfflineMaster(
    JNIEnv* env, jobject thiz, jlong handle, jstring outputWavPath
) {
    auto* eng = fromHandle(handle);
    jfloat resultArr[4] = {0.0f, -70.0f, -96.0f, 0.0f};
    if (!eng) {
        jfloatArray out = env->NewFloatArray(4);
        env->SetFloatArrayRegion(out, 0, 4, resultArr);
        return out;
    }

    jclass cls = env->GetObjectClass(thiz);
    jmethodID progressCb = env->GetMethodID(cls, "onNativeRenderProgress", "(F)V");

    const auto res = eng->renderOfflineMaster(
        jstringToString(env, outputWavPath),
        [env, thiz, progressCb](float p) {
            if (progressCb) {
                env->CallVoidMethod(thiz, progressCb, static_cast<jfloat>(p));
            }
        }
    );

    resultArr[0] = res.success ? 1.0f : 0.0f;
    resultArr[1] = res.integratedLufs;
    resultArr[2] = res.truePeakDbtp;
    resultArr[3] = static_cast<float>(res.totalFrames);

    jfloatArray out = env->NewFloatArray(4);
    env->SetFloatArrayRegion(out, 0, 4, resultArr);
    return out;
}

} // extern "C"
