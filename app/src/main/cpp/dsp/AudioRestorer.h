#pragma once

#include "DspMath.h"
#include "FftAnalyzer.h"
#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <complex>
#include <cstdint>

namespace audiomaster::dsp {

struct AudioRestorerParams {
    bool bypassed = true;
    // Spectral Noise Reduction (STFT Wiener / spectral subtraction)
    bool denoiseEnabled = true;
    float denoiseStrength = 0.65f; // 0 .. 1 (noise floor attenuation depth)
    float denoiseSensitivity = 1.5f; // multiplier on learned noise profile
    // De-Hum (50 Hz or 60 Hz mains hum + 2nd, 3rd, 4th harmonics)
    bool deHumEnabled = false;
    float humFreqHz = 60.0f; // 50.0 or 60.0 Hz
    float deHumQ = 18.0f;
    // Subsonic Rumble Filter
    bool rumbleFilterEnabled = true;
    float rumbleFreqHz = 35.0f;
    // Impulse De-Click suppressor
    bool deClickEnabled = false;
    float deClickThreshold = 0.35f; // 0.05 .. 1.0 sensitivity
};

/**
 * Real-Time Audio Restoration Processor:
 * 1. Subsonic Rumble HPF (24 dB/oct)
 * 2. 50/60 Hz Harmonic De-Hum (4 cascaded narrow notch filters)
 * 3. Impulse De-Click transient suppressor
 * 4. 1024-pt Overlap-Add STFT (75% overlap, Hann window) Wiener Spectral Denoiser
 *    with Noise Profile learning from silent selections or live capture.
 */
class AudioRestorer {
public:
    static constexpr size_t kFftSize = 1024;
    static constexpr size_t kHopSize = 256; // 75% overlap
    static constexpr size_t kNumBins = kFftSize / 2 + 1;

    AudioRestorer() : fft_(kFftSize) {
        // sqrt-Hann window for unity overlap-add reconstruction (sum w^2 over 75% overlap = 1.5)
        for (size_t i = 0; i < kFftSize; ++i) {
            const double hann = 0.5 * (1.0 - std::cos(kTwoPi * static_cast<double>(i) / static_cast<double>(kFftSize)));
            window_[i] = static_cast<float>(std::sqrt(hann));
        }
        noiseProfileMagSq_.fill(1e-7f);
        prevGainL_.fill(1.0f);
        prevGainR_.fill(1.0f);
    }

    void prepare(double sampleRate) noexcept {
        sampleRate_ = std::max(8000.0, sampleRate);
        reset();
        updateFilters();
    }

    void reset() noexcept {
        rumble1_.reset();
        rumble2_.reset();
        for (auto& n : humNotches_) n.reset();

        inRingL_.fill(0.0f);
        inRingR_.fill(0.0f);
        outRingL_.fill(0.0f);
        outRingR_.fill(0.0f);
        inWritePos_ = 0;
        outReadPos_ = 0;
        hopCounter_ = 0;
        prevSampleL_ = prevSampleR_ = 0.0f;
        prev2SampleL_ = prev2SampleR_ = 0.0f;
        localEnergyL_ = localEnergyR_ = 1e-4f;
        prevGainL_.fill(1.0f);
        prevGainR_.fill(1.0f);
    }

    void setParams(const AudioRestorerParams& p) noexcept {
        const bool filterChanged =
            std::abs(p.humFreqHz - params_.humFreqHz) > 0.1f ||
            std::abs(p.deHumQ - params_.deHumQ) > 0.1f ||
            std::abs(p.rumbleFreqHz - params_.rumbleFreqHz) > 0.5f;
        params_ = p;
        if (filterChanged) updateFilters();
    }

    /**
     * Learn spectral noise profile directly from an arbitrary PCM segment (e.g., silent room-tone selection).
     */
    void learnNoiseProfileFromBuffer(const float* left, const float* right, size_t numFrames) noexcept {
        if (numFrames < kFftSize) return;
        std::array<float, kNumBins> accum{};
        accum.fill(0.0f);
        size_t framesCounted = 0;

        for (size_t offset = 0; offset + kFftSize <= numFrames; offset += kHopSize) {
            for (size_t i = 0; i < kFftSize; ++i) {
                const float mono = 0.5f * (left[offset + i] + right[offset + i]);
                learnFftBuf_[i] = {mono * window_[i], 0.0f};
            }
            fft_.forward(learnFftBuf_.data());
            for (size_t k = 0; k < kNumBins; ++k) {
                const float re = learnFftBuf_[k].real();
                const float im = learnFftBuf_[k].imag();
                accum[k] += (re * re + im * im);
            }
            ++framesCounted;
        }

        if (framesCounted > 0) {
            const float inv = 1.0f / static_cast<float>(framesCounted);
            for (size_t k = 0; k < kNumBins; ++k) {
                noiseProfileMagSq_[k] = std::max(1e-10f, accum[k] * inv);
            }
            hasNoiseProfile_.store(true, std::memory_order_release);
        }
    }

    bool hasNoiseProfile() const noexcept {
        return hasNoiseProfile_.load(std::memory_order_acquire);
    }

    void setCapturingNoiseProfile(bool capturing) noexcept {
        if (capturing && !capturingLive_.load(std::memory_order_relaxed)) {
            liveCaptureCount_ = 0;
            liveNoiseAccum_.fill(0.0f);
        }
        capturingLive_.store(capturing, std::memory_order_release);
    }

    void process(float* left, float* right, size_t numFrames) noexcept {
        if (params_.bypassed) return;

        for (size_t i = 0; i < numFrames; ++i) {
            float l = left[i];
            float r = right[i];

            // 1. Subsonic Rumble HPF (24 dB/oct)
            if (params_.rumbleFilterEnabled) {
                rumble1_.processSample(l, r);
                rumble2_.processSample(l, r);
            }

            // 2. 50/60 Hz Harmonic De-Hum Notch Bank (f0, 2*f0, 3*f0, 4*f0)
            if (params_.deHumEnabled) {
                for (auto& notch : humNotches_) {
                    notch.processSample(l, r);
                }
            }

            // 3. Impulse De-Click (2nd-difference transient impulse detector + linear interpolation)
            if (params_.deClickEnabled) {
                l = processDeClick(l, prevSampleL_, prev2SampleL_, localEnergyL_);
                r = processDeClick(r, prevSampleR_, prev2SampleR_, localEnergyR_);
            }

            // 4. Overlap-Add STFT Spectral Noise Reduction
            if (params_.denoiseEnabled) {
                inRingL_[inWritePos_] = l;
                inRingR_[inWritePos_] = r;

                const float outL = outRingL_[outReadPos_];
                const float outR = outRingR_[outReadPos_];
                outRingL_[outReadPos_] = 0.0f;
                outRingR_[outReadPos_] = 0.0f;

                inWritePos_ = (inWritePos_ + 1) & (kFftSize - 1);
                outReadPos_ = (outReadPos_ + 1) & (kFftSize - 1);

                if (++hopCounter_ >= kHopSize) {
                    hopCounter_ = 0;
                    processStftFrame();
                }

                // Scale by 1 / 1.5 (exact overlap-add normalization for 75% sqrt-Hann)
                constexpr float kOlaNorm = 2.0f / 3.0f;
                left[i] = outL * kOlaNorm;
                right[i] = outR * kOlaNorm;
            } else {
                left[i] = l;
                right[i] = r;
            }
        }
    }

private:
    float processDeClick(float x, float& prev1, float& prev2, float& energy) noexcept {
        // Second derivative highlights single-sample discontinuities/clicks
        const float d2 = std::abs(x - 2.0f * prev1 + prev2);
        energy = 0.995f * energy + 0.005f * (d2 * d2);
        const float rmsD2 = std::sqrt(std::max(1e-8f, energy));
        const float threshMult = 8.0f - 5.5f * std::clamp(params_.deClickThreshold, 0.0f, 1.0f);
        float out = x;
        if (d2 > rmsD2 * threshMult && d2 > 0.05f) {
            // Interpolate over click impulse
            out = 0.5f * (prev1 + prev2);
        }
        prev2 = prev1;
        prev1 = out;
        return out;
    }

    void processStftFrame() noexcept {
        for (size_t i = 0; i < kFftSize; ++i) {
            const size_t idx = (inWritePos_ + i) & (kFftSize - 1);
            fftBufL_[i] = {inRingL_[idx] * window_[i], 0.0f};
            fftBufR_[i] = {inRingR_[idx] * window_[i], 0.0f};
        }

        fft_.forward(fftBufL_.data());
        fft_.forward(fftBufR_.data());

        if (capturingLive_.load(std::memory_order_acquire)) {
            ++liveCaptureCount_;
            const float inv = 1.0f / static_cast<float>(liveCaptureCount_);
            for (size_t k = 0; k < kNumBins; ++k) {
                const float magSqL = std::norm(fftBufL_[k]);
                const float magSqR = std::norm(fftBufR_[k]);
                liveNoiseAccum_[k] += 0.5f * (magSqL + magSqR);
                noiseProfileMagSq_[k] = std::max(1e-10f, liveNoiseAccum_[k] * inv);
            }
            hasNoiseProfile_.store(true, std::memory_order_release);
        }

        const float strength = std::clamp(params_.denoiseStrength, 0.0f, 1.0f);
        const float sensitivity = std::clamp(params_.denoiseSensitivity, 0.25f, 4.0f);
        const float minGain = 1.0f - strength * 0.94f; // Floor prevents harsh robotic artifacts

        if (hasNoiseProfile_.load(std::memory_order_acquire) && strength > 0.001f) {
            applyWienerChannel(fftBufL_, prevGainL_, sensitivity, strength, minGain);
            applyWienerChannel(fftBufR_, prevGainR_, sensitivity, strength, minGain);
        }

        fft_.inverse(fftBufL_.data());
        fft_.inverse(fftBufR_.data());

        for (size_t i = 0; i < kFftSize; ++i) {
            const size_t idx = (outReadPos_ + i) & (kFftSize - 1);
            outRingL_[idx] += fftBufL_[i].real() * window_[i];
            outRingR_[idx] += fftBufR_[i].real() * window_[i];
        }
    }

    void applyWienerChannel(
        std::array<std::complex<float>, kFftSize>& spectrum,
        std::array<float, kNumBins>& prevGain,
        float sensitivity,
        float strength,
        float minGain
    ) noexcept {
        for (size_t k = 0; k < kNumBins; ++k) {
            const float sigPower = std::norm(spectrum[k]);
            const float noisePower = noiseProfileMagSq_[k] * sensitivity;

            // Oversubtraction Wiener gain with temporal smoothing (reduces musical noise)
            const float rawGain = (sigPower > 1e-12f)
                ? std::max(0.0f, (sigPower - noisePower * (1.0f + strength)) / sigPower)
                : 0.0f;
            const float targetGain = std::clamp(rawGain, minGain, 1.0f);

            // Smooth gain transitions per bin
            const float smoothAlpha = (targetGain > prevGain[k]) ? 0.65f : 0.35f;
            const float g = prevGain[k] + smoothAlpha * (targetGain - prevGain[k]);
            prevGain[k] = g;

            spectrum[k] *= g;
            if (k > 0 && k < kFftSize / 2) {
                spectrum[kFftSize - k] = std::conj(spectrum[k]);
            }
        }
    }

    void updateFilters() noexcept {
        const double rumbleF = std::clamp(static_cast<double>(params_.rumbleFreqHz), 15.0, 150.0);
        const auto hpf = BiquadCoeffs::calculate(FilterType::HighPass, sampleRate_, rumbleF, 0.0, 0.7071);
        rumble1_.setCoeffs(hpf);
        rumble2_.setCoeffs(hpf);

        const double humF = (params_.humFreqHz < 55.0f) ? 50.0 : 60.0;
        const double q = std::clamp(static_cast<double>(params_.deHumQ), 5.0, 30.0);
        for (size_t h = 0; h < humNotches_.size(); ++h) {
            humNotches_[h].setCoeffs(BiquadCoeffs::calculate(
                FilterType::Notch, sampleRate_, humF * static_cast<double>(h + 1), 0.0, q
            ));
        }
    }

    Radix2Fft fft_;
    double sampleRate_ = 48000.0;
    AudioRestorerParams params_{};

    StereoBiquad rumble1_, rumble2_;
    std::array<StereoBiquad, 4> humNotches_{};

    float prevSampleL_ = 0.0f, prev2SampleL_ = 0.0f, localEnergyL_ = 1e-4f;
    float prevSampleR_ = 0.0f, prev2SampleR_ = 0.0f, localEnergyR_ = 1e-4f;

    std::array<float, kFftSize> window_{};
    std::array<float, kFftSize> inRingL_{}, inRingR_{};
    std::array<float, kFftSize> outRingL_{}, outRingR_{};
    size_t inWritePos_ = 0;
    size_t outReadPos_ = 0;
    size_t hopCounter_ = 0;

    std::array<std::complex<float>, kFftSize> fftBufL_{}, fftBufR_{}, learnFftBuf_{};
    std::array<float, kNumBins> noiseProfileMagSq_{};
    std::array<float, kNumBins> liveNoiseAccum_{};
    std::array<float, kNumBins> prevGainL_{}, prevGainR_{};
    size_t liveCaptureCount_ = 0;
    std::atomic<bool> hasNoiseProfile_{false};
    std::atomic<bool> capturingLive_{false};
};

} // namespace audiomaster::dsp
