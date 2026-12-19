#pragma once
// Runs EngineCore on real audio devices.
//
//  main stream    = the controller's sound card, 4 channels at its own rate (44.1 kHz):
//                   ch 1-2 master (RCA), ch 3-4 headphone cue. It drives the engine.
//  speaker stream = optional second device (phone speaker / Bluetooth) for the master.
//                   With a main stream it is fed through a ring buffer with drift-controlled
//                   resampling, and the cue is delayed to stay in time with it. Without a
//                   main stream (no controller) it drives the engine itself.
#include <oboe/Oboe.h>

#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>

#include "EngineCore.h"
#include "Resampler.h"
#include "SpscQueue.h"

namespace aux {

// Index layout of DjEngine::stats(). Keep in sync with EngineStats in EngineBridge.kt.
enum EngineStat : int {
    kEsMainOpen = 0,
    kEsMainRate,
    kEsMainChannels,
    kEsMainHwChannels,
    kEsMainBurst,
    kEsMainBuffer,
    kEsMainXruns,
    kEsMainLatencyUs,
    kEsMainMmap,
    kEsMainExclusive,
    kEsSpkOpen,
    kEsSpkRate,
    kEsSpkBurst,
    kEsSpkXruns,
    kEsSpkLatencyUs,
    kEsRingFill,
    kEsRingTarget,
    kEsSpkUnderruns,
    kEsCueDelayFrames,
    kEsMainCallbacks,
    kEsMainDisconnects,
    kEsSpkDisconnects,
    kEsCallbackMaxUs,   // longest main/driver callback in the last ~second
    kEsRouteToSpeaker,
    kEsEngineRate,
    kEsCount
};

class DjEngine {
public:
    DjEngine();
    EngineCore& core() { return core_; }

    // Returns 0 or a negative oboe::Result. channels: 4 (master + cue) or 2 (master only).
    int32_t openMain(int32_t deviceId, int32_t sampleRate, int32_t channels, bool exclusive, int32_t bufferBursts);
    void closeMain();
    int32_t openSpeaker(int32_t deviceId);
    void closeSpeaker();

    // true: master goes to the speaker stream (if open), the controller's ch 1-2 are silent.
    void setRouteToSpeaker(bool on) { routeToSpeaker_.store(on); }
    void setCueOffsetMs(float ms) { cueOffsetMs_.store(ms); }

    void stats(int64_t* out);  // kEsCount values; also refreshes the cue delay

private:
    struct MainCb : oboe::AudioStreamDataCallback, oboe::AudioStreamErrorCallback {
        DjEngine* e;
        oboe::DataCallbackResult onAudioReady(oboe::AudioStream* s, void* audio, int32_t frames) override;
        void onErrorAfterClose(oboe::AudioStream*, oboe::Result) override {
            e->mainRunning_.store(false);  // unplugged: a speaker stream takes over as the driver
            e->mainDisconnects_.fetch_add(1);
        }
    };
    struct SpkCb : oboe::AudioStreamDataCallback, oboe::AudioStreamErrorCallback {
        DjEngine* e;
        oboe::DataCallbackResult onAudioReady(oboe::AudioStream* s, void* audio, int32_t frames) override;
        void onErrorAfterClose(oboe::AudioStream*, oboe::Result) override {
            e->spkRunning_.store(false);
            e->spkDisconnects_.fetch_add(1);
        }
    };

    void renderMain(float* out, int32_t ch, int32_t frames);
    void renderSpeaker(float* out, int32_t ch, int32_t frames, double outRate);
    void noteCallbackTime(int64_t startNs);
    void updateCueDelay();

    struct Frame { float l, r; };
    static constexpr int kChunk = 1024;           // render chunk for very large callbacks
    static constexpr int kRing = 32768;           // frames, ~0.7 s at 44.1 kHz
    static constexpr int kDelay = 65536;          // cue delay line, frames (power of two)

    EngineCore core_;
    MainCb mainCb_;
    SpkCb spkCb_;
    std::mutex lock_;  // open/close/stats; never taken in a callback
    std::shared_ptr<oboe::AudioStream> main_, spk_;
    std::atomic<bool> mainRunning_{false}, spkRunning_{false};

    std::atomic<bool> routeToSpeaker_{false};
    std::atomic<float> cueOffsetMs_{0.f};
    std::atomic<int32_t> cueDelay_{0};
    std::atomic<int32_t> ringTarget_{2048};
    std::atomic<int64_t> mainDisconnects_{0}, spkDisconnects_{0}, mainCallbacks_{0};
    std::atomic<int64_t> cbMaxNs_{0};
    std::atomic<int64_t> spkUnderruns_{0};

    SpscQueue<Frame, kRing> ring_;

    // main-callback-only
    float master_[2 * kChunk];
    float cue_[2 * kChunk];
    float delay_[2 * kDelay];
    uint32_t delayW_ = 0;
    int64_t cbWindowStart_ = 0;
    int64_t cbMaxWindow_ = 0;

    // speaker-callback-only
    StreamResampler resampler_;
    DriftControl drift_;
    bool spkPrimed_ = false;
    float spkBuf_[2 * kChunk];
};

}  // namespace aux
