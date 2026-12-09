#pragma once
// Data-driven MIDI -> control resolution. The table comes from the JSON mapping
// (parsed in Kotlin, flattened, passed down); nothing here knows note numbers.
#include <cstdint>
#include <mutex>

#include "MidiParser.h"

namespace aux {

enum class Role : uint8_t {
    Button = 0,       // note (or CC) press/release, value = velocity (note-off => 0)
    Cc7 = 1,          // absolute 0..127
    Cc14Part = 2,     // one half of a 14-bit MSB/LSB pair, value 0..16383
    Relative2c = 4,   // two's complement: 1..63 = +n, 65..127 = n-128
    PitchBend = 5,    // 14-bit pitch-bend message
    Relative64 = 6,   // offset-64: 65 = +1, 63 = -1
};

struct Resolved {
    int16_t control = -1;  // index into the mapping's control list, -1 = unmapped
    int32_t value = 0;
};

class Mapping {
public:
    static constexpr int kMaxControls = 1024;

    // flat = repeated [controlIndex, status, data1, role, flags]; flags bit0 = emit on this msg,
    // bit1 = this is the MSB half of a 14-bit pair.
    void load(const int32_t* flat, int count);
    void clear();

    // Called from the MIDI thread only. Returns false when the message should not
    // produce an event yet (first half of a 14-bit pair).
    bool resolve(const MidiMsg& m, Resolved& out);

private:
    struct Entry {
        int16_t control = -1;
        uint8_t role = 0;
        uint8_t flags = 0;
    };
    std::mutex lock_;  // MIDI thread vs. UI reload. Never touched by the audio callback.
    Entry table_[256][128];
    uint8_t msb_[kMaxControls]{};
    uint8_t lsb_[kMaxControls]{};
};

}  // namespace aux
