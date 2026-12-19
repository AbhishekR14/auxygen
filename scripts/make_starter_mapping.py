#!/usr/bin/env python3
"""Writes app/src/main/assets/mappings/inpulse200mk2.json, the starter mapping.

The addresses come from the Mixxx mapping for the Inpulse 200 MK1
(res/controllers/Hercules_DJControl_Inpulse_200.midi.xml), adjusted with what the
MK2 itself sent in Phase 0: knobs and faders are 14-bit (CC n = MSB, CC n+0x20 = LSB),
the browse encoder is CC 0x01 on channel 1 (two's complement).

Every entry is marked "inferred": it is a best guess until the Mapping test confirms it.
Anything the MIDI learn screen records on the phone replaces this file entirely.
Run: python3 scripts/make_starter_mapping.py
"""
import json
import os

controls = []


def add(id, name, msg, ch, num, behaviour, lsb=None):
    c = {"id": id, "name": name, "msg": msg, "channel": ch, "number": num, "behaviour": behaviour, "inferred": True}
    if lsb is not None:
        c["lsb"] = lsb
        c["lsbFirst"] = False
    controls.append(c)


for deck, num, ch, shift_ch, pad_ch in (("deckA", 1, 2, 5, 7), ("deckB", 2, 3, 6, 8)):
    n = f"Deck {num}"
    add(f"{deck}.play", f"{n} ▶/II (PLAY)", "note", ch, 0x07, "button")
    add(f"{deck}.cue", f"{n} CUE", "note", ch, 0x06, "button")
    add(f"{deck}.sync", f"{n} SYNC", "note", ch, 0x05, "button")
    add(f"{deck}.shift.play", f"{n} SHIFT + ▶/II", "note", shift_ch, 0x07, "button")
    add(f"{deck}.shift.cue", f"{n} SHIFT + CUE", "note", shift_ch, 0x06, "button")
    add(f"{deck}.shift.sync", f"{n} SHIFT + SYNC", "note", shift_ch, 0x05, "button")
    for p in range(4):
        add(f"{deck}.hotcue.pad{p + 1}", f"{n} HOT CUE pad {p + 1}", "note", pad_ch, 0x00 + p, "button")
        add(f"{deck}.hotcue.shift.pad{p + 1}", f"{n} HOT CUE SHIFT + pad {p + 1}", "note", pad_ch, 0x08 + p, "button")
    add(f"{deck}.jog.touch", f"{n} jog touch", "note", ch, 0x08, "button")
    add(f"{deck}.jog.turnTop", f"{n} jog turn (top)", "cc", ch, 0x0A, "relative2c")
    add(f"{deck}.jog.turnSide", f"{n} jog turn (side)", "cc", ch, 0x09, "relative2c")
    add(f"{deck}.shift.jog.search", f"{n} SEARCH (SHIFT + jog)", "cc", shift_ch, 0x0A, "relative2c")
    add(f"{deck}.tempo", f"{n} TEMPO fader", "cc", ch, 0x08, "absolute14", lsb=0x28)
    add(f"{deck}.load", f"{n} LOAD", "note", ch, 0x0D, "button")
    add(f"{deck}.gain", f"{n} GAIN", "cc", ch, 0x05, "absolute14", lsb=0x25)
    add(f"{deck}.eqHigh", f"{n} HIGH", "cc", ch, 0x04, "absolute14", lsb=0x24)
    add(f"{deck}.eqLow", f"{n} LOW", "cc", ch, 0x02, "absolute14", lsb=0x22)
    add(f"{deck}.filter", f"{n} FILTER", "cc", ch, 0x01, "absolute14", lsb=0x21)
    add(f"{deck}.pfl", f"{n} headphone cue 🎧", "note", ch, 0x0C, "button")
    add(f"{deck}.volume", f"{n} channel fader", "cc", ch, 0x00, "absolute14", lsb=0x20)

add("mixer.crossfader", "Crossfader", "cc", 1, 0x00, "absolute14", lsb=0x20)
add("mixer.browse.turn", "BROWSER turn", "cc", 1, 0x01, "relative2c")
add("mixer.browse.push", "BROWSER push", "note", 1, 0x00, "button")
add("mixer.shift.browse.turn", "SHIFT + BROWSER turn", "cc", 4, 0x01, "relative2c")
add("mixer.shift.browse.push", "SHIFT + BROWSER push", "note", 4, 0x00, "button")

mapping = {
    "device": "DJControl Inpulse 200 Mk2 (starter map, not yet confirmed)",
    "schema": 2,
    "starter": True,
    "controls": controls,
    "skipped": [],
}
out = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "mappings", "inpulse200mk2.json")
os.makedirs(os.path.dirname(out), exist_ok=True)
with open(out, "w", encoding="utf-8") as f:
    json.dump(mapping, f, ensure_ascii=False, indent=2)
    f.write("\n")
print(f"wrote {len(controls)} controls to {os.path.normpath(out)}")
