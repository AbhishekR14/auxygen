# Build plan: Android DJ app for Hercules DJControl Inpulse 200 MK2 on a Pixel 11 Pro

You are building a personal Android DJ app. It controls two decks from a **Hercules DJControl Inpulse 200 MK2** plugged into a **Google Pixel 11 Pro (Android 17)** over USB-C. Work in phases. **Do not start a phase until the previous phase's checkpoint has passed on the real phone.** I (the user) will run each build on the phone and report results back to you.

---

## 0. Facts already verified (don't re-research these)

- The Inpulse 200 (MK1 and MK2) is a **class-compliant USB MIDI + USB audio device**, so no driver is needed.
- The Inpulse's sound card has **4 output channels**: 1–2 = MASTER (RCA), 3–4 = HEADPHONES (3.5 mm). The MASTER/HEADPHONE volume knobs and the headphone MASTER button are hardware controls. They change the sound card output directly, but may still send MIDI. **Ignore them in software**, or volume gets applied twice.
- Android MIDI works with generic USB controllers on Pixels (confirmed by a Pixel 6 Pro user with a MIDI monitor app).
- djay for Android can send audio out of the Inpulse 200, but it has no mapping for this controller and no MIDI-learn feature. That's why we're building our own app.
- Pixels have handled 4-channel DJ controllers with headphone cue (Pixel 7a + DDJ-FLX2 in djay). Android 17 adds compatibility tests for 4-channel USB audio. **This exact controller + phone combination is not confirmed yet. Phase 0 checks it.**
- The phone has no headphone jack, and the controller will take the only USB-C port. So **all deploys use wireless ADB** (`adb pair` / `adb connect`), never a cable.
- Music source: **local audio files only** (MP3/AAC/FLAC/WAV). Don't integrate any streaming service.

### 0.1 Learned on the real phone (Phase 0 report, 2026-12)

These came from the device and override anything above that disagrees.

- **The Inpulse sound card runs at 44.1 kHz only.** It offers 4 channels, FLOAT and PCM24, index mask `0xF` and position mask `0xCC` (quad).
  Opening at 48 kHz "works", but Android resamples. The stream then drops to Shared / PerformanceMode None / no MMAP with **138 ms latency**.
  → **Always open the stream at the device's own rate** (read `AudioDeviceInfo.getSampleRates()`); 48 kHz is only a fallback.
- A 4-channel Oboe stream (`channelCount = 4`) opens with `hwChannels = 4`. Still to confirm by ear: ch 3–4 reach only the headphones.
- MIDI device: "Guillemot Corporation DJControl Inpulse 200 Mk2", USB VID `0x06F8` PID `0xB130`, 1 input and 1 output port.
- **Knobs and faders are 14-bit**: CC *n* carries the MSB and CC *n*+32 the LSB, MSB first (e.g. CC 0x04 + 0x24).
  The browse encoder is relative two's complement (CC ch1 #0x01, values 1 / 127).
- A second stream on the phone speaker can run at the same time as the USB stream.
- Power: the controller asks for 100 mA. The phone drew about 475 mA in total during the test. One detach was logged 8 s after the first plug-in.

- **Physical layout (from the user's photo), which overrides earlier guesses.** Per deck: ▶/II, CUE, SYNC, SHIFT, a round LOOP button, 1/2, X2,
  two pad-mode buttons (HOT CUE, STEMS), **4 pads**, jog wheel, TEMPO fader. Lights only: beat-align FWD+ / REV− arrows and tempo arrows under the fader.
  Mixer per channel: LOAD, GAIN, **HIGH, LOW (2-band EQ, no mid)**, FILTER, headphone cue button, channel fader.
  Centre: BROWSER encoder (turn + push), ASSIST./PREP., MASTER and HEADPHONES knobs (hardware), MASTER button (hardware), BEATMATCH GUIDE button, crossfader.
- **Secondary labels are SHIFT functions**: LOOP→VINYL, 1/2→loop IN, X2→loop OUT, HOT CUE→FX, STEMS→SAMPLER (4 pad modes total), jog→SEARCH.

### 0.2 Requirements added by the user after Phase 0

- **Speaker (master) output is selectable**: the controller's RCA (ch 1–2), the phone speaker, or **any Bluetooth device connected to the phone**.
  The list updates live when Bluetooth devices connect or disconnect. The headphone cue always stays on the controller (ch 3–4).
- **Library sources**: pick one or more folders (system folder picker, remembered across restarts) and/or "all music on this phone" (MediaStore).
- **Keep the battery % / current-draw indicator** visible in the main UI (top bar), not only in diagnostics.
- **Full screen**: immersive mode with system bars hidden (swipe to peek) and content drawn beside the camera cutout.

---

## 1. Tech stack

| Layer | Choice | Notes |
|---|---|---|
| Language/UI | Kotlin + Jetpack Compose | Single-activity app, landscape lock |
| Min/target SDK | minSdk 34, targetSdk = latest stable | API 34 gives `AAudioStream_getHardwareChannelCount` |
| Audio engine | C++17 via NDK + CMake, **Oboe** (prefab: `com.google.oboe:oboe`) | Float32, LowLatency, Exclusive sharing |
| MIDI | Kotlin `MidiManager` to discover/open, then **AMidi (NDK)** to read/write in native code | Keeps MIDI to audio latency off the JVM |
| Decoding | NDK `AMediaExtractor` + `AMediaCodec` → full-track float PCM in RAM | The phone has 12–16 GB of RAM; decode the whole track on load |
| Time-stretch / key lock | **SoundTouch** (LGPL, vendored as source) | Tempo change without changing pitch |
| BPM detection | SoundTouch `BPMDetect` | Run on a background thread when a track loads |
| Library | SAF folder pick (persisted) and/or MediaStore "all phone music" + Room DB cache (title, artist, BPM, duration, waveform summary) | Room via KSP; built in Phase 1 |
| Build | Gradle KTS, `./gradlew installDebug` over wireless ADB | |

Threading rule: **the audio callback never allocates, locks, logs or calls JNI.** UI and MIDI talk to the engine through lock-free SPSC queues (commands in) and atomics (state out: play position, levels, BPM).

---

## 2. Project structure

```
app/
  src/main/java/.../
    MainActivity.kt
    ui/            (Compose screens: DecksScreen, LibraryScreen, DiagnosticsScreen, MidiLearnScreen)
    midi/          (ControllerManager.kt – find/open the Inpulse, hand to native)
    audio/         (AudioDeviceFinder.kt – pick USB output, report channel counts)
    library/       (SAF scan, Room DB)
    engine/        (EngineBridge.kt – JNI facade)
  src/main/cpp/
    Engine.{h,cpp}       (Oboe stream, callback, master/cue bus)
    Deck.{h,cpp}         (PCM buffer, playhead, cue/hot cues, loop, tempo, jog)
    Mixer.{h,cpp}        (EQ, filter, channel faders, crossfader curve, PFL)
    Midi.{h,cpp}         (AMidi read thread → command queue; LED output)
    Mapping.{h,cpp}      (data-driven MIDI→action table loaded from JSON)
    Decoder.{h,cpp}
    third_party/soundtouch/
  src/main/assets/mappings/inpulse200mk2.json
```

---

## 3. Phases

### Phase 0: Feasibility spike (the go/no-go gate)

Build a throwaway **DiagnosticsScreen** that does only this:

1. **USB audio check.** List every output from `AudioManager.getDevices(GET_DEVICES_OUTPUTS)` with type, product name, `channelCounts`, `sampleRates` and `encodings`. Find the Inpulse (TYPE_USB_DEVICE / USB_HEADSET, product name containing "Inpulse").
2. **4-channel test.** Open an Oboe output stream on that device ID asking for **4 channels**, Float, 48 kHz (fall back to 44.1 kHz), LowLatency, Exclusive. Show the stream's actual channel count, hardware channel count, sample rate, sharing mode, frames per burst and estimated latency.
3. Buttons: "Tone on ch 1–2" (440 Hz) and "Tone on ch 3–4" (880 Hz).
4. **MIDI check.** Open the Inpulse with `MidiManager`. Show a live log of every incoming message (status, channel, note/CC, value) and its timestamp. Add a button that sends a test note-on to light an LED. Try values 0x7F and 0x00 on a few note numbers until a pad lights.
5. Show whether the phone is supplying power OK. If the device disconnects or browns out, log it.

**Checkpoint 0 (I test on the phone):**
- [ ] The 440 Hz tone comes **only** from the speakers on RCA, and the 880 Hz tone **only** from the headphones. If yes, the 4-channel cue is confirmed. Go.
- [ ] Every knob, fader, button, pad and jog wheel produces MIDI in the log.
- [ ] At least one LED can be lit from the app.
- [ ] The controller stays connected for 10 minutes.

**If the 4-channel output fails** (stream opens with 2 channels, or ch 3–4 are silent or mixed into master), stop and report. Options in order:
- (a) Try `AAudioStreamBuilder_setChannelMask` with a quad mask, plus the alternative index-based layout.
- (b) Ship v1 with master only. The cue can be pre-listened on the phone speaker only if Android allows a second concurrent output; test that too.
- (c) Last resort: a user-space USB audio driver through `UsbManager`/`UsbDeviceConnection` + libusb (like USB Audio Player Pro does). This is a big job, so ask me before trying it.

**If power is flaky:** I'll use a powered USB-C hub with PD pass-through. Don't change code for this.

### Phase 1: MIDI map capture

- Build a **MidiLearnScreen** that walks through a list of named controls ("Deck A Play", "Deck A Jog touch", "Deck A Jog turn", "Crossfader", …). For each one, ask me to move or press it, record the message, and save it to `inpulse200mk2.json`.
- Note for each control: message type (note/CC), channel, number, and value behaviour. Values can be absolute 0–127, 14-bit MSB/LSB pairs (pitch faders may be 14-bit), or relative two's-complement (jog wheels and the browse encoder). Also record the SHIFT layer: SHIFT usually sends a different channel or note.
- Cross-check against the existing references: the Mixxx Inpulse 200 (MK1) mapping in `mixxxdj/mixxx/res/controllers/` and the community "DJControl Inpulse 200 Mk2" djay MIDI map on maps.djtechtools.com. **The MK2 may differ from the MK1. What the hardware actually sends wins.**
- Record LED feedback addresses: play/cue/sync/pad LEDs, the PFL LEDs and the beatmatch-guide arrows if present.

**Checkpoint 1:** The JSON covers every physical control. Pressing anything in a test screen shows the right named action.

### Phase 2: Minimum playable DJ app (MVP)

Engine:
- Two decks. Load from the library, decode to RAM, play/pause, CUE (CDJ-style: set the cue when paused, hold to preview, return on release), and seek.
- Channel faders, crossfader (selectable curve: smooth/sharp), a **2-band EQ (HIGH/LOW) plus GAIN** per channel, matching the hardware, using biquad shelving/peaking with optional kill, and a one-knob filter (LPF one way, HPF the other, flat in the middle).
- Master bus → channels 1–2. Cue bus → channels 3–4. The cue bus carries the PFL-selected decks.
- **Master routing (§0.2).** The engine always renders on the controller stream's callback (44.1 kHz), so the cue keeps the lowest latency.
  When the master is routed to the phone speaker or Bluetooth:
  - Ch 1–2 on the controller go silent. The master mix goes into an SPSC ring buffer read by a second Oboe stream on that device.
  - That second stream runs on a different clock (and often 48 kHz), so it resamples adaptively.
    The ratio is nudged to hold the ring fill level steady, which absorbs the rate mismatch and clock drift without clicks.
  - Bluetooth adds roughly 150–300 ms, so the cue bus is delayed by (master latency − cue latency) to keep both in time.
    There is a manual offset slider. Without a controller, the engine renders directly on the chosen output.
- Pitch fader → tempo (±8 % default, ±16/50 % via SHIFT) with key lock on through SoundTouch.
- Jog wheel: **top touched + vinyl mode on** = scratch (playhead follows the platter, with a smoothing filter). **Side / untouched** = pitch-bend nudge.
- Soft limiter on master to avoid clipping.

UI (landscape, phone-sized):
- Two deck panels: title, artist, BPM, time elapsed/remaining, and a scrolling waveform with the playhead.
- A small library list. The browse encoder scrolls it; the LOAD buttons load to deck A or B.
- An on-screen level meter.

**Checkpoint 2:** I can mix two tracks end to end using only the controller, cueing in headphones, with no glitches for 30 minutes. Measure and show the callback xrun count; it must stay at 0 in normal use.

### Phase 3: DJ features

- BPM detection on load, cached in Room.
- SYNC: tempo match plus beat-phase align to the other deck, with a SHIFT+SYNC leader toggle.
- Beatmatch-guide LEDs, if the hardware has them: drive the tempo/phase arrows from the BPM and phase difference.
- Hot cues on the 4 pads in HOT CUE mode (set / jump / SHIFT+pad = delete), stored per track.
- Loops: LOOP toggles a 4-beat auto-loop, 1/2 and X2 halve/double it, SHIFT+1/2 = loop IN, SHIFT+X2 = loop OUT.
- VINYL (SHIFT+LOOP) toggles vinyl/scratch mode for the jog wheel. SHIFT+jog = SEARCH (fast seek).
- FX pads (SHIFT+HOT CUE mode): echo, flanger, filter sweep (keep the DSP simple).
- STEMS pads: real stem separation is out of scope for v1. Use the pads as kill switches for EQ bands (low / high / filter / all) and say so in the UI.
- Sampler pads (SHIFT+STEMS mode): one-shot samples loaded from a folder.
- Pad mode buttons switch layers, and the pad LEDs reflect the current mode and state.

**Checkpoint 3:** Every labeled control on the hardware does something sensible. LEDs mirror the app state.

### Phase 4: Polish

- Settings: crossfader curve, pitch range, jog sensitivity, key lock on/off, audio buffer size (low/normal/safe).
- Recording the master output to a WAV/M4A file.
- Handle unplug/replug while running: pause the decks, reopen the stream and MIDI, and keep the app alive.
- Keep the screen on while decks are loaded. Use a foreground service so audio survives screen lock.
- Release build with R8/proguard and no logging in hot paths.

---

## 4. Rules for you (Claude Code)

- After each phase, tell me exactly what to test on the phone and what results to report back.
- Keep the MIDI mapping **data-driven** (JSON). Don't hardcode note numbers in C++.
- Add a hidden **DiagnosticsScreen** (long-press the app title) that stays in the app forever: audio device info, stream stats, xrun counter and a live MIDI log.
- Prefer small, reviewable commits per feature.
- If something on the device contradicts this plan, trust the device, update this file and tell me.
