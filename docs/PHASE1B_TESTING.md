# Phase 1b: what to test on the phone

Phase 1b = Phase 1 (MIDI learn, mapping test, output picker, library) reworked to match the
real MK2 layout from your photo, plus full-screen mode.

Install the new APK over wireless ADB:

```sh
adb install -r auxygen-phase1b-debug.apk
```

The app now runs **full screen** (no status or navigation bar; swipe in from an edge to show them briefly).
It opens on four tabs: **Library, Output, MIDI learn, Mapping test**.
The top bar shows the controller status and the **battery % / current draw** chip.
**Long-press the "Auxygen" title** to open the old diagnostics screen (it's hidden now and stays in the app for good).

> Turn the controller's MASTER and HEADPHONE knobs down before any tone.

## 1. Re-check audio at 44.1 kHz (2 minutes)

Phase 0 opened the stream at 48 kHz. The Inpulse only runs at 44.1 kHz, so Android resampled
and fell back to the slow path (138 ms). The app now opens at the device's own rate.

1. Long-press **Auxygen** → **Audio** tab → **Open stream** (Oboe 4ch, Exclusive on).
2. Check the stats line: hoping for `rate=44100 (hw 44100)`, `Exclusive`, `LowLatency`, `mmap=true` and a latency **well under 138 ms**.
   If you see a ⚠ line, note what it says.
3. **Please confirm by ear** (the report can't tell): **Tone ch 1–2** comes only from the RCA speakers,
   and **Tone ch 3–4** only from the headphones.

## 2. Output tab: speaker on controller / phone / Bluetooth

1. Connect your Bluetooth speaker (e.g. the JBL Go 3) to the phone. It should appear in the list within a second or two.
2. For each choice (**DJ controller**, **Phone speaker**, **Bluetooth: …**): select it, then tap **Speaker tone**.
   The tone should come out of that device. Note the "Speaker output latency" shown.
3. Tap **Headphone tone**. It should always come out of the controller's headphones.
4. Disconnect the Bluetooth speaker and check that it disappears from the list.

(The real music routing arrives with the decks in Phase 2. This step checks that every route works.)

## 3. Library

1. **+ Pick a folder** → choose the folder where your songs are (for example `Download` or `Music`). Subfolders are included.
2. And/or **+ Use all music on this phone** → allow the Music & audio permission.
3. Check that the songs appear with the right title/artist/duration, and that search and sort work.
4. Close and reopen the app: the folders should still be there.

## 4. MIDI learn (about 15 minutes, 110 steps)

The walk-through follows the labels printed on your controller: deck 1, then deck 2, then the centre.
Secondary labels are **SHIFT functions**, and they get their own steps:

| Button | With SHIFT held |
|---|---|
| LOOP | VINYL |
| 1/2 | loop IN |
| X2 | loop OUT |
| HOT CUE | FX (pad mode) |
| STEMS | SAMPLER (pad mode) |
| jog wheel | SEARCH |
| ▶/II, CUE, SYNC, LOAD, BROWSER, pads | whatever the hardware sends (recorded, used later) |

1. Do what the prompt says. Buttons save on release. Faders and knobs save after a full sweep.
   Jogs and the BROWSER knob save once you've turned them both ways.
2. **SHIFT steps:** hold the deck's SHIFT, press the button, then let go. The SHIFT press itself is ignored.
3. **LEDs:** with "Check each button's LED" on, the app lights the button you pressed and asks if it lit up.
4. **Pads (4 per deck, 4 modes):** for each mode, the prompt tells you how to select it
   (HOT CUE, SHIFT+HOT CUE for FX, STEMS, SHIFT+STEMS for SAMPLER). You press pad 1 and pad 4;
   pads 2–3 are filled in automatically. If a pad sends the same message in every mode, you'll see
   "Same message as…". Tap **Save anyway** and the app will track the mode itself.
5. **Lights without buttons** (beat align FWD+ / REV− arrows, tempo arrows under the fader):
   the app blinks LEDs one by one. Tap **That one!** when the right light blinks. It steps back a little
   for your reaction time; use ◀ / ▶ until exactly that light is on, then **Yes, save this light**.
6. Anything that's not on your controller or does nothing: **Not on my controller**.
7. Progress saves after every step. When finished, tap **Copy mapping JSON** and paste it into the chat.

(Any mapping you learned with the previous build is discarded, because the layout changed.)

## 5. Mapping test (checkpoint 1)

The screen is laid out like the controller: **Deck 1 | Mixer | Deck 2**, with the live log on the right.
Touch every control: its tile should flash and show the value. **Unmapped messages** should stay at 0.
Tap **LEDs on**: every LED you saved should light, including the arrows. Then tap **off**.

## Report back

1. Paste the **mapping JSON** (MIDI learn → Copy mapping JSON).
2. Paste the **diagnostics report** (long-press Auxygen → Report → Copy to clipboard), taken after steps 1 and 2.
3. Answer:
   - [ ] Stream now at 44.1 kHz on the fast path? What latency?
   - [ ] Tone ch 1–2 **only** on RCA, tone ch 3–4 **only** in headphones?
   - [ ] Speaker tone worked on: controller / phone speaker / Bluetooth?
   - [ ] Library found your songs (folder and/or all phone music)?
   - [ ] Mapping test: every control flashes the right tile, unmapped = 0?
   - [ ] Which LEDs lit up during learning? Did "LEDs on" light all of them?
   - [ ] Full screen OK? Is anything cut off by the camera hole?
   - Was the detach 8 s after the first plug-in in Phase 0 you re-plugging, or did it drop by itself?
