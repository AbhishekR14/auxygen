# Phase 1 (+ output picker and library): what to test on the phone

Install the new APK over wireless ADB:

```sh
adb install -r auxygen-phase1-debug.apk
```

The app now opens on four tabs: **Library, Output, MIDI learn, Mapping test**.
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

## 4. MIDI learn (about 10–15 minutes)

1. Open **MIDI learn**. It walks through every control: Deck A, then Deck B, then the mixer.
2. Do what the prompt says. Buttons save themselves on release. Faders and knobs save once you've swept them
   end to end. Jog wheels and the browse knob save once you've turned them both ways.
3. With **Check each button's LED** on, the app lights the button you just pressed and asks
   **"Did that button light up?"**. Answer Yes or No.
4. If a control doesn't exist on your controller, tap **Not on my controller**.
   If a step's label doesn't match your hardware, do your best guess or skip it, and tell me.
5. For pads you only press pad 1 and pad 8 in each mode. Pads 2–7 are filled in automatically if the numbering is regular.
6. Progress is saved after every step, so you can leave and come back.
7. When finished, tap **Copy mapping JSON** and paste it into the chat. I'll bundle it into the app.

## 5. Mapping test (checkpoint 1)

Open **Mapping test** and touch every control. Its tile should flash and show the value
(faders and knobs show a bar from 0 to 16383, jogs show a running total).
**Unmapped messages** should stay at 0. Anything unmapped shows in amber on the right.

## Report back

1. Paste the **mapping JSON** (MIDI learn → Copy mapping JSON).
2. Paste the **diagnostics report** (long-press Auxygen → Report → Copy to clipboard), taken after steps 1 and 2.
3. Answer:
   - [ ] Stream now at 44.1 kHz on the fast path? What latency?
   - [ ] Tone ch 1–2 **only** on RCA, tone ch 3–4 **only** in headphones?
   - [ ] Speaker tone worked on: controller / phone speaker / Bluetooth?
   - [ ] Library found your songs (folder and/or all phone music)?
   - [ ] Mapping test: every control flashes the right tile, unmapped = 0?
   - [ ] Which LEDs lit up during learning?
   - Was the detach 8 s after the first plug-in in Phase 0 you re-plugging, or did it drop by itself?
