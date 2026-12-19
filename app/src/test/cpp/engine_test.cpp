// Host-side tests for the DJ engine core (decks, mixer, key lock, MIDI actions).
// Built and run by scripts/host_tests.sh. No phone needed.
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <new>
#include <vector>

#include "EngineCore.h"
#include "Mixer.h"

using namespace aux;

static int failures = 0;
#define CHECK(c) do { if (!(c)) { std::printf("FAIL %s:%d %s\n", __FILE__, __LINE__, #c); ++failures; } } while (0)
#define CHECK_NEAR(a, b, tol) do { double _a = (a), _b = (b); if (std::fabs(_a - _b) > (tol)) { \
    std::printf("FAIL %s:%d %s = %g, expected %g (+/- %g)\n", __FILE__, __LINE__, #a, _a, _b, (double)(tol)); ++failures; } } while (0)

// ---- allocation counter: render() must never allocate once warmed up
static bool gCountAllocs = false;
static long gAllocs = 0;
void* operator new(size_t n) { if (gCountAllocs) ++gAllocs; void* p = std::malloc(n ? n : 1); if (!p) throw std::bad_alloc(); return p; }
void* operator new[](size_t n) { if (gCountAllocs) ++gAllocs; void* p = std::malloc(n ? n : 1); if (!p) throw std::bad_alloc(); return p; }
void operator delete(void* p) noexcept { std::free(p); }
void operator delete[](void* p) noexcept { std::free(p); }
void operator delete(void* p, size_t) noexcept { std::free(p); }
void operator delete[](void* p, size_t) noexcept { std::free(p); }

static constexpr int SR = 44100;

static Track* sineTrack(double hz, double seconds, float amp = 0.5f, int sr = SR) {
    auto* t = new Track();
    t->sampleRate = sr;
    t->frames = static_cast<int64_t>(seconds * sr);
    t->pcm.resize(static_cast<size_t>(t->frames) * 2);
    for (int64_t i = 0; i < t->frames; ++i) {
        const float v = amp * static_cast<float>(std::sin(2.0 * M_PI * hz * i / sr));
        t->pcm[i * 2] = t->pcm[i * 2 + 1] = v;
    }
    t->buildWaveform();
    return t;
}

// Frequency estimate from positive-going zero crossings of the left channel.
static double frequency(const std::vector<float>& st, int sr) {
    int crossings = 0;
    int first = -1, last = -1;
    for (size_t i = 1; i < st.size() / 2; ++i) {
        if (st[(i - 1) * 2] <= 0.f && st[i * 2] > 0.f) {
            if (first < 0) first = static_cast<int>(i);
            last = static_cast<int>(i);
            ++crossings;
        }
    }
    if (crossings < 2) return 0;
    return (crossings - 1) * static_cast<double>(sr) / (last - first);
}

static double rms(const std::vector<float>& st) {
    double s = 0;
    for (float v : st) s += v * v;
    return std::sqrt(s / (st.empty() ? 1 : st.size()));
}

struct Rig {
    EngineCore e;
    std::vector<float> m, c;
    Rig() { e.setSampleRate(SR); }
    // Renders `frames` in callback-sized blocks of 192 and returns the master output.
    std::vector<float> run(int frames, int block = 192) {
        std::vector<float> outM, outC;
        m.assign(block * 2, 0.f);
        c.assign(block * 2, 0.f);
        for (int done = 0; done < frames; done += block) {
            const int n = std::min(block, frames - done);
            e.render(m.data(), c.data(), n);
            outM.insert(outM.end(), m.begin(), m.begin() + 2 * n);
            outC.insert(outC.end(), c.begin(), c.begin() + 2 * n);
        }
        lastCue = outC;
        return outM;
    }
    void cmd(CmdType t, int deck, int i = 0, int kind = 0) { Cmd c{}; c.type = t; c.deck = (uint8_t)deck; c.i = i; c.kind = kind; e.command(c); }
    void load(int deck, Track* t, int64_t id = 1) { Cmd c{}; c.type = CmdType::Load; c.deck = (uint8_t)deck; c.track = t; c.id = id; e.command(c); }
    void drainRetired() { while (Track* t = e.popRetired()) delete t; }
    std::vector<float> lastCue;
};

static void testKnobs() {
    CHECK_NEAR(knob::gain(0.5f), 1.0, 1e-6);
    CHECK_NEAR(20 * std::log10(knob::gain(1.f)), 12.0, 1e-3);
    CHECK_NEAR(knob::eq(0.5f), 1.0, 1e-6);
    CHECK_NEAR(knob::eq(0.51f), 1.0, 1e-6);  // dead zone
    CHECK(knob::eq(0.f) == 0.f);
    CHECK_NEAR(knob::eq(1.f), 2.0, 1e-6);
    float a, b;
    crossfaderGains(0.5f, XfCurve::Smooth, a, b);
    CHECK_NEAR(a, 1.0, 1e-6); CHECK_NEAR(b, 1.0, 1e-6);
    crossfaderGains(0.f, XfCurve::Smooth, a, b);
    CHECK_NEAR(a, 1.0, 1e-6); CHECK_NEAR(b, 0.0, 1e-6);
    crossfaderGains(1.f, XfCurve::Sharp, a, b);
    CHECK_NEAR(a, 0.0, 1e-6); CHECK_NEAR(b, 1.0, 1e-6);
    crossfaderGains(0.9f, XfCurve::Sharp, a, b);
    CHECK_NEAR(a, 1.0, 1e-6);
}

static void testPlayAndTempo() {
    Rig r;
    r.load(0, sineTrack(440, 10));
    r.e.setParam(kPVolume, 1, 0.f);
    r.run(SR / 10);
    CHECK(r.e.deck[0].trackFrames.load() == 10 * SR);
    CHECK(!r.e.deck[0].playing.load());
    CHECK_NEAR(rms(r.run(4410)), 0.0, 1e-9);  // loaded but paused: silence

    r.cmd(CmdType::PlayPress, 0);
    auto out = r.run(SR);
    CHECK(r.e.deck[0].playing.load());
    CHECK_NEAR(r.e.deck[0].posFrames.load(), SR, 600);  // 1 s played (key lock latency allowance)
    std::vector<float> tail(out.end() - 2 * 8192, out.end());
    CHECK_NEAR(frequency(tail, SR), 440, 2);
    CHECK_NEAR(rms(tail), 0.5 / std::sqrt(2.0), 0.02);

    // +8 % with key lock: same pitch, faster position
    r.e.setParam(kPTempoInvert, -1, 1.f);  // fader up = faster
    r.e.setParam(kPTempo, 0, 1.f);
    CHECK_NEAR(r.e.tempoRate(0), 1.08, 1e-6);
    const double p0 = r.e.deck[0].posFrames.load();
    out = r.run(SR);
    CHECK_NEAR(r.e.deck[0].posFrames.load() - p0, 1.08 * SR, 400);
    tail.assign(out.end() - 2 * 16384, out.end());
    CHECK_NEAR(frequency(tail, SR), 440, 4);

    // key lock off: pitch follows the tempo
    r.e.setParam(kPKeyLock, 0, 0.f);
    out = r.run(SR / 2);
    tail.assign(out.end() - 2 * 8192, out.end());
    CHECK_NEAR(frequency(tail, SR), 440 * 1.08, 3);

    // default direction: fader down (0) = faster
    r.e.setParam(kPTempoInvert, -1, 0.f);
    r.e.setParam(kPTempo, 0, 0.f);
    CHECK_NEAR(r.e.tempoRate(0), 1.08, 1e-6);
    r.e.setParam(kPTempo, 0, 0.502f);  // inside the centre dead zone
    CHECK_NEAR(r.e.tempoRate(0), 1.0, 1e-9);

    // run to the end: stops by itself
    r.run(10 * SR);
    CHECK(!r.e.deck[0].playing.load());
    r.load(0, nullptr);
    r.run(192);
    r.drainRetired();
}

static void testCdjCue() {
    Rig r;
    r.load(0, sineTrack(440, 20));
    r.e.setParam(kPKeyLock, 0, 0.f);
    r.run(192);
    // Nudge with the jog while paused, then CUE sets the cue point there.
    r.cmd(CmdType::JogTicks, 0, 100, (int)JogKind::Side);
    r.run(192);
    const double nudged = r.e.deck[0].posFrames.load();
    CHECK_NEAR(nudged, 100 * SR * 1.8 / 248, 1);
    r.cmd(CmdType::CueDown, 0); r.cmd(CmdType::CueUp, 0);
    r.run(192);
    CHECK_NEAR(r.e.deck[0].cueFrames.load(), nudged, 1e-6);
    CHECK(!r.e.deck[0].playing.load());

    // Hold CUE at the cue point: preview plays, release returns.
    r.cmd(CmdType::CueDown, 0);
    r.run(SR / 2);
    CHECK(r.e.deck[0].previewing.load());
    CHECK(r.e.deck[0].posFrames.load() > nudged + SR / 3);
    r.cmd(CmdType::CueUp, 0);
    r.run(192);
    CHECK(!r.e.deck[0].previewing.load());
    CHECK_NEAR(r.e.deck[0].posFrames.load(), nudged, 1e-6);

    // CUE held + PLAY: keeps playing after CUE is let go.
    r.cmd(CmdType::CueDown, 0);
    r.run(4410);
    r.cmd(CmdType::PlayPress, 0);
    r.cmd(CmdType::CueUp, 0);
    r.run(4410);
    CHECK(r.e.deck[0].playing.load());
    CHECK(r.e.deck[0].posFrames.load() > nudged + 8000);

    // CUE while playing: back to the cue point, paused.
    r.cmd(CmdType::CueDown, 0); r.cmd(CmdType::CueUp, 0);
    r.run(192);
    CHECK(!r.e.deck[0].playing.load());
    CHECK_NEAR(r.e.deck[0].posFrames.load(), nudged, 1e-6);

    // SHIFT + CUE (to start)
    r.cmd(CmdType::ToStart, 0);
    r.run(192);
    CHECK_NEAR(r.e.deck[0].posFrames.load(), 0, 1e-6);
}

static void testScratch() {
    Rig r;
    r.load(0, sineTrack(440, 20));
    r.run(192);
    r.cmd(CmdType::PlayPress, 0);
    r.run(SR / 2);
    // Touch the platter (vinyl mode on by default) and hold still: playhead stops.
    r.cmd(CmdType::JogTouch, 0, 1);
    r.run(SR / 4);
    const double held = r.e.deck[0].posFrames.load();
    CHECK(r.e.deck[0].scratching.load());
    auto quiet = r.run(SR / 4);
    CHECK_NEAR(r.e.deck[0].posFrames.load(), held, 1);
    CHECK(rms(quiet) < 0.01);
    // Turn forward 124 ticks (half a revolution = 0.9 s of audio).
    for (int i = 0; i < 124; ++i) { r.cmd(CmdType::JogTicks, 0, 1, (int)JogKind::Top); r.run(64, 64); }
    r.run(SR / 4);
    CHECK_NEAR(r.e.deck[0].posFrames.load() - held, 0.9 * SR, 50);
    // Backwards
    for (int i = 0; i < 62; ++i) { r.cmd(CmdType::JogTicks, 0, -1, (int)JogKind::Top); r.run(64, 64); }
    r.run(SR / 4);
    CHECK_NEAR(r.e.deck[0].posFrames.load() - held, 0.45 * SR, 50);
    // Release: carries on playing.
    r.cmd(CmdType::JogTouch, 0, 0);
    const double rel = r.e.deck[0].posFrames.load();
    r.run(SR / 2);
    CHECK(!r.e.deck[0].scratching.load());
    CHECK_NEAR(r.e.deck[0].posFrames.load() - rel, SR / 2, 600);

    // Pitch bend from the side of the jog speeds it up for a while
    const double b0 = r.e.deck[0].posFrames.load();
    for (int i = 0; i < 100; ++i) { r.cmd(CmdType::JogTicks, 0, 3, (int)JogKind::Side); r.run(441, 441); }
    CHECK(r.e.deck[0].posFrames.load() - b0 > 100 * 441 * 1.02);
}

static void testMixer() {
    Rig r;
    r.load(0, sineTrack(60, 10, 0.5f));    // bass on A
    r.load(1, sineTrack(6000, 10, 0.5f));  // treble on B
    r.e.setParam(kPKeyLock, 0, 0.f);
    r.e.setParam(kPKeyLock, 1, 0.f);
    r.run(192);
    r.cmd(CmdType::PlayPress, 0);
    r.cmd(CmdType::PlayPress, 1);
    r.e.setParam(kPVolume, 1, 0.f);
    auto a = r.run(SR / 2);
    const double aOnly = rms(std::vector<float>(a.end() - 8192, a.end()));
    CHECK_NEAR(aOnly, 0.5 / std::sqrt(2.0), 0.02);

    // LOW kill on A removes the bass.
    r.e.setParam(kPEqLow, 0, 0.f);
    a = r.run(SR / 2);
    CHECK(rms(std::vector<float>(a.end() - 8192, a.end())) < 0.05);
    r.e.setParam(kPEqLow, 0, 0.5f);

    // HIGH kill on B removes the treble; LOW kill leaves it.
    r.e.setParam(kPVolume, 0, 0.f);
    r.e.setParam(kPVolume, 1, 1.f);
    r.e.setParam(kPEqLow, 1, 0.f);
    a = r.run(SR / 2);
    CHECK(rms(std::vector<float>(a.end() - 8192, a.end())) > 0.3);
    r.e.setParam(kPEqHigh, 1, 0.f);
    a = r.run(SR / 2);
    CHECK(rms(std::vector<float>(a.end() - 8192, a.end())) < 0.05);
    r.e.setParam(kPEqLow, 1, 0.5f);
    r.e.setParam(kPEqHigh, 1, 0.5f);

    // FILTER fully left (low-pass) kills the 6 kHz tone.
    r.e.setParam(kPFilter, 1, 0.f);
    a = r.run(SR / 2);
    CHECK(rms(std::vector<float>(a.end() - 8192, a.end())) < 0.05);
    // Turned right (high-pass around 650 Hz) keeps it.
    r.e.setParam(kPFilter, 1, 0.8f);
    a = r.run(SR / 2);
    CHECK(rms(std::vector<float>(a.end() - 8192, a.end())) > 0.2);
    r.e.setParam(kPFilter, 1, 0.5f);

    // Crossfader full left: B is gone from master, but PFL on B still puts it in the cue.
    r.e.setParam(kPCrossfader, -1, 0.f);
    r.e.setParam(kPPfl, 1, 1.f);
    a = r.run(SR / 2);
    CHECK(rms(std::vector<float>(a.end() - 8192, a.end())) < 1e-4);
    CHECK(rms(std::vector<float>(r.lastCue.end() - 8192, r.lastCue.end())) > 0.3);
    // No PFL: headphones get the master.
    r.e.setParam(kPPfl, 1, 0.f);
    r.e.setParam(kPCrossfader, -1, 0.5f);
    a = r.run(SR / 4);
    double mr = rms(std::vector<float>(a.end() - 8192, a.end()));
    double cr = rms(std::vector<float>(r.lastCue.end() - 8192, r.lastCue.end()));
    CHECK_NEAR(mr, cr, 1e-6);

    // Limiter: two loud decks plus GAIN at max never exceed the ceiling.
    r.e.setParam(kPVolume, 0, 1.f);
    r.e.setParam(kPGain, 0, 1.f);
    r.e.setParam(kPGain, 1, 1.f);
    a = r.run(SR / 2);
    float peak = 0;
    for (float v : a) peak = std::max(peak, std::fabs(v));
    CHECK(peak <= 0.95f);
    CHECK(r.e.limiterGain.load() < 0.9f);
}

static void testMidiActions() {
    Rig r;
    r.load(0, sineTrack(440, 10));
    r.run(192);
    // control 0 = deck A play, 1 = deck A tempo (14-bit), 2 = jog top, 3 = shift, 4 = crossfader 7-bit
    const int32_t table[] = {
        0, (int)Action::Play, 0, 127,
        1, (int)Action::Tempo, 0, 16383,
        2, (int)Action::JogTop, 0, 0,
        3, (int)Action::Shift, 0, 127,
        4, (int)Action::Crossfader, 0, 127,
        5, (int)Action::Pfl, 1, 127,
    };
    r.e.setActionTable(table, sizeof(table) / sizeof(table[0]));
    r.e.onMidiControl(0, 127);
    r.e.onMidiControl(0, 0);
    r.run(192);
    CHECK(r.e.deck[0].playing.load());
    r.e.onMidiControl(1, 16383);
    CHECK_NEAR(r.e.param(kPTempo, 0), 1.0, 1e-6);
    r.e.onMidiControl(4, 0);
    CHECK_NEAR(r.e.param(kPCrossfader, -1), 0.0, 1e-6);
    r.e.onMidiControl(5, 127);
    r.e.onMidiControl(5, 0);
    CHECK(r.e.param(kPPfl, 1) > 0.5f);
    // SHIFT + jog = search: big jump
    r.cmd(CmdType::PlayPress, 0);  // pause
    r.run(192);
    const double p0 = r.e.deck[0].posFrames.load();
    r.e.onMidiControl(3, 127);
    r.e.onMidiControl(2, 10);
    r.e.onMidiControl(3, 0);
    r.run(192);
    CHECK_NEAR(r.e.deck[0].posFrames.load() - p0, 10 * 8 * SR * 1.8 / 248, 2);
    CHECK(r.e.midiActions.load() == 9);
    // unmapped controls do nothing
    r.e.onMidiControl(900, 127);
    r.e.onMidiControl(-1, 127);
    CHECK(r.e.midiActions.load() == 9);
}

static void testNoAllocInRender() {
    Rig r;
    r.load(0, sineTrack(440, 30));
    r.load(1, sineTrack(330, 30, 0.5f, 48000));  // different rate: resampled while playing
    r.run(192);
    r.cmd(CmdType::PlayPress, 0);
    r.cmd(CmdType::PlayPress, 1);
    r.run(SR);  // warm-up
    std::vector<float> m(2 * 4096), c(2 * 4096);
    gCountAllocs = true;
    gAllocs = 0;
    for (int i = 0; i < 400; ++i) {
        if (i % 50 == 0) r.e.setParam(kPTempo, 0, (i % 100 == 0) ? 0.3f : 0.7f);
        if (i == 100) { Cmd x{}; x.type = CmdType::CueDown; r.e.command(x); x.type = CmdType::CueUp; r.e.command(x); }
        if (i == 120) { Cmd x{}; x.type = CmdType::PlayPress; r.e.command(x); }
        r.e.render(m.data(), c.data(), (i % 3 == 0) ? 4096 : 192);
    }
    gCountAllocs = false;
    std::printf("  allocations in 400 callbacks: %ld\n", gAllocs);
    CHECK(gAllocs == 0);
    // 48 kHz track on a 44.1 kHz engine plays at the right speed and pitch
    r.e.setParam(kPVolume, 0, 0.f);
    r.e.setParam(kPKeyLock, 1, 0.f);
    auto out = r.run(SR / 2);
    std::vector<float> tail(out.end() - 2 * 8192, out.end());
    CHECK_NEAR(frequency(tail, SR), 330, 2);
}

int main() {
    testKnobs();
    testPlayAndTempo();
    testCdjCue();
    testScratch();
    testMixer();
    testMidiActions();
    testNoAllocInRender();
    if (failures) { std::printf("%d engine test(s) FAILED\n", failures); return 1; }
    std::printf("all Engine tests passed\n");
    return 0;
}
