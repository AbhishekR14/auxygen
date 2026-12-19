# Phase 2: set up the controller and mix two tracks

Phase 2 makes Auxygen a working two-deck DJ app. The new **Decks** tab (first tab) plays real
tracks. The controller drives it out of the box through a **starter mapping**, so MIDI learn
is no longer required before you can play.

![Decks screen](img/phase2-decks.png)

*(Rendered in a JVM test with made-up tracks, not a phone screenshot.)*

---

## A. Configure the controller (one-time setup)

### 1. Hardware

| What | Where |
|---|---|
| Phone ↔ controller | USB-C cable from the Pixel straight into the Inpulse's USB port. The phone powers it; no driver needed. If it disconnects on its own, use a powered USB-C hub with PD pass-through. |
| Speakers | Powered speakers into the **RCA MASTER** outputs on the back. |
| Headphones | 3.5 mm jack on the front edge. |
| Hardware knobs | **MASTER** and **HEADPHONES** knobs set the sound card volume directly. The app ignores them on purpose (otherwise volume would apply twice). **Start with both turned down.** |

### 2. Install

The controller uses the phone's only USB-C port, so install over wireless ADB:

```sh
adb pair <phone-ip>:<pair-port>      # once: Developer options → Wireless debugging → Pair
adb connect <phone-ip>:<port>
adb install -r auxygen-phase2-debug.apk
```

### 3. First launch

1. **Library tab** → **+ Pick a folder** (or **+ Use all music on this phone**). Same as Phase 1b.
2. **Output tab** → choose where the **master** goes:
   - **DJ controller (RCA out)**: speakers on the Inpulse (normal setup).
   - **Phone speaker** or **Bluetooth: …**: the master plays there. The headphone cue stays on the controller and is delayed automatically to stay in time.
3. **Decks tab**: the middle column should say *"Master on the controller (RCA), headphones on the controller"*, `44.1 kHz`, a latency figure, and **⚡** (the fast audio path).

### 4. Check the mapping (about 3 minutes)

The starter map comes from the Mixxx mapping for the **MK1** Inpulse 200, adjusted for what
your MK2 sent in Phase 0 (14-bit knobs, the BROWSER encoder). It is a good guess, not a confirmed map.

1. **Mapping test tab**: it should say *"Using the starter map"*.
   - If it says *"Using your learned map"*, a partial map from Phase 1b is still saved.
     Tap **Use starter map instead**, unless you finished all 110 learn steps.
2. Touch every control: play, cue, sync, pads, jog (top and side), tempo, LOAD, GAIN, HIGH, LOW,
   FILTER, 🎧, channel faders, crossfader, BROWSER (turn and push), SHIFT + jog, SHIFT + BROWSER.
   The matching tile should flash. Write down any control that lights the **wrong tile** or bumps
   **Unmapped messages**.
3. To fix one control: **MIDI learn tab** → step to that control → do what it asks → saved.
   Only that control changes. (Learned controls then live in your own map.)

### 5. Settings to check (Decks → ⚙ Settings)

| Setting | Default | Change it if… |
|---|---|---|
| **TEMPO fader: up = faster** | off: pulling the fader **down/toward you** speeds up, like a CDJ | moving the fader toward **+** makes the track *slower* |
| Tempo range per deck | ±8 % | you want ±16 % or ±50 % |
| Key lock per deck | on | you want the pitch to follow the tempo (vinyl style) |
| Vinyl mode per deck | on: touching the jog top **scratches** | you want the jog top to only nudge |
| Sharp crossfader | off (smooth) | you scratch |
| Headphones cue/master | 100 % cue | you want some master mixed into the headphones |
| Headphone delay | 0 ms extra | master on Bluetooth: if the headphones run **ahead of** the speaker, add ms until they match |
| Audio buffer | Normal | you hear crackles (try **Safe**) or want less latency (**Low**) |

---

## B. What each control does now

| Control | Action |
|---|---|
| ▶/II | play / pause |
| CUE | CDJ cue: **paused** somewhere = set the cue point there; **paused on the cue** = plays while held, jumps back on release; **playing** = back to the cue and pause. Hold CUE, then press ▶/II = keeps playing when you let go. |
| SHIFT + CUE | back to the start of the track |
| Jog, **touching the top** | scratch (vinyl mode on). Holding it still stops the track. |
| Jog, **side** (or top with vinyl off) | pitch bend (nudge faster/slower) while playing; frame-by-frame move while paused (use it to find the cue point) |
| SHIFT + jog | SEARCH: fast seek |
| TEMPO | tempo ±8 % (key lock keeps the pitch) |
| GAIN / HIGH / LOW | trim −12…+12 dB / 2-band EQ: full left = **kill**, centre = flat, full right = +6 dB |
| FILTER | centre off; left = low-pass sweep, right = high-pass sweep |
| 🎧 (per channel) | send that deck to the headphones (pre-fader). With no 🎧 on, the headphones play the master. |
| Channel faders, crossfader | volume and A/B blend |
| BROWSER turn / SHIFT + turn | move the selection in the Decks list by 1 / 10 |
| BROWSER push | load the selection into the deck that isn't playing |
| LOAD (each deck) | load the selection into that deck. A **playing** deck refuses (pause it first). |
| LEDs | ▶/II lit while playing; CUE solid on the cue point, blinking when paused elsewhere; 🎧 lit when on |
| SYNC, LOOP, 1/2, X2, pads, pad modes | **Phase 3** (they light in the Mapping test but do nothing on the decks yet) |

On screen: **CUE** and **▶** work like the hardware. **⏮** goes to the start, and a long-press ejects.
Tap the thin overview waveform to jump. **🎧1 / 🎧2** in the middle toggle the cue.

---

## C. Tests (Checkpoint 2)

1. **Load**: turn BROWSER to a track, press LOAD on deck 1. The waveform appears within a few seconds.
   Load another into deck 2.
2. **Cue in the headphones**: deck 1 playing on the speakers. Press 🎧 on deck 2 and start it. You
   should hear deck 2 **only in the headphones** while the channel fader is down.
3. **Beatmatch by hand**: match deck 2 with TEMPO and nudge with the jog side, then fade it in with
   the channel fader and crossfader.
4. **EQ / filter**: LOW full left kills the bass. HIGH full left kills the treble. FILTER sweeps both ways.
5. **Scratch**: touch the top of a jog wheel while playing and move it back and forth.
6. **Master on Bluetooth** (optional): Output tab → your BT speaker. The master moves there, cue
   stays on the controller. Adjust the headphone delay if they drift apart.
7. **Unplug** the controller while playing: the decks pause; plug it back in and press play.
8. **30-minute mix**: keep mixing for 30 minutes. Watch **xruns** in the middle column (should stay
   **0**) and **cpu … µs / …** (the first number should stay well under the second).

## D. Report back

- [ ] Did the starter map work? List every control that hit the **wrong tile** or none (Mapping test).
- [ ] TEMPO direction: did you need to flip the setting?
- [ ] Do the LEDs (▶/II, CUE, 🎧) follow the decks?
- [ ] Headphone cue only in the headphones, master only on the speakers?
- [ ] Key lock: does a track at +8 % keep its key? Any warble or echo?
- [ ] Scratching: does the sound follow your hand? Too sensitive or too slow?
- [ ] Pitch bend (jog side): too strong, too weak?
- [ ] Load time for a ~5-minute MP3 (shown in Diagnostics → event log: "loaded … in N ms").
- [ ] xruns after 30 minutes, and the **cpu** line.
- [ ] Bluetooth master: did it play? Did the headphones stay in time (and with what delay setting)?
- [ ] Paste the diagnostics report (long-press **Auxygen** → Report → Copy).
