#include "OboeAudioEngine.h"
#include "../dsp/DspMath.h"
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>

#ifdef __ANDROID__
#include <android/log.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "AudioMasterEngine", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "AudioMasterEngine", __VA_ARGS__)
#else
#define LOGI(...)
#define LOGE(...)
#endif

namespace audiomaster::engine {

OboeAudioEngine::OboeAudioEngine()
    : cbLeft_(kMaxCallbackFrames, 0.0f),
      cbRight_(kMaxCallbackFrames, 0.0f),
      cbInterleaved_(kMaxCallbackFrames * 2, 0.0f) {
    dspChain_.prepare(48000.0);
}

OboeAudioEngine::~OboeAudioEngine() {
    stopEngine();
}

bool OboeAudioEngine::startEngine(int32_t inputDeviceId, int32_t outputDeviceId, int32_t sampleRate) {
    std::lock_guard<std::mutex> lock(streamMutex_);
    inputDeviceId_ = inputDeviceId;
    outputDeviceId_ = outputDeviceId;
    sampleRate_.store(sampleRate > 0 ? sampleRate : 48000, std::memory_order_release);

    closeStreamsLocked();
    dspChain_.prepare(static_cast<double>(sampleRate_.load(std::memory_order_acquire)));

    const bool ok = openStreamsLocked();
    engineRunning_.store(ok, std::memory_order_release);

    if (ok && !prefetchThreadRunning_.load(std::memory_order_acquire)) {
        prefetchThreadRunning_.store(true, std::memory_order_release);
        prefetchThread_ = std::thread(&OboeAudioEngine::playbackPrefetchLoop, this);
    }
    return ok;
}

void OboeAudioEngine::stopEngine() {
    stopRecording();
    playbackActive_.store(false, std::memory_order_release);
    engineRunning_.store(false, std::memory_order_release);

    prefetchThreadRunning_.store(false, std::memory_order_release);
    if (prefetchThread_.joinable()) {
        prefetchThread_.join();
    }

    std::lock_guard<std::mutex> lock(streamMutex_);
    closeStreamsLocked();
}

bool OboeAudioEngine::setDevices(int32_t inputDeviceId, int32_t outputDeviceId) {
    if (inputDeviceId == inputDeviceId_ && outputDeviceId == outputDeviceId_ && engineRunning_.load()) {
        return true;
    }
    return startEngine(inputDeviceId, outputDeviceId, sampleRate_.load(std::memory_order_acquire));
}

void OboeAudioEngine::setInputMonitoring(bool enabled) noexcept {
    if (enabled && !monitoringEnabled_.load(std::memory_order_relaxed)) {
        monitorRing_.reset();
    }
    monitoringEnabled_.store(enabled, std::memory_order_release);
}

bool OboeAudioEngine::startRecording(const std::string& wavOutputPath) {
    if (recordingActive_.load(std::memory_order_acquire)) {
        stopRecording();
    }
    playbackActive_.store(false, std::memory_order_release);
    recordRing_.reset();
    monitorRing_.reset();
    recordedFrames_.store(0, std::memory_order_release);

    const uint32_t sr = static_cast<uint32_t>(sampleRate_.load(std::memory_order_acquire));
    if (!wavWriter_.open(wavOutputPath, sr, 2)) {
        LOGE("Failed to open 24-bit WAV file for recording: %s", wavOutputPath.c_str());
        return false;
    }

    diskThreadRunning_.store(true, std::memory_order_release);
    recordingActive_.store(true, std::memory_order_release);
    mode_.store(EngineMode::Recording, std::memory_order_release);
    diskThread_ = std::thread(&OboeAudioEngine::diskWriterLoop, this);
    return true;
}

int64_t OboeAudioEngine::stopRecording() {
    if (!recordingActive_.exchange(false, std::memory_order_acq_rel)) {
        return recordedFrames_.load(std::memory_order_acquire);
    }

    diskThreadRunning_.store(false, std::memory_order_release);
    if (diskThread_.joinable()) {
        diskThread_.join();
    }
    wavWriter_.close();
    mode_.store(EngineMode::Idle, std::memory_order_release);
    return recordedFrames_.load(std::memory_order_acquire);
}

void OboeAudioEngine::setTimelineClips(const std::vector<AudioClipDesc>& clips) {
    timeline_.setClips(clips);
    seekToFrame(std::min(playheadFrame_.load(std::memory_order_acquire), timeline_.totalFrames()));
}

void OboeAudioEngine::startPlayback() {
    if (recordingActive_.load(std::memory_order_acquire)) return;
    if (playheadFrame_.load(std::memory_order_acquire) >= timeline_.totalFrames()) {
        seekToFrame(0);
    }
    playbackActive_.store(true, std::memory_order_release);
    mode_.store(EngineMode::Playing, std::memory_order_release);
}

void OboeAudioEngine::pausePlayback() {
    playbackActive_.store(false, std::memory_order_release);
    if (!recordingActive_.load(std::memory_order_acquire)) {
        mode_.store(EngineMode::Idle, std::memory_order_release);
    }
}

void OboeAudioEngine::stopPlayback() {
    pausePlayback();
    seekToFrame(0);
}

void OboeAudioEngine::seekToFrame(int64_t frame) {
    const int64_t clamped = std::clamp<int64_t>(frame, 0, std::max<int64_t>(0, timeline_.totalFrames()));
    seekTargetFrame_.store(clamped, std::memory_order_release);
    playheadFrame_.store(clamped, std::memory_order_release);
    seekRequested_.store(true, std::memory_order_release);
}

void OboeAudioEngine::updateDspParams(const dsp::MasterChainParams& params) {
    dspChain_.updateParams(params);
}

dsp::TelemetrySnapshot OboeAudioEngine::captureTelemetry() const noexcept {
    return dspChain_.captureTelemetry();
}

float OboeAudioEngine::eqMagnitudeDbAt(double freqHz) const noexcept {
    return dspChain_.eqMagnitudeDbAt(freqHz);
}

bool OboeAudioEngine::learnNoiseProfileFromTimelineRange(int64_t startFrame, int64_t frameCount) {
    if (frameCount < 1024) return false;
    const size_t safeFrames = static_cast<size_t>(std::min<int64_t>(frameCount, 48000 * 6));
    std::vector<float> bufL(safeFrames), bufR(safeFrames);
    timeline_.renderFrames(startFrame, bufL.data(), bufR.data(), safeFrames);
    dspChain_.learnNoiseProfileFromBuffer(bufL.data(), bufR.data(), safeFrames);
    return dspChain_.hasNoiseProfile();
}

void OboeAudioEngine::setLiveNoiseCapture(bool capturing) {
    dspChain_.setCapturingNoiseProfile(capturing);
}

bool OboeAudioEngine::hasNoiseProfile() const noexcept {
    return dspChain_.hasNoiseProfile();
}

OfflineRenderResult OboeAudioEngine::renderOfflineMaster(
    const std::string& outputWavPath,
    const std::function<void(float)>& onProgress
) {
    return timeline_.renderOfflineToWav(
        outputWavPath,
        dspChain_.getParams(),
        static_cast<uint32_t>(sampleRate_.load(std::memory_order_acquire)),
        onProgress
    );
}

void OboeAudioEngine::diskWriterLoop() {
    constexpr size_t kChunkFrames = 2048;
    std::vector<float> buf(kChunkFrames * 2);
    size_t flushCounter = 0;

    while (diskThreadRunning_.load(std::memory_order_acquire) || recordRing_.availableToRead() >= 2) {
        const size_t availSamples = recordRing_.availableToRead();
        const size_t samplesToRead = std::min(availSamples - (availSamples & 1u), buf.size());
        if (samplesToRead >= 2) {
            const size_t got = recordRing_.read(buf.data(), samplesToRead);
            const size_t frames = got / 2;
            if (frames > 0 && wavWriter_.isOpen()) {
                wavWriter_.writeInterleavedFloat(buf.data(), frames, true);
                recordedFrames_.fetch_add(static_cast<int64_t>(frames), std::memory_order_release);
                if (++flushCounter >= 24) {
                    flushCounter = 0;
                    wavWriter_.flushHeader();
                }
            }
        } else {
            std::this_thread::sleep_for(std::chrono::milliseconds(4));
        }
    }
}

void OboeAudioEngine::playbackPrefetchLoop() {
    constexpr size_t kChunkFrames = 1024;
    std::vector<float> bufL(kChunkFrames), bufR(kChunkFrames);
    std::vector<float> interleaved(kChunkFrames * 2);

    while (prefetchThreadRunning_.load(std::memory_order_acquire)) {
        if (seekRequested_.exchange(false, std::memory_order_acq_rel)) {
            playbackRing_.reset();
            prefetchReadFrame_.store(seekTargetFrame_.load(std::memory_order_acquire), std::memory_order_release);
        }

        if (!playbackActive_.load(std::memory_order_acquire)) {
            std::this_thread::sleep_for(std::chrono::milliseconds(5));
            continue;
        }

        const int64_t total = timeline_.totalFrames();
        const int64_t cur = prefetchReadFrame_.load(std::memory_order_acquire);

        if (total > 0 && cur < total && playbackRing_.availableToWrite() >= kChunkFrames * 2) {
            const size_t frames = static_cast<size_t>(std::min<int64_t>(kChunkFrames, total - cur));
            timeline_.renderFrames(cur, bufL.data(), bufR.data(), frames);
            for (size_t i = 0; i < frames; ++i) {
                interleaved[i * 2] = bufL[i];
                interleaved[i * 2 + 1] = bufR[i];
            }
            playbackRing_.write(interleaved.data(), frames * 2);
            prefetchReadFrame_.store(cur + static_cast<int64_t>(frames), std::memory_order_release);
        } else {
            std::this_thread::sleep_for(std::chrono::milliseconds(3));
        }
    }
}

bool OboeAudioEngine::openStreamsLocked() {
#ifdef __ANDROID__
    const int32_t reqSampleRate = sampleRate_.load(std::memory_order_acquire);

    // 1. Open Low-Latency Stereo Output Stream
    oboe::AudioStreamBuilder outBuilder;
    outBuilder.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Exclusive)
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(oboe::ChannelCount::Stereo)
        ->setSampleRate(reqSampleRate)
        ->setUsage(oboe::Usage::Media)
        ->setContentType(oboe::ContentType::Music)
        ->setDataCallback(this)
        ->setErrorCallback(this);
    if (outputDeviceId_ > 0) {
        outBuilder.setDeviceId(outputDeviceId_);
    }

    oboe::Result outRes = outBuilder.openStream(outputStream_);
    if (outRes != oboe::Result::OK) {
        // Fallback to Shared mode if Exclusive is rejected by device HAL
        outBuilder.setSharingMode(oboe::SharingMode::Shared);
        outRes = outBuilder.openStream(outputStream_);
    }
    if (outRes != oboe::Result::OK || !outputStream_) {
        LOGE("Failed to open Oboe output stream: %s", oboe::convertToText(outRes));
        return false;
    }

    const int32_t actualRate = outputStream_->getSampleRate();
    sampleRate_.store(actualRate, std::memory_order_release);
    dspChain_.prepare(static_cast<double>(actualRate));

    // Set optimal buffer size (2 bursts for ultra-low latency without glitches)
    outputStream_->setBufferSizeInFrames(outputStream_->getFramesPerBurst() * 2);

    // 2. Open Low-Latency Input Stream (try stereo first for USB interfaces, fallback to mono)
    oboe::AudioStreamBuilder inBuilder;
    inBuilder.setDirection(oboe::Direction::Input)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Exclusive)
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(oboe::ChannelCount::Stereo)
        ->setSampleRate(actualRate)
        ->setInputPreset(oboe::InputPreset::Unprocessed)
        ->setDataCallback(this)
        ->setErrorCallback(this);
    if (inputDeviceId_ > 0) {
        inBuilder.setDeviceId(inputDeviceId_);
    }

    oboe::Result inRes = inBuilder.openStream(inputStream_);
    if (inRes != oboe::Result::OK) {
        inBuilder.setChannelCount(oboe::ChannelCount::Mono)
            ->setSharingMode(oboe::SharingMode::Shared)
            ->setInputPreset(oboe::InputPreset::Generic);
        inRes = inBuilder.openStream(inputStream_);
    }

    if (inRes == oboe::Result::OK && inputStream_) {
        inputChannelCount_.store(inputStream_->getChannelCount(), std::memory_order_release);
        inputStream_->requestStart();
    } else {
        LOGI("Oboe input stream unavailable (permission or device absent): %s", oboe::convertToText(inRes));
        inputStream_.reset();
    }

    outputStream_->requestStart();
    LOGI("Oboe engine started @ %d Hz (outDev=%d, inDev=%d, inCh=%d)",
         actualRate, outputStream_->getDeviceId(),
         inputStream_ ? inputStream_->getDeviceId() : -1,
         inputChannelCount_.load());
    return true;
#else
    return true;
#endif
}

void OboeAudioEngine::closeStreamsLocked() {
#ifdef __ANDROID__
    if (inputStream_) {
        inputStream_->requestStop();
        inputStream_->close();
        inputStream_.reset();
    }
    if (outputStream_) {
        outputStream_->requestStop();
        outputStream_->close();
        outputStream_.reset();
    }
#endif
}

#ifdef __ANDROID__
oboe::DataCallbackResult OboeAudioEngine::onAudioReady(
    oboe::AudioStream* audioStream,
    void* audioData,
    int32_t numFrames
) {
    if (!audioData || numFrames <= 0) return oboe::DataCallbackResult::Continue;
    const size_t frames = std::min<size_t>(static_cast<size_t>(numFrames), kMaxCallbackFrames);
    float* pcm = static_cast<float*>(audioData);

    if (audioStream->getDirection() == oboe::Direction::Input) {
        const int32_t ch = audioStream->getChannelCount();
        float peak = 0.0f;

        for (size_t i = 0; i < frames; ++i) {
            const float l = (ch >= 2) ? pcm[i * ch] : pcm[i];
            const float r = (ch >= 2) ? pcm[i * ch + 1] : pcm[i];
            cbInterleaved_[i * 2] = l;
            cbInterleaved_[i * 2 + 1] = r;
            peak = std::max(peak, std::max(std::abs(l), std::abs(r)));
        }
        inputLevelDb_.store(std::clamp(dsp::linearToDb(peak), -96.0f, 6.0f), std::memory_order_relaxed);

        if (recordingActive_.load(std::memory_order_acquire)) {
            recordRing_.write(cbInterleaved_.data(), frames * 2);
        }
        if (monitoringEnabled_.load(std::memory_order_acquire)) {
            monitorRing_.write(cbInterleaved_.data(), frames * 2);
        }
        return oboe::DataCallbackResult::Continue;
    }

    // Output stream callback (Stereo Float)
    std::fill_n(cbLeft_.data(), frames, 0.0f);
    std::fill_n(cbRight_.data(), frames, 0.0f);
    bool hasSignal = false;

    if (playbackActive_.load(std::memory_order_acquire)) {
        const size_t got = playbackRing_.read(cbInterleaved_.data(), frames * 2);
        const size_t gotFrames = got / 2;
        for (size_t i = 0; i < gotFrames; ++i) {
            cbLeft_[i] = cbInterleaved_[i * 2];
            cbRight_[i] = cbInterleaved_[i * 2 + 1];
        }
        const int64_t newPos = playheadFrame_.fetch_add(static_cast<int64_t>(gotFrames), std::memory_order_acq_rel)
                               + static_cast<int64_t>(gotFrames);
        const int64_t total = timeline_.totalFrames();
        if (total > 0 && newPos >= total && playbackRing_.availableToRead() == 0) {
            playbackActive_.store(false, std::memory_order_release);
            mode_.store(EngineMode::Idle, std::memory_order_release);
        }
        hasSignal = true;
    } else if (monitoringEnabled_.load(std::memory_order_acquire)) {
        // Keep monitor latency tightly bounded (drain excess drift > 2048 stereo samples)
        while (monitorRing_.availableToRead() > 4096) {
            monitorRing_.read(cbInterleaved_.data(), 512);
        }
        const size_t got = monitorRing_.read(cbInterleaved_.data(), frames * 2);
        const size_t gotFrames = got / 2;
        for (size_t i = 0; i < gotFrames; ++i) {
            cbLeft_[i] = cbInterleaved_[i * 2];
            cbRight_[i] = cbInterleaved_[i * 2 + 1];
        }
        hasSignal = gotFrames > 0;
    }

    if (hasSignal) {
        dspChain_.processBlock(cbLeft_.data(), cbRight_.data(), frames);
    }

    for (size_t i = 0; i < frames; ++i) {
        pcm[i * 2] = cbLeft_[i];
        pcm[i * 2 + 1] = cbRight_[i];
    }
    return oboe::DataCallbackResult::Continue;
}

void OboeAudioEngine::onErrorAfterClose(oboe::AudioStream* /*stream*/, oboe::Result error) {
    if (error == oboe::Result::ErrorDisconnected && engineRunning_.load(std::memory_order_acquire)) {
        LOGI("Oboe stream disconnected (hot-plug); restarting engine...");
        std::thread([this]() {
            startEngine(inputDeviceId_, outputDeviceId_, sampleRate_.load(std::memory_order_acquire));
        }).detach();
    }
}
#endif

} // namespace audiomaster::engine
