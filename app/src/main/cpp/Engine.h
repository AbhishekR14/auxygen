#pragma once
// Phase 0: diagnostic tone stream. Opens an Oboe output stream on a given device
// with a requested channel layout and plays test tones on chosen channels.
// Phase 2 turns this into the real engine (master bus on ch 1-2, cue bus on ch 3-4).
#include <oboe/Oboe.h>
#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>

namespace aux {

enum class ChannelRequest : int32_t {
    Count4 = 0,     // setChannelCount(4)
    QuadMask = 1,   // setChannelMask(Quad)
    Stereo = 2,     // setChannelCount(2), baseline
};

// Index layout of the array returned by ToneStream::stats().
enum StatIndex : int {
    kStatOpen = 0,
    kStatChannelCount,
    kStatHwChannelCount,
    kStatSampleRate,
    kStatHwSampleRate,
    kStatSharingMode,     // 0 = Exclusive, 1 = Shared
    kStatPerfMode,        // 10 None, 11 PowerSaving, 12 LowLatency
    kStatFramesPerBurst,
    kStatBufferSize,
    kStatBufferCapacity,
    kStatXruns,
    kStatLatencyMicros,   // -1 if unknown
    kStatCallbacks,
    kStatFormat,          // 2 = Float
    kStatDeviceId,
    kStatDisconnects,
    kStatChannelMask,
    kStatLastError,
    kStatApi,             // 1 = OpenSLES, 2 = AAudio
    kStatMMap,            // 1 = MMAP (lowest latency path) if known
    kStatCount
};

class ToneStream : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    // Returns 0 on success or a negative oboe::Result.
    int32_t open(int32_t deviceId, ChannelRequest req, int32_t sampleRate, bool exclusive);
    void close();

    // Bit n set => tone on output channel n (0-based). Channels 0,1 get 440 Hz, 2,3 get 880 Hz.
    void setChannelMask(uint32_t mask) { toneMask_.store(mask, std::memory_order_relaxed); }
    void setLevel(float lin) { level_.store(lin, std::memory_order_relaxed); }

    void stats(int64_t* out);  // fills kStatCount values; call from a non-audio thread

    oboe::DataCallbackResult onAudioReady(oboe::AudioStream* s, void* audio, int32_t frames) override;
    void onErrorAfterClose(oboe::AudioStream* s, oboe::Result error) override;

private:
    std::mutex lock_;  // guards stream_ against concurrent open/close/stats (never taken in callback)
    std::shared_ptr<oboe::AudioStream> stream_;
    std::atomic<uint32_t> toneMask_{0};
    std::atomic<float> level_{0.1f};
    std::atomic<int64_t> callbacks_{0};
    std::atomic<int32_t> disconnects_{0};
    std::atomic<int32_t> lastError_{0};

    // Audio-thread-only state.
    double phase_[2]{0.0, 0.0};
    float gain_[8]{};  // per-channel smoothed gain, avoids clicks
};

}  // namespace aux
