#include "DjEngine.h"

#include <android/log.h>
#include <time.h>

#include <algorithm>
#include <cstring>

#define LOG_TAG "AuxDj"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace aux {

namespace {
int64_t nowNs() {
    timespec t{};
    clock_gettime(CLOCK_MONOTONIC, &t);
    return static_cast<int64_t>(t.tv_sec) * 1000000000LL + t.tv_nsec;
}

void shut(std::shared_ptr<oboe::AudioStream>& s) {
    if (!s) return;
    s->stop();
    s->close();
    s.reset();
}
}  // namespace

DjEngine::DjEngine() {
    mainCb_.e = this;
    spkCb_.e = this;
    std::memset(delay_, 0, sizeof(delay_));
}

int32_t DjEngine::openMain(int32_t deviceId, int32_t sampleRate, int32_t channels, bool exclusive, int32_t bufferBursts) {
    std::unique_lock<std::mutex> lk(lock_);
    mainRunning_.store(false);
    shut(main_);
    // The speaker stream may be driving the engine: stop it before the engine rate changes.
    const int32_t spkDevice = spk_ ? spk_->getDeviceId() : 0;
    spkRunning_.store(false);
    shut(spk_);

    oboe::AudioStreamBuilder b;
    b.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(exclusive ? oboe::SharingMode::Exclusive : oboe::SharingMode::Shared)
        ->setFormat(oboe::AudioFormat::Float)
        ->setFormatConversionAllowed(false)
        ->setChannelConversionAllowed(false)
        ->setChannelCount(channels)
        ->setUsage(oboe::Usage::Media)
        ->setContentType(oboe::ContentType::Music)
        ->setDataCallback(&mainCb_)
        ->setErrorCallback(&mainCb_);
    if (deviceId > 0) b.setDeviceId(deviceId);
    if (sampleRate > 0) b.setSampleRate(sampleRate);

    std::shared_ptr<oboe::AudioStream> s;
    oboe::Result r = b.openStream(s);
    if (r != oboe::Result::OK) {
        LOGW("main openStream failed: %s", oboe::convertToText(r));
        return static_cast<int32_t>(r);
    }
    core_.setSampleRate(s->getSampleRate());
    s->setBufferSizeInFrames(s->getFramesPerBurst() * std::max(1, std::min(bufferBursts, 8)));
    std::memset(delay_, 0, sizeof(delay_));
    delayW_ = 0;
    main_ = s;
    mainRunning_.store(true);
    r = s->requestStart();
    if (r != oboe::Result::OK) {
        LOGW("main requestStart failed: %s", oboe::convertToText(r));
        mainRunning_.store(false);
        shut(main_);
        return static_cast<int32_t>(r);
    }
    LOGI("main open: dev=%d ch=%d hwch=%d sr=%d burst=%d buf=%d", s->getDeviceId(), s->getChannelCount(),
         s->getHardwareChannelCount(), s->getSampleRate(), s->getFramesPerBurst(), s->getBufferSizeInFrames());
    lk.unlock();
    if (spkDevice > 0) openSpeaker(spkDevice);  // reopens as a consumer of the controller's master
    return 0;
}

void DjEngine::closeMain() {
    int32_t spkDevice = 0;
    {
        std::lock_guard<std::mutex> g(lock_);
        mainRunning_.store(false);
        shut(main_);
        spkDevice = spk_ ? spk_->getDeviceId() : 0;
    }
    // A speaker stream that was fed by the controller must now drive the engine itself.
    if (spkDevice > 0) openSpeaker(spkDevice);
}

int32_t DjEngine::openSpeaker(int32_t deviceId) {
    std::lock_guard<std::mutex> g(lock_);
    spkRunning_.store(false);
    shut(spk_);

    const bool driver = !mainRunning_.load();
    oboe::AudioStreamBuilder b;
    b.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(oboe::SharingMode::Shared)
        ->setFormat(oboe::AudioFormat::Float)
        ->setChannelCount(2)
        ->setUsage(oboe::Usage::Media)
        ->setContentType(oboe::ContentType::Music)
        ->setDataCallback(&spkCb_)
        ->setErrorCallback(&spkCb_);
    if (deviceId > 0) b.setDeviceId(deviceId);
    std::shared_ptr<oboe::AudioStream> s;
    oboe::Result r = b.openStream(s);
    if (r != oboe::Result::OK) {
        LOGW("speaker openStream failed: %s", oboe::convertToText(r));
        return static_cast<int32_t>(r);
    }
    if (driver) {
        core_.setSampleRate(s->getSampleRate());
    } else {
        // Ring target: enough to cover one burst of each side plus margin, in engine frames.
        const double inRate = core_.sampleRate();
        const double outRate = s->getSampleRate();
        const int mainBurst = main_ ? main_->getFramesPerBurst() : 256;
        const int spkBurstIn = static_cast<int>(s->getFramesPerBurst() * inRate / outRate + 1);
        const int target = std::min(kRing / 2, 2 * (mainBurst + spkBurstIn) + 512);
        ringTarget_.store(target);
        drift_.configure(inRate, outRate, target);
        resampler_.reset();
        spkPrimed_ = false;
        Frame f;
        while (ring_.pop(f)) {}  // speaker callback isn't running: we are the only consumer
    }
    spk_ = s;
    spkRunning_.store(true);
    r = s->requestStart();
    if (r != oboe::Result::OK) {
        LOGW("speaker requestStart failed: %s", oboe::convertToText(r));
        spkRunning_.store(false);
        shut(spk_);
        return static_cast<int32_t>(r);
    }
    LOGI("speaker open: dev=%d sr=%d burst=%d driver=%d", s->getDeviceId(), s->getSampleRate(),
         s->getFramesPerBurst(), driver ? 1 : 0);
    return 0;
}

void DjEngine::closeSpeaker() {
    std::lock_guard<std::mutex> g(lock_);
    spkRunning_.store(false);
    shut(spk_);
}

void DjEngine::noteCallbackTime(int64_t startNs) {
    const int64_t now = nowNs();
    const int64_t d = now - startNs;
    if (d > cbMaxWindow_) cbMaxWindow_ = d;
    if (now - cbWindowStart_ > 1000000000LL) {
        cbMaxNs_.store(cbMaxWindow_, std::memory_order_relaxed);
        cbMaxWindow_ = 0;
        cbWindowStart_ = now;
    }
}

oboe::DataCallbackResult DjEngine::MainCb::onAudioReady(oboe::AudioStream* s, void* audio, int32_t frames) {
    const int64_t t0 = nowNs();
    e->renderMain(static_cast<float*>(audio), s->getChannelCount(), frames);
    e->mainCallbacks_.fetch_add(1, std::memory_order_relaxed);
    e->noteCallbackTime(t0);
    return oboe::DataCallbackResult::Continue;
}

void DjEngine::renderMain(float* out, int32_t ch, int32_t frames) {
    const bool toSpk = routeToSpeaker_.load(std::memory_order_relaxed) && spkRunning_.load(std::memory_order_relaxed);
    const uint32_t delay = toSpk ? static_cast<uint32_t>(cueDelay_.load(std::memory_order_relaxed)) : 0u;
    constexpr uint32_t mask = kDelay - 1;
    for (int off = 0; off < frames; off += kChunk) {
        const int m = std::min(kChunk, frames - off);
        core_.render(master_, cue_, m);
        if (toSpk) {
            for (int i = 0; i < m; ++i) ring_.push(Frame{master_[2 * i], master_[2 * i + 1]});  // drops if full
        }
        float* o = out + static_cast<size_t>(off) * ch;
        for (int i = 0; i < m; ++i) {
            const uint32_t w = delayW_ & mask;
            delay_[2 * w] = cue_[2 * i];
            delay_[2 * w + 1] = cue_[2 * i + 1];
            const uint32_t rd = (delayW_ - delay) & mask;
            ++delayW_;
            float* f = o + static_cast<size_t>(i) * ch;
            f[0] = toSpk ? 0.f : master_[2 * i];
            if (ch > 1) f[1] = toSpk ? 0.f : master_[2 * i + 1];
            if (ch >= 4) {
                f[2] = delay_[2 * rd];
                f[3] = delay_[2 * rd + 1];
                for (int c = 4; c < ch; ++c) f[c] = 0.f;
            }
        }
    }
}

oboe::DataCallbackResult DjEngine::SpkCb::onAudioReady(oboe::AudioStream* s, void* audio, int32_t frames) {
    const int64_t t0 = nowNs();
    e->renderSpeaker(static_cast<float*>(audio), s->getChannelCount(), frames, s->getSampleRate());
    if (!e->mainRunning_.load(std::memory_order_relaxed)) e->noteCallbackTime(t0);
    return oboe::DataCallbackResult::Continue;
}

void DjEngine::renderSpeaker(float* out, int32_t ch, int32_t frames, double outRate) {
    const bool driver = !mainRunning_.load(std::memory_order_relaxed);
    for (int off = 0; off < frames; off += kChunk) {
        const int m = std::min(kChunk, frames - off);
        if (driver) {
            // No controller: the engine runs on this device. Only one driver exists at a time
            // (openMain stops this stream first), so borrowing cue_ here is safe.
            core_.render(spkBuf_, cue_, m);
        } else {
            const double fill = static_cast<double>(ring_.sizeApprox());
            const int target = ringTarget_.load(std::memory_order_relaxed);
            if (!spkPrimed_) {
                if (fill < target) {
                    std::memset(spkBuf_, 0, sizeof(float) * 2 * m);
                } else {
                    Frame f;
                    for (int64_t k = drift_.excess(fill); k > 0; --k) ring_.pop(f);
                    resampler_.reset();
                    spkPrimed_ = true;
                }
            }
            if (spkPrimed_) {
                const double ratio = drift_.ratio(fill, m, outRate);
                const int got = resampler_.process(spkBuf_, m, ratio, [this](float* lr) {
                    Frame f;
                    if (!ring_.pop(f)) return false;
                    lr[0] = f.l;
                    lr[1] = f.r;
                    return true;
                });
                if (got < m) {
                    spkPrimed_ = false;
                    if (routeToSpeaker_.load(std::memory_order_relaxed)) spkUnderruns_.fetch_add(1, std::memory_order_relaxed);
                }
            }
        }
        float* o = out + static_cast<size_t>(off) * ch;
        for (int i = 0; i < m; ++i) {
            o[i * ch] = spkBuf_[2 * i];
            if (ch > 1) o[i * ch + 1] = spkBuf_[2 * i + 1];
            for (int c = 2; c < ch; ++c) o[i * ch + c] = 0.f;
        }
    }
}

void DjEngine::updateCueDelay() {
    // Caller holds lock_.
    if (!main_ || !spk_ || !routeToSpeaker_.load()) {
        cueDelay_.store(0);
        return;
    }
    const double rate = core_.sampleRate();
    auto ml = main_->calculateLatencyMillis();
    auto sl = spk_->calculateLatencyMillis();
    const double mainMs = ml ? ml.value() : 0.0;
    const double spkMs = sl ? sl.value() : 0.0;
    const double ringMs = ringTarget_.load() * 1000.0 / rate;
    double ms = spkMs + ringMs - mainMs + cueOffsetMs_.load();
    if (ms < 0) ms = 0;
    int32_t frames = static_cast<int32_t>(ms * rate / 1000.0);
    frames = std::min(frames, kDelay - kChunk - 1);
    cueDelay_.store(frames);
}

void DjEngine::stats(int64_t* v) {
    for (int i = 0; i < kEsCount; ++i) v[i] = 0;
    std::lock_guard<std::mutex> g(lock_);
    updateCueDelay();
    if (main_ && mainRunning_.load()) {
        v[kEsMainOpen] = 1;
        v[kEsMainRate] = main_->getSampleRate();
        v[kEsMainChannels] = main_->getChannelCount();
        v[kEsMainHwChannels] = main_->getHardwareChannelCount();
        v[kEsMainBurst] = main_->getFramesPerBurst();
        v[kEsMainBuffer] = main_->getBufferSizeInFrames();
        auto x = main_->getXRunCount();
        v[kEsMainXruns] = x ? x.value() : -1;
        auto l = main_->calculateLatencyMillis();
        v[kEsMainLatencyUs] = l ? static_cast<int64_t>(l.value() * 1000) : -1;
        v[kEsMainMmap] = oboe::OboeExtensions::isMMapUsed(main_.get()) ? 1 : 0;
        v[kEsMainExclusive] = main_->getSharingMode() == oboe::SharingMode::Exclusive ? 1 : 0;
    }
    if (spk_ && spkRunning_.load()) {
        v[kEsSpkOpen] = 1;
        v[kEsSpkRate] = spk_->getSampleRate();
        v[kEsSpkBurst] = spk_->getFramesPerBurst();
        auto x = spk_->getXRunCount();
        v[kEsSpkXruns] = x ? x.value() : -1;
        auto l = spk_->calculateLatencyMillis();
        v[kEsSpkLatencyUs] = l ? static_cast<int64_t>(l.value() * 1000) : -1;
    }
    v[kEsRingFill] = static_cast<int64_t>(ring_.sizeApprox());
    v[kEsRingTarget] = ringTarget_.load();
    v[kEsSpkUnderruns] = spkUnderruns_.load();
    v[kEsCueDelayFrames] = cueDelay_.load();
    v[kEsMainCallbacks] = mainCallbacks_.load();
    v[kEsMainDisconnects] = mainDisconnects_.load();
    v[kEsSpkDisconnects] = spkDisconnects_.load();
    v[kEsCallbackMaxUs] = cbMaxNs_.load() / 1000;
    v[kEsRouteToSpeaker] = routeToSpeaker_.load() ? 1 : 0;
    v[kEsEngineRate] = core_.sampleRate();
}

}  // namespace aux
