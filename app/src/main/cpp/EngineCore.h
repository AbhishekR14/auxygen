#pragma once
// The DJ engine without any audio device: two decks, the mixer, MIDI actions and the
// command queues. DjEngine (Android) drives render() from an Oboe callback; host tests
// drive it directly. render() never allocates, locks, logs or calls JNI.
#include <atomic>
#include <cstdint>
#include <mutex>

#include "Deck.h"
#include "Mixer.h"
#include "SpscQueue.h"

namespace aux {

// What a mapped MIDI control does. Kotlin builds the table from control ids
// (ControllerMapping -> EngineActions.kt); the numbers must match there.
enum class Action : uint8_t {
    None = 0,
    Play = 1,
    Cue = 2,
    ToStart = 3,
    JogTouch = 4,
    JogTop = 5,
    JogSide = 6,
    JogSearch = 7,
    VinylToggle = 8,
    Tempo = 9,
    Gain = 10,
    EqHigh = 11,
    EqLow = 12,
    Filter = 13,
    Volume = 14,
    Pfl = 15,
    Crossfader = 16,
    Shift = 17,
    KeyLockToggle = 18,
};

// Parameters settable from the UI (and from MIDI through actions). Must match EngineBridge.kt.
enum ParamId : int32_t {
    // per deck
    kPTempo = 0,       // fader position 0..1 (0.5 = centre)
    kPGain = 1,
    kPEqHigh = 2,
    kPEqLow = 3,
    kPFilter = 4,
    kPVolume = 5,
    kPTempoRange = 6,  // 0.08 = +/-8 %
    kPKeyLock = 7,     // 0/1
    kPVinyl = 8,       // 0/1
    kPPfl = 9,         // 0/1
    kPDeckCount = 10,
    // global
    kPCrossfader = 100,
    kPXfCurve = 101,   // 0 smooth, 1 sharp
    kPCueMix = 102,    // 0 = cue only, 1 = master only (when a PFL is on)
    kPMasterGain = 103,
    kPCueGain = 104,
    kPTempoInvert = 105,  // 1 = fader up is faster
};

enum class CmdType : uint8_t { PlayPress, CueDown, CueUp, ToStart, JogTouch, JogTicks, Seek, Load };

struct Cmd {
    CmdType type;
    uint8_t deck;
    int32_t i;      // ticks / on-off / jog kind (JogTicks: kind in `kind`)
    int32_t kind;
    double d;       // seek fraction
    Track* track;   // Load
    int64_t id;     // Load: UI track id
};

class EngineCore {
public:
    static constexpr int kDecks = 2;
    static constexpr int kMaxControls = 1024;

    EngineCore();

    // Call while no stream is running.
    void setSampleRate(int32_t sr);
    int32_t sampleRate() const { return sr_; }

    // ---- any non-audio thread
    void setParam(int32_t id, int32_t deck, float v);
    float param(int32_t id, int32_t deck) const;
    bool command(const Cmd& c);  // UI commands (serialised by a mutex on the producer side)
    Track* popRetired() { Track* t = nullptr; return retired_.pop(t) ? t : nullptr; }

    // ---- MIDI thread
    // flat = repeated [controlIndex, action, deck, maxValue]
    void setActionTable(const int32_t* flat, int count);
    void onMidiControl(int32_t control, int32_t value);

    // ---- audio thread: master and cue are interleaved stereo, n frames each.
    void render(float* master, float* cue, int n);

    // ---- read-only state for the UI
    DeckState deck[kDecks];
    std::atomic<float> deckPeak[kDecks];
    std::atomic<float> masterPeak{0}, cuePeak{0}, limiterGain{1};
    std::atomic<int64_t> renderedFrames{0};
    std::atomic<int32_t> midiActions{0};

    float tempoRate(int d) const;  // speed factor from the fader, range and direction

private:
    void apply(const Cmd& c);

    int32_t sr_ = 44100;
    bool configured_ = false;
    Deck decks_[kDecks];
    ChannelStrip strips_[kDecks];
    Limiter limiter_;

    // parameters (atomics, written anywhere, read by the audio thread)
    std::atomic<float> p_[kDecks][kPDeckCount];
    std::atomic<float> xfader_{0.5f}, xfCurve_{0}, cueMix_{0}, masterGain_{1}, cueGain_{1}, tempoInvert_{0};
    std::atomic<bool> shift_[kDecks];

    std::atomic<uint64_t> actions_[kMaxControls];

    std::mutex uiLock_;
    SpscQueue<Cmd, 256> uiQ_;
    SpscQueue<Cmd, 1024> midiQ_;
    SpscQueue<Track*, 16> retired_;

    // audio-thread-only
    float buf_[kDecks][2 * Deck::kMaxBlock];
    float cueBus_[2 * Deck::kMaxBlock];
    float volG_[kDecks]{0, 0};
    float xfG_[kDecks]{1, 1};
    float masterG_ = 1.f;
};

}  // namespace aux
