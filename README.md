# auxygen

A personal Android DJ app for the **Hercules DJControl Inpulse 200 MK2** on a Pixel phone.
The full build plan is in [docs/INPULSE_DJ_PLAN.md](docs/INPULSE_DJ_PLAN.md).

**Status: 0.4.0: Phase 2 (two-deck DJ engine, Decks screen, starter controller map) and Spotify remote mode, waiting for the phone test.** Long-press the title for diagnostics.

Everything done so far, with install, controller and Spotify setup: [docs/WHATS_NEW.md](docs/WHATS_NEW.md).

**Spotify remote mode:** the **Spotify** tab lets the controller play, skip, seek and pick playlists in the
Spotify app (Premium needed; no mixing). Setup and test steps: [docs/SPOTIFY.md](docs/SPOTIFY.md#spotify-remote-mode-built-in).

## Build

You need JDK 17+ and the Android SDK with:
- platform `android-37.2`
- build-tools `37.0.0`
- NDK `29.0.14206865`
- CMake `3.31.6`

```sh
echo "sdk.dir=/path/to/Android/sdk" > local.properties
./gradlew assembleDebug        # → app/build/outputs/apk/debug/app-debug.apk
```

## Install over wireless ADB

The controller uses the phone's only USB-C port, so deploy over Wi-Fi:

1. On the phone: **Settings → System → Developer options → Wireless debugging → on**.
2. Tap **Pair device with pairing code** and run
   `adb pair <ip>:<pairing-port>`. Enter the 6-digit code.
3. Back on the main Wireless debugging screen, note the **IP address & port** and run
   `adb connect <ip>:<port>`.
4. Run `./gradlew installDebug`, or `adb install -r app/build/outputs/apk/debug/app-debug.apk`.
5. Plug the controller in and open **Auxygen**.

## Tests

```sh
./scripts/host_tests.sh           # native MIDI parser, mapping resolver, DJ engine, resampler (g++)
./gradlew testDebugUnitTest       # Kotlin tests, including the full-app test (FullAppTest)
./scripts/virtual_inpulse.sh      # scripted mix on a virtual Inpulse 200 MK2, writes WAVs
```

No controller at hand? The virtual Inpulse sends the MK2's MIDI through the real parser, starter
map and DJ engine. See [docs/SPOTIFY.md](docs/SPOTIFY.md#testing-without-the-controller), which also
explains why Spotify can't be mixed in this app.

## Test procedures on the phone

- Phase 0: [docs/PHASE0_TESTING.md](docs/PHASE0_TESTING.md)
- Phase 1b (MIDI learn, mapping test, output picker, library): [docs/PHASE1B_TESTING.md](docs/PHASE1B_TESTING.md)
- Phase 2 (controller setup, decks, Checkpoint 2): [docs/PHASE2_TESTING.md](docs/PHASE2_TESTING.md)
- Spotify remote mode: [docs/SPOTIFY.md](docs/SPOTIFY.md#test-it-on-the-phone-about-5-minutes)
