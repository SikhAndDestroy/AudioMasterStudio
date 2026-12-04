#pragma once

#include "DspMath.h"
#include <array>
#include <atomic>
#include <cmath>
#include <complex>
#include <cstdint>
#include <vector>

namespace audiomaster::dsp {

/**
 * In-place Radix-2 Cooley-Tukey FFT supporting both forward and inverse transforms.
 * Pre-computes bit-reversal permutation and twiddle factors for zero-allocation execution.
 */
class Radix2Fft {
public:
    explicit Radix2Fft(size_t size = 2048) { configure(size); }

    void configure(size_t size) {
        size_ = size;
        log2Size_ = 0;
        while ((size_t(1) << log2Size_) < size_) ++log2Size_;

        bitRev_.resize(size_);
        for (size_t i = 0; i < size_; ++i) {
            size_t rev = 0;
            size_t x = i;
            for (size_t b = 0; b < log2Size_; ++b) {
                rev = (rev << 1) | (x & 1);
                x >>= 1;
            }
            bitRev_[i] = rev;
        }

        twiddlesFwd_.resize(size_ / 2);
        twiddlesInv_.resize(size_ / 2);
        for (size_t k = 0; k < size_ / 2; ++k) {
            const double angle = -kTwoPi * static_cast<double>(k) / static_cast<double>(size_);
            twiddlesFwd_[k] = {static_cast<float>(std::cos(angle)), static_cast<float>(std::sin(angle))};
            twiddlesInv_[k] = {static_cast<float>(std::cos(-angle)), static_cast<float>(std::sin(-angle))};
        }
    }

    size_t size() const noexcept { return size_; }

    void forward(std::complex<float>* data) const noexcept {
        transform(data, twiddlesFwd_, false);
    }

    void inverse(std::complex<float>* data) const noexcept {
        transform(data, twiddlesInv_, true);
    }

private:
    void transform(
        std::complex<float>* data,
        const std::vector<std::complex<float>>& twiddles,
        bool scaleInverse
    ) const noexcept {
        for (size_t i = 0; i < size_; ++i) {
            const size_t j = bitRev_[i];
            if (i < j) std::swap(data[i], data[j]);
        }

        for (size_t len = 2; len <= size_; len <<= 1) {
            const size_t halfLen = len >> 1;
            const size_t step = size_ / len;
            for (size_t i = 0; i < size_; i += len) {
                for (size_t j = 0; j < halfLen; ++j) {
                    const auto u = data[i + j];
                    const auto v = data[i + j + halfLen] * twiddles[j * step];
                    data[i + j] = u + v;
                    data[i + j + halfLen] = u - v;
                }
            }
        }

        if (scaleInverse) {
            const float invN = 1.0f / static_cast<float>(size_);
            for (size_t i = 0; i < size_; ++i) {
                data[i] *= invN;
            }
        }
    }

    size_t size_ = 0;
    size_t log2Size_ = 0;
    std::vector<size_t> bitRev_;
    std::vector<std::complex<float>> twiddlesFwd_;
    std::vector<std::complex<float>> twiddlesInv_;
};

/**
 * Real-time 2048-point Hann-windowed FFT spectrum analyzer producing 64 logarithmically
 * spaced display bands (20 Hz - 20 kHz) with zero heap allocations on the audio thread.
 */
class SpectrumAnalyzer {
public:
    static constexpr size_t kFftSize = 2048;
    static constexpr size_t kDisplayBins = 64;

    SpectrumAnalyzer() : fft_(kFftSize) {
        for (size_t i = 0; i < kFftSize; ++i) {
            hannWindow_[i] = static_cast<float>(
                0.5 * (1.0 - std::cos(kTwoPi * static_cast<double>(i) / static_cast<double>(kFftSize - 1)))
            );
        }
        smoothedDb_.fill(-96.0f);
        publishedBins_.fill(-96.0f);
    }

    void prepare(double sampleRate) noexcept {
        sampleRate_ = std::max(8000.0, sampleRate);
        writePos_ = 0;
        samplesSinceCompute_ = 0;
        ring_.fill(0.0f);
        smoothedDb_.fill(-96.0f);
    }

    void pushMonoSample(float sample) noexcept {
        ring_[writePos_] = sample;
        writePos_ = (writePos_ + 1) & (kFftSize - 1);
        ++samplesSinceCompute_;
        // Recompute spectrum every 512 samples (~10.6 ms at 48 kHz)
        if (samplesSinceCompute_ >= 512) {
            samplesSinceCompute_ = 0;
            computeSpectrum();
        }
    }

    void copyDisplayBins(float* out64Bins) const noexcept {
        // Atomic sequence read via snapshot copy
        const uint32_t active = activeBuffer_.load(std::memory_order_acquire);
        const auto& src = doubleBuf_[active];
        for (size_t i = 0; i < kDisplayBins; ++i) {
            out64Bins[i] = src[i];
        }
    }

private:
    void computeSpectrum() noexcept {
        for (size_t i = 0; i < kFftSize; ++i) {
            const size_t idx = (writePos_ + i) & (kFftSize - 1);
            fftBuf_[i] = {ring_[idx] * hannWindow_[i], 0.0f};
        }
        fft_.forward(fftBuf_.data());

        // Coherent gain of Hann window is 0.5, single-sided spectrum multiplies by 2 -> scale = 4 / N
        const float scale = 4.0f / static_cast<float>(kFftSize);
        const double minFreq = 20.0;
        const double maxFreq = std::min(20000.0, sampleRate_ * 0.49);
        const double ratio = maxFreq / minFreq;
        const double binHz = sampleRate_ / static_cast<double>(kFftSize);

        const uint32_t nextBuf = 1u - activeBuffer_.load(std::memory_order_relaxed);
        auto& dst = doubleBuf_[nextBuf];

        for (size_t b = 0; b < kDisplayBins; ++b) {
            const double t0 = static_cast<double>(b) / static_cast<double>(kDisplayBins);
            const double t1 = static_cast<double>(b + 1) / static_cast<double>(kDisplayBins);
            const double f0 = minFreq * std::pow(ratio, t0);
            const double f1 = minFreq * std::pow(ratio, t1);

            size_t k0 = std::max<size_t>(1, static_cast<size_t>(std::floor(f0 / binHz)));
            size_t k1 = std::min<size_t>(kFftSize / 2 - 1, static_cast<size_t>(std::ceil(f1 / binHz)));
            if (k1 < k0) k1 = k0;

            float peakMag = 0.0f;
            for (size_t k = k0; k <= k1; ++k) {
                const float re = fftBuf_[k].real();
                const float im = fftBuf_[k].imag();
                const float mag = std::sqrt(re * re + im * im) * scale;
                if (mag > peakMag) peakMag = mag;
            }

            const float db = std::clamp(linearToDb(peakMag), -96.0f, 6.0f);
            // Fast attack, smooth decay for studio spectrum readability
            const float coeff = (db > smoothedDb_[b]) ? 0.55f : 0.18f;
            smoothedDb_[b] += coeff * (db - smoothedDb_[b]);
            dst[b] = smoothedDb_[b];
        }

        activeBuffer_.store(nextBuf, std::memory_order_release);
    }

    Radix2Fft fft_;
    double sampleRate_ = 48000.0;
    size_t writePos_ = 0;
    size_t samplesSinceCompute_ = 0;
    std::array<float, kFftSize> hannWindow_{};
    std::array<float, kFftSize> ring_{};
    std::array<std::complex<float>, kFftSize> fftBuf_{};
    std::array<float, kDisplayBins> smoothedDb_{};
    std::array<float, kDisplayBins> publishedBins_{};
    std::array<std::array<float, kDisplayBins>, 2> doubleBuf_{};
    std::atomic<uint32_t> activeBuffer_{0};
};

} // namespace audiomaster::dsp
