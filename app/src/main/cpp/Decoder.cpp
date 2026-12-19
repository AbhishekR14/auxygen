#include "Decoder.h"

#include <android/log.h>
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaExtractor.h>
#include <media/NdkMediaFormat.h>

#include <algorithm>
#include <cstring>
#include <memory>
#include <vector>

#include "Resampler.h"

#define LOG_TAG "AuxDecode"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace aux {

namespace {
constexpr int32_t kPcm16 = 2;     // AudioFormat.ENCODING_PCM_16BIT
constexpr int32_t kPcmFloat = 4;  // AudioFormat.ENCODING_PCM_FLOAT

struct ExtractorDel { void operator()(AMediaExtractor* e) const { AMediaExtractor_delete(e); } };
struct CodecDel { void operator()(AMediaCodec* c) const { AMediaCodec_stop(c); AMediaCodec_delete(c); } };
struct FormatDel { void operator()(AMediaFormat* f) const { AMediaFormat_delete(f); } };

void appendFrames(std::vector<float>& dst, const uint8_t* data, size_t bytes, int32_t enc, int32_t ch) {
    if (ch <= 0) return;
    const size_t sampleBytes = enc == kPcmFloat ? 4 : 2;
    const size_t frames = bytes / (sampleBytes * ch);
    const size_t base = dst.size();
    dst.resize(base + frames * 2);
    float* out = dst.data() + base;
    for (size_t f = 0; f < frames; ++f) {
        float l, r;
        if (enc == kPcmFloat) {
            const float* s = reinterpret_cast<const float*>(data) + f * ch;
            l = s[0];
            r = ch > 1 ? s[1] : s[0];
        } else {
            const int16_t* s = reinterpret_cast<const int16_t*>(data) + f * ch;
            l = s[0] / 32768.f;
            r = (ch > 1 ? s[1] : s[0]) / 32768.f;
        }
        out[2 * f] = l;
        out[2 * f + 1] = r;
    }
}
}  // namespace

Track* decodeToTrack(int fd, int64_t offset, int64_t length, int32_t targetRate,
                     std::atomic<float>* progress, const std::atomic<bool>* cancel, int32_t* err) {
    auto fail = [err](int32_t e) -> Track* { if (err) *err = e; return nullptr; };
    if (progress) progress->store(0.f);

    std::unique_ptr<AMediaExtractor, ExtractorDel> ex(AMediaExtractor_new());
    if (AMediaExtractor_setDataSourceFd(ex.get(), fd, offset, length) != AMEDIA_OK) return fail(kDecodeNoSource);

    int track = -1;
    std::unique_ptr<AMediaFormat, FormatDel> fmt;
    const char* mime = nullptr;
    for (size_t i = 0; i < AMediaExtractor_getTrackCount(ex.get()); ++i) {
        std::unique_ptr<AMediaFormat, FormatDel> f(AMediaExtractor_getTrackFormat(ex.get(), i));
        const char* m = nullptr;
        if (AMediaFormat_getString(f.get(), AMEDIAFORMAT_KEY_MIME, &m) && m && std::strncmp(m, "audio/", 6) == 0) {
            track = static_cast<int>(i);
            fmt = std::move(f);
            mime = m;
            break;
        }
    }
    if (track < 0) return fail(kDecodeNoAudio);
    AMediaExtractor_selectTrack(ex.get(), static_cast<size_t>(track));

    int32_t rate = 44100, ch = 2, enc = kPcm16;
    int64_t durationUs = 0;
    AMediaFormat_getInt32(fmt.get(), AMEDIAFORMAT_KEY_SAMPLE_RATE, &rate);
    AMediaFormat_getInt32(fmt.get(), AMEDIAFORMAT_KEY_CHANNEL_COUNT, &ch);
    AMediaFormat_getInt64(fmt.get(), AMEDIAFORMAT_KEY_DURATION, &durationUs);

    std::unique_ptr<AMediaCodec, CodecDel> codec(AMediaCodec_createDecoderByType(mime));
    if (!codec) return fail(kDecodeNoCodec);
    // Ask for float output; decoders that can't do it give 16-bit, which we handle too.
    AMediaFormat_setInt32(fmt.get(), AMEDIAFORMAT_KEY_PCM_ENCODING, kPcmFloat);
    if (AMediaCodec_configure(codec.get(), fmt.get(), nullptr, nullptr, 0) != AMEDIA_OK ||
        AMediaCodec_start(codec.get()) != AMEDIA_OK) {
        return fail(kDecodeCodecFailed);
    }
    {
        std::unique_ptr<AMediaFormat, FormatDel> outFmt(AMediaCodec_getOutputFormat(codec.get()));
        if (outFmt) {
            AMediaFormat_getInt32(outFmt.get(), AMEDIAFORMAT_KEY_PCM_ENCODING, &enc);
            AMediaFormat_getInt32(outFmt.get(), AMEDIAFORMAT_KEY_SAMPLE_RATE, &rate);
            AMediaFormat_getInt32(outFmt.get(), AMEDIAFORMAT_KEY_CHANNEL_COUNT, &ch);
        }
    }

    std::vector<float> pcm;
    if (durationUs > 0) pcm.reserve(static_cast<size_t>((durationUs / 1e6 + 1.0) * rate) * 2);

    bool inputDone = false, outputDone = false;
    int idle = 0;
    while (!outputDone) {
        if (cancel && cancel->load(std::memory_order_relaxed)) return fail(kDecodeCancelled);
        if (!inputDone) {
            const ssize_t in = AMediaCodec_dequeueInputBuffer(codec.get(), 5000);
            if (in >= 0) {
                size_t cap = 0;
                uint8_t* buf = AMediaCodec_getInputBuffer(codec.get(), static_cast<size_t>(in), &cap);
                const ssize_t n = buf ? AMediaExtractor_readSampleData(ex.get(), buf, cap) : -1;
                if (n < 0) {
                    AMediaCodec_queueInputBuffer(codec.get(), static_cast<size_t>(in), 0, 0, 0,
                                                 AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM);
                    inputDone = true;
                } else {
                    const int64_t pts = AMediaExtractor_getSampleTime(ex.get());
                    AMediaCodec_queueInputBuffer(codec.get(), static_cast<size_t>(in), 0, static_cast<size_t>(n),
                                                 pts < 0 ? 0 : static_cast<uint64_t>(pts), 0);
                    AMediaExtractor_advance(ex.get());
                    if (progress && durationUs > 0) progress->store(0.9f * std::min(1.f, static_cast<float>(pts) / durationUs));
                }
            }
        }
        AMediaCodecBufferInfo info{};
        const ssize_t out = AMediaCodec_dequeueOutputBuffer(codec.get(), &info, 5000);
        if (out >= 0) {
            idle = 0;
            size_t size = 0;
            const uint8_t* data = AMediaCodec_getOutputBuffer(codec.get(), static_cast<size_t>(out), &size);
            if (data && info.size > 0) appendFrames(pcm, data + info.offset, static_cast<size_t>(info.size), enc, ch);
            AMediaCodec_releaseOutputBuffer(codec.get(), static_cast<size_t>(out), false);
            if (info.flags & AMEDIACODEC_BUFFER_FLAG_END_OF_STREAM) outputDone = true;
        } else if (out == AMEDIACODEC_INFO_OUTPUT_FORMAT_CHANGED) {
            std::unique_ptr<AMediaFormat, FormatDel> f(AMediaCodec_getOutputFormat(codec.get()));
            AMediaFormat_getInt32(f.get(), AMEDIAFORMAT_KEY_PCM_ENCODING, &enc);
            AMediaFormat_getInt32(f.get(), AMEDIAFORMAT_KEY_SAMPLE_RATE, &rate);
            AMediaFormat_getInt32(f.get(), AMEDIAFORMAT_KEY_CHANNEL_COUNT, &ch);
            LOGI("output format: rate=%d ch=%d enc=%d", rate, ch, enc);
        } else if (out == AMEDIACODEC_INFO_TRY_AGAIN_LATER) {
            if (inputDone && ++idle > 400) break;  // 2 s without output after EOS: give up, keep what we have
        } else if (out != AMEDIACODEC_INFO_OUTPUT_BUFFERS_CHANGED) {
            LOGW("dequeueOutputBuffer error %zd", out);
            return fail(kDecodeCodecFailed);
        }
    }
    codec.reset();
    ex.reset();

    const int64_t frames = static_cast<int64_t>(pcm.size() / 2);
    if (frames == 0) return fail(kDecodeEmpty);

    auto* t = new Track();
    if (targetRate > 0 && targetRate != rate) {
        std::atomic<float>* p = progress;
        float rp = 0.f;
        t->frames = resampleStereo(pcm.data(), frames, rate, targetRate, t->pcm, &rp);
        t->sampleRate = targetRate;
        if (p) p->store(0.97f);
    } else {
        t->pcm = std::move(pcm);
        t->frames = frames;
        t->sampleRate = rate;
    }
    t->buildWaveform();
    if (progress) progress->store(1.f);
    if (err) *err = kDecodeOk;
    LOGI("decoded %lld frames at %d Hz (source %d Hz, %d ch, enc %d)", static_cast<long long>(t->frames),
         t->sampleRate, rate, ch, enc);
    return t;
}

}  // namespace aux
