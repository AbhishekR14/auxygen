#include "Engine.h"

#include <android/log.h>
#include <cmath>

#define LOG_TAG "AuxEngine"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace aux {

int32_t ToneStream::open(int32_t deviceId, ChannelRequest req, int32_t sampleRate, bool exclusive) {
    close();
    std::lock_guard<std::mutex> g(lock_);

    oboe::AudioStreamBuilder b;
    b.setDirection(oboe::Direction::Output)
        ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
        ->setSharingMode(exclusive ? oboe::SharingMode::Exclusive : oboe::SharingMode::Shared)
        ->setFormat(oboe::AudioFormat::Float)
        ->setFormatConversionAllowed(false)
        ->setChannelConversionAllowed(false)
        ->setUsage(oboe::Usage::Media)
        ->setContentType(oboe::ContentType::Music)
        ->setDataCallback(this)
        ->setErrorCallback(this);
    if (deviceId > 0) b.setDeviceId(deviceId);
    if (sampleRate > 0) b.setSampleRate(sampleRate);

    switch (req) {
        case ChannelRequest::Count4: b.setChannelCount(4); break;
        case ChannelRequest::QuadMask: b.setChannelMask(oboe::ChannelMask::Quad); break;
        case ChannelRequest::Stereo: b.setChannelCount(2); break;
    }

    std::shared_ptr<oboe::AudioStream> s;
    oboe::Result r = b.openStream(s);
    if (r != oboe::Result::OK) {
        LOGW("openStream failed: %s", oboe::convertToText(r));
        lastError_.store(static_cast<int32_t>(r));
        return static_cast<int32_t>(r);
    }
    // Two bursts is the usual low-latency sweet spot.
    s->setBufferSizeInFrames(s->getFramesPerBurst() * 2);
    for (float& g2 : gain_) g2 = 0.f;
    phase_[0] = phase_[1] = 0.0;
    callbacks_.store(0);
    r = s->requestStart();
    if (r != oboe::Result::OK) {
        LOGW("requestStart failed: %s", oboe::convertToText(r));
        s->close();
        lastError_.store(static_cast<int32_t>(r));
        return static_cast<int32_t>(r);
    }
    LOGI("stream open: dev=%d ch=%d hwch=%d sr=%d sharing=%d burst=%d", s->getDeviceId(),
         s->getChannelCount(), s->getHardwareChannelCount(), s->getSampleRate(),
         static_cast<int>(s->getSharingMode()), s->getFramesPerBurst());
    lastError_.store(0);
    stream_ = s;
    return 0;
}

void ToneStream::close() {
    std::lock_guard<std::mutex> g(lock_);
    if (stream_) {
        stream_->stop();
        stream_->close();
        stream_.reset();
    }
}

oboe::DataCallbackResult ToneStream::onAudioReady(oboe::AudioStream* s, void* audio, int32_t frames) {
    float* out = static_cast<float*>(audio);
    const int ch = s->getChannelCount();
    const double sr = s->getSampleRate();
    const uint32_t mask = toneMask_.load(std::memory_order_relaxed);
    const float level = level_.load(std::memory_order_relaxed);
    const double inc0 = 2.0 * M_PI * 440.0 / sr;
    const double inc1 = 2.0 * M_PI * 880.0 / sr;
    const float smooth = 0.002f;  // ~10 ms ramp at 48 kHz

    for (int f = 0; f < frames; ++f) {
        const float s0 = static_cast<float>(std::sin(phase_[0]));
        const float s1 = static_cast<float>(std::sin(phase_[1]));
        phase_[0] += inc0;
        phase_[1] += inc1;
        if (phase_[0] > 2.0 * M_PI) phase_[0] -= 2.0 * M_PI;
        if (phase_[1] > 2.0 * M_PI) phase_[1] -= 2.0 * M_PI;
        for (int c = 0; c < ch; ++c) {
            const float target = ((mask >> c) & 1u) ? level : 0.f;
            if (c < 8) gain_[c] += (target - gain_[c]) * smooth;
            const float gc = c < 8 ? gain_[c] : 0.f;
            out[f * ch + c] = gc * (c < 2 ? s0 : s1);
        }
    }
    callbacks_.fetch_add(1, std::memory_order_relaxed);
    return oboe::DataCallbackResult::Continue;
}

void ToneStream::onErrorAfterClose(oboe::AudioStream*, oboe::Result error) {
    // Typically ErrorDisconnected when the controller is unplugged or browns out.
    disconnects_.fetch_add(1);
    lastError_.store(static_cast<int32_t>(error));
    LOGW("stream closed by error: %s", oboe::convertToText(error));
}

void ToneStream::stats(int64_t* out) {
    for (int i = 0; i < kStatCount; ++i) out[i] = 0;
    out[kStatLatencyMicros] = -1;
    out[kStatDisconnects] = disconnects_.load();
    out[kStatLastError] = lastError_.load();
    out[kStatCallbacks] = callbacks_.load();

    std::lock_guard<std::mutex> g(lock_);
    auto s = stream_;
    if (!s || s->getState() == oboe::StreamState::Closed ||
        s->getState() == oboe::StreamState::Disconnected) {
        return;
    }
    out[kStatOpen] = 1;
    out[kStatChannelCount] = s->getChannelCount();
    out[kStatHwChannelCount] = s->getHardwareChannelCount();
    out[kStatSampleRate] = s->getSampleRate();
    out[kStatHwSampleRate] = s->getHardwareSampleRate();
    out[kStatSharingMode] = static_cast<int64_t>(s->getSharingMode());
    out[kStatPerfMode] = static_cast<int64_t>(s->getPerformanceMode());
    out[kStatFramesPerBurst] = s->getFramesPerBurst();
    out[kStatBufferSize] = s->getBufferSizeInFrames();
    out[kStatBufferCapacity] = s->getBufferCapacityInFrames();
    auto x = s->getXRunCount();
    out[kStatXruns] = x ? x.value() : -1;
    auto lat = s->calculateLatencyMillis();
    if (lat) out[kStatLatencyMicros] = static_cast<int64_t>(lat.value() * 1000.0);
    out[kStatFormat] = static_cast<int64_t>(s->getFormat());
    out[kStatDeviceId] = s->getDeviceId();
    out[kStatChannelMask] = static_cast<int64_t>(s->getChannelMask());
    out[kStatApi] = static_cast<int64_t>(s->getAudioApi());
    out[kStatMMap] = oboe::OboeExtensions::isMMapUsed(s.get()) ? 1 : 0;
}

}  // namespace aux
