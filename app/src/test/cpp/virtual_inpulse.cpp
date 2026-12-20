// Virtual Hercules DJControl Inpulse 200 MK2.
//
// Plays a short scripted mix without the hardware. Every move is sent as the raw MIDI bytes the
// controller sends (note on/off, 14-bit CC pairs, relative jog CCs) and goes through the app's own
// path: MidiParser -> Mapping::resolve -> EngineCore::onMidiControl -> EngineCore::render,
// the same chain MidiIO::readLoop runs on the phone. The MIDI addresses and both lookup tables
// come from the starter map, exported by VirtualInpulseExportTest (see scripts/virtual_inpulse.sh).
//
// Usage: virtual_inpulse <starter-tables.txt> <output dir>
// Writes <out>/master.wav (speakers) and <out>/headphones.wav (cue), 44.1 kHz 16-bit stereo.
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <fstream>
#include <map>
#include <sstream>
#include <string>
#include <vector>

#include "EngineCore.h"
#include "Mapping.h"
#include "MidiParser.h"

using namespace aux;

static int failures = 0;
static void check(bool ok, const char* what) {
    std::printf("  %s  %s\n", ok ? "PASS" : "FAIL", what);
    if (!ok) ++failures;
}

static constexpr int SR = 44100;

// ------------------------------------------------------------------ the starter map

struct Control {
    int index;
    std::string id, msg, behaviour;
    int channel, number, lsb;
    bool lsbFirst;
};

struct Tables {
    std::map<std::string, Control> byId;
    std::vector<std::string> idOf;
    std::vector<int32_t> flat, actions;
};

static bool loadTables(const char* path, Tables& t) {
    std::ifstream in(path);
    if (!in) return false;
    std::string line;
    while (std::getline(in, line)) {
        std::istringstream s(line);
        std::string kind;
        s >> kind;
        if (kind == "control") {
            Control c;
            int lf = 0;
            s >> c.index >> c.id >> c.msg >> c.channel >> c.number >> c.lsb >> lf >> c.behaviour;
            c.lsbFirst = lf != 0;
            t.byId[c.id] = c;
            if (static_cast<int>(t.idOf.size()) <= c.index) t.idOf.resize(c.index + 1);
            t.idOf[c.index] = c.id;
        } else if (kind == "flat" || kind == "actions") {
            int n = 0;
            s >> n;
            auto& v = kind == "flat" ? t.flat : t.actions;
            v.resize(n);
            for (int i = 0; i < n; ++i) s >> v[i];
        }
    }
    return !t.byId.empty() && !t.flat.empty() && !t.actions.empty();
}

// ------------------------------------------------------------------ synthetic tracks

// A simple house loop: kick on every beat, a hi-hat on the off-beat and a steady pad tone,
// so each deck can be told apart in the mix by its pad frequency.
static Track* makeTrack(double bpm, double padHz, double seconds) {
    auto* t = new Track();
    t->sampleRate = SR;
    t->frames = static_cast<int64_t>(seconds * SR);
    t->pcm.resize(static_cast<size_t>(t->frames) * 2);
    const double beat = 60.0 / bpm;
    uint32_t rng = 12345;
    double kickPhase = 0;
    for (int64_t i = 0; i < t->frames; ++i) {
        const double ts = static_cast<double>(i) / SR;
        const double inBeat = std::fmod(ts, beat);
        const double f = 50.0 + 90.0 * std::exp(-inBeat * 30.0);  // pitch drop 140 -> 50 Hz
        kickPhase += 2.0 * M_PI * f / SR;
        double v = 0.7 * std::sin(kickPhase) * std::exp(-inBeat * 9.0);
        const double off = std::fmod(ts + beat / 2, beat);
        rng = rng * 1664525u + 1013904223u;
        const double noise = (static_cast<double>(rng >> 8) / 8388608.0) - 1.0;
        v += 0.12 * noise * std::exp(-off * 120.0);
        v += 0.18 * std::sin(2.0 * M_PI * padHz * ts);
        t->pcm[i * 2] = t->pcm[i * 2 + 1] = static_cast<float>(v);
    }
    t->buildWaveform();
    return t;
}

// Amplitude of one frequency in the left channel (Goertzel).
static double tone(const std::vector<float>& st, size_t fromFrame, size_t frames, double hz) {
    const double w = 2.0 * M_PI * hz / SR, k = 2.0 * std::cos(w);
    double s1 = 0, s2 = 0;
    for (size_t i = fromFrame; i < fromFrame + frames && i * 2 < st.size(); ++i) {
        const double s0 = st[i * 2] + k * s1 - s2;
        s2 = s1;
        s1 = s0;
    }
    const double re = s1 - s2 * std::cos(w), im = s2 * std::sin(w);
    return 2.0 * std::sqrt(re * re + im * im) / frames;
}

static double rms(const std::vector<float>& st, size_t fromFrame, size_t frames) {
    double s = 0;
    size_t n = 0;
    for (size_t i = fromFrame * 2; i < (fromFrame + frames) * 2 && i < st.size(); ++i, ++n) s += st[i] * st[i];
    return n ? std::sqrt(s / n) : 0;
}

static void writeWav(const std::string& path, const std::vector<float>& st) {
    std::ofstream f(path, std::ios::binary);
    auto u32 = [&](uint32_t v) { f.write(reinterpret_cast<const char*>(&v), 4); };
    auto u16 = [&](uint16_t v) { f.write(reinterpret_cast<const char*>(&v), 2); };
    const uint32_t bytes = static_cast<uint32_t>(st.size() * 2);
    f.write("RIFF", 4); u32(36 + bytes); f.write("WAVEfmt ", 8);
    u32(16); u16(1); u16(2); u32(SR); u32(SR * 4); u16(4); u16(16);
    f.write("data", 4); u32(bytes);
    for (float v : st) {
        const float c = v > 1.f ? 1.f : (v < -1.f ? -1.f : v);
        u16(static_cast<uint16_t>(static_cast<int16_t>(c * 32767.f)));
    }
}

// ------------------------------------------------------------------ the virtual controller

class VirtualInpulse {
public:
    VirtualInpulse(const Tables& t, EngineCore& e, Mapping& m) : t_(t), e_(e), m_(m) {}

    // Buttons send note on 127 / note on 0 on their channel, like the MK2.
    void press(const std::string& id) { button(id, 127); }
    void release(const std::string& id) { button(id, 0); }
    void tap(const std::string& id) { press(id); release(id); }

    // Faders and knobs: 0..1. 14-bit controls send the MSB then the LSB CC (or the order the map says).
    void move(const std::string& id, double pos) {
        const Control& c = get(id);
        if (c.behaviour == "absolute14" && c.lsb >= 0) {
            const int v = static_cast<int>(std::lround(pos * 16383));
            const uint8_t st = static_cast<uint8_t>(0xB0 | (c.channel - 1));
            const uint8_t msb[3] = {st, static_cast<uint8_t>(c.number), static_cast<uint8_t>(v >> 7)};
            const uint8_t lsb[3] = {st, static_cast<uint8_t>(c.lsb), static_cast<uint8_t>(v & 0x7F)};
            if (c.lsbFirst) { send(lsb, 3); send(msb, 3); } else { send(msb, 3); send(lsb, 3); }
        } else {
            const uint8_t b[3] = {static_cast<uint8_t>(0xB0 | (c.channel - 1)), static_cast<uint8_t>(c.number),
                                  static_cast<uint8_t>(std::lround(pos * 127))};
            send(b, 3);
        }
    }

    // Jog wheels and the BROWSER encoder: relative CC, one message per tick burst.
    void turn(const std::string& id, int ticks) {
        const Control& c = get(id);
        int v = c.behaviour == "relative64" ? 64 + ticks : (ticks & 0x7F);
        const uint8_t b[3] = {static_cast<uint8_t>(0xB0 | (c.channel - 1)), static_cast<uint8_t>(c.number),
                              static_cast<uint8_t>(v)};
        send(b, 3);
    }

    // Which control the app resolved the last message to (what DeckEngine would see for LOAD).
    std::string lastResolved() const { return lastControl_ >= 0 ? t_.idOf[lastControl_] : "(unmapped)"; }
    long messagesSent() const { return sent_; }

private:
    const Control& get(const std::string& id) const {
        auto it = t_.byId.find(id);
        if (it == t_.byId.end()) { std::printf("no control %s in the starter map\n", id.c_str()); std::exit(2); }
        return it->second;
    }
    void button(const std::string& id, int vel) {
        const Control& c = get(id);
        const uint8_t st = static_cast<uint8_t>((c.msg == "note" ? 0x90 : 0xB0) | (c.channel - 1));
        const uint8_t b[3] = {st, static_cast<uint8_t>(c.number), static_cast<uint8_t>(vel)};
        send(b, 3);
    }
    // Same as MidiIO::readLoop on the phone.
    void send(const uint8_t* b, size_t n) {
        ++sent_;
        parser_.feed(b, n, 0, [this](const MidiMsg& msg) {
            Resolved r;
            if (!m_.resolve(msg, r)) return;  // first half of a 14-bit pair
            lastControl_ = r.control;
            if (r.control >= 0) e_.onMidiControl(r.control, r.value);
        });
    }

    const Tables& t_;
    EngineCore& e_;
    Mapping& m_;
    MidiParser parser_;
    int lastControl_ = -1;
    long sent_ = 0;
};

// ------------------------------------------------------------------ the session

struct Session {
    EngineCore e;
    std::vector<float> master, cue;
    Session() { e.setSampleRate(SR); }
    size_t now() const { return master.size() / 2; }
    void play(double seconds) {
        constexpr int block = 192;  // a Pixel's audio burst
        float m[block * 2], c[block * 2];
        const int frames = static_cast<int>(seconds * SR);
        for (int done = 0; done < frames; done += block) {
            const int n = std::min(block, frames - done);
            e.render(m, c, n);
            master.insert(master.end(), m, m + 2 * n);
            cue.insert(cue.end(), c, c + 2 * n);
        }
    }
};

int main(int argc, char** argv) {
    if (argc < 3) { std::printf("usage: %s <starter-tables.txt> <out dir>\n", argv[0]); return 2; }
    static Tables t;
    if (!loadTables(argv[1], t)) { std::printf("could not read %s\n", argv[1]); return 2; }
    static Mapping map;
    map.load(t.flat.data(), static_cast<int>(t.flat.size()));
    static Session s;
    s.e.setActionTable(t.actions.data(), static_cast<int>(t.actions.size()));
    VirtualInpulse dj(t, s.e, map);

    constexpr double A_BPM = 120, B_BPM = 126, A_HZ = 440, B_HZ = 660;
    std::printf("Virtual Inpulse 200 MK2: %zu controls in the starter map\n", t.byId.size());
    std::printf("Deck 1: \"Track A\" %g BPM (pad %g Hz).  Deck 2: \"Track B\" %g BPM (pad %g Hz)\n\n",
                A_BPM, A_HZ, B_BPM, B_HZ);

    std::printf("1. Load both decks with the LOAD buttons\n");
    dj.tap("deckA.load");
    check(dj.lastResolved() == "deckA.load", "LOAD (deck 1) resolves to deckA.load");
    dj.tap("deckB.load");
    check(dj.lastResolved() == "deckB.load", "LOAD (deck 2) resolves to deckB.load");
    // LOAD itself is handled in Kotlin (DeckEngine picks the highlighted track); load directly here.
    auto load = [&](int deck, Track* tr, int64_t id) {
        Cmd c{}; c.type = CmdType::Load; c.deck = static_cast<uint8_t>(deck); c.track = tr; c.id = id; s.e.command(c);
    };
    load(0, makeTrack(A_BPM, A_HZ, 60), 1);
    load(1, makeTrack(B_BPM, B_HZ, 60), 2);

    std::printf("2. Set the mixer: crossfader left, channel faders up, knobs centred\n");
    dj.move("mixer.crossfader", 0.0);
    for (const char* d : {"deckA", "deckB"}) {
        const std::string p(d);
        dj.move(p + ".volume", 1.0);
        dj.move(p + ".gain", 0.5);
        dj.move(p + ".eqHigh", 0.5);
        dj.move(p + ".eqLow", 0.5);
        dj.move(p + ".filter", 0.5);
        dj.move(p + ".tempo", 0.5);
    }
    s.play(0.1);
    check(std::fabs(s.e.param(kPCrossfader, 0) - 0.0f) < 1e-3f, "crossfader reads 0 (full left)");
    check(std::fabs(s.e.param(kPVolume, 1) - 1.0f) < 1e-3f, "deck 2 channel fader reads 1 (up)");

    std::printf("3. PLAY on deck 1\n");
    dj.tap("deckA.play");
    size_t t0 = s.now();
    s.play(4);
    check(s.e.deck[0].playing.load(), "deck 1 is playing");
    check(tone(s.master, t0 + SR, 2 * SR, A_HZ) > 0.05, "speakers: track A is audible");
    check(tone(s.master, t0 + SR, 2 * SR, B_HZ) < 0.01, "speakers: track B is silent");

    std::printf("4. Headphone CUE (PFL) on deck 2, PLAY deck 2\n");
    dj.tap("deckB.pfl");
    dj.tap("deckB.play");
    t0 = s.now();
    s.play(2);
    check(s.e.param(kPPfl, 1) > 0.5f, "deck 2 PFL is on");
    check(tone(s.cue, t0 + SR / 2, SR, B_HZ) > 0.05, "headphones: track B is audible");
    check(tone(s.master, t0 + SR / 2, SR, B_HZ) < 0.01, "speakers: track B still silent (crossfader left)");

    std::printf("5. Match deck 2's tempo to deck 1 with the tempo fader (by ear: %g -> %g BPM)\n", B_BPM, A_BPM);
    const double want = A_BPM / B_BPM;
    // Which end is faster depends on the "tempo fader up = faster" setting, so try one end first.
    dj.move("deckB.tempo", 1.0);
    const bool upIsFaster = s.e.tempoRate(1) > 1.0f;
    std::printf("     fader %s = faster (range +/-%.0f %%)\n", upIsFaster ? "up" : "down",
                100 * s.e.param(kPTempoRange, 1));
    double lo = 0, hi = 1, pos = 0.5;
    for (int step = 0; step < 20; ++step) {  // halve the gap each move, like finding it by ear
        pos = (lo + hi) / 2;
        dj.move("deckB.tempo", pos);
        if ((s.e.tempoRate(1) > want) == upIsFaster) hi = pos; else lo = pos;
    }
    s.play(0.5);
    std::printf("     tempo fader at %.3f, speed %.4f (target %.4f) = %.2f BPM\n",
                pos, s.e.tempoRate(1), want, B_BPM * s.e.tempoRate(1));
    check(std::fabs(s.e.deck[1].rate.load() - want) < 0.002, "deck 2 now plays at 120 BPM");
    t0 = s.now();
    s.play(1);
    check(tone(s.cue, t0, SR, B_HZ) > 0.05, "key lock on: track B keeps its pitch (660 Hz)");

    std::printf("6. Nudge deck 2 forward with the jog wheel's outer ring\n");
    double p0 = s.e.deck[1].posFrames.load();
    for (int i = 0; i < 20; ++i) { dj.turn("deckB.jog.turnSide", 3); s.play(0.025); }
    s.play(0.5);
    const double moved = s.e.deck[1].posFrames.load() - p0;
    const double nominal = want * 1.0 * SR;
    std::printf("     moved %.0f frames in 1.0 s (%.0f without the nudge)\n", moved, nominal);
    check(moved > nominal + 50, "the nudge pushed deck 2 ahead");

    std::printf("7. Crossfade from deck 1 to deck 2 over 8 seconds\n");
    for (int i = 0; i <= 64; ++i) { dj.move("mixer.crossfader", i / 64.0); s.play(0.125); }
    t0 = s.now();
    s.play(2);
    check(tone(s.master, t0, 2 * SR, B_HZ) > 0.05, "speakers: track B is audible");
    check(tone(s.master, t0, 2 * SR, A_HZ) < 0.01, "speakers: track A is gone");

    std::printf("8. Headphone CUE off on deck 2, PAUSE deck 1, SHIFT+CUE back to its start\n");
    dj.tap("deckB.pfl");
    dj.tap("deckA.play");
    dj.tap("deckA.shift.cue");
    s.play(0.5);
    check(s.e.param(kPPfl, 1) < 0.5f, "deck 2 PFL is off");
    check(!s.e.deck[0].playing.load(), "deck 1 is paused");
    check(s.e.deck[0].posFrames.load() < 1.0, "deck 1 is back at the start");

    std::printf("9. Scratch deck 2: touch the jog top, pull back, let go\n");
    dj.press("deckB.jog.touch");
    s.play(0.05);
    check(s.e.deck[1].scratching.load(), "deck 2 is scratching while the jog is touched");
    p0 = s.e.deck[1].posFrames.load();
    for (int i = 0; i < 10; ++i) { dj.turn("deckB.jog.turnTop", -6); s.play(0.02); }
    check(s.e.deck[1].posFrames.load() < p0, "pulling the jog back moves the track back");
    dj.release("deckB.jog.touch");
    s.play(1.5);
    check(!s.e.deck[1].scratching.load() && s.e.deck[1].playing.load(), "deck 2 plays on after the scratch");

    std::printf("10. Low EQ kill on deck 2, then bring it back\n");
    t0 = s.now();
    s.play(1);
    const double kickBefore = tone(s.master, t0, SR, 63);
    dj.move("deckB.eqLow", 0.0);
    s.play(0.2);
    t0 = s.now();
    s.play(1);
    const double kickAfter = tone(s.master, t0, SR, 63);
    std::printf("     bass at 63 Hz: %.4f -> %.4f\n", kickBefore, kickAfter);
    check(kickAfter < kickBefore * 0.25, "LOW knob down cuts the kick");
    dj.move("deckB.eqLow", 0.5);
    s.play(2);

    std::printf("11. Channel fader down on deck 2\n");
    for (int i = 32; i >= 0; --i) { dj.move("deckB.volume", i / 32.0); s.play(0.05); }
    t0 = s.now();
    s.play(1);
    check(rms(s.master, t0 + SR / 4, SR / 2) < 1e-4, "speakers are silent");

    std::printf("\n%ld MIDI messages sent, %d reached the engine as actions, %.1f s of audio\n",
                dj.messagesSent(), s.e.midiActions.load(), s.now() / static_cast<double>(SR));
    const std::string out = argv[2];
    writeWav(out + "/master.wav", s.master);
    writeWav(out + "/headphones.wav", s.cue);
    std::printf("wrote %s/master.wav and %s/headphones.wav\n", out.c_str(), out.c_str());
    if (failures) { std::printf("%d check(s) FAILED\n", failures); return 1; }
    std::printf("all virtual controller checks passed\n");
    return 0;
}
