#pragma once
// Zero-delay-feedback state variable filter (Andrew Simper / Cytomic "SVF linear trap").
// Stays stable and click-free while its cutoff is modulated, which a DJ filter knob does
// constantly. Header-only, no allocation: safe for the audio callback and host tests.
#include <cmath>

namespace aux {

struct SvfCoeffs {
    float a1 = 1.f, a2 = 0.f, a3 = 0.f, k = 1.4142f;

    // fc in Hz, q > 0. fc is clamped below Nyquist.
    void set(float fc, float q, float sampleRate) {
        const float maxFc = 0.45f * sampleRate;
        if (fc > maxFc) fc = maxFc;
        if (fc < 10.f) fc = 10.f;
        const float g = std::tan(static_cast<float>(M_PI) * fc / sampleRate);
        k = 1.f / q;
        a1 = 1.f / (1.f + g * (g + k));
        a2 = g * a1;
        a3 = g * a2;
    }
};

// One channel of filter state.
struct SvfState {
    float ic1 = 0.f, ic2 = 0.f;

    // Returns low-pass; writes band-pass and high-pass if asked.
    inline float tick(const SvfCoeffs& c, float v0, float* bp = nullptr, float* hp = nullptr) {
        const float v3 = v0 - ic2;
        const float v1 = c.a1 * ic1 + c.a2 * v3;
        const float v2 = ic2 + c.a2 * ic1 + c.a3 * v3;
        ic1 = 2.f * v1 - ic1;
        ic2 = 2.f * v2 - ic2;
        if (bp) *bp = v1;
        if (hp) *hp = v0 - c.k * v1 - v2;
        return v2;
    }

    void reset() { ic1 = ic2 = 0.f; }
};

}  // namespace aux
