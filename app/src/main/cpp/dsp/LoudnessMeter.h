#pragma once

#include "DspMath.h"
#include "TruePeakLimiter.h"
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <vector>

namespace audiomaster::dsp {

struct LoudnessReadings {
    float momentaryLufs = -70.0f;
    float shortTermLufs = -70.0f;
    float integratedLufs = -70.0f;
    float truePeakDbtp = -96.0f;
    float peakLeftDb = -96.0f;
    float peakRightDb = -96.0f;
    float rmsLeftDb = -96.0f;
    float rmsRightDb = -96.0f;
};

/**
 * ITU-R BS.1770-4 K-Weighted Loudness & 4x True-Peak Meter.
 * Implements:
 * - Stage 1 Pre-Filter (acoustic head high-shelf, +4 dB above ~1.68 kHz)
 * - Stage 2 RLB Weighting (38 Hz high-pass)
 * - 100 ms overlapping block energies for:
 *   - Momentary LUFS (400 ms window = 4 blocks)
 *   - Short-Term LUFS (3000 ms window = 30 blocks)
 *   - Gated Integrated LUFS (-70 LKFS absolute gate + -10 LU relative gate)
 */
class LoudnessMeter {
public:
    void prepare(double sampleRate) noexcept {
        sampleRate_ = std::max(8000.0, sampleRate);
        blockSamples_ = std::max<size_t>(1, static_cast<size_t>(std::llround(sampleRate_ * 0.1))); // 100 ms
        configureKWeighting(sampleRate_);
        reset();
    }

    void reset() noexcept {
        kStage1_.reset();
        kStage2_.reset();
        truePeakDetector_.reset();
        blockEnergySum_ = 0.0;
        blockSampleCount_ = 0;
        ring30_.fill(0.0);
        ringPos_ = 0;
        ringCount_ = 0;
        integratedBlocks_.clear();
        integratedBlocks_.reserve(4096);
        maxTruePeakLin_ = 0.0f;

        momentaryLufs_.store(-70.0f, std::memory_order_relaxed);
        shortTermLufs_.store(-70.0f, std::memory_order_relaxed);
        integratedLufs_.store(-70.0f, std::memory_order_relaxed);
        truePeakDbtp_.store(-96.0f, std::memory_order_relaxed);
        peakLeftDb_.store(-96.0f, std::memory_order_relaxed);
        peakRightDb_.store(-96.0f, std::memory_order_relaxed);
        rmsLeftDb_.store(-96.0f, std::memory_order_relaxed);
        rmsRightDb_.store(-96.0f, std::memory_order_relaxed);
    }

    void process(const float* left, const float* right, size_t numFrames) noexcept {
        if (numFrames == 0) return;

        float blkPeakL = 0.0f;
        float blkPeakR = 0.0f;
        double sumSqL = 0.0;
        double sumSqR = 0.0;
        float blkTruePeak = 0.0f;

        for (size_t i = 0; i < numFrames; ++i) {
            const float l = left[i];
            const float r = right[i];

            blkPeakL = std::max(blkPeakL, std::abs(l));
            blkPeakR = std::max(blkPeakR, std::abs(r));
            sumSqL += static_cast<double>(l) * l;
            sumSqR += static_cast<double>(r) * r;

            const float tp = truePeakDetector_.detectTruePeak(l, r);
            if (tp > blkTruePeak) blkTruePeak = tp;

            // K-weighting cascade
            float kl = l;
            float kr = r;
            kStage1_.processSample(kl, kr);
            kStage2_.processSample(kl, kr);

            // Stereo channels both have G_i = 1.0 in BS.1770-4
            blockEnergySum_ += static_cast<double>(kl) * kl + static_cast<double>(kr) * kr;
            if (++blockSampleCount_ >= blockSamples_) {
                const double meanSquare100ms = blockEnergySum_ / static_cast<double>(blockSampleCount_);
                push100msBlock(meanSquare100ms);
                blockEnergySum_ = 0.0;
                blockSampleCount_ = 0;
            }
        }

        if (blkTruePeak > maxTruePeakLin_) maxTruePeakLin_ = blkTruePeak;
        const float rmsL = static_cast<float>(std::sqrt(sumSqL / static_cast<double>(numFrames)));
        const float rmsR = static_cast<float>(std::sqrt(sumSqR / static_cast<double>(numFrames)));

        peakLeftDb_.store(std::clamp(linearToDb(blkPeakL), -96.0f, 12.0f), std::memory_order_relaxed);
        peakRightDb_.store(std::clamp(linearToDb(blkPeakR), -96.0f, 12.0f), std::memory_order_relaxed);
        rmsLeftDb_.store(std::clamp(linearToDb(rmsL), -96.0f, 12.0f), std::memory_order_relaxed);
        rmsRightDb_.store(std::clamp(linearToDb(rmsR), -96.0f, 12.0f), std::memory_order_relaxed);
        truePeakDbtp_.store(std::clamp(linearToDb(maxTruePeakLin_), -96.0f, 12.0f), std::memory_order_relaxed);
    }

    LoudnessReadings readings() const noexcept {
        return {
            momentaryLufs_.load(std::memory_order_relaxed),
            shortTermLufs_.load(std::memory_order_relaxed),
            integratedLufs_.load(std::memory_order_relaxed),
            truePeakDbtp_.load(std::memory_order_relaxed),
            peakLeftDb_.load(std::memory_order_relaxed),
            peakRightDb_.load(std::memory_order_relaxed),
            rmsLeftDb_.load(std::memory_order_relaxed),
            rmsRightDb_.load(std::memory_order_relaxed)
        };
    }

private:
    static inline double energyToLufs(double z) noexcept {
        if (z <= 1e-12) return -70.0;
        return std::max(-70.0, -0.691 + 10.0 * std::log10(z));
    }

    void push100msBlock(double ms100) noexcept {
        ring30_[ringPos_] = ms100;
        ringPos_ = (ringPos_ + 1) % 30;
        if (ringCount_ < 30) ++ringCount_;

        // Momentary (400 ms = last 4 blocks)
        const size_t mCount = std::min<size_t>(ringCount_, 4);
        double mSum = 0.0;
        for (size_t k = 0; k < mCount; ++k) {
            const size_t idx = (ringPos_ + 30 - 1 - k) % 30;
            mSum += ring30_[idx];
        }
        const double mEnergy = mSum / static_cast<double>(mCount);
        const double mLufs = energyToLufs(mEnergy);
        momentaryLufs_.store(static_cast<float>(mLufs), std::memory_order_relaxed);

        // Short-term (3000 ms = last 30 blocks)
        double sSum = 0.0;
        for (size_t k = 0; k < ringCount_; ++k) sSum += ring30_[k];
        const double sLufs = energyToLufs(sSum / static_cast<double>(ringCount_));
        shortTermLufs_.store(static_cast<float>(sLufs), std::memory_order_relaxed);

        // Integrated gated loudness (only blocks >= -70 LKFS enter gating pool)
        if (mCount == 4 && mLufs > -70.0) {
            if (integratedBlocks_.size() < integratedBlocks_.capacity()) {
                integratedBlocks_.push_back(mEnergy);
            }
            // Absolute gate average -> relative threshold (-10 LU)
            double absSum = 0.0;
            for (double e : integratedBlocks_) absSum += e;
            const double absMean = absSum / static_cast<double>(integratedBlocks_.size());
            const double relThreshLufs = energyToLufs(absMean) - 10.0;
            const double relThreshEnergy = std::pow(10.0, (relThreshLufs + 0.691) * 0.1);

            double gatedSum = 0.0;
            size_t gatedCount = 0;
            for (double e : integratedBlocks_) {
                if (e >= relThreshEnergy) {
                    gatedSum += e;
                    ++gatedCount;
                }
            }
            if (gatedCount > 0) {
                integratedLufs_.store(
                    static_cast<float>(energyToLufs(gatedSum / static_cast<double>(gatedCount))),
                    std::memory_order_relaxed
                );
            }
        }
    }

    void configureKWeighting(double fs) noexcept {
        // Exact ITU-R BS.1770-4 coefficients at 48 kHz; bilinear-scaled for other rates
        if (std::abs(fs - 48000.0) < 1.0) {
            kStage1_.setCoeffs({
                1.53512485958697,
               -2.69169618940638,
                1.19839281085285,
               -1.69065929318241,
                0.73248077421585
            });
            kStage2_.setCoeffs({
                1.0,
               -2.0,
                1.0,
               -1.99004745483398,
                0.99007225036621
            });
        } else {
            // Bilinear transform of ITU-R BS.1770-4 analog prototypes
            const double f0 = 1681.974450955533;
            const double G = 3.999843853973347;
            const double Q = 0.7071752369554196;
            const double K = std::tan(kPi * f0 / fs);
            const double Vh = std::pow(10.0, G / 20.0);
            const double Vb = std::pow(Vh, 0.4996667741545416);
            const double a0 = 1.0 + K / Q + K * K;
            kStage1_.setCoeffs({
                (Vh + Vb * K / Q + K * K) / a0,
                2.0 * (K * K - Vh) / a0,
                (Vh - Vb * K / Q + K * K) / a0,
                2.0 * (K * K - 1.0) / a0,
                (1.0 - K / Q + K * K) / a0
            });

            const double f1 = 38.13547087602444;
            const double Q1 = 0.5003270373238773;
            const double K1 = std::tan(kPi * f1 / fs);
            const double a01 = 1.0 + K1 / Q1 + K1 * K1;
            kStage2_.setCoeffs({
                1.0 / a01,
                -2.0 / a01,
                1.0 / a01,
                2.0 * (K1 * K1 - 1.0) / a01,
                (1.0 - K1 / Q1 + K1 * K1) / a01
            });
        }
    }

    double sampleRate_ = 48000.0;
    size_t blockSamples_ = 4800;
    StereoBiquad kStage1_, kStage2_;
    TruePeakDetector4x truePeakDetector_;

    double blockEnergySum_ = 0.0;
    size_t blockSampleCount_ = 0;
    std::array<double, 30> ring30_{};
    size_t ringPos_ = 0;
    size_t ringCount_ = 0;
    std::vector<double> integratedBlocks_;
    float maxTruePeakLin_ = 0.0f;

    std::atomic<float> momentaryLufs_{-70.0f};
    std::atomic<float> shortTermLufs_{-70.0f};
    std::atomic<float> integratedLufs_{-70.0f};
    std::atomic<float> truePeakDbtp_{-96.0f};
    std::atomic<float> peakLeftDb_{-96.0f};
    std::atomic<float> peakRightDb_{-96.0f};
    std::atomic<float> rmsLeftDb_{-96.0f};
    std::atomic<float> rmsRightDb_{-96.0f};
};

} // namespace audiomaster::dsp
