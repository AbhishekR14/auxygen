#include "EngineCore.h"

#include <cmath>
#include <cstring>

namespace aux {

namespace {
inline void storeMax(std::atomic<float>& a, float v) {
    if (v > a.load(std::memory_order_relaxed)) a.store(v, std::memory_order_relaxed);
}
}  // namespace

EngineCore::EngineCore() {
    for (int d = 0; d < kDecks; ++d) {
        for (auto& p : p_[d]) p.store(0.f);
        p_[d][kPTempo].store(0.5f);
        p_[d][kPGain].store(0.5f);
        p_[d][kPEqHigh].store(0.5f);
        p_[d][kPEqLow].store(0.5f);
        p_[d][kPFilter].store(0.5f);
        p_[d][kPVolume].store(1.f);
        p_[d][kPTempoRange].store(0.08f);
        p_[d][kPKeyLock].store(1.f);
        p_[d][kPVinyl].store(1.f);
        shift_[d].store(false);
        deckPeak[d].store(0.f);
    }
    for (auto& a : actions_) a.store(0);
    setSampleRate(44100);
}

void EngineCore::setSampleRate(int32_t sr) {
    sr = sr > 0 ? sr : 44100;
    if (sr == sr_ && configured_) return;
    configured_ = true;
    sr_ = sr;
    for (int d = 0; d < kDecks; ++d) {
        decks_[d].setSampleRate(sr_);
        strips_[d].setSampleRate(static_cast<float>(sr_));
    }
    limiter_.setSampleRate(static_cast<float>(sr_));
}

void EngineCore::setParam(int32_t id, int32_t d, float v) {
    if (id < kPDeckCount) {
        if (d < 0 || d >= kDecks) return;
        p_[d][id].store(v, std::memory_order_relaxed);
        return;
    }
    switch (id) {
        case kPCrossfader: xfader_.store(v); break;
        case kPXfCurve: xfCurve_.store(v); break;
        case kPCueMix: cueMix_.store(v); break;
        case kPMasterGain: masterGain_.store(v); break;
        case kPCueGain: cueGain_.store(v); break;
        case kPTempoInvert: tempoInvert_.store(v); break;
        default: break;
    }
}

float EngineCore::param(int32_t id, int32_t d) const {
    if (id < kPDeckCount) return (d >= 0 && d < kDecks) ? p_[d][id].load(std::memory_order_relaxed) : 0.f;
    switch (id) {
        case kPCrossfader: return xfader_.load();
        case kPXfCurve: return xfCurve_.load();
        case kPCueMix: return cueMix_.load();
        case kPMasterGain: return masterGain_.load();
        case kPCueGain: return cueGain_.load();
        case kPTempoInvert: return tempoInvert_.load();
        default: return 0.f;
    }
}

float EngineCore::tempoRate(int d) const {
    float t = p_[d][kPTempo].load(std::memory_order_relaxed) * 2.f - 1.f;  // -1..1
    if (tempoInvert_.load(std::memory_order_relaxed) < 0.5f) t = -t;  // default: fader down = faster
    // Small dead zone so the centre detent gives exactly 0 %.
    constexpr float dz = 0.01f;
    const float at = std::fabs(t);
    t = at < dz ? 0.f : (t > 0 ? 1.f : -1.f) * (at - dz) / (1.f - dz);
    return 1.f + t * p_[d][kPTempoRange].load(std::memory_order_relaxed);
}

bool EngineCore::command(const Cmd& c) {
    std::lock_guard<std::mutex> g(uiLock_);
    return uiQ_.push(c);
}

void EngineCore::setActionTable(const int32_t* flat, int count) {
    for (auto& a : actions_) a.store(0, std::memory_order_relaxed);
    for (int i = 0; i + 4 <= count; i += 4) {
        const int32_t control = flat[i];
        if (control < 0 || control >= kMaxControls) continue;
        const uint64_t packed = (static_cast<uint64_t>(flat[i + 1] & 0xFF)) |
                                (static_cast<uint64_t>(flat[i + 2] & 0xFF) << 8) |
                                (static_cast<uint64_t>(static_cast<uint32_t>(flat[i + 3])) << 32);
        actions_[control].store(packed, std::memory_order_relaxed);
    }
}

void EngineCore::onMidiControl(int32_t control, int32_t value) {
    if (control < 0 || control >= kMaxControls) return;
    const uint64_t e = actions_[control].load(std::memory_order_relaxed);
    const auto action = static_cast<Action>(e & 0xFF);
    const int d = static_cast<int>((e >> 8) & 0xFF);
    const int32_t maxV = static_cast<int32_t>(e >> 32);
    if (action == Action::None || d >= kDecks) return;
    midiActions.fetch_add(1, std::memory_order_relaxed);
    const float v = maxV > 0 ? static_cast<float>(value) / static_cast<float>(maxV) : 0.f;
    const bool press = value > 0;
    Cmd c{};
    c.deck = static_cast<uint8_t>(d);
    switch (action) {
        case Action::Play: if (press) { c.type = CmdType::PlayPress; midiQ_.push(c); } break;
        case Action::Cue: c.type = press ? CmdType::CueDown : CmdType::CueUp; midiQ_.push(c); break;
        case Action::ToStart: if (press) { c.type = CmdType::ToStart; midiQ_.push(c); } break;
        case Action::JogTouch: c.type = CmdType::JogTouch; c.i = press ? 1 : 0; midiQ_.push(c); break;
        case Action::JogTop:
        case Action::JogSide:
        case Action::JogSearch: {
            c.type = CmdType::JogTicks;
            c.i = value;
            JogKind k = action == Action::JogTop ? JogKind::Top : (action == Action::JogSide ? JogKind::Side : JogKind::Search);
            if (shift_[d].load(std::memory_order_relaxed)) k = JogKind::Search;  // SHIFT + jog = SEARCH
            c.kind = static_cast<int32_t>(k);
            midiQ_.push(c);
            break;
        }
        case Action::VinylToggle:
            if (press) p_[d][kPVinyl].store(p_[d][kPVinyl].load() > 0.5f ? 0.f : 1.f);
            break;
        case Action::KeyLockToggle:
            if (press) p_[d][kPKeyLock].store(p_[d][kPKeyLock].load() > 0.5f ? 0.f : 1.f);
            break;
        case Action::Pfl:
            if (press) p_[d][kPPfl].store(p_[d][kPPfl].load() > 0.5f ? 0.f : 1.f);
            break;
        case Action::Tempo: p_[d][kPTempo].store(v, std::memory_order_relaxed); break;
        case Action::Gain: p_[d][kPGain].store(v, std::memory_order_relaxed); break;
        case Action::EqHigh: p_[d][kPEqHigh].store(v, std::memory_order_relaxed); break;
        case Action::EqLow: p_[d][kPEqLow].store(v, std::memory_order_relaxed); break;
        case Action::Filter: p_[d][kPFilter].store(v, std::memory_order_relaxed); break;
        case Action::Volume: p_[d][kPVolume].store(v, std::memory_order_relaxed); break;
        case Action::Crossfader: xfader_.store(v, std::memory_order_relaxed); break;
        case Action::Shift: shift_[d].store(press, std::memory_order_relaxed); break;
        case Action::None: break;
    }
}

void EngineCore::apply(const Cmd& c) {
    if (c.deck >= kDecks) return;
    Deck& dk = decks_[c.deck];
    const bool vinyl = p_[c.deck][kPVinyl].load(std::memory_order_relaxed) > 0.5f;
    switch (c.type) {
        case CmdType::PlayPress: dk.playPress(); break;
        case CmdType::CueDown: dk.cueDown(); break;
        case CmdType::CueUp: dk.cueUp(); break;
        case CmdType::ToStart: dk.toStart(); break;
        case CmdType::JogTouch: dk.jogTouch(c.i != 0, vinyl); break;
        case CmdType::JogTicks: dk.jogTicks(c.i, static_cast<JogKind>(c.kind), vinyl); break;
        case CmdType::Seek: dk.seekFraction(c.d); break;
        case CmdType::Load: {
            Track* old = dk.load(c.track, c.id);
            if (old && !retired_.push(old)) { /* queue full: leak rather than free on the audio thread */ }
            break;
        }
    }
}

void EngineCore::render(float* master, float* cue, int n) {
    Cmd c;
    while (uiQ_.pop(c)) apply(c);
    while (midiQ_.pop(c)) apply(c);

    const XfCurve curve = xfCurve_.load(std::memory_order_relaxed) > 0.5f ? XfCurve::Sharp : XfCurve::Smooth;
    float xa, xb;
    crossfaderGains(xfader_.load(std::memory_order_relaxed), curve, xa, xb);
    const float xfT[kDecks] = {xa, xb};
    const float masterT = masterGain_.load(std::memory_order_relaxed);
    const float cueMix = cueMix_.load(std::memory_order_relaxed);
    const float cueGain = cueGain_.load(std::memory_order_relaxed);

    float mPeak = 0.f, cPeak = 0.f, minLim = 1.f;
    for (int off = 0; off < n; off += Deck::kMaxBlock) {
        const int m = (n - off) < Deck::kMaxBlock ? (n - off) : Deck::kMaxBlock;
        float* mo = master + 2 * off;
        float* co = cue + 2 * off;
        std::memset(mo, 0, sizeof(float) * 2 * m);
        std::memset(cueBus_, 0, sizeof(float) * 2 * m);
        bool anyPfl = false;

        for (int d = 0; d < kDecks; ++d) {
            auto& p = p_[d];
            decks_[d].render(buf_[d], m, tempoRate(d), p[kPKeyLock].load(std::memory_order_relaxed) > 0.5f);
            const float pk = strips_[d].process(buf_[d], m, p[kPGain].load(std::memory_order_relaxed),
                                                p[kPEqLow].load(std::memory_order_relaxed),
                                                p[kPEqHigh].load(std::memory_order_relaxed),
                                                p[kPFilter].load(std::memory_order_relaxed));
            storeMax(deckPeak[d], pk);

            const bool pfl = p[kPPfl].load(std::memory_order_relaxed) > 0.5f;
            if (pfl) {
                anyPfl = true;
                for (int i = 0; i < 2 * m; ++i) cueBus_[i] += buf_[d][i];
            }
            // Ramp fader x crossfader across the block.
            const float g0 = volG_[d] * xfG_[d];
            volG_[d] = knob::fader(p[kPVolume].load(std::memory_order_relaxed));
            xfG_[d] = xfT[d];
            const float g1 = volG_[d] * xfG_[d];
            for (int i = 0; i < m; ++i) {
                const float g = g0 + (g1 - g0) * static_cast<float>(i + 1) / m;
                mo[2 * i] += buf_[d][2 * i] * g;
                mo[2 * i + 1] += buf_[d][2 * i + 1] * g;
            }
        }

        const float mg0 = masterG_;
        masterG_ = masterT;
        for (int i = 0; i < m; ++i) {
            const float g = mg0 + (masterG_ - mg0) * static_cast<float>(i + 1) / m;
            mo[2 * i] *= g;
            mo[2 * i + 1] *= g;
        }
        const float lg = limiter_.process(mo, m);
        if (lg < minLim) minLim = lg;

        for (int i = 0; i < 2 * m; ++i) {
            float x = anyPfl ? cueBus_[i] * (1.f - cueMix) + mo[i] * cueMix : mo[i];
            x *= cueGain;
            if (x > 1.f) x = 1.f;
            if (x < -1.f) x = -1.f;
            co[i] = x;
            const float am = std::fabs(mo[i]), ac = std::fabs(x);
            if (am > mPeak) mPeak = am;
            if (ac > cPeak) cPeak = ac;
        }
    }
    storeMax(masterPeak, mPeak);
    storeMax(cuePeak, cPeak);
    limiterGain.store(minLim, std::memory_order_relaxed);
    for (int d = 0; d < kDecks; ++d) decks_[d].publish(deck[d]);
    renderedFrames.fetch_add(n, std::memory_order_relaxed);
}

}  // namespace aux
