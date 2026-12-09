// Host-side unit test for Mapping:
//   g++ -std=c++17 -I app/src/main/cpp app/src/main/cpp/Mapping.cpp app/src/test/cpp/mapping_test.cpp -o /tmp/t && /tmp/t
#include "Mapping.h"

#include <cstdio>
#include <vector>

using namespace aux;

static int failures = 0;
#define CHECK(c) do { if (!(c)) { std::printf("FAIL %s:%d %s\n", __FILE__, __LINE__, #c); ++failures; } } while (0)

static MidiMsg msg(uint8_t s, uint8_t d1, uint8_t d2) { return MidiMsg{0, s, d1, d2, 3}; }

int main() {
    static Mapping map;  // large table, keep it off the stack
    std::vector<int32_t> flat = {
        // control, status, data1, role, flags
        0, 0x91, 0x07, 0, 1,     // deckA.play  note ch2 #7
        1, 0xB0, 0x00, 2, 2,     // crossfader MSB (store)
        1, 0xB0, 0x20, 2, 1,     // crossfader LSB (emit)
        2, 0xB1, 0x0A, 4, 1,     // jog, two's complement
        3, 0xB0, 0x01, 6, 1,     // encoder, offset-64
        4, 0xE1, 0x00, 5, 1,     // pitch bend ch2
    };
    map.load(flat.data(), static_cast<int>(flat.size()));
    Resolved r;

    CHECK(map.resolve(msg(0x91, 0x07, 0x7F), r) && r.control == 0 && r.value == 127);
    CHECK(map.resolve(msg(0x91, 0x07, 0x00), r) && r.control == 0 && r.value == 0);
    CHECK(map.resolve(msg(0x81, 0x07, 0x40), r) && r.control == 0 && r.value == 0);  // note-off => 0

    CHECK(!map.resolve(msg(0xB0, 0x00, 0x40), r));               // MSB alone: no event yet
    CHECK(map.resolve(msg(0xB0, 0x20, 0x05), r) && r.control == 1 && r.value == ((0x40 << 7) | 5));
    CHECK(!map.resolve(msg(0xB0, 0x00, 0x7F), r));
    CHECK(map.resolve(msg(0xB0, 0x20, 0x7F), r) && r.value == 16383);

    CHECK(map.resolve(msg(0xB1, 0x0A, 0x01), r) && r.control == 2 && r.value == 1);
    CHECK(map.resolve(msg(0xB1, 0x0A, 0x7F), r) && r.value == -1);
    CHECK(map.resolve(msg(0xB1, 0x0A, 0x41), r) && r.value == -63);

    CHECK(map.resolve(msg(0xB0, 0x01, 0x41), r) && r.control == 3 && r.value == 1);
    CHECK(map.resolve(msg(0xB0, 0x01, 0x3F), r) && r.value == -1);

    CHECK(map.resolve(msg(0xE1, 0x00, 0x40), r) && r.control == 4 && r.value == 8192);

    CHECK(map.resolve(msg(0x92, 0x07, 0x7F), r) && r.control == -1);  // other channel: unmapped
    map.clear();
    CHECK(map.resolve(msg(0x91, 0x07, 0x7F), r) && r.control == -1);

    std::printf(failures ? "%d FAILURES\n" : "all Mapping tests passed\n", failures);
    return failures ? 1 : 0;
}
