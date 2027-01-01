# Looper (Android)

An offline, account-free looper for any instrument: record a loop, stack
layers on top of it, and mute or unmute them.

The original brief is in [BRIEF.md](BRIEF.md). What was tested,
and what still needs a physical-device check, is in [TEST_REPORT.md](TEST_REPORT.md).

## Build

Requirements (versions used for this delivery):

| Tool | Version |
| --- | --- |
| JDK | 17 or newer (built with Temurin 21) |
| Android SDK platform | 37.1 (`platforms;android-37.1`) |
| Android NDK | 29.0.14206865 |
| CMake (SDK package) | 4.1.2 (`cmake;4.1.2`, includes Ninja) |
| Host C++17 compiler | g++ or clang (only for the host-side native tests) |

```sh
# point Gradle at the SDK once
echo "sdk.dir=$HOME/Android/Sdk" > local.properties

./gradlew assembleDebug        # → app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The debug APK is not committed; build it with the command above (CI or a GitHub release can host prebuilt APKs).

## Tests

```sh
./gradlew check                       # C++ core tests + JVM unit tests + lint
./gradlew hostNativeTest              # only the C++ core tests (runs on the build machine)
./gradlew testDebugUnitTest           # only the JVM tests (Robolectric + host native core)
./gradlew connectedDebugAndroidTest   # on a connected phone (see below)
```

* **Host native tests** (`app/src/test/cpp`): the same C++ looper core that runs in the
  Oboe callback, compiled for the build machine and rendered offline.
* **JVM tests** (`app/src/test/java`): the real `SessionController`, Room database and
  file store, driving the host build of the native core through the same JNI layer
  as the app. The "microphone" is a scripted signal, so these are simulations, not
  microphone results.
* **Device test** (`app/src/androidTest`): an acoustic speaker→mic loopback on a real
  phone. It **plays clicks through the speaker** and records them with the built-in mic.
  `connectedDebugAndroidTest` **uninstalls the app afterwards, deleting its sessions.**

## Using it

1. **+ → Record.** The microphone permission is requested at this point and nowhere
   earlier. Play, then tap **Done**: the loop closes and starts repeating. This first
   recording (Layer 1) sets the loop length.
2. **Record** again to add a layer, while it plays or from Stopped. A countdown runs to
   the next loop start (A), with **Cancel** available. Recording goes on pass after pass
   while you hear every layer that is on, until you tap **Done**; then the new layer joins
   the mix. A layer is always a whole number of passes: **Done** during the first pass
   keeps one pass, and later it keeps the pass you are in (silence after Done), unless you
   tap it just after the loop comes round (within 1 s). So a 4-chord loop can carry a
   solo over 8 passes; shorter layers repeat under longer ones, the position line shows
   the song pass (e.g. `3/8`), and **Stop** returns to the top of the song.
3. Every layer has an on/off switch (tap the row or the switch) and a ⋮ menu with
   **Volume**, **Rename** and **Delete**. Layer 1 can only be deleted when it's the last one.
4. Drag the A/B handles under the waveform to loop a section; tap the waveform to seek.
   **Full loop** appears when a section is selected. Markers are locked while recording.
5. **Share** (top right) exports the song (A–B repeated until every layer has played through) as you hear it now — enabled
   layers at their volumes — as a 16-bit WAV and opens the share sheet (LINE, mail, AI apps…).
6. **⚙** (top right): routes, microphone choice, recording offset per route,
   **Measure latency**, and optional echo cancellation.

### Latency on a phone without a headphone jack

The app corrects recordings by the device-reported output+input latency plus a
per-route offset in milliseconds. Positive values move late recordings earlier. On the
test phone the reported latency (8 ms) was far below the real acoustic round trip
(43 ms), so use **Measure latency (plays clicks)** once on the built-in speaker. It plays
six clicks, finds them in the mic recording and sets the offset. With headphones the
mic can't hear the output, so set the offset by ear. Offset changes only affect new
recordings; existing layers are never moved.

## Architecture

```
Compose UI (ui/…)  ──►  SessionController (session/)  ──►  AudioEngine (JNI facade)
     ▲  StateFlow             │ Room + files (data/)            │ commands (lock-free SPSC)
     └────────────────────────┘                                 ▼
                                                 LooperCore (C++, real-time, no alloc/locks/IO)
                                                 driven by the Oboe output callback, which
                                                 also reads the input stream non-blocking
```

* **One frame clock.** The output callback renders the mix and reads the mic in the same
  callback, so captured and played frames share one timeline. Loop timing is done with
  integer frames on the audio thread; the UI only polls the position (about 60 Hz) and
  never schedules audio.
* **Timeline.** The backing defines it. The loop is a half-open range [A, B) of at least
  500 ms. It wraps at B mid-buffer, with 2 ms fades at the boundaries that don't change
  the cycle length. Each overdub stores its start frame and length on the backing timeline
  and plays only where it overlaps the selection. Range edits never touch recordings.
* **Capture alignment.** The core keeps about 5 s of mic history indexed by the frame clock.
  An overdub for timeline frame *k* is taken from the input read at render frame
  *k + compensation*. Positive compensation reads later input, so early notes are taken
  from buffered audio and the capture continues past B until the last note's tail arrives.
* **Mixing.** Float mixing with per-layer gain smoothing (no clicks on toggles), edge fades
  on overdubs, an instant-attack peak limiter at −0.45 dBFS and a hard ceiling. Live mic
  input is never sent to the output, and playback is never mixed into a recording.
* **Recording level.** The mic is opened without AGC, so an instrument records far below
  full scale. When a recording completes, it is boosted so its peak reaches −3 dBFS (at
  most +24 dB, never attenuated) before it is saved. The swap ramps through the layer's
  gain smoothing, so the level rises without a click.
* **Thread safety.** Buffers are owned by the control side and handed to the audio thread
  as raw pointers through the command queue. They are freed only after the audio thread
  acknowledges, via a sequence number, that it no longer uses them.
* **Persistence.** Room tables `sessions`, `takes`, `audio_assets`. Each asset stores its
  sample rate. Recordings are lossless mono 32-bit float WAV in app-private storage,
  written to `*.tmp`, fsynced, renamed, then committed to the database. At launch the app
  removes leftover `.tmp` files, unreferenced files and orphaned asset rows. An asset is
  deleted only when the last session or layer referencing it goes. (The `takes` table
  holds every layer after the first; the first is the session's backing asset.)
* **Interruptions.** Backgrounding, audio-focus loss and device disconnects stop
  capture, keep the valid part of a partial overdub, release the microphone and reopen
  output when appropriate. Previous recordings are never touched.

## Known limitations

* Audio is held in memory while a session is open. A backing can be up to 5 minutes long:
  about 58 MB is reserved during backing capture and trimmed afterwards.
* Overdubs in progress live in memory. Process death mid-capture loses that
  capture; everything saved before it is kept.
* Playback stops when the app goes to the background (no foreground service).
* Echo cancellation uses the platform `AcousticEchoCanceler` on the capture session. It
  can change your tone, is off by default, and whether it helps depends on the device.
* Deferred: metronome, cloud sync, effects. Export is a single mixed WAV via the share sheet.
