#pragma once

#include <atomic>
#include <cstddef>
#include <cstring>
#include <vector>

namespace audiomaster::dsp {

/**
 * Wait-free Single-Producer Single-Consumer (SPSC) lock-free ring buffer
 * for real-time audio callback <-> disk writer / monitoring / UI metering transfer.
 */
template <typename T>
class LockFreeRingBuffer {
public:
    explicit LockFreeRingBuffer(size_t capacityPowerOfTwo = 65536) {
        size_t cap = 1;
        while (cap < capacityPowerOfTwo) cap <<= 1;
        buffer_.resize(cap);
        mask_ = cap - 1;
    }

    void reset() noexcept {
        readIndex_.store(0, std::memory_order_relaxed);
        writeIndex_.store(0, std::memory_order_relaxed);
    }

    size_t capacity() const noexcept { return buffer_.size(); }

    size_t availableToRead() const noexcept {
        const size_t w = writeIndex_.load(std::memory_order_acquire);
        const size_t r = readIndex_.load(std::memory_order_relaxed);
        return w - r;
    }

    size_t availableToWrite() const noexcept {
        return buffer_.size() - availableToRead();
    }

    size_t write(const T* data, size_t count) noexcept {
        const size_t w = writeIndex_.load(std::memory_order_relaxed);
        const size_t r = readIndex_.load(std::memory_order_acquire);
        const size_t freeSpace = buffer_.size() - (w - r);
        const size_t toWrite = (count < freeSpace) ? count : freeSpace;
        if (toWrite == 0) return 0;

        const size_t start = w & mask_;
        const size_t firstPart = std::min(toWrite, buffer_.size() - start);
        std::memcpy(buffer_.data() + start, data, firstPart * sizeof(T));
        if (toWrite > firstPart) {
            std::memcpy(buffer_.data(), data + firstPart, (toWrite - firstPart) * sizeof(T));
        }

        writeIndex_.store(w + toWrite, std::memory_order_release);
        return toWrite;
    }

    size_t read(T* dest, size_t count) noexcept {
        const size_t r = readIndex_.load(std::memory_order_relaxed);
        const size_t w = writeIndex_.load(std::memory_order_acquire);
        const size_t avail = w - r;
        const size_t toRead = (count < avail) ? count : avail;
        if (toRead == 0) return 0;

        const size_t start = r & mask_;
        const size_t firstPart = std::min(toRead, buffer_.size() - start);
        std::memcpy(dest, buffer_.data() + start, firstPart * sizeof(T));
        if (toRead > firstPart) {
            std::memcpy(dest + firstPart, buffer_.data(), (toRead - firstPart) * sizeof(T));
        }

        readIndex_.store(r + toRead, std::memory_order_release);
        return toRead;
    }

private:
    std::vector<T> buffer_;
    size_t mask_ = 0;
    alignas(64) std::atomic<size_t> writeIndex_{0};
    alignas(64) std::atomic<size_t> readIndex_{0};
};

} // namespace audiomaster::dsp
