#pragma once
// Single-producer / single-consumer lock-free ring buffer.
// Safe to use from the audio callback: push/pop never allocate or lock.
#include <atomic>
#include <cstddef>
#include <type_traits>

namespace aux {

template <typename T, size_t CapacityPow2>
class SpscQueue {
    static_assert((CapacityPow2 & (CapacityPow2 - 1)) == 0, "capacity must be a power of two");
    static_assert(std::is_trivially_copyable<T>::value, "T must be trivially copyable");

public:
    bool push(const T& v) {
        const size_t w = write_.load(std::memory_order_relaxed);
        const size_t r = read_.load(std::memory_order_acquire);
        if (w - r >= CapacityPow2) return false;  // full
        buf_[w & kMask] = v;
        write_.store(w + 1, std::memory_order_release);
        return true;
    }

    bool pop(T& out) {
        const size_t r = read_.load(std::memory_order_relaxed);
        const size_t w = write_.load(std::memory_order_acquire);
        if (r == w) return false;  // empty
        out = buf_[r & kMask];
        read_.store(r + 1, std::memory_order_release);
        return true;
    }

    size_t sizeApprox() const {
        return write_.load(std::memory_order_acquire) - read_.load(std::memory_order_acquire);
    }

private:
    static constexpr size_t kMask = CapacityPow2 - 1;
    T buf_[CapacityPow2]{};
    alignas(64) std::atomic<size_t> write_{0};
    alignas(64) std::atomic<size_t> read_{0};
};

}  // namespace aux
