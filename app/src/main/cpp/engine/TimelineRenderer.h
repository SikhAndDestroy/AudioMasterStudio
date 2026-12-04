#pragma once

#include "../dsp/DspMath.h"
#include "../dsp/MasterDspChain.h"
#include "../io/WavFileIO.h"
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace audiomaster::engine {

enum class FadeCurveType : int32_t {
    Linear = 0,
    Logarithmic = 1
};

struct AudioClipDesc {
    std::string sourcePath;
    int64_t sourceStartFrame = 0;
    int64_t frameCount = 0;
    int64_t timelineStartFrame = 0;
    float gainDb = 0.0f;
    int64_t fadeInFrames = 0;
    FadeCurveType fadeInCurve = FadeCurveType::Linear;
    int64_t fadeOutFrames = 0;
    FadeCurveType fadeOutCurve = FadeCurveType::Linear;
};

struct OfflineRenderResult {
    bool success = false;
    float integratedLufs = -70.0f;
    float truePeakDbtp = -96.0f;
    int64_t totalFrames = 0;
};

/**
 * Sample-accurate Non-Destructive Edit Decision List (EDL) Timeline Renderer.
 * Evaluates overlapping/contiguous clips, per-clip gain, and linear/logarithmic fades
 * directly from uncompressed source WAV files in real time or offline master bounce.
 */
class TimelineRenderer {
public:
    static inline float evaluateFadeGain(int64_t pos, int64_t length, FadeCurveType curve, bool isFadeOut) noexcept {
        if (length <= 0) return 1.0f;
        float t = std::clamp(static_cast<float>(pos) / static_cast<float>(length), 0.0f, 1.0f);
        if (isFadeOut) t = 1.0f - t;

        if (curve == FadeCurveType::Linear) {
            return t;
        } else {
            // Musical logarithmic / equal-power perceptual fade curve (-60 dB taper to 0 dB)
            if (t <= 0.0001f) return 0.0f;
            return std::pow(t, 2.2f);
        }
    }

    void setClips(const std::vector<AudioClipDesc>& clips) {
        std::lock_guard<std::mutex> lock(mutex_);
        clips_ = clips;
        totalFrames_ = 0;
        for (const auto& c : clips_) {
            totalFrames_ = std::max(totalFrames_, c.timelineStartFrame + c.frameCount);
            if (!c.sourcePath.empty() && readers_.find(c.sourcePath) == readers_.end()) {
                auto reader = std::make_unique<io::WavReader>();
                if (reader->open(c.sourcePath)) {
                    readers_[c.sourcePath] = std::move(reader);
                }
            }
        }
    }

    int64_t totalFrames() const {
        std::lock_guard<std::mutex> lock(mutex_);
        return totalFrames_;
    }

    /**
     * Render stereo float32 frames starting at `timelineFrame` from the active EDL.
     */
    void renderFrames(int64_t timelineFrame, float* outL, float* outR, size_t numFrames) {
        std::fill_n(outL, numFrames, 0.0f);
        std::fill_n(outR, numFrames, 0.0f);

        std::lock_guard<std::mutex> lock(mutex_);
        if (clips_.empty() || numFrames == 0) return;

        if (clipScratchL_.size() < numFrames) {
            clipScratchL_.resize(numFrames);
            clipScratchR_.resize(numFrames);
        }

        const int64_t reqStart = timelineFrame;
        const int64_t reqEnd = timelineFrame + static_cast<int64_t>(numFrames);

        for (const auto& clip : clips_) {
            if (clip.frameCount <= 0) continue;
            const int64_t clipStart = clip.timelineStartFrame;
            const int64_t clipEnd = clipStart + clip.frameCount;

            if (clipEnd <= reqStart || clipStart >= reqEnd) continue;

            auto it = readers_.find(clip.sourcePath);
            if (it == readers_.end() || !it->second || !it->second->isOpen()) continue;

            const int64_t overlapStart = std::max(reqStart, clipStart);
            const int64_t overlapEnd = std::min(reqEnd, clipEnd);
            const size_t overlapLen = static_cast<size_t>(overlapEnd - overlapStart);
            const size_t outOffset = static_cast<size_t>(overlapStart - reqStart);
            const int64_t localStart = overlapStart - clipStart;
            const uint64_t srcOffset = static_cast<uint64_t>(std::max<int64_t>(0, clip.sourceStartFrame + localStart));

            it->second->readStereoFrames(srcOffset, clipScratchL_.data(), clipScratchR_.data(), overlapLen);

            const float clipGain = dsp::dbToLinear(clip.gainDb);
            const int64_t fadeOutStart = clip.frameCount - clip.fadeOutFrames;

            for (size_t i = 0; i < overlapLen; ++i) {
                const int64_t posInClip = localStart + static_cast<int64_t>(i);
                float env = clipGain;

                if (clip.fadeInFrames > 0 && posInClip < clip.fadeInFrames) {
                    env *= evaluateFadeGain(posInClip, clip.fadeInFrames, clip.fadeInCurve, false);
                }
                if (clip.fadeOutFrames > 0 && posInClip >= fadeOutStart) {
                    env *= evaluateFadeGain(posInClip - fadeOutStart, clip.fadeOutFrames, clip.fadeOutCurve, true);
                }

                outL[outOffset + i] += clipScratchL_[i] * env;
                outR[outOffset + i] += clipScratchR_[i] * env;
            }
        }
    }

    /**
     * Compute waveform peaks directly from the current non-destructive EDL timeline.
     */
    std::vector<float> computeTimelinePeaks(size_t numBins) {
        std::vector<float> peaks(numBins, 0.0f);
        const int64_t total = totalFrames();
        if (total <= 0 || numBins == 0) return peaks;

        constexpr size_t kBlock = 4096;
        std::vector<float> bufL(kBlock), bufR(kBlock);
        int64_t pos = 0;
        while (pos < total) {
            const size_t n = static_cast<size_t>(std::min<int64_t>(kBlock, total - pos));
            renderFrames(pos, bufL.data(), bufR.data(), n);
            for (size_t i = 0; i < n; ++i) {
                const size_t bin = std::min<size_t>(
                    numBins - 1,
                    static_cast<size_t>(((pos + static_cast<int64_t>(i)) * static_cast<int64_t>(numBins)) / total)
                );
                const float amp = std::max(std::abs(bufL[i]), std::abs(bufR[i]));
                if (amp > peaks[bin]) peaks[bin] = amp;
            }
            pos += static_cast<int64_t>(n);
        }
        return peaks;
    }

    /**
     * Offline master bounce: renders the complete non-destructive EDL through an isolated
     * MasterDspChain instance into a 24-bit / 48 kHz master PCM WAV file with progress callbacks.
     */
    OfflineRenderResult renderOfflineToWav(
        const std::string& outputWavPath,
        const dsp::MasterChainParams& dspParams,
        uint32_t sampleRate,
        const std::function<void(float)>& onProgress = nullptr
    ) {
        OfflineRenderResult result{};
        const int64_t total = totalFrames();
        if (total <= 0) return result;

        io::Wav24Writer writer;
        if (!writer.open(outputWavPath, sampleRate, 2)) return result;

        dsp::MasterDspChain offlineChain;
        auto renderParams = dspParams;
        renderParams.abBypassActive = false; // Always bounce mastered wet signal
        offlineChain.prepare(static_cast<double>(sampleRate));
        offlineChain.updateParams(renderParams);

        constexpr size_t kBlock = 2048;
        std::vector<float> bufL(kBlock), bufR(kBlock);

        int64_t pos = 0;
        while (pos < total) {
            const size_t n = static_cast<size_t>(std::min<int64_t>(kBlock, total - pos));
            renderFrames(pos, bufL.data(), bufR.data(), n);
            offlineChain.processBlock(bufL.data(), bufR.data(), n);
            if (!writer.writePlanarFloat(bufL.data(), bufR.data(), n, true)) {
                writer.close();
                return result;
            }
            pos += static_cast<int64_t>(n);
            if (onProgress) {
                onProgress(static_cast<float>(pos) / static_cast<float>(total));
            }
        }

        writer.close();
        const auto telemetry = offlineChain.captureTelemetry();
        result.success = true;
        result.integratedLufs = telemetry.loudness.integratedLufs;
        result.truePeakDbtp = telemetry.loudness.truePeakDbtp;
        result.totalFrames = total;
        return result;
    }

private:
    mutable std::mutex mutex_;
    std::vector<AudioClipDesc> clips_;
    int64_t totalFrames_ = 0;
    std::unordered_map<std::string, std::unique_ptr<io::WavReader>> readers_;
    std::vector<float> clipScratchL_;
    std::vector<float> clipScratchR_;
};

} // namespace audiomaster::engine
