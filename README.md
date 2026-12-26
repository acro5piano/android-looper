# Guitar Practice Looper (Android)

An offline, account-free Android app for practicing guitar improvisation:
record a backing loop, record takes over it, compare them, overdub
layers and keep notes on what to practice next.

The brief is in [GuitarPracticeLooper.md](GuitarPracticeLooper.md). What was tested,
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

1. **New Session → Record Backing.** The microphone permission is requested at this point
   and nowhere earlier. Play a progression and tap **Finish Backing**: the loop closes and
   starts repeating.
2. **Record Take** while it plays. A countdown runs to the next loop start (A), with
   **Cancel** available. One pass is captured; then the backing plus the new take plays
   back. Earlier takes stay muted during the attempt and are switched off afterwards.
3. **Overdub** records while every enabled layer plays, then adds the new layer to the mix.
4. Each row has **On/Off**, volume, **Only** (this take on, other takes off, backing
   unchanged), name, **Notes** and a confirmed delete. **Undo/Redo** switch the newest
   layer off and on again without deleting anything.
5. Markers: drag the A/B handles under the waveform, or use **Set A/Set B** (at the
   playhead), **−10 ms/+10 ms** and **Full Loop**. They are locked while armed or recording.
6. **Audio** (top right): routes, microphone choice, recording offset per route,
   **Measure latency**, and optional echo cancellation.

### Latency on a phone without a headphone jack

The app corrects recordings by the device-reported output+input latency plus a
per-route offset in milliseconds. Positive values move late recordings earlier. On the
test phone the reported latency (8 ms) was far below the real acoustic round trip
(43 ms), so use **Measure latency (plays clicks)** once on the built-in speaker. It plays
six clicks, finds them in the mic recording and sets the offset. With headphones the
mic can't hear the output, so set the offset by ear. Offset changes only affect new
recordings; existing takes are never moved.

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
  the cycle length. Each take stores its start frame and length on the backing timeline
  and plays only where it overlaps the selection. Range edits never touch recordings.
* **Capture alignment.** The core keeps about 5 s of mic history indexed by the frame clock.
  A take for timeline frame *k* is taken from the input read at render frame
  *k + compensation*. Positive compensation reads later input, so early notes are taken
  from buffered audio and the capture continues past B until the last note's tail arrives.
* **Mixing.** Float mixing with per-layer gain smoothing (no clicks on toggles), edge fades
  on takes, an instant-attack peak limiter at −0.45 dBFS and a hard ceiling. Live mic
  input is never sent to the output, and playback is never mixed into a recording.
* **Thread safety.** Buffers are owned by the control side and handed to the audio thread
  as raw pointers through the command queue. They are freed only after the audio thread
  acknowledges, via a sequence number, that it no longer uses them.
* **Persistence.** Room tables `sessions`, `takes`, `audio_assets`. Each asset stores its
  sample rate. Recordings are lossless mono 32-bit float WAV in app-private storage,
  written to `*.tmp`, fsynced, renamed, then committed to the database. At launch the app
  removes leftover `.tmp` files, unreferenced files and orphaned asset rows. Backing assets
  are shared by **Practice Again** entries and deleted only when the last reference goes.
* **Interruptions.** Backgrounding, audio-focus loss and device disconnects stop
  capture, keep the valid part of a partial take, release the microphone and reopen
  output when appropriate. Previous recordings are never touched.

## Known limitations

* Audio is held in memory while a session is open. A backing can be up to 5 minutes long:
  about 58 MB is reserved during backing capture and trimmed afterwards.
* Takes and overdubs in progress live in memory. Process death mid-capture loses that
  capture; everything saved before it is kept.
* Playback stops when the app goes to the background (no foreground service).
* Echo cancellation uses the platform `AcousticEchoCanceler` on the capture session. It
  can change guitar tone, is off by default, and whether it helps depends on the device.
* Deferred, as the brief asks: metronome, export, cloud sync, effects.
