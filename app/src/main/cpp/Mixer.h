#pragma once
// Channel strip (GAIN, 2-band EQ, one-knob FILTER, channel fader) and master limiter.
// Matches the Inpulse 200 MK2 mixer: HIGH and LOW only, no MID. Audio thread only.
#include <cmath>

#include "dsp/Svf.h"

namespace aux {

// Knob conversions (0..1 knob position -> linear gain). Exposed for tests.
namespace knob {
// GAIN: -12 dB .. 0 dB (centre) .. +12 dB
inline float gain(float x) { return std::pow(10.f, (x - 0.5f) * 24.f / 20.f); }
// EQ band: full kill at 0, unity at the centre (with a small dead zone), +6 dB at 1.
inline float eq(float x) {
    if (std::fabs(x - 0.5f) < 0.02f) return 1.f;
    if (x < 0.5f) {
        if (x < 0.02f) return 0.f;
        const float t = x / 0.5f;
        return t * t;
    }
    return 1.f + (x - 0.5f) * 2.f;  // 1 .. 2
}
// Channel fader: squared curve, 0 at the bottom.
inline float fader(float x) { return x <= 0.f ? 0.f : (x >= 1.f ? 1.f : x * x); }
}  // namespace knob

enum class XfCurve : int { Smooth = 0, Sharp = 1 };

// Crossfader gains for deck A (left) and B (right); c = 0 (full A) .. 1 (full B).
inline void crossfaderGains(float c, XfCurve curve, float& a, float& b) {
    if (c < 0.f) c = 0.f;
    if (c > 1.f) c = 1.f;
    if (curve == XfCurve::Sharp) {
        // Scratch curve: both fully open except the last 4 % at each end.
        a = c > 0.96f ? (1.f - c) / 0.04f : 1.f;
        b = c < 0.04f ? c / 0.04f : 1.f;
    } else {
        // Full volume for both at the centre, constant-power fade from the centre to each end.
        a = std::fmin(1.f, 1.41421356f * std::cos(c * static_cast<float>(M_PI) * 0.5f));
        b = std::fmin(1.f, 1.41421356f * std::sin(c * static_cast<float>(M_PI) * 0.5f));
    }
}

// Linkwitz-Riley 4th-order crossover: two cascaded Butterworth SVF stages per side.
// low + high is an allpass (flat magnitude), and each side falls at 24 dB/octave, which is
// what makes a full EQ kill actually silent.
struct Lr4Split {
    SvfState a, lo2, hi2;
    inline void tick(const SvfCoeffs& k, float x, float& lo, float& hi) {
        float hp1;
        const float lp1 = a.tick(k, x, nullptr, &hp1);
        lo = lo2.tick(k, lp1);
        hi2.tick(k, hp1, nullptr, &hi);
    }
    void reset() { a.reset(); lo2.reset(); hi2.reset(); }
};

class ChannelStrip {
public:
    static constexpr float kLowHz = 220.f;
    static constexpr float kHighHz = 2200.f;

    void setSampleRate(float sr) {
        sr_ = sr;
        loC_.set(kLowHz, 0.70710678f, sr);
        hiC_.set(kHighHz, 0.70710678f, sr);
        reset();
    }

    void reset() {
        for (auto& s : split1_) s.reset();
        for (auto& s : split2_) s.reset();
        for (auto& s : lowAp_) s.reset();
        for (auto& s : flt_) s.reset();
    }

    // In-place on interleaved stereo. Targets are knob positions 0..1. Returns the peak after
    // the strip (pre-fader) for the channel meter.
    float process(float* buf, int n, float gainK, float eqLowK, float eqHighK, float filterK) {
        const float gT = knob::gain(gainK), loT = knob::eq(eqLowK), hiT = knob::eq(eqHighK);
        float peak = 0.f;
        constexpr int kSub = 32;  // coefficients update every 32 frames
        for (int start = 0; start < n; start += kSub) {
            const int m = (n - start) < kSub ? (n - start) : kSub;
            // Smooth toward the targets (~5 ms) so knob moves don't zipper.
            const float a = 1.f - std::exp(-static_cast<float>(m) / (0.005f * sr_));
            const float g0 = g_, lo0 = lo_g_, hi0 = hi_g_;
            g_ += a * (gT - g_);
            lo_g_ += a * (loT - lo_g_);
            hi_g_ += a * (hiT - hi_g_);
            filt_ += a * (filterK - filt_);

            // FILTER: centre = off; left = low-pass sweeping down, right = high-pass sweeping up.
            const float d = filt_ - 0.5f;
            const float ad = std::fabs(d);
            const float wet = ad < 0.02f ? 0.f : std::fmin(1.f, (ad - 0.02f) / 0.05f);
            const bool lowPass = d < 0.f;
            if (wet > 0.f) {
                const float t = std::fmin(1.f, (ad - 0.02f) / 0.48f);
                const float fc = lowPass ? 20000.f * std::pow(80.f / 20000.f, t) : 20.f * std::pow(8000.f / 20.f, t);
                fltC_.set(fc, 0.9f, sr_);
            }
            for (int i = 0; i < m; ++i) {
                const float frac = static_cast<float>(i + 1) / m;
                const float g = g0 + (g_ - g0) * frac;
                const float gl = lo0 + (lo_g_ - lo0) * frac;
                const float gh = hi0 + (hi_g_ - hi0) * frac;
                float* f = buf + 2 * (start + i);
                for (int c = 0; c < 2; ++c) {
                    const float x = f[c] * g;
                    // 2-band EQ as a 3-way LR4 crossover with the mid band fixed:
                    // low = LP(f1) * AP(f2), mid = HP(f1) * LP(f2), high = HP(f1) * HP(f2).
                    // The sum is an allpass, so the strip is flat with both knobs centred.
                    float low, rest, mid, high, l1, l2;
                    split1_[c].tick(loC_, x, low, rest);
                    split2_[c].tick(hiC_, rest, mid, high);
                    lowAp_[c].tick(hiC_, low, l1, l2);  // phase-align the lows with the mid/high split
                    float y = gl * (l1 + l2) + mid + gh * high;
                    if (wet > 0.f) {
                        float hp;
                        const float lp = flt_[c].tick(fltC_, y, nullptr, &hp);
                        y = y * (1.f - wet) + (lowPass ? lp : hp) * wet;
                    } else {
                        flt_[c].tick(fltC_, y);  // keep the state warm, no jump when it engages
                    }
                    f[c] = y;
                    const float ay = std::fabs(y);
                    if (ay > peak) peak = ay;
                }
            }
        }
        return peak;
    }

private:
    float sr_ = 44100.f;
    SvfCoeffs loC_, hiC_, fltC_;
    Lr4Split split1_[2], split2_[2], lowAp_[2];
    SvfState flt_[2];
    float g_ = 1.f, lo_g_ = 1.f, hi_g_ = 1.f, filt_ = 0.5f;
};

// Peak limiter on the master: instant attack, ~150 ms release, ceiling -0.5 dBFS.
class Limiter {
public:
    void setSampleRate(float sr) { rel_ = 1.f - std::exp(-1.f / (0.15f * sr)); }
    // Returns the smallest gain applied in this block (1 = no limiting).
    float process(float* buf, int n) {
        float minG = 1.f;
        for (int i = 0; i < n; ++i) {
            float& l = buf[2 * i];
            float& r = buf[2 * i + 1];
            const float p = std::fmax(std::fabs(l), std::fabs(r));
            g_ += (1.f - g_) * rel_;
            if (p * g_ > kCeil) g_ = kCeil / p;
            l *= g_;
            r *= g_;
            if (g_ < minG) minG = g_;
        }
        return minG;
    }

private:
    static constexpr float kCeil = 0.944f;
    float g_ = 1.f, rel_ = 0.0001f;
};

}  // namespace aux
