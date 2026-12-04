#pragma once

#include "DspMath.h"
#include "MultibandCompressor.h"
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>

namespace audiomaster::dsp {

struct StereoImagerParams {
    bool bypassed = false;
    float width = 1.0f;           // 0.0 = Mono, 1.0 = Unity, 2.0 = Extra Wide
    float balance = 0.0f;         // -1.0 (Left) .. +1.0 (Right)
    bool bassMonoEnabled = true;
    float bassMonoFreqHz = 120.0f; // Collapse sub-bass below this frequency to pure mono
};

/**
 * Mid/Side Stereo Imager with LR4 Bass Mono-Maker, real-time Pearson Phase
 * Correlation meter [-1, +1], and decimated stereo vectorscope (goniometer) buffer.
 */
class StereoImager {
public:
    static constexpr size_t kVectorscopePoints = 128;

    void prepare(double sampleRate) noexcept {
        sampleRate_ = std::max(8000.0, sampleRate);
        widthSmoother_.prepare(sampleRate_, 15.0);
        balanceSmoother_.prepare(sampleRate_, 15.0);
        widthSmoother_.reset(params_.width);
        balanceSmoother_.reset(params_.balance);
        bassCrossover_.prepare(sampleRate_, params_.bassMonoFreqHz);
        // ~150 ms correlation integration time constant
        corrAlpha_ = static_cast<float>(1.0 - std::exp(-1.0 / (0.15 * sampleRate_)));
        reset();
    }

    void reset() noexcept {
        bassCrossover_.reset();
        widthSmoother_.reset(params_.width);
        balanceSmoother_.reset(params_.balance);
        covLR_ = 0.0f;
        varL_ = 0.0f;
        varR_ = 0.0f;
        phaseCorrelation_.store(1.0f, std::memory_order_relaxed);
        vecWritePos_ = 0;
        vecDecimCounter_ = 0;
        for (auto& b : vectorscopeBuf_) b.fill(0.0f);
    }

    void setParams(const StereoImagerParams& p) noexcept {
        const bool freqChanged = std::abs(p.bassMonoFreqHz - params_.bassMonoFreqHz) > 0.5f;
        params_ = p;
        params_.width = std::clamp(params_.width, 0.0f, 2.0f);
        params_.balance = std::clamp(params_.balance, -1.0f, 1.0f);
        params_.bassMonoFreqHz = std::clamp(params_.bassMonoFreqHz, 40.0f, 400.0f);
        widthSmoother_.setTarget(params_.width);
        balanceSmoother_.setTarget(params_.balance);
        if (freqChanged) {
            bassCrossover_.prepare(sampleRate_, params_.bassMonoFreqHz);
        }
    }

    void process(float* left, float* right, size_t numFrames) noexcept {
        constexpr float kInvSqrt2 = 0.7071067811865475244f;

        for (size_t i = 0; i < numFrames; ++i) {
            float l = left[i];
            float r = right[i];

            if (!params_.bypassed) {
                const float width = widthSmoother_.next();
                const float bal = balanceSmoother_.next();

                if (params_.bassMonoEnabled) {
                    float loL, loR, hiL, hiR;
                    bassCrossover_.split(l, r, loL, loR, hiL, hiR);

                    // Low band forced to mono (Mid only)
                    const float loMono = 0.5f * (loL + loR);

                    // High band processed with Mid/Side width matrix
                    const float mid = (hiL + hiR) * kInvSqrt2;
                    const float side = (hiL - hiR) * kInvSqrt2 * width;
                    const float outHiL = (mid + side) * kInvSqrt2;
                    const float outHiR = (mid - side) * kInvSqrt2;

                    l = loMono + outHiL;
                    r = loMono + outHiR;
                } else {
                    const float mid = (l + r) * kInvSqrt2;
                    const float side = (l - r) * kInvSqrt2 * width;
                    l = (mid + side) * kInvSqrt2;
                    r = (mid - side) * kInvSqrt2;
                }

                // Stereo balance pan law
                if (bal < 0.0f) {
                    r *= (1.0f + bal);
                } else if (bal > 0.0f) {
                    l *= (1.0f - bal);
                }

                left[i] = l;
                right[i] = r;
            }

            // Update Pearson Phase Correlation: rho = E[L*R] / sqrt(E[L^2] * E[R^2])
            covLR_ += corrAlpha_ * (l * r - covLR_);
            varL_ += corrAlpha_ * (l * l - varL_);
            varR_ += corrAlpha_ * (r * r - varR_);

            // Capture decimated goniometer/vectorscope coordinates (every 8th sample)
            if (++vecDecimCounter_ >= 8) {
                vecDecimCounter_ = 0;
                const uint32_t writeBuf = 1u - activeVecBuf_.load(std::memory_order_relaxed);
                vectorscopeBuf_[writeBuf][vecWritePos_ * 2] = l;
                vectorscopeBuf_[writeBuf][vecWritePos_ * 2 + 1] = r;
                if (++vecWritePos_ >= kVectorscopePoints) {
                    vecWritePos_ = 0;
                    activeVecBuf_.store(writeBuf, std::memory_order_release);
                }
            }
        }

        const float denom = std::sqrt(std::max(1e-12f, varL_ * varR_));
        const float corr = (varL_ + varR_ < 1e-10f)
            ? 1.0f
            : std::clamp(covLR_ / denom, -1.0f, 1.0f);
        phaseCorrelation_.store(corr, std::memory_order_relaxed);
    }

    float phaseCorrelation() const noexcept {
        return phaseCorrelation_.load(std::memory_order_relaxed);
    }

    void copyVectorscope(float* outInterleaved256) const noexcept {
        const uint32_t idx = activeVecBuf_.load(std::memory_order_acquire);
        const auto& src = vectorscopeBuf_[idx];
        for (size_t i = 0; i < kVectorscopePoints * 2; ++i) {
            outInterleaved256[i] = src[i];
        }
    }

private:
    double sampleRate_ = 48000.0;
    StereoImagerParams params_{};
    OnePoleSmoother widthSmoother_, balanceSmoother_;
    LinkwitzRiley4Crossover bassCrossover_;

    float corrAlpha_ = 0.001f;
    float covLR_ = 0.0f;
    float varL_ = 0.0f;
    float varR_ = 0.0f;
    std::atomic<float> phaseCorrelation_{1.0f};

    std::array<std::array<float, kVectorscopePoints * 2>, 2> vectorscopeBuf_{};
    std::atomic<uint32_t> activeVecBuf_{0};
    size_t vecWritePos_ = 0;
    size_t vecDecimCounter_ = 0;
};

} // namespace audiomaster::dsp
