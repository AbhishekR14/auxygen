#pragma once
// A fully decoded track held in RAM: interleaved stereo float at `sampleRate`.
// Created by the decoder on a background thread, handed to a deck through the command
// queue, and deleted on a non-audio thread once the deck lets go of it (see retire queue).
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>

namespace aux {

struct Track {
    std::vector<float> pcm;   // L R L R ...
    int64_t frames = 0;
    int32_t sampleRate = 44100;
    // Waveform summary for the UI: per bin of kWaveBin frames, two bytes:
    // overall peak (0..255) and low-band peak (0..255), used for colouring.
    std::vector<uint8_t> wave;
    static constexpr int kWaveBin = 256;

    inline void frame(int64_t i, float& l, float& r) const {
        if (i < 0 || i >= frames) { l = r = 0.f; return; }
        l = pcm[static_cast<size_t>(i) * 2];
        r = pcm[static_cast<size_t>(i) * 2 + 1];
    }

    void buildWaveform();
};

inline void Track::buildWaveform() {
    const int64_t bins = (frames + kWaveBin - 1) / kWaveBin;
    wave.assign(static_cast<size_t>(bins) * 2, 0);
    // One-pole low-pass around 200 Hz picks out the bass for colouring.
    const float a = 1.f - static_cast<float>(std::exp(-2.0 * 3.14159265358979 * 200.0 / sampleRate));
    float lp = 0.f;
    for (int64_t b = 0; b < bins; ++b) {
        float peak = 0.f, low = 0.f;
        const int64_t end = std::min<int64_t>(frames, (b + 1) * kWaveBin);
        for (int64_t i = b * kWaveBin; i < end; ++i) {
            const float m = 0.5f * (pcm[i * 2] + pcm[i * 2 + 1]);
            lp += a * (m - lp);
            const float am = m < 0 ? -m : m;
            const float al = lp < 0 ? -lp : lp;
            if (am > peak) peak = am;
            if (al > low) low = al;
        }
        if (peak > 1.f) peak = 1.f;
        if (low > 1.f) low = 1.f;
        wave[b * 2] = static_cast<uint8_t>(peak * 255.f + 0.5f);
        wave[b * 2 + 1] = static_cast<uint8_t>(low * 255.f + 0.5f);
    }
}

}  // namespace aux
