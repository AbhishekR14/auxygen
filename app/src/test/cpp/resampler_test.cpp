// Host-side tests for the offline and real-time resamplers and the drift controller.
#include <cmath>
#include <cstdio>
#include <deque>
#include <vector>

#include "Resampler.h"

using namespace aux;

static int failures = 0;
#define CHECK(c) do { if (!(c)) { std::printf("FAIL %s:%d %s\n", __FILE__, __LINE__, #c); ++failures; } } while (0)
#define CHECK_NEAR(a, b, tol) do { double _a = (a), _b = (b); if (std::fabs(_a - _b) > (tol)) { \
    std::printf("FAIL %s:%d %s = %g, expected %g (+/- %g)\n", __FILE__, __LINE__, #a, _a, _b, (double)(tol)); ++failures; } } while (0)

static std::vector<float> sine(double hz, int sr, int frames, float amp = 0.5f) {
    std::vector<float> v(frames * 2);
    for (int i = 0; i < frames; ++i) v[i * 2] = v[i * 2 + 1] = amp * static_cast<float>(std::sin(2 * M_PI * hz * i / sr));
    return v;
}

// Amplitude of `hz` in the left channel (single-bin DFT over the middle of the signal).
static double toneLevel(const std::vector<float>& st, double hz, int sr) {
    const size_t n = st.size() / 2;
    const size_t a = n / 4, b = 3 * n / 4;
    double re = 0, im = 0;
    for (size_t i = a; i < b; ++i) {
        re += st[i * 2] * std::cos(2 * M_PI * hz * i / sr);
        im += st[i * 2] * std::sin(2 * M_PI * hz * i / sr);
    }
    return 2 * std::sqrt(re * re + im * im) / (b - a);
}

static void testOffline() {
    // 48 kHz -> 44.1 kHz keeps a 1 kHz tone at the same level and frequency
    auto in = sine(1000, 48000, 48000);
    std::vector<float> out;
    float progress = 0;
    const int64_t n = resampleStereo(in.data(), 48000, 48000, 44100, out, &progress);
    CHECK(n == 44100);
    CHECK(progress == 1.f);
    CHECK_NEAR(toneLevel(out, 1000, 44100), 0.5, 0.005);

    // A 23 kHz tone (above the 44.1 kHz Nyquist) must not alias down into the audible band.
    auto hi = sine(23000, 48000, 48000);
    resampleStereo(hi.data(), 48000, 48000, 44100, out);
    const double alias = toneLevel(out, 44100 - 23000, 44100);  // would appear at 21.1 kHz
    std::printf("  alias level of a 23 kHz tone: %.1f dB\n", 20 * std::log10(alias / 0.5 + 1e-12));
    CHECK(alias < 0.5 * 0.001);  // < -60 dB

    // Upsampling 22.05 -> 44.1 kHz
    auto lo = sine(440, 22050, 22050);
    resampleStereo(lo.data(), 22050, 22050, 44100, out);
    CHECK_NEAR(toneLevel(out, 440, 44100), 0.5, 0.005);

    // Same rate: plain copy
    resampleStereo(in.data(), 48000, 48000, 48000, out);
    CHECK(out == in);
}

// Producer at 44.1 kHz in bursts of 96 (the Inpulse stream), consumer at 48 kHz in bursts of
// 960 (a Bluetooth stream) with its clock 150 ppm fast. The fill must settle near the target
// and the consumer must not underrun after the start.
static void testDrift() {
    std::deque<float> ring;
    const double inRate = 44100, outRate = 48000 * 1.00015;
    const int inBurst = 96, outBurst = 960;
    const double target = 3000;
    DriftControl dc;
    dc.configure(44100, 48000, target);
    StreamResampler rs;
    double phaseIn = 0;
    double tIn = 0, tOut = 0;
    std::vector<float> out(outBurst * 2);
    int underrunsAfterStart = 0;
    double minFill = 1e9, maxFill = 0;
    double toneMeasured = 0;
    std::vector<float> lastOut;
    bool started = false;
    for (int step = 0; step < 200000; ++step) {
        // advance whichever device's next callback comes first
        const double nextIn = tIn + inBurst / inRate;
        const double nextOut = tOut + outBurst / outRate;
        if (nextIn <= nextOut) {
            tIn = nextIn;
            for (int i = 0; i < inBurst; ++i) {
                const float v = 0.5f * static_cast<float>(std::sin(phaseIn));
                phaseIn += 2 * M_PI * 1000 / 44100;
                ring.push_back(v);
                ring.push_back(v);
            }
        } else {
            tOut = nextOut;
            if (tOut < 0.2) continue;  // consumer starts once the ring has filled a bit
            if (!started) {  // like DjEngine: drop the backlog on the first callback
                for (int64_t k = dc.excess(ring.size() / 2.0); k > 0; --k) { ring.pop_front(); ring.pop_front(); }
                started = true;
            }
            const double fill = ring.size() / 2.0;
            const double ratio = dc.ratio(fill, outBurst, 48000);
            const int64_t before = rs.underruns();
            rs.process(out.data(), outBurst, ratio, [&](float* lr) {
                if (ring.size() < 2) return false;
                lr[0] = ring.front(); ring.pop_front();
                lr[1] = ring.front(); ring.pop_front();
                return true;
            });
            if (tOut > 2.0) {
                if (rs.underruns() != before) ++underrunsAfterStart;
                minFill = std::min(minFill, fill);
                maxFill = std::max(maxFill, fill);
            }
            if (tOut > 50) { lastOut.insert(lastOut.end(), out.begin(), out.end()); if (lastOut.size() > 48000 * 2) break; }
        }
    }
    toneMeasured = toneLevel(lastOut, 1000 * (48000 / 48000.0), 48000);
    std::printf("  drift: fill %.0f..%.0f (target %.0f), underruns after start: %d, avg %.0f\n",
                minFill, maxFill, target, underrunsAfterStart, dc.averageFill());
    CHECK(underrunsAfterStart == 0);
    CHECK_NEAR(dc.averageFill(), target, target * 0.15);
    CHECK(toneMeasured > 0.45);  // the 1 kHz tone survives intact
}

int main() {
    testOffline();
    testDrift();
    if (failures) { std::printf("%d resampler test(s) FAILED\n", failures); return 1; }
    std::printf("all Resampler tests passed\n");
    return 0;
}
