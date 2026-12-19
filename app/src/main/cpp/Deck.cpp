#include "Deck.h"

#include <cmath>
#include <cstring>

namespace aux {

namespace {
constexpr int kFeed = 256;        // frames fed to SoundTouch at a time
constexpr int kPrimeFrames = 4096; // audio fed before the target position when key lock starts
constexpr double kScratchTau = 0.02;  // s, how quickly the playhead follows the platter
constexpr double kBendTau = 0.06;     // s, pitch-bend smoothing
constexpr double kBendPerRevPerSec = 0.10;  // one jog revolution per second = +10 % speed
constexpr double kSearchMultiplier = 8.0;

inline float hermite(float xm1, float x0, float x1, float x2, float t) {
    const float c = (x1 - xm1) * 0.5f;
    const float v = x0 - x1;
    const float w = c + v;
    const float a = w + v + (x2 - x0) * 0.5f;
    const float b = w + a;
    return ((((a * t) - b) * t + c) * t + x0);
}
}  // namespace

Deck::Deck() { setSampleRate(44100); }

void Deck::setSampleRate(int32_t sr) {
    sr_ = sr > 0 ? sr : 44100;
    st_.setChannels(2);
    st_.setSampleRate(static_cast<uint>(sr_));
    st_.setSetting(SETTING_USE_QUICKSEEK, 1);
    st_.setRate(1.0);
    st_.setTempo(1.0);
    // Warm up so SoundTouch's internal buffers reach their working size here, not in the callback.
    std::memset(feed_, 0, sizeof(feed_));
    for (int i = 0; i < 64; ++i) {
        st_.putSamples(feed_, kFeed);
        st_.receiveSamples(tmp_, kMaxBlock);
    }
    st_.clear();
    stActive_ = false;
    stTempo_ = 1.0;
    calibrateStretch();
    srRatio_ = track_ ? static_cast<double>(track_->sampleRate) / sr_ : 1.0;
    st_.setRate(srRatio_);
}

void Deck::calibrateStretch() {
    // A short 1 kHz burst at a known frame, played key-locked at tempo 1 from a cue point
    // shortly before it. Where it comes out tells us how far off priming and the position
    // estimate are. WSOLA picks its splice points from the content, so this is good to a few ms.
    Track probe;
    probe.sampleRate = sr_;
    probe.frames = 3 * static_cast<int64_t>(sr_);
    probe.pcm.assign(static_cast<size_t>(probe.frames) * 2, 0.f);
    const int64_t burst = sr_;
    for (int64_t i = 0; i < sr_ / 100; ++i) {
        const float v = 0.9f * static_cast<float>(std::sin(2.0 * M_PI * 1000.0 * i / sr_));
        probe.pcm[(burst + i) * 2] = probe.pcm[(burst + i) * 2 + 1] = v;
    }
    Track* saved = track_;
    const double savedRatio = srRatio_;
    track_ = &probe;
    srRatio_ = 1.0;
    st_.setRate(1.0);
    stLatency_ = stStart_ = stOffset_ = 0;

    // 1) how much input sits unprocessed after priming
    pos_ = 0;
    primeStretch(1.0);
    stLatency_ = st_.numUnprocessedSamples();

    // 2) prime 2000 frames before the burst and find it in the output
    const double target = static_cast<double>(burst - 2000);
    pos_ = target;
    primeStretch(1.0);
    int64_t out = 0;
    for (int b = 0; b < 100; ++b) {
        renderStretched(tmp_, kMaxBlock, 1.0);
        int found = -1;
        for (int i = 0; i < kMaxBlock; ++i)
            if (std::fabs(tmp_[2 * i]) > 0.2f) { found = i; break; }
        if (found >= 0) {
            const double heardStart = static_cast<double>(burst) - (out + found);  // input frame of output 0
            stStart_ = heardStart - target;
            const double heardEnd = static_cast<double>(burst) + (kMaxBlock - found);
            stOffset_ = pos_ - heardEnd;  // pos_ already has stOffset_ = 0 subtracted
            break;
        }
        out += kMaxBlock;
    }
    st_.clear();
    stActive_ = false;
    track_ = saved;
    srRatio_ = savedRatio;
    pos_ = 0;
}

Track* Deck::load(Track* t, int64_t id) {
    Track* old = track_;
    track_ = t;
    trackId_ = t ? id : 0;
    pos_ = cue_ = scratchTarget_ = 0;
    playing_ = previewing_ = atEnd_ = false;
    scratching_ = false;
    bend_ = lastRate_ = 0;
    bendTicks_ = 0;
    xfRemain_ = 0;  // the old track is going away: no crossfade from it
    stActive_ = false;
    st_.clear();
    const double ratio = t ? static_cast<double>(t->sampleRate) / sr_ : 1.0;
    if (ratio != srRatio_) {
        srRatio_ = ratio;
        st_.setRate(srRatio_);
    }
    return old;
}

void Deck::discontinuity() {
    xfPos_ = pos_;
    xfRate_ = (moving() || scratching_) ? lastRate_ : 0.0;
    xfRemain_ = kXfade;
}

void Deck::leaveStretch() {
    if (!stActive_) return;
    stActive_ = false;
    st_.clear();
}

void Deck::playPress() {
    if (!track_) return;
    if (previewing_) {  // CUE held, then PLAY: keep playing after CUE is released
        previewing_ = false;
        playing_ = true;
        return;
    }
    discontinuity();
    if (playing_) {
        playing_ = false;
        leaveStretch();
    } else {
        if (atEnd_ || pos_ >= track_->frames) { pos_ = 0; atEnd_ = false; }
        playing_ = true;
    }
}

void Deck::cueDown() {
    if (!track_) return;
    if (playing_) {  // back to the cue point and pause
        discontinuity();
        playing_ = false;
        leaveStretch();
        pos_ = cue_;
        return;
    }
    if (previewing_) return;
    if (std::fabs(pos_ - cue_) > 1.0) {  // paused somewhere else: set the cue here
        cue_ = pos_;
        return;
    }
    discontinuity();
    previewing_ = true;  // paused at the cue point: play while held
}

void Deck::cueUp() {
    if (!previewing_) return;
    discontinuity();
    previewing_ = false;
    leaveStretch();
    pos_ = cue_;
}

void Deck::toStart() {
    if (!track_) return;
    discontinuity();
    previewing_ = false;
    leaveStretch();
    pos_ = 0;
    scratchTarget_ = 0;
    atEnd_ = false;
}

void Deck::seekFraction(double f) {
    if (!track_) return;
    if (f < 0) f = 0;
    if (f > 1) f = 1;
    discontinuity();
    leaveStretch();
    pos_ = f * static_cast<double>(track_->frames);
    scratchTarget_ = pos_;
    atEnd_ = false;
}

void Deck::jogTouch(bool on, bool vinylMode) {
    touched_ = on;
    if (on && vinylMode && track_) {
        leaveStretch();
        scratching_ = true;
        scratchTarget_ = pos_;
    } else if (!on && scratching_) {
        scratching_ = false;
    }
}

void Deck::jogTicks(int32_t ticks, JogKind kind, bool vinylMode) {
    (void)vinylMode;
    if (!track_ || ticks == 0) return;
    const double fpt = track_->sampleRate * kSecondsPerRev / kTicksPerRev;  // track frames per tick
    const double len = static_cast<double>(track_->frames);
    if (kind == JogKind::Search) {
        discontinuity();
        leaveStretch();
        pos_ += ticks * fpt * kSearchMultiplier;
        if (pos_ < 0) pos_ = 0;
        if (pos_ > len) pos_ = len;
        scratchTarget_ = pos_;
        return;
    }
    if (scratching_ && kind == JogKind::Top) {
        scratchTarget_ += ticks * fpt;
        if (scratchTarget_ < 0) scratchTarget_ = 0;
        if (scratchTarget_ > len) scratchTarget_ = len;
        return;
    }
    if (moving()) {
        bendTicks_ += ticks;
        return;
    }
    if (!scratching_) {  // paused: the jog nudges the playhead (find the cue point by hand)
        pos_ += ticks * fpt;
        if (pos_ < 0) pos_ = 0;
        if (pos_ > len) pos_ = len;
    }
}

void Deck::readFrame(double p, float& l, float& r) const {
    const double fl = std::floor(p);
    const int64_t i = static_cast<int64_t>(fl);
    const float t = static_cast<float>(p - fl);
    float l0, r0, l1, r1, l2, r2, l3, r3;
    track_->frame(i - 1, l0, r0);
    track_->frame(i, l1, r1);
    track_->frame(i + 1, l2, r2);
    track_->frame(i + 2, l3, r3);
    l = hermite(l0, l1, l2, l3, t);
    r = hermite(r0, r1, r2, r3, t);
}

void Deck::renderDirect(float* out, int n, double r0, double r1) {
    const bool audible = moving() || scratching_;
    for (int i = 0; i < n; ++i) {
        const double r = r0 + (r1 - r0) * (i + 1) / n;
        float l = 0.f, rr = 0.f;
        if (audible) {
            readFrame(pos_, l, rr);
            if (scratching_) {  // fade out a still platter instead of holding a DC level
                const float g = static_cast<float>(std::fmin(1.0, std::fabs(r) * 50.0));
                l *= g;
                rr *= g;
            }
            pos_ += r;
        }
        out[2 * i] = l;
        out[2 * i + 1] = rr;
    }
}

void Deck::primeStretch(double tempo) {
    st_.clear();
    st_.setTempo(tempo);
    stTempo_ = tempo;
    const double target = pos_;
    // Aim earlier by the calibrated start offset so the first frame heard is the target.
    const double aim = target - stStart_;
    stIn_ = std::floor(aim) - kPrimeFrames;
    const double end = aim + stLatency_;
    while (stIn_ < end) {
        const int64_t base = static_cast<int64_t>(stIn_);
        for (int k = 0; k < kFeed; ++k) track_->frame(base + k, feed_[2 * k], feed_[2 * k + 1]);
        st_.putSamples(feed_, kFeed);
        stIn_ += kFeed;
    }
    st_.receiveSamples(st_.numSamples());  // discard: we only wanted the pipeline full
    pos_ = target;
    stActive_ = true;
}

void Deck::renderStretched(float* out, int n, double tempo) {
    if (!stActive_) primeStretch(tempo);
    if (std::fabs(tempo - stTempo_) > 1e-6) {
        st_.setTempo(tempo);
        stTempo_ = tempo;
    }
    while (st_.numSamples() < static_cast<uint>(n)) {
        const int64_t base = static_cast<int64_t>(stIn_);
        for (int k = 0; k < kFeed; ++k) track_->frame(base + k, feed_[2 * k], feed_[2 * k + 1]);
        st_.putSamples(feed_, kFeed);
        stIn_ += kFeed;
    }
    const uint got = st_.receiveSamples(out, static_cast<uint>(n));
    for (int i = static_cast<int>(got); i < n; ++i) out[2 * i] = out[2 * i + 1] = 0.f;
    pos_ = stIn_ - st_.numUnprocessedSamples() - st_.numSamples() * tempo * srRatio_ - stOffset_;
}

void Deck::render(float* out, int n, double tempo, bool keyLock) {
    if (n > kMaxBlock) n = kMaxBlock;
    if (!track_) {
        std::memset(out, 0, sizeof(float) * 2 * n);
        return;
    }
    const double dt = static_cast<double>(n) / sr_;
    const double bendTarget = bendTicks_ / dt / kTicksPerRev * kBendPerRevPerSec;
    bendTicks_ = 0;
    bend_ += (1.0 - std::exp(-dt / kBendTau)) * (bendTarget - bend_);
    if (bend_ > 0.9) bend_ = 0.9;
    if (bend_ < -0.9) bend_ = -0.9;

    // Remember where the crossfade tail reads from before the new audio moves the playhead.
    if (scratching_) {
        leaveStretch();
        double r1 = (scratchTarget_ - pos_) / (kScratchTau * sr_);
        if (r1 > 8) r1 = 8;
        if (r1 < -8) r1 = -8;
        renderDirect(out, n, lastRate_, r1);
        lastRate_ = r1;
    } else if (moving()) {
        const double r = tempo * (1.0 + bend_);
        if (keyLock && r > 0.25 && r < 4.0) {
            renderStretched(out, n, r);
            lastRate_ = r * srRatio_;
        } else {
            leaveStretch();
            const double r1 = r * srRatio_;
            renderDirect(out, n, lastRate_, r1);
            lastRate_ = r1;
        }
    } else {
        leaveStretch();
        bend_ = 0;
        std::memset(out, 0, sizeof(float) * 2 * n);
        lastRate_ = 0;
    }

    // Declick: crossfade from the audio as it would have continued before the jump.
    if (xfRemain_ > 0) {
        for (int i = 0; i < n && xfRemain_ > 0; ++i, --xfRemain_) {
            const float w = static_cast<float>(xfRemain_) / kXfade;
            float ol = 0.f, orr = 0.f;
            if (xfRate_ != 0.0) {
                readFrame(xfPos_, ol, orr);
                xfPos_ += xfRate_;
            }
            out[2 * i] = out[2 * i] * (1.f - w) + ol * w;
            out[2 * i + 1] = out[2 * i + 1] * (1.f - w) + orr * w;
        }
    }

    const double len = static_cast<double>(track_->frames);
    if (pos_ >= len && (playing_ || previewing_)) {
        playing_ = previewing_ = false;
        atEnd_ = true;
        leaveStretch();
    }
    if (pos_ > len) pos_ = len;
    if (pos_ < 0) pos_ = 0;
}

void Deck::publish(DeckState& s) const {
    s.posFrames.store(pos_, std::memory_order_relaxed);
    s.cueFrames.store(cue_, std::memory_order_relaxed);
    s.trackFrames.store(track_ ? track_->frames : 0, std::memory_order_relaxed);
    s.trackRate.store(track_ ? track_->sampleRate : 0, std::memory_order_relaxed);
    s.trackId.store(trackId_, std::memory_order_relaxed);
    s.rate.store(static_cast<float>(srRatio_ != 0 ? lastRate_ / srRatio_ : 0), std::memory_order_relaxed);
    s.playing.store(playing_, std::memory_order_relaxed);
    s.previewing.store(previewing_, std::memory_order_relaxed);
    s.scratching.store(scratching_, std::memory_order_relaxed);
    s.keyLockActive.store(stActive_, std::memory_order_relaxed);
}

}  // namespace aux
