# Can Auxygen play music from Spotify?

Checked December 2026. **Short answer: not for mixing.** Spotify does not let a third-party app
like Auxygen get the audio it would need. That is a policy and technical limit, not a missing feature.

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

## What Auxygen could still do (legitimately)

A **"Spotify remote" mode** through the App Remote SDK. The controller's PLAY, CUE, jog and BROWSER
would control the Spotify app: play/pause, skip, seek, pick a playlist. It would be a party
jukebox, not a mix. Spotify's audio would play on its own, and the decks couldn't play at the same
time without overlapping (which the policy forbids). It needs a Spotify developer app (client ID)
registered to your account and Premium. It also goes against the plan's "local files only" rule, so it
would need a plan change first.

For mixing in Auxygen, use local files (MP3/AAC/FLAC/WAV) from a store that sells DRM-free downloads
(Beatport, Bandcamp, Juno, iTunes).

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
