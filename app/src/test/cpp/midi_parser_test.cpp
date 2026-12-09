// Host-side unit test for MidiParser (no Android needed):
//   g++ -std=c++17 -I app/src/main/cpp app/src/test/cpp/midi_parser_test.cpp -o /tmp/t && /tmp/t
#include "MidiParser.h"

#include <cstdio>
#include <vector>

using aux::MidiMsg;
using aux::MidiParser;

static int failures = 0;
#define CHECK(c) do { if (!(c)) { std::printf("FAIL %s:%d %s\n", __FILE__, __LINE__, #c); ++failures; } } while (0)

static std::vector<MidiMsg> parse(MidiParser& p, std::vector<uint8_t> bytes) {
    std::vector<MidiMsg> out;
    p.feed(bytes.data(), bytes.size(), 42, [&](const MidiMsg& m) { out.push_back(m); });
    return out;
}

int main() {
    {   // plain note on + CC
        MidiParser p;
        auto v = parse(p, {0x91, 0x07, 0x7F, 0xB0, 0x00, 0x40});
        CHECK(v.size() == 2);
        CHECK(v[0].status == 0x91 && v[0].data1 == 0x07 && v[0].data2 == 0x7F && v[0].length == 3);
        CHECK(v[1].status == 0xB0 && v[1].data1 == 0x00 && v[1].data2 == 0x40);
        CHECK(v[0].timestampNanos == 42);
    }
    {   // running status, e.g. a jog wheel spewing CCs
        MidiParser p;
        auto v = parse(p, {0xB1, 0x0A, 0x01, 0x0A, 0x7F, 0x0A, 0x01});
        CHECK(v.size() == 3);
        CHECK(v[1].status == 0xB1 && v[1].data1 == 0x0A && v[1].data2 == 0x7F);
    }
    {   // running status split across packets
        MidiParser p;
        auto a = parse(p, {0xB2, 0x30});
        auto b = parse(p, {0x10, 0x30, 0x11});
        CHECK(a.empty());
        CHECK(b.size() == 2 && b[0].data2 == 0x10 && b[1].data2 == 0x11);
    }
    {   // realtime byte in the middle of a message does not break it
        MidiParser p;
        auto v = parse(p, {0x90, 0x10, 0xF8, 0x20});
        CHECK(v.size() == 2);
        CHECK(v[0].status == 0xF8);
        CHECK(v[1].status == 0x90 && v[1].data1 == 0x10 && v[1].data2 == 0x20);
    }
    {   // program change: one data byte
        MidiParser p;
        auto v = parse(p, {0xC0, 0x05, 0x06});
        CHECK(v.size() == 2 && v[0].length == 2 && v[1].data1 == 0x06);
    }
    {   // sysex is reported as one chunk with its length, then running status is cleared
        MidiParser p;
        auto v = parse(p, {0xF0, 0x00, 0x01, 0x02, 0xF7, 0x10});
        CHECK(v.size() == 1 && v[0].length == 0xFF && v[0].data1 == 3);
    }
    {   // stray data with no status is dropped
        MidiParser p;
        auto v = parse(p, {0x10, 0x20, 0x90, 0x01, 0x02});
        CHECK(v.size() == 1 && v[0].data1 == 0x01);
    }
    std::printf(failures ? "%d FAILURES\n" : "all MidiParser tests passed\n", failures);
    return failures ? 1 : 0;
}
