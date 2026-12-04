#pragma once

#include "DspMath.h"
#include "FftAnalyzer.h"
#include <array>
#include <cmath>
#include <cstdint>

namespace audiomaster::dsp {

struct EqBandParams {
    bool enabled = true;
    FilterType type = FilterType::Bell;
    float frequencyHz = 1000.0f;
    float gainDb = 0.0f;
    float q = 1.0f;
};

struct ParametricEqParams {
    static constexpr size_t kNumBands = 8;
    bool bypassed = false;
    float outputGainDb = 0.0f;
    std::array<EqBandParams, kNumBands> bands = {{
        {true, FilterType::HighPass, 30.0f, 0.0f, 0.707f},
        {true, FilterType::LowShelf, 85.0f, 0.0f, 0.707f},
        {true, FilterType::Bell, 250.0f, 0.0f, 1.2f},
        {true, FilterType::Bell, 800.0f, 0.0f, 1.2f},
        {true, FilterType::Bell, 2400.0f, 0.0f, 1.4f},
        {true, FilterType::Bell, 6000.0f, 0.0f, 1.4f},
        {true, FilterType::HighShelf, 12000.0f, 0.0f, 0.707f},
        {false, FilterType::LowPass, 19500.0f, 0.0f, 0.707f}
    }};
};

/**
 * 8-Band Stereo Parametric Equalizer with double-precision RBJ biquads,
 * exact analytical frequency response evaluation, and pre/post FFT spectrum taps.
 */
class ParametricEq {
public:
    static constexpr size_t kNumBands = ParametricEqParams::kNumBands;

    void prepare(double sampleRate) noexcept {
        sampleRate_ = std::max(8000.0, sampleRate);
        outputGainSmoother_.prepare(sampleRate_, 10.0);
        outputGainSmoother_.reset(dbToLinear(params_.outputGainDb));
        preFft_.prepare(sampleRate_);
        postFft_.prepare(sampleRate_);
        for (auto& f : filters_) f.reset();
        updateAllCoefficients();
    }

    void reset() noexcept {
        for (auto& f : filters_) f.reset();
        preFft_.prepare(sampleRate_);
        postFft_.prepare(sampleRate_);
    }

    void setParams(const ParametricEqParams& params) noexcept {
        bool coeffsChanged = false;
        for (size_t i = 0; i < kNumBands; ++i) {
            const auto& a = params_.bands[i];
            const auto& b = params.bands[i];
            if (a.enabled != b.enabled || a.type != b.type ||
                std::abs(a.frequencyHz - b.frequencyHz) > 0.01f ||
                std::abs(a.gainDb - b.gainDb) > 0.005f ||
                std::abs(a.q - b.q) > 0.001f) {
                coeffsChanged = true;
                break;
            }
        }
        params_ = params;
        outputGainSmoother_.setTarget(dbToLinear(params_.outputGainDb));
        if (coeffsChanged) {
            updateAllCoefficients();
        }
    }

    const ParametricEqParams& params() const noexcept { return params_; }

    void process(float* left, float* right, size_t numFrames) noexcept {
        for (size_t i = 0; i < numFrames; ++i) {
            float l = left[i];
            float r = right[i];
            preFft_.pushMonoSample(0.5f * (l + r));

            if (!params_.bypassed) {
                for (size_t b = 0; b < kNumBands; ++b) {
                    if (params_.bands[b].enabled) {
                        filters_[b].processSample(l, r);
                    }
                }
                const float g = outputGainSmoother_.next();
                l *= g;
                r *= g;
            }

            postFft_.pushMonoSample(0.5f * (l + r));
            left[i] = l;
            right[i] = r;
        }
    }

    /**
     * Exact combined magnitude response in dB across all enabled bands at freqHz.
     */
    float combinedMagnitudeDbAt(double freqHz) const noexcept {
        if (params_.bypassed) return 0.0f;
        double totalDb = static_cast<double>(params_.outputGainDb);
        for (size_t b = 0; b < kNumBands; ++b) {
            if (params_.bands[b].enabled) {
                totalDb += filters_[b].coeffs().magnitudeDbAt(freqHz, sampleRate_);
            }
        }
        return static_cast<float>(totalDb);
    }

    void copyPreSpectrum(float* out64) const noexcept { preFft_.copyDisplayBins(out64); }
    void copyPostSpectrum(float* out64) const noexcept { postFft_.copyDisplayBins(out64); }

private:
    void updateAllCoefficients() noexcept {
        for (size_t b = 0; b < kNumBands; ++b) {
            const auto& bp = params_.bands[b];
            filters_[b].setCoeffs(BiquadCoeffs::calculate(
                bp.type,
                sampleRate_,
                static_cast<double>(bp.frequencyHz),
                static_cast<double>(bp.gainDb),
                static_cast<double>(bp.q)
            ));
        }
    }

    double sampleRate_ = 48000.0;
    ParametricEqParams params_{};
    std::array<StereoBiquad, kNumBands> filters_{};
    OnePoleSmoother outputGainSmoother_{};
    SpectrumAnalyzer preFft_{};
    SpectrumAnalyzer postFft_{};
};

} // namespace audiomaster::dsp
