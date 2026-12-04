#pragma once

#include "DspMath.h"
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>

namespace audiomaster::dsp {

enum class SaturationMode : int32_t {
    AnalogTape = 0,
    VacuumTube = 1
};

struct HarmonicSaturatorParams {
    bool bypassed = false;
    SaturationMode mode = SaturationMode::AnalogTape;
    float driveDb = 3.0f;       // 0 .. 24 dB
    float warmth = 0.35f;       // 0 .. 1 (analog low-mid warmth & harmonic bias)
    float exciterAmount = 0.2f; // 0 .. 1 (high-frequency harmonic exciter blend)
    float exciterFreqHz = 4500.0f;
    float mix = 1.0f;           // 0 .. 1 dry/wet
    float outputTrimDb = 0.0f;
};

/**
 * 2x Oversampled Half-Band FIR Stereo Upsampler/Downsampler + Analog Tape/Tube
 * Harmonic Saturator and High-Frequency Harmonic Exciter.
 */
class HarmonicSaturator {
public:
    void prepare(double sampleRate) noexcept {
        sampleRate_ = std::max(8000.0, sampleRate);
        driveSmoother_.prepare(sampleRate_, 12.0);
        mixSmoother_.prepare(sampleRate_, 12.0);
        exciterSmoother_.prepare(sampleRate_, 12.0);
        outputSmoother_.prepare(sampleRate_, 12.0);

        driveSmoother_.reset(dbToLinear(params_.driveDb));
        mixSmoother_.reset(params_.mix);
        exciterSmoother_.reset(params_.exciterAmount);
        outputSmoother_.reset(dbToLinear(params_.outputTrimDb));

        reset();
        updateFilters();
    }

    void reset() noexcept {
        upStateL_.fill(0.0f);
        upStateR_.fill(0.0f);
        downStateL_.fill(0.0f);
        downStateR_.fill(0.0f);
        warmthShelf_.reset();
        exciterHpf_.reset();
        dcBlocker_.reset();
    }

    void setParams(const HarmonicSaturatorParams& p) noexcept {
        const bool filterChanged =
            std::abs(p.warmth - params_.warmth) > 0.005f ||
            std::abs(p.exciterFreqHz - params_.exciterFreqHz) > 5.0f;
        params_ = p;
        driveSmoother_.setTarget(dbToLinear(std::clamp(params_.driveDb, 0.0f, 24.0f)));
        mixSmoother_.setTarget(std::clamp(params_.mix, 0.0f, 1.0f));
        exciterSmoother_.setTarget(std::clamp(params_.exciterAmount, 0.0f, 1.0f));
        outputSmoother_.setTarget(dbToLinear(std::clamp(params_.outputTrimDb, -18.0f, 12.0f)));
        if (filterChanged) updateFilters();
    }

    void process(float* left, float* right, size_t numFrames) noexcept {
        if (params_.bypassed) return;

        for (size_t i = 0; i < numFrames; ++i) {
            const float dryL = left[i];
            const float dryR = right[i];
            const float drive = driveSmoother_.next();
            const float mix = mixSmoother_.next();
            const float exciterAmt = exciterSmoother_.next();
            const float outTrim = outputSmoother_.next();

            // Pre-emphasis analog warmth shelf before saturation
            float satInL = dryL;
            float satInR = dryR;
            warmthShelf_.processSample(satInL, satInR);

            // 2x oversampled nonlinear waveshaping to suppress harmonic aliasing
            float upL0, upL1, upR0, upR1;
            upsample2x(satInL, upStateL_, upL0, upL1);
            upsample2x(satInR, upStateR_, upR0, upR1);

            upL0 = shapeSample(upL0, drive, params_.warmth, params_.mode);
            upL1 = shapeSample(upL1, drive, params_.warmth, params_.mode);
            upR0 = shapeSample(upR0, drive, params_.warmth, params_.mode);
            upR1 = shapeSample(upR1, drive, params_.warmth, params_.mode);

            float wetL = downsample2x(upL0, upL1, downStateL_);
            float wetR = downsample2x(upR0, upR1, downStateR_);

            // Remove DC offset introduced by asymmetric tube/tape waveshaping
            dcBlocker_.processSample(wetL, wetR);

            // Parallel High-Frequency Harmonic Exciter (band-isolated gentle saturation)
            if (exciterAmt > 0.001f) {
                float hiL = dryL;
                float hiR = dryR;
                exciterHpf_.processSample(hiL, hiR);
                const float exL = std::tanh(hiL * 2.8f) - hiL * 0.45f;
                const float exR = std::tanh(hiR * 2.8f) - hiR * 0.45f;
                wetL += exL * exciterAmt * 0.55f;
                wetR += exR * exciterAmt * 0.55f;
            }

            left[i] = (dryL * (1.0f - mix) + wetL * mix) * outTrim;
            right[i] = (dryR * (1.0f - mix) + wetR * mix) * outTrim;
        }
    }

private:
    static constexpr size_t kFirLen = 15;
    // Symmetric 15-tap Kaiser-windowed half-band low-pass FIR kernel (sum = 1.0)
    static constexpr std::array<float, kFirLen> kHalfBand = {
        -0.0064f, 0.0f, 0.0258f, 0.0f, -0.0752f, 0.0f, 0.3058f,
         0.5000f,
         0.3058f, 0.0f, -0.0752f, 0.0f, 0.0258f, 0.0f, -0.0064f
    };

    static inline void upsample2x(
        float x,
        std::array<float, kFirLen>& state,
        float& out0,
        float& out1
    ) noexcept {
        // Insert x followed by 0 and filter with 2x gain
        for (size_t k = kFirLen - 1; k >= 2; --k) state[k] = state[k - 2];
        state[1] = x;
        state[0] = 0.0f;

        float acc0 = 0.0f;
        float acc1 = 0.0f;
        // Phase 0 (odd taps shifted) and Phase 1 (even taps)
        for (size_t k = 0; k < kFirLen; ++k) {
            acc0 += state[k] * kHalfBand[k];
        }
        // Shift by 1 zero sample for second sub-sample
        float s0 = 0.0f;
        acc1 = s0 * kHalfBand[0];
        for (size_t k = 1; k < kFirLen; ++k) {
            acc1 += state[k - 1] * kHalfBand[k];
        }
        out0 = acc0 * 2.0f;
        out1 = acc1 * 2.0f;
    }

    static inline float downsample2x(
        float x0,
        float x1,
        std::array<float, kFirLen>& state
    ) noexcept {
        for (size_t k = kFirLen - 1; k >= 2; --k) state[k] = state[k - 2];
        state[1] = x0;
        state[0] = x1;

        float acc = 0.0f;
        for (size_t k = 0; k < kFirLen; ++k) {
            acc += state[k] * kHalfBand[k];
        }
        return acc;
    }

    static inline float shapeSample(
        float x,
        float drive,
        float warmth,
        SaturationMode mode
    ) noexcept {
        const float driven = x * drive;
        const float norm = 1.0f / std::max(1.0f, std::tanh(drive));
        if (mode == SaturationMode::AnalogTape) {
            // Subtle magnetic tape hysteresis asymmetry + smooth tanh saturation
            const float bias = 0.08f * warmth;
            const float y = std::tanh(driven + bias) - std::tanh(bias);
            return y * norm;
        } else {
            // Vacuum tube triode curve: richer 2nd harmonic even-order asymmetry
            const float bias = 0.22f * warmth;
            const float pos = driven + bias;
            const float y = (pos >= 0.0f)
                ? std::tanh(pos * 1.15f)
                : (pos / (1.0f + std::abs(pos) * 0.85f));
            const float dcZero = std::tanh(bias * 1.15f);
            return (y - dcZero) * norm;
        }
    }

    void updateFilters() noexcept {
        // Gentle analog warmth low-shelf (+0 to +2.5 dB around 110 Hz)
        warmthShelf_.setCoeffs(BiquadCoeffs::calculate(
            FilterType::LowShelf, sampleRate_, 110.0, static_cast<double>(params_.warmth) * 2.5, 0.707
        ));
        exciterHpf_.setCoeffs(BiquadCoeffs::calculate(
            FilterType::HighPass, sampleRate_, std::clamp(static_cast<double>(params_.exciterFreqHz), 1500.0, 12000.0), 0.0, 0.707
        ));
        // 15 Hz DC-blocking high-pass filter
        dcBlocker_.setCoeffs(BiquadCoeffs::calculate(
            FilterType::HighPass, sampleRate_, 15.0, 0.0, 0.707
        ));
    }

    double sampleRate_ = 48000.0;
    HarmonicSaturatorParams params_{};
    OnePoleSmoother driveSmoother_, mixSmoother_, exciterSmoother_, outputSmoother_;
    std::array<float, kFirLen> upStateL_{}, upStateR_{};
    std::array<float, kFirLen> downStateL_{}, downStateR_{};
    StereoBiquad warmthShelf_, exciterHpf_, dcBlocker_;
};

} // namespace audiomaster::dsp
