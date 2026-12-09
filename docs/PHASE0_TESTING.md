# Phase 0: what to test on the phone

Install the debug APK over wireless ADB (see README), plug the Inpulse into the phone,
then open **Auxygen**. The app has five tabs: **Audio, MIDI, LEDs, Power, Report**.

> Turn the controller's **MASTER** and **HEADPHONE** knobs down before the first tone.
> The tone level slider starts at 0.10 (about −20 dBFS).

## 1. Audio: is the 4-channel cue possible?

1. Open the **Audio** tab. The Inpulse should appear in the left list, highlighted and marked
   "← Inpulse detected". If it isn't selected, tap it.
2. Leave mode on **Oboe 4ch (count)** with **Exclusive** on, then tap **Open stream**.
3. Read the green or orange stats block. Note `channels`, `hwChannels`, `rate`, `Exclusive/Shared`,
   `mmap` and `latency`.
4. Tap **Tone ch 1–2 (master)**. You should hear 440 Hz (an A) **only from the speakers on RCA**.
5. Tap **Tone ch 3–4 (phones)**. You should hear 880 Hz (an octave higher) **only in the headphones**.
6. Optional: tap **ch1 … ch4** one at a time to check left/right on each output.

If step 4 or 5 fails, the stream shows 2 channels, or the tones leak into the wrong output:
- Repeat steps 2–5 with **Oboe 4ch (quad mask)**, then with **AudioTrack index 0xF**.
  This is fallback (a) in the plan.
- Also try with **Exclusive** turned off.
- Then try fallback (b): tap **Open speaker stream**, then **Speaker tone ON**, while the
  USB stream is still playing. Does the phone speaker play at the same time as the controller?

## 2. MIDI: does every control send something?

1. Open the **MIDI** tab. The Inpulse should already show **open: …**. If not, tap **Open**.
2. Move **every** control: each knob, fader, button (also with SHIFT held), all pads in every
   pad mode, both jog wheels (top touch, top turn, side turn), and the browse encoder (turn and push).
3. The live log on the right shows each message. "Controls seen" on the left counts each distinct
   control. Check that `dropped` stays at 0.

## 3. LEDs: can the app light one?

1. Open the **LEDs** tab. Try **Channel 2, Note 0x07** (or anything) and tap **Send 0x7F (on)**.
2. Faster: tap **Everything, all 16 channels ON**. Does anything light up? Then tap **…OFF**.
3. To find a specific LED, choose a channel, tap **Sweep notes from here** and watch the controller.
   When an LED lights, tap **That one lit!**. This records the channel and note in the event log.
   Tip: the Mixxx MK1 mapping uses channels 1–2 for decks and 6–7 for pads, but trust what you see.

## 4. Power: does it stay connected for 10 minutes?

1. Open the **Power** tab and leave the app open (the screen stays on). Play a tone or move
   controls now and then.
2. The big timer should pass **10:00** and turn green, with **Detaches: 0**.
3. Any brown-out shows up in the event log as `USB DETACHED`, `AUDIO -`, `MIDI -` or
   `Audio stream DISCONNECTED`.

## 5. Report back

Open the **Report** tab, tap **Copy to clipboard**, and paste the whole report into the chat.
Also answer the checklist:

- [ ] 440 Hz came **only** from the RCA speakers and 880 Hz **only** from the headphones
      (say which mode worked: count / quad mask / index 0xF, Exclusive on or off)
- [ ] Every knob, fader, button, pad and jog wheel produced MIDI (list any that didn't)
- [ ] At least one LED lit (which channel or note?)
- [ ] The controller stayed connected for 10 minutes
- Anything odd: clicks, crackles, the app crashing, or the controller rebooting
