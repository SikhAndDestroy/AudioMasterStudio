#pragma once

#include "DspMath.h"
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>

namespace audiomaster::dsp {

struct CompressorBandParams {
    bool bypassed = false;
    bool solo = false;
    bool muted = false;
    float thresholdDb = -18.0f;
    float ratio = 3.0f;
    float attackMs = 12.0f;
    float releaseMs = 120.0f;
    float kneeDb = 6.0f;
    float makeupGainDb = 0.0f;
};

struct MultibandCompressorParams {
    static constexpr size_t kNumBands = 4;
    bool bypassed = false;
    bool multibandMode = true; // false = Single-Band full spectrum compressor using band[0]
    std::array<float, 3> crossoverHz = {120.0f, 1200.0f, 6500.0f};
    std::array<CompressorBandParams, kNumBands> bands = {{
        {false, false, false, -18.0f, 3.0f, 20.0f, 160.0f, 6.0f, 0.0f},
        {false, false, false, -18.0f, 2.8f, 12.0f, 130.0f, 6.0f, 0.0f},
        {false, false, false, -16.0f, 2.5f, 8.0f, 100.0f, 5.0f, 0.0f},
        {false, false, false, -15.0f, 2.2f, 5.0f, 80.0f, 4.0f, 0.0f}
    }};
};

/**
 * Linkwitz-Riley 4th-order (24 dB/oct) crossover pair: two cascaded 2nd-order Butterworth
 * LPFs + two cascaded 2nd-order Butterworth HPFs (Q = 0.7071067811865476).
 * At the crossover frequency each side is -6 dB in-phase, so LP + HP sums flat (0 dB).
 */
class LinkwitzRiley4Crossover {
public:
    void prepare(double sampleRate, double cutoffHz) noexcept {
        constexpr double kButterworthQ = 0.70710678118654757;
        const auto lp = BiquadCoeffs::calculate(FilterType::LowPass, sampleRate, cutoffHz, 0.0, kButterworthQ);
        const auto hp = BiquadCoeffs::calculate(FilterType::HighPass, sampleRate, cutoffHz, 0.0, kButterworthQ);
        const auto ap = BiquadCoeffs::calculate(FilterType::AllPass, sampleRate, cutoffHz, 0.0, kButterworthQ);
        lp1_.setCoeffs(lp);
        lp2_.setCoeffs(lp);
        hp1_.setCoeffs(hp);
        hp2_.setCoeffs(hp);
        ap_.setCoeffs(ap);
    }

    void reset() noexcept {
        lp1_.reset();
        lp2_.reset();
        hp1_.reset();
        hp2_.reset();
        ap_.reset();
    }

    inline void split(
        float inL, float inR,
        float& lowL, float& lowR,
        float& highL, float& highR
    ) noexcept {
        lowL = inL;
        lowR = inR;
        lp1_.processSample(lowL, lowR);
        lp2_.processSample(lowL, lowR);

        highL = inL;
        highR = inR;
        hp1_.processSample(highL, highR);
        hp2_.processSample(highL, highR);
    }

    inline void processAllPass(float& l, float& r) noexcept {
        ap_.processSample(l, r);
    }

private:
    StereoBiquad lp1_, lp2_;
    StereoBiquad hp1_, hp2_;
    StereoBiquad ap_;
};

/**
 * Single stereo dynamic range compressor with soft-knee quadratic transfer function,
 * decoupled attack/release envelope detector, and gain reduction metering.
 */
class BandCompressor {
public:
    void prepare(double sampleRate) noexcept {
        sampleRate_ = std::max(8000.0, sampleRate);
        envDb_ = -96.0f;
        currentGrDb_ = 0.0f;
        updateTimeConstants();
    }

    void reset() noexcept {
        envDb_ = -96.0f;
        currentGrDb_ = 0.0f;
    }

    void setParams(const CompressorBandParams& p) noexcept {
        params_ = p;
        updateTimeConstants();
    }

    /**
     * Exact soft-knee static gain reduction calculation (returns <= 0 dB).
     */
    static float computeGainReductionDb(
        float inputDb,
        float thresholdDb,
        float ratio,
        float kneeDb
    ) noexcept {
        const float safeRatio = std::max(1.0f, ratio);
        const float halfKnee = std::max(0.0f, kneeDb) * 0.5f;
        const float overshoot = inputDb - thresholdDb;

        if (halfKnee <= 0.001f) {
            if (overshoot <= 0.0f) return 0.0f;
            return overshoot * (1.0f / safeRatio - 1.0f);
        }

        if (overshoot <= -halfKnee) {
            return 0.0f;
        } else if (overshoot >= halfKnee) {
            return overshoot * (1.0f / safeRatio - 1.0f);
        } else {
            const float x = overshoot + halfKnee;
            return ((1.0f / safeRatio - 1.0f) * x * x) / (4.0f * halfKnee);
        }
    }

    inline void processSample(float& l, float& r) noexcept {
        if (params_.muted) {
            l = 0.0f;
            r = 0.0f;
            currentGrDb_ = 0.0f;
            return;
        }
        if (params_.bypassed) {
            currentGrDb_ = 0.0f;
            return;
        }

        const float detectorLin = std::max(std::abs(l), std::abs(r));
        const float detectorDb = linearToDb(detectorLin);

        // Smooth level envelope in dB domain with separate attack and release ballistics
        const float coeff = (detectorDb > envDb_) ? attackCoeff_ : releaseCoeff_;
        envDb_ = coeff * envDb_ + (1.0f - coeff) * detectorDb;
        if (envDb_ < -96.0f) envDb_ = -96.0f;

        const float grDb = computeGainReductionDb(envDb_, params_.thresholdDb, params_.ratio, params_.kneeDb);
        currentGrDb_ = grDb;

        const float totalGain = dbToLinear(grDb + params_.makeupGainDb);
        l *= totalGain;
        r *= totalGain;
    }

    float currentGainReductionDb() const noexcept { return currentGrDb_; }

private:
    void updateTimeConstants() noexcept {
        const double atkSec = std::clamp(static_cast<double>(params_.attackMs), 0.1, 250.0) * 0.001;
        const double relSec = std::clamp(static_cast<double>(params_.releaseMs), 5.0, 2500.0) * 0.001;
        attackCoeff_ = static_cast<float>(std::exp(-1.0 / (atkSec * sampleRate_)));
        releaseCoeff_ = static_cast<float>(std::exp(-1.0 / (relSec * sampleRate_)));
    }

    double sampleRate_ = 48000.0;
    CompressorBandParams params_{};
    float attackCoeff_ = 0.99f;
    float releaseCoeff_ = 0.999f;
    float envDb_ = -96.0f;
    float currentGrDb_ = 0.0f;
};

/**
 * Single-Band & 4-Band Linkwitz-Riley (LR4) Multiband Dynamic Compressor.
 * Phase-compensated 4-band split guarantees flat magnitude summation (+/- 0.05 dB)
 * when all bands are at unity gain.
 */
class MultibandCompressor {
public:
    static constexpr size_t kNumBands = MultibandCompressorParams::kNumBands;

    void prepare(double sampleRate) noexcept {
        sampleRate_ = std::max(8000.0, sampleRate);
        for (auto& b : compressors_) b.prepare(sampleRate_);
        updateCrossovers();
        for (auto& gr : gainReductionDb_) gr.store(0.0f, std::memory_order_relaxed);
    }

    void reset() noexcept {
        xoverMid_.reset();
        xoverLow_.reset();
        xoverHigh_.reset();
        for (auto& b : compressors_) b.reset();
        for (auto& gr : gainReductionDb_) gr.store(0.0f, std::memory_order_relaxed);
    }

    void setParams(const MultibandCompressorParams& params) noexcept {
        const bool xoverChanged =
            std::abs(params.crossoverHz[0] - params_.crossoverHz[0]) > 0.5f ||
            std::abs(params.crossoverHz[1] - params_.crossoverHz[1]) > 0.5f ||
            std::abs(params.crossoverHz[2] - params_.crossoverHz[2]) > 0.5f;
        params_ = params;
        // Enforce strictly ascending crossover frequencies
        params_.crossoverHz[0] = std::clamp(params_.crossoverHz[0], 40.0f, 600.0f);
        params_.crossoverHz[1] = std::clamp(params_.crossoverHz[1], params_.crossoverHz[0] + 100.0f, 4500.0f);
        params_.crossoverHz[2] = std::clamp(params_.crossoverHz[2], params_.crossoverHz[1] + 400.0f, 14000.0f);

        for (size_t i = 0; i < kNumBands; ++i) {
            compressors_[i].setParams(params_.bands[i]);
        }
        if (xoverChanged) {
            updateCrossovers();
        }
    }

    void process(float* left, float* right, size_t numFrames) noexcept {
        if (params_.bypassed) {
            for (auto& gr : gainReductionDb_) gr.store(0.0f, std::memory_order_relaxed);
            return;
        }

        if (!params_.multibandMode) {
            float minGr = 0.0f;
            for (size_t i = 0; i < numFrames; ++i) {
                compressors_[0].processSample(left[i], right[i]);
                minGr = std::min(minGr, compressors_[0].currentGainReductionDb());
            }
            gainReductionDb_[0].store(minGr, std::memory_order_relaxed);
            gainReductionDb_[1].store(0.0f, std::memory_order_relaxed);
            gainReductionDb_[2].store(0.0f, std::memory_order_relaxed);
            gainReductionDb_[3].store(0.0f, std::memory_order_relaxed);
            return;
        }

        bool anySolo = false;
        for (size_t b = 0; b < kNumBands; ++b) {
            if (params_.bands[b].solo) anySolo = true;
        }

        std::array<float, kNumBands> peakGr = {0.0f, 0.0f, 0.0f, 0.0f};

        for (size_t i = 0; i < numFrames; ++i) {
            const float inL = left[i];
            const float inR = right[i];

            // Symmetric tree split at f1 (mid), then low half at f0 and high half at f2,
            // with allpass phase alignment on opposite branches so LR4 bands sum completely flat!
            float loHalfL, loHalfR, hiHalfL, hiHalfR;
            xoverMid_.split(inL, inR, loHalfL, loHalfR, hiHalfL, hiHalfR);

            // Phase-align low half with f2 allpass, high half with f0 allpass
            xoverHigh_.processAllPass(loHalfL, loHalfR);
            xoverLow_.processAllPass(hiHalfL, hiHalfR);

            float b0L, b0R, b1L, b1R, b2L, b2R, b3L, b3R;
            xoverLow_.split(loHalfL, loHalfR, b0L, b0R, b1L, b1R);
            xoverHigh_.split(hiHalfL, hiHalfR, b2L, b2R, b3L, b3R);

            compressors_[0].processSample(b0L, b0R);
            compressors_[1].processSample(b1L, b1R);
            compressors_[2].processSample(b2L, b2R);
            compressors_[3].processSample(b3L, b3R);

            for (size_t b = 0; b < kNumBands; ++b) {
                peakGr[b] = std::min(peakGr[b], compressors_[b].currentGainReductionDb());
            }

            float sumL = 0.0f, sumR = 0.0f;
            if (!anySolo || params_.bands[0].solo) { sumL += b0L; sumR += b0R; }
            if (!anySolo || params_.bands[1].solo) { sumL += b1L; sumR += b1R; }
            if (!anySolo || params_.bands[2].solo) { sumL += b2L; sumR += b2R; }
            if (!anySolo || params_.bands[3].solo) { sumL += b3L; sumR += b3R; }

            left[i] = sumL;
            right[i] = sumR;
        }

        for (size_t b = 0; b < kNumBands; ++b) {
            gainReductionDb_[b].store(peakGr[b], std::memory_order_relaxed);
        }
    }

    std::array<float, kNumBands> getGainReductionDb() const noexcept {
        return {
            gainReductionDb_[0].load(std::memory_order_relaxed),
            gainReductionDb_[1].load(std::memory_order_relaxed),
            gainReductionDb_[2].load(std::memory_order_relaxed),
            gainReductionDb_[3].load(std::memory_order_relaxed)
        };
    }

private:
    void updateCrossovers() noexcept {
        xoverLow_.prepare(sampleRate_, params_.crossoverHz[0]);
        xoverMid_.prepare(sampleRate_, params_.crossoverHz[1]);
        xoverHigh_.prepare(sampleRate_, params_.crossoverHz[2]);
    }

    double sampleRate_ = 48000.0;
    MultibandCompressorParams params_{};
    LinkwitzRiley4Crossover xoverLow_, xoverMid_, xoverHigh_;
    std::array<BandCompressor, kNumBands> compressors_{};
    std::array<std::atomic<float>, kNumBands> gainReductionDb_{};
};

} // namespace audiomaster::dsp
