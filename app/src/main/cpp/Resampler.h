#pragma once
// Sample-rate conversion.
//  * resampleStereo(): offline, windowed-sinc, used once per track at load time so the
//    deck plays at the engine's rate (the Inpulse runs at 44.1 kHz, files are often 48 kHz).
//  * StreamResampler + DriftControl: real-time, for sending the master mix through a ring
//    buffer to a second device (phone speaker / Bluetooth) whose clock and rate differ.
// No Android deps: unit-tested on the host.
#include <cmath>
#include <cstdint>
#include <vector>

namespace aux {

// Interleaved stereo in -> interleaved stereo out at outRate. `progress` (optional) is set
// to 0..1 as it goes. Returns the number of output frames.
int64_t resampleStereo(const float* in, int64_t inFrames, int32_t inRate, int32_t outRate,
                       std::vector<float>& out, float* progress = nullptr);

// Real-time variable-ratio resampler (4-point Hermite). `ratio` = input frames consumed per
// output frame. Input comes from pop(float* lr) which returns false when nothing is available.
class StreamResampler {
public:
    template <typename Pop>
    int process(float* out, int n, double ratio, Pop&& pop) {
        int produced = 0;
        for (int i = 0; i < n; ++i) {
            while (frac_ >= 1.0) {
                float lr[2];
                if (!pop(lr)) {  // underrun: hold silence for the rest of this block
                    for (; i < n; ++i) out[2 * i] = out[2 * i + 1] = 0.f;
                    underruns_++;
                    return produced;
                }
                for (int c = 0; c < 2; ++c) {
                    h_[c][0] = h_[c][1];
                    h_[c][1] = h_[c][2];
                    h_[c][2] = h_[c][3];
                    h_[c][3] = lr[c];
                }
                frac_ -= 1.0;
            }
            const float t = static_cast<float>(frac_);
            for (int c = 0; c < 2; ++c) out[2 * i + c] = hermite(h_[c][0], h_[c][1], h_[c][2], h_[c][3], t);
            frac_ += ratio;
            ++produced;
        }
        return produced;
    }

    void reset() {
        frac_ = 1.0;
        for (auto& ch : h_)
            for (float& v : ch) v = 0.f;
    }
    int64_t underruns() const { return underruns_; }

private:
    static inline float hermite(float xm1, float x0, float x1, float x2, float t) {
        const float c = (x1 - xm1) * 0.5f;
        const float v = x0 - x1;
        const float w = c + v;
        const float a = w + v + (x2 - x0) * 0.5f;
        const float b = w + a;
        return ((((a * t) - b) * t + c) * t + x0);
    }
    double frac_ = 1.0;
    float h_[2][4]{};
    int64_t underruns_ = 0;
};

// Keeps a ring buffer's fill level at a target by nudging the consumer's resampling ratio.
// Absorbs the nominal rate difference and clock drift between two devices without clicks.
class DriftControl {
public:
    void configure(double inRate, double outRate, double targetFill) {
        nominal_ = inRate / outRate;
        target_ = targetFill;
        avg_ = targetFill;
    }
    // Call once per consumer callback with the current fill (frames) and the callback size.
    // Proportional only: the drift between two crystals is < 0.1 %, so the steady-state fill
    // error (drift / gain) stays within a few percent of the target, and nothing winds up.
    double ratio(double fill, int frames, double outRate) {
        const double dt = frames / outRate;
        avg_ += (1.0 - std::exp(-dt / 0.5)) * (fill - avg_);  // 0.5 s average: bursts cancel out
        const double e = (avg_ - target_) / target_;          // >0: too full, read faster
        double adj = 0.01 * e;
        if (adj > 0.005) adj = 0.005;    // at most 0.5 % (about 9 cents, inaudible)
        if (adj < -0.005) adj = -0.005;
        return nominal_ * (1.0 + adj);
    }
    // Frames to drop so the consumer starts at the target fill instead of with a backlog.
    int64_t excess(double fill) const { return fill > target_ ? static_cast<int64_t>(fill - target_) : 0; }
    double averageFill() const { return avg_; }

private:
    double nominal_ = 1.0, target_ = 1024, avg_ = 1024;
};

}  // namespace aux
