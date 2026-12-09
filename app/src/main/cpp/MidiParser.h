#pragma once
// Byte-stream MIDI parser with running-status support.
// Header-only and free of Android deps so it can be unit-tested on the host.
#include <cstdint>
#include <cstddef>

namespace aux {

struct MidiMsg {
    int64_t timestampNanos;  // AMidi timestamp (CLOCK_MONOTONIC)
    uint8_t status;          // full status byte, e.g. 0x91
    uint8_t data1;
    uint8_t data2;
    uint8_t length;          // 1..3 for channel/system-common msgs, 0xFF marks a sysex chunk
};

class MidiParser {
public:
    // Calls sink(const MidiMsg&) for every complete message found in `data`.
    template <typename Sink>
    void feed(const uint8_t* data, size_t len, int64_t ts, Sink&& sink) {
        for (size_t i = 0; i < len; ++i) {
            const uint8_t b = data[i];
            if (b >= 0xF8) {  // realtime: may appear anywhere, never affects running status
                sink(MidiMsg{ts, b, 0, 0, 1});
                continue;
            }
            if (b & 0x80) {  // status byte
                if (inSysex_ && b == 0xF7) {
                    sink(MidiMsg{ts, 0xF0, static_cast<uint8_t>(sysexLen_ & 0x7F),
                                 static_cast<uint8_t>((sysexLen_ >> 7) & 0x7F), 0xFF});
                    inSysex_ = false;
                    running_ = 0;
                    continue;
                }
                inSysex_ = false;
                if (b == 0xF0) {
                    inSysex_ = true;
                    sysexLen_ = 0;
                    running_ = 0;
                    continue;
                }
                status_ = b;
                count_ = 0;
                needed_ = dataBytesFor(b);
                running_ = (b < 0xF0) ? b : 0;  // system common cancels running status
                if (needed_ == 0) {
                    sink(MidiMsg{ts, b, 0, 0, 1});
                    status_ = 0;
                }
                continue;
            }
            // data byte
            if (inSysex_) {
                ++sysexLen_;
                continue;
            }
            if (status_ == 0) {
                if (running_ == 0) continue;  // stray data byte, drop it
                status_ = running_;
                needed_ = dataBytesFor(running_);
                count_ = 0;
            }
            data_[count_++] = b;
            if (count_ >= needed_) {
                sink(MidiMsg{ts, status_, data_[0], needed_ > 1 ? data_[1] : uint8_t(0),
                             static_cast<uint8_t>(needed_ + 1)});
                count_ = 0;
                // keep status_ for running status on channel messages
                status_ = running_;
            }
        }
    }

    static uint8_t dataBytesFor(uint8_t status) {
        if (status < 0xF0) {
            const uint8_t hi = status & 0xF0;
            return (hi == 0xC0 || hi == 0xD0) ? 1 : 2;
        }
        switch (status) {
            case 0xF1: case 0xF3: return 1;
            case 0xF2: return 2;
            default: return 0;
        }
    }

private:
    uint8_t status_ = 0;
    uint8_t running_ = 0;
    uint8_t needed_ = 0;
    uint8_t count_ = 0;
    uint8_t data_[2]{};
    bool inSysex_ = false;
    uint32_t sysexLen_ = 0;
};

}  // namespace aux
