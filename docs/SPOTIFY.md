# Can Auxygen play music from Spotify?

Checked December 2026. **Short answer: not for mixing.** Spotify does not let a third-party app
like Auxygen get the audio it would need. That is a policy and technical limit, not a missing feature.
What Auxygen *can* do is control Spotify from the Inpulse:
[Spotify remote mode](#spotify-remote-mode-built-in).

## Why not

| Route | What it gives | Why it doesn't work for a DJ app |
|---|---|---|
| Spotify **App Remote SDK** (Android) | Tells the Spotify app to play, pause, skip, seek | The Spotify app plays the audio, not Auxygen. Auxygen never gets the samples, so no tempo, key lock, EQ, crossfader, headphone cue or second deck. |
| Spotify **Web API** | Search, playlists, "play this on device X" | Metadata and remote control only, no audio. Since Feb 2026 a personal-tier app needs Premium on the owner's account and allows only 5 users. |
| **Web Playback SDK** | Playback in a browser | Browser only, DRM-protected; the page can't read or process the audio. |
| Recording Spotify's output (Android playback capture) | The audio stream | Breaks Spotify's terms, and Spotify can block capture. Not an option. |

On top of that, the [Spotify Developer Policy](https://developer.spotify.com/policy) says an app must not
"segue, mix, re-mix, or overlap any Spotify Content with any other audio content". That covers what
Auxygen is for: two decks, crossfading, beat matching.

## Who *can* mix Spotify

Since September 2025, Spotify Premium works inside **rekordbox, Serato and djay**. Since December 2025
that includes **rekordbox and djay on Android**. These are licensed partner deals, not a public API.
Hercules' own **DJUCED** app isn't on the list.

So if you want to mix Spotify tracks on the Inpulse 200 MK2 today:
**djay (Android) + Spotify Premium + the Inpulse 200 MK2**. djay supports Hercules controllers. Check
that the MK2 is on djay's supported-controller list first.

## Spotify remote mode (built in)

The **Spotify** tab turns the Inpulse into a remote for the Spotify app. Spotify plays the music
itself; Auxygen only sends commands through the Web API. That is allowed, because nothing is mixed:
while remote mode is on, **the decks are paused and locked**, the engine ignores the controller,
and Auxygen releases the sound card so Android can play Spotify through the controller's outputs.

![Spotify tab](img/spotify-remote.png)

*(Rendered in a JVM test with made-up data, not a phone screenshot.)*

### Controller layout in remote mode

| Control | Does |
|---|---|
| PLAY (either deck) | Play / pause |
| CUE | Back to the start of the track; press again within 3 s for the previous track |
| SHIFT + CUE | Back to the start |
| SYNC | Next track |
| Jog wheel (top or side) | Seek, about 20 s per turn. Sent once the wheel stops, not on every tick |
| SHIFT + jog | Seek fast, about 2:40 per turn |
| BROWSER turn / SHIFT + turn | Move through your playlists / jump 10 |
| BROWSER push, LOAD | Play the highlighted playlist |
| Pad 1 / Pad 2 (hot cue mode) | Shuffle / repeat (off → playlist → track). Their LEDs show the state |
| Pad 3 / Pad 4 | Back / forward 10 s |
| Channel fader (either) | Spotify volume (sent at most every 200 ms) |
| PLAY LEDs | Lit while Spotify plays |
| Crossfader, EQ, FILTER, GAIN, TEMPO, headphone buttons | Nothing (no mixing) |

### One-time setup

You need **Spotify Premium**. Spotify's API refuses playback commands from free accounts.

1. On a computer, open the [Spotify developer dashboard](https://developer.spotify.com/dashboard) and
   **Create app**. Tick **Web API**.
2. Add the Redirect URI **`http://127.0.0.1:8898/callback`**, exactly like that. Spotify no longer
   accepts `localhost` or custom app schemes, only loopback IPs or HTTPS. Auxygen catches the
   redirect with a small listener on the phone itself.
3. **User Management**: add the email of the Spotify account you'll use. A personal app allows 5
   users, and the app owner's account needs Premium.
4. Copy the app's **Client ID**. There's no secret: Auxygen signs in with PKCE.
5. In Auxygen: **Spotify tab → paste the Client ID → Connect Spotify**. The browser opens, you approve,
   then tap **Back to Auxygen**.

### Test it on the phone (about 5 minutes)

1. Open the Spotify app once so the phone shows up as a Spotify Connect device. Then go back to Auxygen.
2. **Spotify tab**: your name, *Premium*, your playlists, and **Pixel … · Smartphone** under *Plays on*.
3. Tap a playlist: it plays on the phone. ⇄, ⏮, ❚❚, ⏭, ↻ and the volume slider all work from the screen.
4. Turn on **Controller → Spotify**. The top bar shows **♫ Spotify remote**, and the Decks tab says
   remote mode is on when you press its play buttons.
5. With the controller plugged in, Spotify should come out of the **controller's RCA outputs**. If it
   comes out of the phone speaker, unplug and re-plug the controller, or pick the USB output in
   Android's media output switcher.
6. Go through the table above: PLAY, CUE, SYNC, jog, BROWSER + push, pads 1–4, channel fader.
7. Turn remote mode **off**: the decks work again and the pads go dark.

If something fails, the tab shows why: *Premium is needed*, *No active Spotify device* (open Spotify,
or tap **Play here** on a device), or *asked us to slow down* (Spotify's rate limit; Auxygen waits as told).

### How it's built

| File | What |
|---|---|
| `spotify/SpotifyAuth.kt` | PKCE sign-in, token exchange and refresh |
| `spotify/LoopbackReceiver.kt` | Catches the `127.0.0.1` redirect |
| `spotify/SpotifyApi.kt` | The Web API calls (player, devices, playlists, me) |
| `spotify/RemoteControls.kt` | Controller → command table, LEDs |
| `spotify/SpotifyRemote.kt` | State, polling, jog/fader throttling, errors, remote-mode lock |
| `engine/DeckEngine.kt` | `lockDecks()` / `unlockDecks()`: pause, lock, release the sound card |
| `ui/SpotifyScreen.kt` | The tab |

Tests (`./gradlew testDebugUnitTest`) run without a phone, controller or Spotify account:

- **`SpotifyRemoteTest`**: a virtual Inpulse drives remote mode against an in-memory Spotify (`FakeSpotify`).
  It sends the starter map's control indices and values, exactly what the app's MIDI layer delivers.
  It covers:
  - sign-in through a real loopback redirect
  - every control in the table above, including one seek per jog burst and throttled volume
  - mixer controls sending nothing
  - Premium, no-device and rate-limit errors
  - token refresh, sign-out, and the deck lock
- **`SpotifyClientTest`**:
  - PKCE against the RFC 7636 example
  - the exact requests sent
  - the old and the 2026 playlist JSON shapes
  - the real HTTP transport and the loopback listener on real sockets
- **`SpotifyScreenTest`**: renders the tab and checks its buttons.

What the tests can't cover: the real Spotify service (it needs your account and Client ID) and where
Android routes Spotify's audio. Check those on the phone with the steps above.

## Testing without the controller

`./scripts/virtual_inpulse.sh` plays a scripted mix on a **virtual Inpulse 200 MK2**. It sends the
same raw MIDI the controller sends (note on/off, 14-bit fader pairs, relative jog ticks). The
messages go through the app's own MIDI parser, the starter map and the native DJ engine, then the
script checks each step:

1. LOAD on both decks resolves to the right controls
2. Mixer set: crossfader left, faders up, knobs centred
3. PLAY deck 1: track A on the speakers
4. Headphone CUE + PLAY on deck 2: track B in the headphones only
5. Tempo fader: deck 2 brought from 126 to 120 BPM, pitch kept by key lock
6. Jog outer ring nudges deck 2 forward
7. Crossfade from deck 1 to deck 2 over 8 s
8. Pause deck 1, SHIFT+CUE back to its start
9. Scratch: touch the jog top, pull back, let go
10. LOW knob kills the kick
11. Channel fader down: silence

It writes `app/build/virtual-inpulse/master.wav` (speakers) and `headphones.wav` (cue) so you can
listen to the result. Needs JDK 17, the Android SDK (for the Kotlin export step) and g++. The UI,
Oboe output and USB connection are not simulated; those still need the phone and the controller.
