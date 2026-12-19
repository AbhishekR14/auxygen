#include "Resampler.h"

#include <algorithm>

namespace aux {

namespace {
constexpr int kHalfTaps = 32;   // zero crossings on each side
constexpr int kPhases = 512;    // table resolution between input samples

double besselI0(double x) {
    double sum = 1, term = 1;
    for (int k = 1; k < 30; ++k) {
        term *= (x / (2 * k)) * (x / (2 * k));
        sum += term;
    }
    return sum;
}
}  // namespace

int64_t resampleStereo(const float* in, int64_t inFrames, int32_t inRate, int32_t outRate,
                       std::vector<float>& out, float* progress) {
    if (inFrames <= 0 || inRate <= 0 || outRate <= 0) {
        out.clear();
        return 0;
    }
    if (inRate == outRate) {
        out.assign(in, in + inFrames * 2);
        if (progress) *progress = 1.f;
        return inFrames;
    }
    const double step = static_cast<double>(inRate) / outRate;  // input frames per output frame
    // Low-pass at the lower Nyquist (with a little guard band) to avoid aliasing on downsampling.
    const double cutoff = std::min(1.0, 1.0 / step) * 0.91;  // 20 kHz when going to 44.1 kHz
    const double beta = 9.0;  // Kaiser window, ~-90 dB stop band
    const double i0b = besselI0(beta);
    const int width = static_cast<int>(std::ceil(kHalfTaps / cutoff));  // taps per side in input samples

    // Kernel table: (kPhases + 1) rows x (2 * width) taps.
    const int taps = 2 * width;
    std::vector<float> table(static_cast<size_t>(kPhases + 1) * taps);
    for (int ph = 0; ph <= kPhases; ++ph) {
        const double frac = static_cast<double>(ph) / kPhases;
        double norm = 0;
        for (int k = 0; k < taps; ++k) {
            const double x = (k - width + 1) - frac;  // distance from the output point
            const double sx = x * cutoff;
            const double sinc = std::fabs(sx) < 1e-9 ? 1.0 : std::sin(M_PI * sx) / (M_PI * sx);
            const double r = x / width;
            const double win = std::fabs(r) >= 1.0 ? 0.0 : besselI0(beta * std::sqrt(1.0 - r * r)) / i0b;
            const double v = sinc * win;
            table[static_cast<size_t>(ph) * taps + k] = static_cast<float>(v);
            norm += v;
        }
        for (int k = 0; k < taps; ++k) table[static_cast<size_t>(ph) * taps + k] /= static_cast<float>(norm);
    }

    const int64_t outFrames = inFrames * outRate / inRate;
    out.assign(static_cast<size_t>(outFrames) * 2, 0.f);
    for (int64_t o = 0; o < outFrames; ++o) {
        const double pos = o * step;
        const int64_t base = static_cast<int64_t>(std::floor(pos));
        const double frac = pos - base;
        const double fph = frac * kPhases;
        const int ph = static_cast<int>(fph);
        const float t = static_cast<float>(fph - ph);
        const float* k0 = &table[static_cast<size_t>(ph) * taps];
        const float* k1 = k0 + taps;
        float l = 0, r = 0;
        const int64_t first = base - width + 1;
        for (int k = 0; k < taps; ++k) {
            const int64_t i = first + k;
            if (i < 0 || i >= inFrames) continue;
            const float w = k0[k] + (k1[k] - k0[k]) * t;
            l += in[i * 2] * w;
            r += in[i * 2 + 1] * w;
        }
        out[o * 2] = l;
        out[o * 2 + 1] = r;
        if (progress && (o & 0xFFFF) == 0) *progress = static_cast<float>(o) / outFrames;
    }
    if (progress) *progress = 1.f;
    return outFrames;
}

}  // namespace aux
