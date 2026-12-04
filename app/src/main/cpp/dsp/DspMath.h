#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <numbers>

namespace audiomaster::dsp {

constexpr double kPi = 3.14159265358979323846;
constexpr double kTwoPi = 2.0 * kPi;
constexpr float kMinGainLinear = 1e-6f; // -120 dB
constexpr float kMinDb = -120.0f;

inline float dbToLinear(float db) noexcept {
    if (db <= kMinDb) return 0.0f;
    return std::pow(10.0f, db * 0.05f);
}

inline double dbToLinearDouble(double db) noexcept {
    if (db <= -120.0) return 0.0;
    return std::pow(10.0, db * 0.05);
}

inline float linearToDb(float lin) noexcept {
    const float mag = std::abs(lin);
    if (mag <= kMinGainLinear) return kMinDb;
    return 20.0f * std::log10(mag);
}

inline float flushDenormal(float x) noexcept {
    return (std::abs(x) < 1e-24f) ? 0.0f : x;
}

inline double flushDenormal(double x) noexcept {
    return (std::abs(x) < 1e-30) ? 0.0 : x;
}

inline float sanitizeSample(float x) noexcept {
    if (!std::isfinite(x)) return 0.0f;
    return std::clamp(x, -16.0f, 16.0f);
}

/**
 * Exponential one-pole parameter smoother to eliminate zipper noise on audio thread.
 */
class OnePoleSmoother {
public:
    void prepare(double sampleRate, double timeMs) noexcept {
        const double tau = std::max(0.0001, timeMs * 0.001);
        alpha_ = static_cast<float>(1.0 - std::exp(-1.0 / (tau * std::max(1.0, sampleRate))));
    }

    void reset(float value) noexcept {
        current_ = value;
        target_ = value;
    }

    void setTarget(float target) noexcept { target_ = target; }

    float next() noexcept {
        current_ += alpha_ * (target_ - current_);
        current_ = flushDenormal(current_);
        return current_;
    }

    float current() const noexcept { return current_; }
    float target() const noexcept { return target_; }

private:
    float current_ = 0.0f;
    float target_ = 0.0f;
    float alpha_ = 0.01f;
};

enum class FilterType : int32_t {
    Bell = 0,
    LowShelf = 1,
    HighShelf = 2,
    HighPass = 3,
    LowPass = 4,
    Notch = 5,
    AllPass = 6
};

struct BiquadCoeffs {
    double b0 = 1.0;
    double b1 = 0.0;
    double b2 = 0.0;
    double a1 = 0.0;
    double a2 = 0.0;

    static BiquadCoeffs identity() noexcept { return {}; }

    /**
     * Exact Robert Bristow-Johnson Audio EQ Cookbook biquad coefficient calculation.
     */
    static BiquadCoeffs calculate(
        FilterType type,
        double sampleRate,
        double freqHz,
        double gainDb,
        double q
    ) noexcept {
        const double sr = std::max(8000.0, sampleRate);
        const double fc = std::clamp(freqHz, 10.0, sr * 0.485);
        const double safeQ = std::clamp(q, 0.1, 24.0);
        const double w0 = kTwoPi * fc / sr;
        const double cosW0 = std::cos(w0);
        const double sinW0 = std::sin(w0);
        const double alpha = sinW0 / (2.0 * safeQ);
        const double A = std::pow(10.0, gainDb / 40.0);

        double b0 = 1.0, b1 = 0.0, b2 = 0.0;
        double a0 = 1.0, a1 = 0.0, a2 = 0.0;

        switch (type) {
            case FilterType::Bell: {
                b0 = 1.0 + alpha * A;
                b1 = -2.0 * cosW0;
                b2 = 1.0 - alpha * A;
                a0 = 1.0 + alpha / A;
                a1 = -2.0 * cosW0;
                a2 = 1.0 - alpha / A;
                break;
            }
            case FilterType::LowShelf: {
                const double sqrtA = std::sqrt(A);
                const double twoSqrtAAlpha = 2.0 * sqrtA * alpha;
                b0 = A * ((A + 1.0) - (A - 1.0) * cosW0 + twoSqrtAAlpha);
                b1 = 2.0 * A * ((A - 1.0) - (A + 1.0) * cosW0);
                b2 = A * ((A + 1.0) - (A - 1.0) * cosW0 - twoSqrtAAlpha);
                a0 = (A + 1.0) + (A - 1.0) * cosW0 + twoSqrtAAlpha;
                a1 = -2.0 * ((A - 1.0) + (A + 1.0) * cosW0);
                a2 = (A + 1.0) + (A - 1.0) * cosW0 - twoSqrtAAlpha;
                break;
            }
            case FilterType::HighShelf: {
                const double sqrtA = std::sqrt(A);
                const double twoSqrtAAlpha = 2.0 * sqrtA * alpha;
                b0 = A * ((A + 1.0) + (A - 1.0) * cosW0 + twoSqrtAAlpha);
                b1 = -2.0 * A * ((A - 1.0) + (A + 1.0) * cosW0);
                b2 = A * ((A + 1.0) + (A - 1.0) * cosW0 - twoSqrtAAlpha);
                a0 = (A + 1.0) - (A - 1.0) * cosW0 + twoSqrtAAlpha;
                a1 = 2.0 * ((A - 1.0) - (A + 1.0) * cosW0);
                a2 = (A + 1.0) - (A - 1.0) * cosW0 - twoSqrtAAlpha;
                break;
            }
            case FilterType::HighPass: {
                b0 = (1.0 + cosW0) * 0.5;
                b1 = -(1.0 + cosW0);
                b2 = (1.0 + cosW0) * 0.5;
                a0 = 1.0 + alpha;
                a1 = -2.0 * cosW0;
                a2 = 1.0 - alpha;
                break;
            }
            case FilterType::LowPass: {
                b0 = (1.0 - cosW0) * 0.5;
                b1 = 1.0 - cosW0;
                b2 = (1.0 - cosW0) * 0.5;
                a0 = 1.0 + alpha;
                a1 = -2.0 * cosW0;
                a2 = 1.0 - alpha;
                break;
            }
            case FilterType::Notch: {
                b0 = 1.0;
                b1 = -2.0 * cosW0;
                b2 = 1.0;
                a0 = 1.0 + alpha;
                a1 = -2.0 * cosW0;
                a2 = 1.0 - alpha;
                break;
            }
            case FilterType::AllPass: {
                b0 = 1.0 - alpha;
                b1 = -2.0 * cosW0;
                b2 = 1.0 + alpha;
                a0 = 1.0 + alpha;
                a1 = -2.0 * cosW0;
                a2 = 1.0 - alpha;
                break;
            }
        }

        const double invA0 = 1.0 / a0;
        return BiquadCoeffs{
            b0 * invA0,
            b1 * invA0,
            b2 * invA0,
            a1 * invA0,
            a2 * invA0
        };
    }

    /**
     * Exact analytical magnitude response in dB at frequency fHz.
     */
    double magnitudeDbAt(double fHz, double sampleRate) const noexcept {
        const double w = kTwoPi * fHz / std::max(8000.0, sampleRate);
        const double cosW = std::cos(w);
        const double cos2W = std::cos(2.0 * w);
        const double sinW = std::sin(w);
        const double sin2W = std::sin(2.0 * w);

        const double numRe = b0 + b1 * cosW + b2 * cos2W;
        const double numIm = -(b1 * sinW + b2 * sin2W);
        const double denRe = 1.0 + a1 * cosW + a2 * cos2W;
        const double denIm = -(a1 * sinW + a2 * sin2W);

        const double numMagSq = numRe * numRe + numIm * numIm;
        const double denMagSq = std::max(1e-20, denRe * denRe + denIm * denIm);
        return 10.0 * std::log10(std::max(1e-20, numMagSq / denMagSq));
    }
};

/**
 * Direct Form II Transposed double-precision stereo biquad filter.
 */
class StereoBiquad {
public:
    void setCoeffs(const BiquadCoeffs& c) noexcept { coeffs_ = c; }
    const BiquadCoeffs& coeffs() const noexcept { return coeffs_; }

    void reset() noexcept {
        z1L_ = z2L_ = 0.0;
        z1R_ = z2R_ = 0.0;
    }

    inline void processSample(float& left, float& right) noexcept {
        const double xL = static_cast<double>(left);
        const double yL = coeffs_.b0 * xL + z1L_;
        z1L_ = flushDenormal(coeffs_.b1 * xL - coeffs_.a1 * yL + z2L_);
        z2L_ = flushDenormal(coeffs_.b2 * xL - coeffs_.a2 * yL);
        left = static_cast<float>(yL);

        const double xR = static_cast<double>(right);
        const double yR = coeffs_.b0 * xR + z1R_;
        z1R_ = flushDenormal(coeffs_.b1 * xR - coeffs_.a1 * yR + z2R_);
        z2R_ = flushDenormal(coeffs_.b2 * xR - coeffs_.a2 * yR);
        right = static_cast<float>(yR);
    }

    inline double processMono(double x) noexcept {
        const double y = coeffs_.b0 * x + z1L_;
        z1L_ = flushDenormal(coeffs_.b1 * x - coeffs_.a1 * y + z2L_);
        z2L_ = flushDenormal(coeffs_.b2 * x - coeffs_.a2 * y);
        return y;
    }

private:
    BiquadCoeffs coeffs_{};
    double z1L_ = 0.0, z2L_ = 0.0;
    double z1R_ = 0.0, z2R_ = 0.0;
};

} // namespace audiomaster::dsp
