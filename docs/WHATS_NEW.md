# Auxygen 0.4.0: everything on this branch

This page summarises all the work on the branch `ccr-97733479-u9fo1q`, from the empty project to
version **0.4.0**. That covers Phase 0 to Phase 2, the fixes, the full-app test and Spotify remote
mode. It also explains how to install the app, set up the controller and Spotify, run the tests,
and what still has to be checked on the phone.

Other docs, for more detail:
- Build plan and decisions: [INPULSE_DJ_PLAN.md](INPULSE_DJ_PLAN.md)
- Phone test steps: [PHASE0_TESTING.md](PHASE0_TESTING.md), [PHASE1B_TESTING.md](PHASE1B_TESTING.md),
  [PHASE2_TESTING.md](PHASE2_TESTING.md)
- Spotify: [SPOTIFY.md](SPOTIFY.md)

---

## 1. At a glance

| | |
|---|---|
| App | Auxygen, a personal two-deck DJ app for the **Hercules DJControl Inpulse 200 MK2** on a Pixel |
| Version | **0.4.0** (versionCode 7), debug APK, arm64 only, Android 14+ (minSdk 34) |
| Tabs | **Decks · Library · Spotify · Output · MIDI learn · Mapping test**. Long-press the title for Diagnostics. |
| Works now | Two decks with key lock, EQ, filter, CDJ cue, scratch, pitch bend, headphone cue, crossfader. Starter controller map. Library from folders or all phone music. Master on the controller, phone speaker or Bluetooth. Spotify remote mode. |
| Not yet (Phase 3) | SYNC, loops, hot cues, pad modes, beat grid |
| Tested here | Native engine on the PC, 48 JVM tests including a full-app run, a scripted mix on a virtual Inpulse |
| Phone-only | Real sound, USB MIDI and LEDs, decoding real files, the live Spotify service |

---

## 2. Install and first run

### Build (optional; the APK is attached to the chat)

You need JDK 17+ and the Android SDK with platform `android-37.2`, build-tools `37.0.0`,
NDK `29.0.14206865` and CMake `3.31.6`.

```sh
echo "sdk.dir=/path/to/Android/sdk" > local.properties
./gradlew assembleDebug        # → app/build/outputs/apk/debug/app-debug.apk
```

### Install over wireless ADB

The controller takes the phone's only USB-C port, so install over Wi-Fi:

1. Phone: **Settings → System → Developer options → Wireless debugging → on**.
2. **Pair device with pairing code**, then on the computer `adb pair <ip>:<pairing-port>` and enter the code.
3. `adb connect <ip>:<port>` (the address on the main Wireless debugging screen).
4. `adb install -r auxygen-0.4.0-debug.apk`
5. Plug the controller in and open **Auxygen**.

If an older Auxygen is installed, `install -r` keeps your library and settings.

### Set up the controller (one time)

1. **Hardware**: USB-C cable from the phone straight into the Inpulse (no driver, the phone powers
   it). Powered speakers on the **RCA MASTER** outputs, headphones in the front jack.
   **Turn the MASTER and HEADPHONES knobs down before the first play.** The app ignores those two
   knobs on purpose, because they already set the sound card's volume.
2. **Library tab → + Pick a folder** (or **+ Use all music on this phone**).
3. **Output tab**: choose where the master goes: **DJ controller (RCA out)**, **Phone speaker** or
   **Bluetooth**. The headphone cue always stays on the controller.
4. **Decks tab**: the middle column should say *Master on the controller (RCA), headphones on the
   controller*, `44.1 kHz`, a latency figure and **⚡**.
5. **Mapping test tab**: it should say *Using the starter map*. Touch every control and check that
   the matching tile flashes. To fix a control that hits the wrong tile, use the **MIDI learn** tab
   on just that control.
6. **Decks → ⚙ Settings**: check the TEMPO direction, tempo range (±8 / 16 / 50 %), key lock,
   vinyl mode, sharp crossfader, headphone cue/master mix, headphone delay (for Bluetooth) and
   audio buffer size.

The full control table and the Checkpoint 2 tests are in [PHASE2_TESTING.md](PHASE2_TESTING.md).

---

## 3. How to set up Spotify

Spotify **cannot be mixed** in Auxygen. Spotify gives third-party apps no audio, and its developer
policy forbids mixing. What Auxygen does instead is **remote mode**: the Spotify app plays the
music, and the Inpulse controls it. While remote mode is on, the decks are paused and locked.
If you want to really mix Spotify tracks, use **djay (Android) with Spotify Premium**, which is a
licensed partner app. The reasons are explained in [SPOTIFY.md](SPOTIFY.md).

You need **Spotify Premium**. Spotify refuses playback commands from free accounts.

### One-time setup on a computer

1. Open the [Spotify developer dashboard](https://developer.spotify.com/dashboard) and **Create app**.
   Tick **Web API**.
2. Add the Redirect URI **`http://127.0.0.1:8898/callback`**, exactly as written. Spotify only
   accepts loopback IPs or HTTPS now, so not `localhost`. Auxygen catches the redirect with a small
   listener on the phone.
3. **User Management**: add the email of the Spotify account you will use. A personal app allows 5
   users, and the app owner's account must have Premium.
4. Copy the app's **Client ID**. There is no client secret: Auxygen signs in with PKCE.

### On the phone

1. Open the Spotify app once, so the phone shows up as a Spotify Connect device.
2. Auxygen → **Spotify tab** → paste the **Client ID** → **Connect Spotify**. Approve in the
   browser, then tap **Back to Auxygen**.
3. The tab shows your name, *Premium*, your playlists, and the phone under *Plays on*.
4. Tap a playlist: it plays. ⇄, ⏮, ❚❚, ⏭, ↻ and the volume slider work from the screen.
5. Turn on **Controller → Spotify**. The top bar shows **♫ Spotify remote**.
6. Spotify should now come out of the controller's RCA outputs. If it plays from the phone speaker,
   re-plug the controller or choose the USB output in Android's media output switcher.
7. Turn remote mode off to get the decks back.

### Controller in remote mode

| Control | Does |
|---|---|
| PLAY (either deck) | Play / pause |
| CUE | Back to the start; press again within 3 s for the previous track |
| SHIFT + CUE | Back to the start |
| SYNC | Next track |
| Jog wheel | Seek about 20 s per turn (sent once the wheel stops) |
| SHIFT + jog | Seek about 2:40 per turn |
| BROWSER turn / SHIFT + turn | Move through playlists / jump 10 |
| BROWSER push, LOAD | Play the highlighted playlist |
| Pad 1 / Pad 2 (hot cue mode) | Shuffle / repeat, with LEDs showing the state |
| Pad 3 / Pad 4 | Back / forward 10 s |
| Channel fader | Spotify volume (at most every 200 ms) |
| PLAY LEDs | Lit while Spotify plays |
| Crossfader, EQ, FILTER, GAIN, TEMPO, 🎧 | Nothing (no mixing) |

Errors show on the tab: *Premium is needed*, *No active Spotify device* (open Spotify or tap
**Play here**), or *asked us to slow down* (rate limit; the app waits as Spotify says).

---

## 4. What was built, phase by phase

### Phase 0: feasibility checks (9 Dec)

A diagnostics screen (Audio, MIDI, LEDs, Power, Report) to prove the phone and the controller can
do what a DJ app needs. Native C++ with Oboe/AAudio and AMidi.

What the phone test showed (kept in the plan, §0.1):
- The Inpulse's sound card runs at **44.1 kHz only**. At 48 kHz Android resamples and latency goes
  to about 138 ms, so the app always opens it at 44.1 kHz.
- A **4-channel stream works**: master on channels 1–2 (RCA), headphones on 3–4.
- Knobs and faders send **14-bit** values; USB IDs are VID 0x06F8 / PID 0xB130.
- LEDs can be lit from the app.

### Phase 1 and 1b: MIDI map, library and output (9 Dec)

- MIDI is resolved to named controls **in native code** from a mapping table, so the audio side
  never waits on Kotlin.
- App shell with tabs; controller, power and audio devices live at app level.
- **MIDI learn**: a 110-step walk through every control, laid out like the real MK2, including
  SHIFT functions and both jog wheel surfaces.
- **Mapping test**: a picture of the controller that flashes the tile you touch, plus an LED check.
- **Music library** from picked folders (Storage Access Framework) or all music on the phone
  (MediaStore), stored in Room.
- **Output picker**: controller, phone speaker or Bluetooth.
- Battery/USB power chip in the top bar; the app runs full screen.

### Phase 2: the DJ engine and Decks screen (19 Dec)

Native engine (`app/src/main/cpp`):
- Two **decks** and a **mixer** with a lock-free command queue, so the audio callback never locks
  or allocates (checked by a host test).
- **Key lock** with SoundTouch 2.4.1 (vendored). Its start offset is calibrated, so the timing error
  is about 3 ms at ±8 %.
- **2-band EQ** as an LR4 crossover at 220 Hz / 2.2 kHz: LOW and HIGH fully kill (> 40 dB), flat
  at centre. **Filter** knob: low-pass left, high-pass right.
- **CDJ cue**, **scratch** (jog top), **pitch bend** (jog side), **search** (SHIFT + jog), frame
  stepping while paused.
- **Headphone cue** per channel (pre-fader), with a cue/master mix.
- **Decoder** using MediaCodec, with waveform and BPM estimate.
- **Master on the phone speaker or Bluetooth**: a second stream fed through a ring buffer with
  drift control (±0.5 % max). The headphones stay on the controller and are delayed to match.
- On connect the app sends `B0 7F 7F`, so the controller reports where every knob and fader is.
- Unplugging the controller **pauses** the decks instead of moving the music to the phone speaker.

App (`app/src/main/java/com/auxygen/dj`):
- **Decks tab** (now the first tab): two decks with waveforms, time, CUE/▶/⏮, tempo and key lock,
  a track list with search, and per-deck LOAD chips. The middle column shows the outputs, latency,
  xruns and CPU time.
- **Starter map** for the Inpulse 200 MK2 (`assets/mappings/inpulse200mk2.json`, made by
  `scripts/make_starter_mapping.py`), from the Mixxx MK1 mapping adjusted for the MK2. You can play
  without doing MIDI learn first. A learned map still wins.
- ⚙ Settings, LEDs for ▶/II, CUE and 🎧, BROWSER and LOAD from the controller.

### Fixes (20 Dec)

| Problem | Fix |
|---|---|
| A folder added in the Library didn't show on the Decks tab | The Decks view model now rebuilds its list whenever the library changes (0.3.1) |
| The search box took too much space | Smaller search field, wider track list |
| Tapping a setting's label did nothing | The whole settings row is now the switch |
| Unplugging while a deck had just started could leave it playing | Pause reads the engine's current state |
| The app crashed on phones without MIDI support | The controller code handles a missing MIDI service |
| The battery chip could show "-2147483648%" | Hidden when the phone doesn't report a value |
| Spotify step 4 said the Client ID box was "below" | Reworded: it is next to the steps |

### Full-app test (20 Dec)

`FullAppTest` runs the **whole app** on the computer under Robolectric: the real activity, screens,
view models, Room library, folder scan and settings. Only the native engine is swapped for a
`FakeEngine` (through a new `NativeApi` seam in `EngineBridge`), and the phone gets a fake speaker,
a fake Inpulse sound card and a fake music folder. It covers:

1. The app picks the controller's sound card at 44.1 kHz on start
2. Songs from a picked folder, subfolders included, show on the Decks tab; non-audio files are skipped
3. Load, play, CUE, eject and search from the screen; a file that can't be decoded shows an error
4. BROWSER, LOAD and PLAY from the controller
5. Unplugging pauses the decks; replugging brings the sound card back
6. Settings reach the engine and are saved
7. Every tab opens, including Diagnostics and Spotify

Screenshots of each step go to `app/build/screenshots/app-*.png`.

### Virtual Inpulse and Spotify remote mode (20 Dec)

- **Virtual Inpulse 200 MK2** (`scripts/virtual_inpulse.sh`): sends the controller's real MIDI
  bytes through the app's parser, the starter map and the native engine, plays an 11-step mix and
  checks each step. It writes `master.wav` and `headphones.wav` to `app/build/virtual-inpulse/`
  so you can listen.
- **Spotify remote mode** (`app/src/main/java/com/auxygen/dj/spotify/`): PKCE sign-in with a
  loopback listener, Web API client, the controller command table and LEDs, polling and
  throttling, and the deck lock. The Spotify tab is `ui/SpotifyScreen.kt`. The work was done on a
  separate branch (`ccr-a8fe770a-6523ih`), moved onto this branch, and that branch was deleted.

---

## 5. Tests

```sh
./scripts/host_tests.sh           # native engine on the PC (g++)
./gradlew testDebugUnitTest       # 48 JVM tests
./scripts/virtual_inpulse.sh      # scripted mix on a virtual Inpulse, writes WAVs
```

| Suite | Tests | What |
|---|---|---|
| `host_tests.sh` | 4 programs | MIDI parser, mapping resolver, engine (decks, mixer, key lock, EQ kill, cue, no allocation in the callback), resampler and drift |
| `FullAppTest` | 7 | The whole app, see above |
| `DecksScreenTest` | 3 | Decks screen rendering and screenshot |
| `EngineActionsTest` | 3 | Starter map → engine actions |
| `LearnDetectorTest` | 10 | MIDI learn detection |
| `SpotifyClientTest` | 12 | PKCE, requests, JSON shapes, HTTP and loopback on real sockets |
| `SpotifyRemoteTest` | 8 | Virtual Inpulse against a fake Spotify: every control, errors, token refresh, deck lock |
| `SpotifyScreenTest` | 4 | The Spotify tab |
| `VirtualInpulseExportTest` | 1 | Exports the starter map and action table for the virtual Inpulse |

All of them pass on 0.4.0.

**What only the phone can check**: real sound and latency, USB MIDI and the LEDs, decoding your
own files, Bluetooth timing, and the live Spotify service and where Android routes its audio. There
is no Android emulator in the cloud sandbox (no hardware virtualisation), which is why the app is
tested with Robolectric and the virtual controller instead.

---

## 6. What to send back after testing on the phone

- Phase 2: the checklist in [PHASE2_TESTING.md §D](PHASE2_TESTING.md#d-report-back). Most useful:
  controls that hit the wrong tile, TEMPO direction, LEDs, cue only in the headphones, key lock
  quality, xruns after 30 minutes.
- Spotify: did sign-in work, did the phone show under *Plays on*, did the sound come out of the
  controller, and which controls in the table above didn't behave.
- The diagnostics report: long-press **Auxygen** → Report → Copy.

---

## 7. Commits on this branch

All authored by Abhishek Ranjan.

| Date | Commit |
|---|---|
| 9 Dec | Set up Android project: Gradle, Compose, NDK and Oboe |
| | Add native layer for the Phase 0 audio and MIDI checks |
| | Add Phase 0 diagnostics screen |
| | Document build, wireless ADB install and Phase 0 test steps |
| | Resolve MIDI to named controls natively from a mapping table |
| | Move controller, power and devices to app scope; add app shell |
| | Add MIDI learn and mapping test screens (Phase 1) |
| | Add music library from picked folders or all phone music |
| | Add speaker output picker: controller, phone speaker or Bluetooth |
| | Update plan with Phase 0 findings and new requirements; add Phase 1 test guide |
| | Match MIDI learn to the real MK2 layout |
| | Lay out the mapping test like the controller and add an LED check |
| | Run the app full screen |
| | Document Phase 1b: MK2 layout, SHIFT functions and test steps |
| 19 Dec | Vendor SoundTouch 2.4.1 for key lock and BPM detection |
| | Add the DJ engine core: decks, mixer, key lock, MIDI actions |
| | Phase 2: native DJ engine streams, decoder and JNI |
| | Phase 2: Decks screen, deck engine and Inpulse 200 MK2 starter map |
| | Phase 2: JVM tests for engine actions and a Robolectric Decks screenshot |
| | Phase 2: controller setup and Checkpoint 2 test guide |
| 20 Dec | Fix the Decks track list staying empty; compact search box |
| | Fix issues found by the full-app test |
| | Add a full-app Robolectric test with a fake native engine |
| | Add a virtual Inpulse 200 MK2 and notes on Spotify |
| | Add Spotify remote mode: the Inpulse controls the Spotify app |
| | Release 0.4.0: Spotify step wording, full-app test of the Spotify tab, this summary |

---

## 8. Next: Phase 3

After the phone confirms Phase 2: SYNC and beat grid, loops (LOOP, ½, ×2), hot cues and the other
pad modes, and any fixes to the starter map from your Mapping test notes.
