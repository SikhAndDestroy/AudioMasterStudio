#pragma once

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <string>
#include <vector>

namespace audiomaster::io {

struct WavHeaderInfo {
    uint16_t audioFormat = 1; // 1 = PCM, 3 = IEEE Float
    uint16_t numChannels = 2;
    uint32_t sampleRate = 48000;
    uint16_t bitsPerSample = 24;
    uint64_t dataOffset = 44;
    uint64_t dataBytes = 0;
    uint64_t totalFrames = 0;
};

/**
 * Streaming 24-bit / 48 kHz (configurable) Uncompressed PCM WAV Writer
 * with optional TPDF dither for mathematically pristine 24-bit quantization.
 */
class Wav24Writer {
public:
    ~Wav24Writer() { close(); }

    bool open(const std::string& path, uint32_t sampleRate = 48000, uint16_t numChannels = 2) {
        close();
        file_ = std::fopen(path.c_str(), "wb");
        if (!file_) return false;

        sampleRate_ = sampleRate;
        numChannels_ = std::clamp<uint16_t>(numChannels, 1, 2);
        bytesWritten_ = 0;
        framesWritten_ = 0;
        prngState_ = 0x12345678u;

        writeHeader(0);
        return true;
    }

    bool writeInterleavedFloat(const float* interleaved, size_t numFrames, bool applyTpdfDither = true) {
        if (!file_ || numFrames == 0) return false;

        const size_t totalSamples = numFrames * numChannels_;
        scratchBytes_.resize(totalSamples * 3);
        uint8_t* dst = scratchBytes_.data();

        constexpr double kScale24 = 8388607.0; // 2^23 - 1
        for (size_t i = 0; i < totalSamples; ++i) {
            double sample = static_cast<double>(std::clamp(interleaved[i], -1.0f, 1.0f));
            double scaled = sample * kScale24;
            if (applyTpdfDither) {
                scaled += nextTpdf();
            }
            int32_t quantized = static_cast<int32_t>(std::llround(std::clamp(scaled, -8388608.0, 8388607.0)));
            dst[0] = static_cast<uint8_t>(quantized & 0xFF);
            dst[1] = static_cast<uint8_t>((quantized >> 8) & 0xFF);
            dst[2] = static_cast<uint8_t>((quantized >> 16) & 0xFF);
            dst += 3;
        }

        const size_t wrote = std::fwrite(scratchBytes_.data(), 1, scratchBytes_.size(), file_);
        bytesWritten_ += wrote;
        framesWritten_ += numFrames;
        return wrote == scratchBytes_.size();
    }

    bool writePlanarFloat(const float* left, const float* right, size_t numFrames, bool applyTpdfDither = true) {
        if (!file_ || numFrames == 0) return false;
        interleavedScratch_.resize(numFrames * numChannels_);
        if (numChannels_ == 2) {
            for (size_t i = 0; i < numFrames; ++i) {
                interleavedScratch_[i * 2] = left[i];
                interleavedScratch_[i * 2 + 1] = right[i];
            }
        } else {
            for (size_t i = 0; i < numFrames; ++i) {
                interleavedScratch_[i] = 0.5f * (left[i] + right[i]);
            }
        }
        return writeInterleavedFloat(interleavedScratch_.data(), numFrames, applyTpdfDither);
    }

    void flushHeader() {
        if (!file_) return;
        const long pos = std::ftell(file_);
        std::fseek(file_, 0, SEEK_SET);
        writeHeader(static_cast<uint32_t>(std::min<uint64_t>(bytesWritten_, 0xFFFFFFFFu - 44u)));
        std::fseek(file_, pos, SEEK_SET);
        std::fflush(file_);
    }

    void close() {
        if (!file_) return;
        flushHeader();
        std::fclose(file_);
        file_ = nullptr;
    }

    uint64_t framesWritten() const noexcept { return framesWritten_; }
    bool isOpen() const noexcept { return file_ != nullptr; }

private:
    double nextUniform() noexcept {
        // Fast xorshift32 PRNG in [0, 1)
        uint32_t x = prngState_;
        x ^= x << 13;
        x ^= x >> 17;
        x ^= x << 5;
        prngState_ = x;
        return static_cast<double>(x) * (1.0 / 4294967296.0);
    }

    double nextTpdf() noexcept {
        return (nextUniform() - nextUniform()); // Triangular distribution in (-1, +1) LSB
    }

    void writeU16(uint16_t v) {
        uint8_t b[2] = {static_cast<uint8_t>(v & 0xFF), static_cast<uint8_t>((v >> 8) & 0xFF)};
        std::fwrite(b, 1, 2, file_);
    }

    void writeU32(uint32_t v) {
        uint8_t b[4] = {
            static_cast<uint8_t>(v & 0xFF),
            static_cast<uint8_t>((v >> 8) & 0xFF),
            static_cast<uint8_t>((v >> 16) & 0xFF),
            static_cast<uint8_t>((v >> 24) & 0xFF)
        };
        std::fwrite(b, 1, 4, file_);
    }

    void writeHeader(uint32_t dataSize) {
        constexpr uint16_t kBitsPerSample = 24;
        const uint16_t blockAlign = numChannels_ * (kBitsPerSample / 8);
        const uint32_t byteRate = sampleRate_ * blockAlign;

        std::fwrite("RIFF", 1, 4, file_);
        writeU32(36u + dataSize);
        std::fwrite("WAVE", 1, 4, file_);
        std::fwrite("fmt ", 1, 4, file_);
        writeU32(16u);
        writeU16(1u); // PCM
        writeU16(numChannels_);
        writeU32(sampleRate_);
        writeU32(byteRate);
        writeU16(blockAlign);
        writeU16(kBitsPerSample);
        std::fwrite("data", 1, 4, file_);
        writeU32(dataSize);
    }

    std::FILE* file_ = nullptr;
    uint32_t sampleRate_ = 48000;
    uint16_t numChannels_ = 2;
    uint64_t bytesWritten_ = 0;
    uint64_t framesWritten_ = 0;
    uint32_t prngState_ = 0x12345678u;
    std::vector<uint8_t> scratchBytes_;
    std::vector<float> interleavedScratch_;
};

/**
 * Random-access RIFF/WAVE reader supporting 16-bit PCM, 24-bit PCM, 32-bit PCM,
 * and 32-bit IEEE Float (mono or stereo), always converting cleanly to stereo float32.
 */
class WavReader {
public:
    ~WavReader() { close(); }

    bool open(const std::string& path) {
        close();
        file_ = std::fopen(path.c_str(), "rb");
        if (!file_) return false;
        path_ = path;

        uint8_t riff[12];
        if (std::fread(riff, 1, 12, file_) != 12) { close(); return false; }
        if (std::memcmp(riff, "RIFF", 4) != 0 || std::memcmp(riff + 8, "WAVE", 4) != 0) {
            close();
            return false;
        }

        bool foundFmt = false;
        bool foundData = false;
        while (!foundData) {
            uint8_t chunkHdr[8];
            if (std::fread(chunkHdr, 1, 8, file_) != 8) break;
            const uint32_t chunkSize = readU32(chunkHdr + 4);

            if (std::memcmp(chunkHdr, "fmt ", 4) == 0 && chunkSize >= 16) {
                std::vector<uint8_t> fmt(chunkSize);
                if (std::fread(fmt.data(), 1, chunkSize, file_) != chunkSize) break;
                info_.audioFormat = readU16(fmt.data() + 0);
                info_.numChannels = readU16(fmt.data() + 2);
                info_.sampleRate = readU32(fmt.data() + 4);
                info_.bitsPerSample = readU16(fmt.data() + 14);
                // Handle WAVE_FORMAT_EXTENSIBLE (0xFFFE)
                if (info_.audioFormat == 0xFFFE && chunkSize >= 40) {
                    info_.audioFormat = readU16(fmt.data() + 24);
                }
                foundFmt = true;
            } else if (std::memcmp(chunkHdr, "data", 4) == 0) {
                info_.dataOffset = static_cast<uint64_t>(std::ftell(file_));
                info_.dataBytes = chunkSize;
                foundData = true;
            } else {
                const uint64_t skip = chunkSize + (chunkSize & 1u);
                if (std::fseek(file_, static_cast<long>(skip), SEEK_CUR) != 0) break;
            }
        }

        if (!foundFmt || !foundData || info_.numChannels == 0 || info_.bitsPerSample == 0) {
            close();
            return false;
        }

        const uint32_t bytesPerFrame = info_.numChannels * (info_.bitsPerSample / 8);
        if (bytesPerFrame == 0) { close(); return false; }
        info_.totalFrames = info_.dataBytes / bytesPerFrame;
        return true;
    }

    void close() {
        if (file_) {
            std::fclose(file_);
            file_ = nullptr;
        }
        info_ = {};
    }

    bool isOpen() const noexcept { return file_ != nullptr; }
    const WavHeaderInfo& info() const noexcept { return info_; }
    const std::string& path() const noexcept { return path_; }

    /**
     * Read `numFrames` starting at `startFrame` into planar stereo float buffers.
     * Returns actual number of frames read (remaining frames zero-filled).
     */
    size_t readStereoFrames(uint64_t startFrame, float* outL, float* outR, size_t numFrames) {
        if (!file_ || numFrames == 0) return 0;
        if (startFrame >= info_.totalFrames) {
            std::fill_n(outL, numFrames, 0.0f);
            std::fill_n(outR, numFrames, 0.0f);
            return 0;
        }

        const size_t avail = static_cast<size_t>(
            std::min<uint64_t>(numFrames, info_.totalFrames - startFrame)
        );
        const uint32_t bytesPerSample = info_.bitsPerSample / 8;
        const uint32_t bytesPerFrame = info_.numChannels * bytesPerSample;
        const uint64_t byteOffset = info_.dataOffset + startFrame * bytesPerFrame;

        if (std::fseek(file_, static_cast<long>(byteOffset), SEEK_SET) != 0) return 0;

        rawBuf_.resize(avail * bytesPerFrame);
        const size_t bytesRead = std::fread(rawBuf_.data(), 1, rawBuf_.size(), file_);
        const size_t framesRead = bytesRead / bytesPerFrame;

        const uint8_t* ptr = rawBuf_.data();
        for (size_t f = 0; f < framesRead; ++f) {
            float ch0 = decodeSample(ptr, info_.audioFormat, info_.bitsPerSample);
            ptr += bytesPerSample;
            float ch1 = ch0;
            if (info_.numChannels >= 2) {
                ch1 = decodeSample(ptr, info_.audioFormat, info_.bitsPerSample);
                ptr += bytesPerSample * (info_.numChannels - 1);
            }
            outL[f] = ch0;
            outR[f] = ch1;
        }

        if (framesRead < numFrames) {
            std::fill(outL + framesRead, outL + numFrames, 0.0f);
            std::fill(outR + framesRead, outR + numFrames, 0.0f);
        }
        return framesRead;
    }

    /**
     * Compute waveform peak summary (max absolute amplitude per bin in [0, 1]) directly from PCM data.
     */
    static std::vector<float> computeWaveformPeaks(const std::string& path, size_t numBins) {
        std::vector<float> peaks(numBins, 0.0f);
        WavReader reader;
        if (!reader.open(path) || reader.info().totalFrames == 0 || numBins == 0) {
            return peaks;
        }

        const uint64_t totalFrames = reader.info().totalFrames;
        constexpr size_t kChunk = 4096;
        std::vector<float> bufL(kChunk), bufR(kChunk);

        uint64_t framePos = 0;
        while (framePos < totalFrames) {
            const size_t read = reader.readStereoFrames(framePos, bufL.data(), bufR.data(), kChunk);
            if (read == 0) break;
            for (size_t i = 0; i < read; ++i) {
                const uint64_t absFrame = framePos + i;
                const size_t bin = std::min<size_t>(
                    numBins - 1,
                    static_cast<size_t>((absFrame * numBins) / totalFrames)
                );
                const float amp = std::max(std::abs(bufL[i]), std::abs(bufR[i]));
                if (amp > peaks[bin]) peaks[bin] = amp;
            }
            framePos += read;
        }
        return peaks;
    }

private:
    static uint16_t readU16(const uint8_t* p) noexcept {
        return static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8);
    }

    static uint32_t readU32(const uint8_t* p) noexcept {
        return static_cast<uint32_t>(p[0]) |
               (static_cast<uint32_t>(p[1]) << 8) |
               (static_cast<uint32_t>(p[2]) << 16) |
               (static_cast<uint32_t>(p[3]) << 24);
    }

    static float decodeSample(const uint8_t* p, uint16_t fmt, uint16_t bps) noexcept {
        if (fmt == 3 && bps == 32) {
            float v = 0.0f;
            std::memcpy(&v, p, sizeof(float));
            return std::clamp(v, -1.0f, 1.0f);
        }
        if (bps == 16) {
            int16_t v = static_cast<int16_t>(readU16(p));
            return static_cast<float>(v) * (1.0f / 32768.0f);
        }
        if (bps == 24) {
            int32_t v = static_cast<int32_t>(p[0]) |
                        (static_cast<int32_t>(p[1]) << 8) |
                        (static_cast<int32_t>(p[2]) << 16);
            if (v & 0x800000) v |= ~0xFFFFFF; // Sign-extend 24-bit
            return static_cast<float>(v) * (1.0f / 8388608.0f);
        }
        if (bps == 32) {
            int32_t v = static_cast<int32_t>(readU32(p));
            return static_cast<float>(v) * (1.0f / 2147483648.0f);
        }
        return 0.0f;
    }

    std::FILE* file_ = nullptr;
    std::string path_;
    WavHeaderInfo info_{};
    std::vector<uint8_t> rawBuf_;
};

} // namespace audiomaster::io
