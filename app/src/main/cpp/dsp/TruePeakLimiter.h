#pragma once

#include "DspMath.h"
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <vector>

namespace audiomaster::dsp {

struct TruePeakLimiterParams {
    bool bypassed = false;
    float inputGainDb = 0.0f;   // 0 .. +18 dB push into limiter
    float ceilingDb = -1.0f;    // -6.0 .. -0.1 dBTP
    float releaseMs = 60.0f;    // 10 .. 500 ms
};

/**
 * 4x Oversampled ITU-R BS.1770-4 Polyphase FIR True-Peak Detector.
 * Detects inter-sample peaks between discrete digital PCM samples.
 */
class TruePeakDetector4x {
public:
    static constexpr size_t kTapsPerPhase = 12;

    TruePeakDetector4x() {
        // Compute exact Kaiser/Blackman-windowed 4x sinc interpolation polyphase bank
        // normalized to exact unity DC gain per phase (0.00, 0.25, 0.50, 0.75 sample shifts)
        constexpr int kHalf = static_cast<int>(kTapsPerPhase) / 2;
        for (size_t p = 0; p < 4; ++p) {
            const double frac = static_cast<double>(p) * 0.25;
            double sum = 0.0;
            for (size_t t = 0; t < kTapsPerPhase; ++t) {
                const double n = static_cast<double>(static_cast<int>(t) - (kHalf - 1)) - frac;
                const double sinc = (std::abs(n) < 1e-9) ? 1.0 : (std::sin(kPi * n) / (kPi * n));
                // Blackman window over 12 taps
                const double wPos = (static_cast<double>(t) + (1.0 - frac)) / static_cast<double>(kTapsPerPhase);
                const double win = 0.42 - 0.5 * std::cos(kTwoPi * wPos) + 0.08 * std::cos(2.0 * kTwoPi * wPos);
                coeffs_[p][t] = static_cast<float>(sinc * win);
                sum += sinc * win;
            }
            if (std::abs(sum) > 1e-9) {
                for (size_t t = 0; t < kTapsPerPhase; ++t) {
                    coeffs_[p][t] = static_cast<float>(coeffs_[p][t] / sum);
                }
            }
        }
    }

    void reset() noexcept {
        histL_.fill(0.0f);
        histR_.fill(0.0f);
        writeIdx_ = 0;
    }

    inline float detectTruePeak(float l, float r) noexcept {
        histL_[writeIdx_] = l;
        histR_[writeIdx_] = r;

        float maxPeak = std::max(std::abs(l), std::abs(r));

        // Evaluate 4 polyphase sub-sample interpolation phases
        for (size_t p = 0; p < 4; ++p) {
            float accL = 0.0f;
            float accR = 0.0f;
            size_t idx = writeIdx_;
            for (size_t t = 0; t < kTapsPerPhase; ++t) {
                const float c = coeffs_[p][t];
                accL += histL_[idx] * c;
                accR += histR_[idx] * c;
                idx = (idx == 0) ? (kTapsPerPhase - 1) : (idx - 1);
            }
            maxPeak = std::max(maxPeak, std::max(std::abs(accL), std::abs(accR)));
        }

        writeIdx_ = (writeIdx_ + 1) % kTapsPerPhase;
        return maxPeak;
    }

private:
    std::array<std::array<float, kTapsPerPhase>, 4> coeffs_{};
    std::array<float, kTapsPerPhase> histL_{}, histR_{};
    size_t writeIdx_ = 0;
};

/**
 * Mastering Look-Ahead True-Peak Limiter:
 * - 5 ms look-ahead delay line so gain reduction ramps smoothly BEFORE transient hits
 * - 4x oversampled True-Peak detection preventing inter-sample clipping
 * - Smooth attack / adaptive release envelope + strict brickwall ceiling enforcement
 */
class TruePeakLimiter {
public:
    void prepare(double sampleRate) noexcept {
        sampleRate_ = std::max(8000.0, sampleRate);
        lookAheadSamples_ = std::clamp(static_cast<size_t>(sampleRate_ * 0.005), size_t(16), size_t(512));
        delayL_.assign(lookAheadSamples_, 0.0f);
        delayR_.assign(lookAheadSamples_, 0.0f);
        peakWindow_.assign(lookAheadSamples_, 0.0f);

        inputGainSmoother_.prepare(sampleRate_, 10.0);
        inputGainSmoother_.reset(dbToLinear(params_.inputGainDb));
        ceilingLin_ = dbToLinear(params_.ceilingDb);
        updateBallistics();
        reset();
    }

    void reset() noexcept {
        std::fill(delayL_.begin(), delayL_.end(), 0.0f);
        std::fill(delayR_.begin(), delayR_.end(), 0.0f);
        std::fill(peakWindow_.begin(), peakWindow_.end(), 0.0f);
        delayPos_ = 0;
        smoothedGain_ = 1.0f;
        detector_.reset();
        gainReductionDb_.store(0.0f, std::memory_order_relaxed);
    }

    void setParams(const TruePeakLimiterParams& p) noexcept {
        params_ = p;
        params_.inputGainDb = std::clamp(params_.inputGainDb, -6.0f, 24.0f);
        params_.ceilingDb = std::clamp(params_.ceilingDb, -6.0f, -0.1f);
        params_.releaseMs = std::clamp(params_.releaseMs, 10.0f, 500.0f);
        inputGainSmoother_.setTarget(dbToLinear(params_.inputGainDb));
        ceilingLin_ = dbToLinear(params_.ceilingDb);
        updateBallistics();
    }

    void process(float* left, float* right, size_t numFrames) noexcept {
        if (params_.bypassed) {
            gainReductionDb_.store(0.0f, std::memory_order_relaxed);
            return;
        }

        float minGain = 1.0f;

        for (size_t i = 0; i < numFrames; ++i) {
            const float drive = inputGainSmoother_.next();
            const float inL = left[i] * drive;
            const float inR = right[i] * drive;

            // Detect 4x true peak of incoming look-ahead sample
            const float tp = detector_.detectTruePeak(inL, inR);

            // Retrieve delayed audio and store incoming sample
            const float delayedL = delayL_[delayPos_];
            const float delayedR = delayR_[delayPos_];
            delayL_[delayPos_] = inL;
            delayR_[delayPos_] = inR;
            peakWindow_[delayPos_] = tp;
            delayPos_ = (delayPos_ + 1) % lookAheadSamples_;

            // Maximum true peak across the entire look-ahead horizon
            float maxHorizonPeak = 0.0f;
            for (size_t k = 0; k < lookAheadSamples_; ++k) {
                if (peakWindow_[k] > maxHorizonPeak) maxHorizonPeak = peakWindow_[k];
            }

            // Include small 0.05 dB safety margin for FIR overshoot immunity
            const float safeCeiling = ceilingLin_ * 0.994f;
            const float targetGain = (maxHorizonPeak > safeCeiling)
                ? (safeCeiling / maxHorizonPeak)
                : 1.0f;

            // Fast look-ahead attack so gain arrives strictly <= targetGain before peak exits delay line
            if (targetGain < smoothedGain_) {
                smoothedGain_ = attackCoeff_ * smoothedGain_ + (1.0f - attackCoeff_) * targetGain;
            } else {
                smoothedGain_ = releaseCoeff_ * smoothedGain_ + (1.0f - releaseCoeff_) * targetGain;
            }

            // Guarantee strict ceiling safety on exiting delayed sample as well
            float appliedGain = smoothedGain_;
            if (maxHorizonPeak > safeCeiling && appliedGain > targetGain * 1.002f) {
                appliedGain = targetGain;
            }
            const float delayedMax = std::max(std::abs(delayedL), std::abs(delayedR));
            if (delayedMax * appliedGain > ceilingLin_) {
                appliedGain = ceilingLin_ / delayedMax;
                smoothedGain_ = std::min(smoothedGain_, appliedGain);
            }

            if (appliedGain < minGain) minGain = appliedGain;

            left[i] = std::clamp(delayedL * appliedGain, -ceilingLin_, ceilingLin_);
            right[i] = std::clamp(delayedR * appliedGain, -ceilingLin_, ceilingLin_);
        }

        gainReductionDb_.store(linearToDb(minGain), std::memory_order_relaxed);
    }

    float gainReductionDb() const noexcept {
        return gainReductionDb_.load(std::memory_order_relaxed);
    }

    size_t latencySamples() const noexcept { return lookAheadSamples_; }

private:
    void updateBallistics() noexcept {
        // Attack reaches >99% within look-ahead window
        const double atkSec = std::max(0.0005, (static_cast<double>(lookAheadSamples_) / sampleRate_) * 0.22);
        const double relSec = static_cast<double>(params_.releaseMs) * 0.001;
        attackCoeff_ = static_cast<float>(std::exp(-1.0 / (atkSec * sampleRate_)));
        releaseCoeff_ = static_cast<float>(std::exp(-1.0 / (relSec * sampleRate_)));
    }

    double sampleRate_ = 48000.0;
    size_t lookAheadSamples_ = 240;
    TruePeakLimiterParams params_{};
    OnePoleSmoother inputGainSmoother_{};
    float ceilingLin_ = 0.89125f;
    float attackCoeff_ = 0.9f;
    float releaseCoeff_ = 0.9995f;
    float smoothedGain_ = 1.0f;

    std::vector<float> delayL_, delayR_, peakWindow_;
    size_t delayPos_ = 0;
    TruePeakDetector4x detector_{};
    std::atomic<float> gainReductionDb_{0.0f};
};

} // namespace audiomaster::dsp
