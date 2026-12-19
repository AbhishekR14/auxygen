#pragma once
// One deck: a decoded track in RAM, a fractional playhead, CDJ-style cue, jog wheel
// (scratch / pitch bend / search) and tempo with optional key lock (SoundTouch).
// Every method except the constructor and setSampleRate() runs on the audio thread only.
// Nothing here allocates or locks after setSampleRate(); host-testable (no Android deps).
#include <atomic>
#include <cstdint>

#include "SoundTouch.h"
#include "Track.h"

namespace aux {

enum class JogKind : int32_t { Top = 0, Side = 1, Search = 2 };

// Read-only view of a deck for the UI; written by the audio thread after every callback.
struct DeckState {
    std::atomic<double> posFrames{0};     // in track frames
    std::atomic<double> cueFrames{0};
    std::atomic<int64_t> trackFrames{0};
    std::atomic<int32_t> trackRate{0};
    std::atomic<int64_t> trackId{0};      // id the UI gave the track at load time, 0 = empty
    std::atomic<float> rate{0};           // effective playback speed, 1 = normal
    std::atomic<bool> playing{false};
    std::atomic<bool> previewing{false};  // CUE held from pause
    std::atomic<bool> scratching{false};
    std::atomic<bool> keyLockActive{false};
};

class Deck {
public:
    static constexpr int kMaxBlock = 512;      // render() is called with at most this many frames
    static constexpr double kTicksPerRev = 248.0;  // Inpulse jog resolution (Mixxx DJCi200)
    static constexpr double kSecondsPerRev = 1.8;  // 33 1/3 rpm

    Deck();
    Deck(const Deck&) = delete;
    Deck& operator=(const Deck&) = delete;

    // Not on the audio thread: call while the stream is stopped.
    void setSampleRate(int32_t sr);

    // ---- commands (audio thread)
    // Swaps in a new track (may be null to eject). Returns the previous one for the caller
    // to retire off the audio thread.
    Track* load(Track* t, int64_t id);
    void playPress();
    void cueDown();
    void cueUp();
    void toStart();
    void seekFraction(double f);
    void jogTouch(bool on, bool vinylMode);
    void jogTicks(int32_t ticks, JogKind kind, bool vinylMode);

    // Renders `n` (<= kMaxBlock) stereo frames into out. tempo = speed factor from the fader.
    void render(float* out, int n, double tempo, bool keyLock);

    void publish(DeckState& s) const;

    // Test hooks
    double position() const { return pos_; }
    bool playing() const { return playing_; }
    bool previewing() const { return previewing_; }
    double cuePoint() const { return cue_; }

private:
    bool moving() const { return (playing_ || previewing_) && !scratching_ && track_; }
    void discontinuity();  // start a short crossfade from the current position
    void readFrame(double p, float& l, float& r) const;
    void renderDirect(float* out, int n, double r0, double r1);
    void renderStretched(float* out, int n, double tempo);
    void primeStretch(double tempo);
    void leaveStretch();
    void calibrateStretch();  // measures SoundTouch's start offset and latency (non-audio thread)

    Track* track_ = nullptr;
    int64_t trackId_ = 0;
    int32_t sr_ = 44100;
    double srRatio_ = 1.0;  // track rate / engine rate

    double pos_ = 0;      // playhead, track frames
    double cue_ = 0;
    bool playing_ = false;
    bool previewing_ = false;
    bool atEnd_ = false;

    // jog
    bool touched_ = false;
    bool scratching_ = false;
    double scratchTarget_ = 0;  // platter position the playhead follows
    int32_t bendTicks_ = 0;     // ticks since the last block
    double bend_ = 0;           // smoothed bend, fraction of speed
    double lastRate_ = 0;       // rate at the end of the previous block (for ramps)

    // declick crossfade
    double xfPos_ = 0, xfRate_ = 0;
    int xfRemain_ = 0;
    static constexpr int kXfade = 128;

    // key lock
    soundtouch::SoundTouch st_;
    bool stActive_ = false;
    double stIn_ = 0;        // next input frame fed to SoundTouch
    double stLatency_ = 0;   // input frames fed past the target when priming
    double stStart_ = 0;     // calibrated: heard start minus target after priming
    double stOffset_ = 0;    // calibrated: position estimate minus what is heard
    double stTempo_ = 1.0;
    float feed_[2 * 256];
    float tmp_[2 * kMaxBlock];
};

}  // namespace aux
