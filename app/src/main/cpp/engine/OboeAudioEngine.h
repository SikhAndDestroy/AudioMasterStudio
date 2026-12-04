#pragma once

#include "../dsp/LockFreeRingBuffer.h"
#include "../dsp/MasterDspChain.h"
#include "../io/WavFileIO.h"
#include "TimelineRenderer.h"
#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#ifdef __ANDROID__
#include <oboe/Oboe.h>
#endif

namespace audiomaster::engine {

enum class EngineMode : int32_t {
    Idle = 0,
    Playing = 1,
    Recording = 2
};

/**
 * Full-Duplex Low-Latency Android Oboe Audio Engine.
 * - Explicit hardware Input & Output Device ID routing (AudioDeviceInfo.id)
 * - 24-bit / 48 kHz uncompressed PCM WAV recording via wait-free SPSC ring buffer & disk thread
 * - Latency-safe real-time input monitoring routed through MasterDspChain
 * - Non-destructive EDL timeline playback with scrubbing & A/B loudness-matched bypass
 */
class OboeAudioEngine
#ifdef __ANDROID__
    : public oboe::AudioStreamDataCallback,
      public oboe::AudioStreamErrorCallback
#endif
{
public:
    OboeAudioEngine();
    ~OboeAudioEngine();

    bool startEngine(int32_t inputDeviceId, int32_t outputDeviceId, int32_t sampleRate = 48000);
    void stopEngine();
    bool setDevices(int32_t inputDeviceId, int32_t outputDeviceId);

    void setInputMonitoring(bool enabled) noexcept;
    bool isInputMonitoring() const noexcept { return monitoringEnabled_.load(std::memory_order_acquire); }

    bool startRecording(const std::string& wavOutputPath);
    int64_t stopRecording();

    void setTimelineClips(const std::vector<AudioClipDesc>& clips);
    void startPlayback();
    void pausePlayback();
    void stopPlayback();
    void seekToFrame(int64_t frame);

    int64_t playheadFrame() const noexcept { return playheadFrame_.load(std::memory_order_acquire); }
    int64_t totalTimelineFrames() const { return timeline_.totalFrames(); }
    int64_t recordedFrames() const noexcept { return recordedFrames_.load(std::memory_order_acquire); }
    int32_t sampleRate() const noexcept { return sampleRate_.load(std::memory_order_acquire); }
    float inputLevelDb() const noexcept { return inputLevelDb_.load(std::memory_order_relaxed); }
    int32_t engineMode() const noexcept { return static_cast<int32_t>(mode_.load(std::memory_order_acquire)); }

    void updateDspParams(const dsp::MasterChainParams& params);
    dsp::TelemetrySnapshot captureTelemetry() const noexcept;
    float eqMagnitudeDbAt(double freqHz) const noexcept;

    bool learnNoiseProfileFromTimelineRange(int64_t startFrame, int64_t frameCount);
    void setLiveNoiseCapture(bool capturing);
    bool hasNoiseProfile() const noexcept;

    OfflineRenderResult renderOfflineMaster(
        const std::string& outputWavPath,
        const std::function<void(float)>& onProgress
    );

#ifdef __ANDROID__
    oboe::DataCallbackResult onAudioReady(
        oboe::AudioStream* audioStream,
        void* audioData,
        int32_t numFrames
    ) override;

    void onErrorAfterClose(oboe::AudioStream* stream, oboe::Result error) override;
#endif

private:
    bool openStreamsLocked();
    void closeStreamsLocked();
    void diskWriterLoop();
    void playbackPrefetchLoop();

    std::mutex streamMutex_;
#ifdef __ANDROID__
    std::shared_ptr<oboe::AudioStream> inputStream_;
    std::shared_ptr<oboe::AudioStream> outputStream_;
#endif

    int32_t inputDeviceId_ = 0;  // 0 = Oboe::kUnspecified
    int32_t outputDeviceId_ = 0; // 0 = Oboe::kUnspecified
    std::atomic<int32_t> sampleRate_{48000};
    std::atomic<int32_t> inputChannelCount_{1};

    std::atomic<EngineMode> mode_{EngineMode::Idle};
    std::atomic<bool> engineRunning_{false};
    std::atomic<bool> monitoringEnabled_{false};
    std::atomic<bool> recordingActive_{false};
    std::atomic<bool> playbackActive_{false};
    std::atomic<int64_t> playheadFrame_{0};
    std::atomic<int64_t> recordedFrames_{0};
    std::atomic<float> inputLevelDb_{-96.0f};

    dsp::MasterDspChain dspChain_;
    TimelineRenderer timeline_;

    // Lock-free SPSC ring buffers (stereo float32 interleaved)
    dsp::LockFreeRingBuffer<float> recordRing_{262144};   // Audio input -> Disk writer
    dsp::LockFreeRingBuffer<float> monitorRing_{32768};   // Audio input -> Output monitor
    dsp::LockFreeRingBuffer<float> playbackRing_{65536};  // EDL prefetch thread -> Output callback

    // Dedicated disk writer thread for 24-bit WAV recording
    io::Wav24Writer wavWriter_;
    std::thread diskThread_;
    std::atomic<bool> diskThreadRunning_{false};

    // Dedicated EDL playback disk prefetch thread so Oboe output callback NEVER touches disk I/O
    std::thread prefetchThread_;
    std::atomic<bool> prefetchThreadRunning_{false};
    std::atomic<int64_t> prefetchReadFrame_{0};
    std::atomic<bool> seekRequested_{false};
    std::atomic<int64_t> seekTargetFrame_{0};

    // Pre-allocated real-time callback scratch buffers (zero heap allocation on audio thread)
    static constexpr size_t kMaxCallbackFrames = 4096;
    std::vector<float> cbLeft_;
    std::vector<float> cbRight_;
    std::vector<float> cbInterleaved_;
};

} // namespace audiomaster::engine
