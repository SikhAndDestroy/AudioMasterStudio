#pragma once

#include "AudioRestorer.h"
#include "HarmonicSaturator.h"
#include "LoudnessMeter.h"
#include "MultibandCompressor.h"
#include "ParametricEq.h"
#include "StereoImager.h"
#include "TruePeakLimiter.h"
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <mutex>

namespace audiomaster::dsp {

enum class DspModuleId : int32_t {
    Restorer = 0,
    ParametricEq = 1,
    MultibandCompressor = 2,
    HarmonicSaturator = 3,
    StereoImager = 4,
    TruePeakLimiter = 5
};

constexpr size_t kNumDspModules = 6;

struct MasterChainParams {
    std::array<DspModuleId, kNumDspModules> moduleOrder = {
        DspModuleId::Restorer,
        DspModuleId::ParametricEq,
        DspModuleId::MultibandCompressor,
        DspModuleId::HarmonicSaturator,
        DspModuleId::StereoImager,
        DspModuleId::TruePeakLimiter
    };
    bool abBypassActive = false;       // true = audition original (dry), false = mastered (wet)
    bool abLoudnessMatch = true;       // match dry loudness to wet loudness during A/B comparison
    float masterOutputGainDb = 0.0f;

    AudioRestorerParams restorer{};
    ParametricEqParams eq{};
    MultibandCompressorParams compressor{};
    HarmonicSaturatorParams saturator{};
    StereoImagerParams imager{};
    TruePeakLimiterParams limiter{};
};

struct TelemetrySnapshot {
    LoudnessReadings loudness{};
    float dryShortTermLufs = -70.0f;
    float abMatchGainDb = 0.0f;
    float phaseCorrelation = 1.0f;
    std::array<float, 4> compGainReductionDb = {0.0f, 0.0f, 0.0f, 0.0f};
    float limiterGainReductionDb = 0.0f;
    std::array<float, SpectrumAnalyzer::kDisplayBins> preEqSpectrum{};
    std::array<float, SpectrumAnalyzer::kDisplayBins> postEqSpectrum{};
    std::array<float, StereoImager::kVectorscopePoints * 2> vectorscope{};
};

/**
 * Reorderable Modular Mastering & Restoration DSP Chain with lock-free UI updates,
 * click-free 5ms A/B bypass crossfading, and automatic loudness-matched A/B comparison.
 */
class MasterDspChain {
public:
    static constexpr size_t kMaxBlockSize = 4096;

    void prepare(double sampleRate) noexcept {
        sampleRate_ = std::max(8000.0, sampleRate);
        restorer_.prepare(sampleRate_);
        eq_.prepare(sampleRate_);
        compressor_.prepare(sampleRate_);
        saturator_.prepare(sampleRate_);
        imager_.prepare(sampleRate_);
        limiter_.prepare(sampleRate_);
        wetMeter_.prepare(sampleRate_);
        dryMeter_.prepare(sampleRate_);

        abMixSmoother_.prepare(sampleRate_, 5.0); // 5ms click-free A/B crossfade
        abMixSmoother_.reset(activeParams_.abBypassActive ? 0.0f : 1.0f);
        abMatchGainSmoother_.prepare(sampleRate_, 80.0);
        abMatchGainSmoother_.reset(1.0f);
        masterGainSmoother_.prepare(sampleRate_, 10.0);
        masterGainSmoother_.reset(dbToLinear(activeParams_.masterOutputGainDb));

        applyParamsInternal(activeParams_);
    }

    void reset() noexcept {
        restorer_.reset();
        eq_.reset();
        compressor_.reset();
        saturator_.reset();
        imager_.reset();
        limiter_.reset();
        wetMeter_.reset();
        dryMeter_.reset();
    }

    /**
     * Thread-safe UI parameter staging. Audio thread picks up latest snapshot lock-free.
     */
    void updateParams(const MasterChainParams& newParams) {
        std::lock_guard<std::mutex> lock(paramStagingMutex_);
        const uint32_t nextIdx = 1u - stagedIndex_.load(std::memory_order_relaxed);
        stagedParams_[nextIdx] = newParams;
        stagedIndex_.store(nextIdx, std::memory_order_release);
        paramsDirty_.store(true, std::memory_order_release);
    }

    MasterChainParams getParams() const {
        const uint32_t idx = stagedIndex_.load(std::memory_order_acquire);
        return stagedParams_[idx];
    }

    void learnNoiseProfileFromBuffer(const float* left, const float* right, size_t numFrames) noexcept {
        restorer_.learnNoiseProfileFromBuffer(left, right, numFrames);
    }

    void setCapturingNoiseProfile(bool capturing) noexcept {
        restorer_.setCapturingNoiseProfile(capturing);
    }

    bool hasNoiseProfile() const noexcept {
        return restorer_.hasNoiseProfile();
    }

    float eqMagnitudeDbAt(double freqHz) const noexcept {
        return eq_.combinedMagnitudeDbAt(freqHz);
    }

    /**
     * Process stereo float32 PCM buffer in-place on the real-time audio thread (zero allocations).
     */
    void processBlock(float* left, float* right, size_t numFrames) noexcept {
        if (paramsDirty_.exchange(false, std::memory_order_acquire)) {
            const uint32_t idx = stagedIndex_.load(std::memory_order_acquire);
            activeParams_ = stagedParams_[idx];
            applyParamsInternal(activeParams_);
        }

        size_t offset = 0;
        while (offset < numFrames) {
            const size_t chunk = std::min(numFrames - offset, kMaxBlockSize);
            processSubBlock(left + offset, right + offset, chunk);
            offset += chunk;
        }
    }

    TelemetrySnapshot captureTelemetry() const noexcept {
        TelemetrySnapshot snap{};
        snap.loudness = wetMeter_.readings();
        snap.dryShortTermLufs = dryMeter_.readings().shortTermLufs;
        snap.abMatchGainDb = lastAbMatchGainDb_.load(std::memory_order_relaxed);
        snap.phaseCorrelation = imager_.phaseCorrelation();
        snap.compGainReductionDb = compressor_.getGainReductionDb();
        snap.limiterGainReductionDb = limiter_.gainReductionDb();
        eq_.copyPreSpectrum(snap.preEqSpectrum.data());
        eq_.copyPostSpectrum(snap.postEqSpectrum.data());
        imager_.copyVectorscope(snap.vectorscope.data());
        return snap;
    }

private:
    void applyParamsInternal(const MasterChainParams& p) noexcept {
        restorer_.setParams(p.restorer);
        eq_.setParams(p.eq);
        compressor_.setParams(p.compressor);
        saturator_.setParams(p.saturator);
        imager_.setParams(p.imager);
        limiter_.setParams(p.limiter);
        abMixSmoother_.setTarget(p.abBypassActive ? 0.0f : 1.0f);
        masterGainSmoother_.setTarget(dbToLinear(std::clamp(p.masterOutputGainDb, -24.0f, 12.0f)));
    }

    void processSubBlock(float* left, float* right, size_t count) noexcept {
        // Save dry reference for click-free A/B bypass and loudness matching
        for (size_t i = 0; i < count; ++i) {
            dryL_[i] = sanitizeSample(left[i]);
            dryR_[i] = sanitizeSample(right[i]);
            left[i] = dryL_[i];
            right[i] = dryR_[i];
        }
        dryMeter_.process(dryL_.data(), dryR_.data(), count);

        // Run dynamically ordered modular DSP rack
        for (size_t slot = 0; slot < kNumDspModules; ++slot) {
            switch (activeParams_.moduleOrder[slot]) {
                case DspModuleId::Restorer:
                    restorer_.process(left, right, count);
                    break;
                case DspModuleId::ParametricEq:
                    eq_.process(left, right, count);
                    break;
                case DspModuleId::MultibandCompressor:
                    compressor_.process(left, right, count);
                    break;
                case DspModuleId::HarmonicSaturator:
                    saturator_.process(left, right, count);
                    break;
                case DspModuleId::StereoImager:
                    imager_.process(left, right, count);
                    break;
                case DspModuleId::TruePeakLimiter:
                    limiter_.process(left, right, count);
                    break;
            }
        }

        // Apply master output trim to wet path
        for (size_t i = 0; i < count; ++i) {
            const float g = masterGainSmoother_.next();
            left[i] = sanitizeSample(left[i] * g);
            right[i] = sanitizeSample(right[i] * g);
        }

        // Measure processed wet output loudness
        wetMeter_.process(left, right, count);

        // Compute automatic loudness-matching compensation for dry path
        float matchGainDb = 0.0f;
        if (activeParams_.abLoudnessMatch) {
            const float wetLufs = wetMeter_.readings().shortTermLufs;
            const float dryLufs = dryMeter_.readings().shortTermLufs;
            if (wetLufs > -55.0f && dryLufs > -55.0f) {
                matchGainDb = std::clamp(wetLufs - dryLufs, -18.0f, 18.0f);
            }
        }
        lastAbMatchGainDb_.store(matchGainDb, std::memory_order_relaxed);
        abMatchGainSmoother_.setTarget(dbToLinear(matchGainDb));

        // Crossfade dry (loudness-matched) <-> wet smoothly over 5ms
        for (size_t i = 0; i < count; ++i) {
            const float wetAmt = abMixSmoother_.next();
            const float dryComp = abMatchGainSmoother_.next();
            if (wetAmt < 0.9999f) {
                const float dryAmt = 1.0f - wetAmt;
                left[i] = left[i] * wetAmt + (dryL_[i] * dryComp) * dryAmt;
                right[i] = right[i] * wetAmt + (dryR_[i] * dryComp) * dryAmt;
            }
        }
    }

    double sampleRate_ = 48000.0;
    MasterChainParams activeParams_{};
    std::array<MasterChainParams, 2> stagedParams_{};
    std::atomic<uint32_t> stagedIndex_{0};
    std::atomic<bool> paramsDirty_{false};
    std::mutex paramStagingMutex_;

    AudioRestorer restorer_{};
    ParametricEq eq_{};
    MultibandCompressor compressor_{};
    HarmonicSaturator saturator_{};
    StereoImager imager_{};
    TruePeakLimiter limiter_{};

    LoudnessMeter wetMeter_{};
    LoudnessMeter dryMeter_{};

    OnePoleSmoother abMixSmoother_{};
    OnePoleSmoother abMatchGainSmoother_{};
    OnePoleSmoother masterGainSmoother_{};
    std::atomic<float> lastAbMatchGainDb_{0.0f};

    std::array<float, kMaxBlockSize> dryL_{};
    std::array<float, kMaxBlockSize> dryR_{};
};

} // namespace audiomaster::dsp
