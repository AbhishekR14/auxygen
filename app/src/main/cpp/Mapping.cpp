#include "Mapping.h"

namespace aux {

void Mapping::clear() {
    std::lock_guard<std::mutex> g(lock_);
    for (auto& row : table_)
        for (auto& e : row) e = Entry{};
}

void Mapping::load(const int32_t* flat, int count) {
    std::lock_guard<std::mutex> g(lock_);
    for (auto& row : table_)
        for (auto& e : row) e = Entry{};
    for (int i = 0; i + 5 <= count; i += 5) {
        const int32_t control = flat[i];
        const int32_t status = flat[i + 1];
        const int32_t data1 = flat[i + 2];
        if (control < 0 || control >= kMaxControls || status < 0x80 || status > 0xFF || data1 < 0 || data1 > 127) continue;
        Entry& e = table_[status][data1];
        e.control = static_cast<int16_t>(control);
        e.role = static_cast<uint8_t>(flat[i + 3]);
        e.flags = static_cast<uint8_t>(flat[i + 4]);
        // Note-on entries also catch note-off for the same note.
        if ((status & 0xF0) == 0x90) table_[(status & 0x0F) | 0x80][data1] = e;
    }
    for (int c = 0; c < kMaxControls; ++c) msb_[c] = lsb_[c] = 0;
}

bool Mapping::resolve(const MidiMsg& m, Resolved& out) {
    out = Resolved{};
    if (m.length == 0xFF || m.status < 0x80 || m.status >= 0xF0) return true;  // unmapped, still log it
    const uint8_t kind = m.status & 0xF0;
    std::lock_guard<std::mutex> g(lock_);
    const Entry& e = table_[m.status][kind == 0xE0 ? 0 : (m.data1 & 0x7F)];
    if (e.control < 0) return true;
    out.control = e.control;
    switch (static_cast<Role>(e.role)) {
        case Role::Button:
            out.value = (kind == 0x80) ? 0 : m.data2;
            return true;
        case Role::Cc7:
            out.value = m.data2;
            return true;
        case Role::Cc14Part: {
            if (e.flags & 2) msb_[e.control] = m.data2; else lsb_[e.control] = m.data2;
            out.value = (msb_[e.control] << 7) | lsb_[e.control];
            return (e.flags & 1) != 0;
        }
        case Role::Relative2c:
            out.value = m.data2 < 64 ? m.data2 : static_cast<int32_t>(m.data2) - 128;
            return true;
        case Role::Relative64:
            out.value = static_cast<int32_t>(m.data2) - 64;
            return true;
        case Role::PitchBend:
            out.value = (m.data2 << 7) | m.data1;
            return true;
    }
    return true;
}

}  // namespace aux
