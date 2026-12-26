# Test report

## Update — 2026-12-26: rename and simplified UI

Changes: the app is now **Looper** (`app.looper`), recording is overdub-only (Record Take,
Only, Undo/Redo and Practice Again removed), and both screens were reduced to the essentials.
The native core is unchanged.

* `./gradlew check` → **BUILD SUCCESSFUL**: all C++ core checks pass and 15/15 JVM tests pass.
  `SessionFlowTest` now covers backing → two overdubs (each hears every enabled layer) →
  mute/unmute keeps the playhead → cancel while armed / during capture restores the mix →
  partial overdub on Stop → cold restart. `RepositoryTest` replaces the Practice Again test
  with a delete-session test (rows and files removed).
* Later the same day: every recording is now a plain layer (Layer 1 sets the loop length and can
  be renamed, and deleted once it's the last layer), Notes are hidden, and screens slide
  horizontally instead of crossfading.
* On the SM-A576Q (built-in speaker and mic, no instrument), starting from cleared app data:
  recorded a loop, recorded a layer (countdown → Overdubbing → Done), toggled layers during
  playback, used the layer and session menus, deleted the only layer (session empty again,
  file removed), deleted the test session. Recorded the screen to check the list → session
  slide. These were UI/flow checks, not audio-quality measurements.

The report below is the original delivery's (2026-12-25). Where it mentions Record Take,
Only, Undo/Redo or Practice Again, those features have since been removed.

## Original report — 2026-12-25

The report has three parts, kept separate on purpose:

1. Automated tests on the build machine (simulated audio).
2. Automated and manual checks on a physical phone (real speaker and mic, **no guitar**).
3. Physical-device checks that are **still pending**.

No simulated result below is presented as a microphone result.

## Environment

* Build machine: Linux x86-64, Temurin JDK 21, AGP 9.5.1, Gradle 9.6.1, Kotlin 2.4.21,
  NDK 29.0.14206865, CMake 4.1.2, host g++.
* Phone: Samsung **SM-A576Q** (product `a57xjpn`), Android API 37, arm64-v8a, no headphone
  jack, connected over USB.
  Route used: output = built-in speaker (device id 3), input = built-in mic "bottom"
  (device id 16). Both streams opened in exclusive (MMAP) mode at 48 kHz with 96-frame bursts.

## 1. Automated tests on the build machine (simulated audio)

`./gradlew check` → **BUILD SUCCESSFUL**, with 0 failures in the 86 C++ checks and 15/15 JVM tests passing.

### C++ looper core (`./gradlew hostNativeTest`, 12 groups, 86 checks)

The real-time core compiled for the host and rendered offline.

| Test | What it asserts |
| --- | --- |
| `loop_100_cycles_exact_frames_no_drift` | Loop of 44,101 frames (not divisible by 192, 37 or 512-frame buffers); 100 cycles render exactly 100 × 44,101 frames. An impulse lands at exactly *k* × 44,101 + 500 every cycle (no drift), and the playhead ends at A. |
| `take_overlap_full_loop_and_partial_selection` | The brief's example: 30 s backing, take at 8–12 s. Full Loop → take audible only at 8–12 s. Selection 10–14 s → 2 s of take then 2 s of silence, for 2 cycles. The take's PCM is byte-identical afterwards. |
| `record_take_latency_compensation_and_mute_previous_takes` | Simulated 50 ms loopback with matching compensation → the recorded click lands on its exact backing frame. Previous takes are silent during Record Take and stay off afterwards. |
| `overdub_keeps_previous_mix_audible` | During an overdub you hear all enabled layers; afterwards you hear the previous mix plus the new layer. |
| `two_overdubs_toggle_independently_and_keep_playhead` | Two overdubs at 0.1 and 0.2 are independently audible in every on/off combination and with gain changes. The playhead advances exactly by the rendered frames across switches. |
| `stop_and_finish_early_save_partial_takes` | Stop and Finish Early keep the recorded portion (±1 buffer). Stop halts playback; Finish Early keeps playing. Captures under 0.1 s are discarded. |
| `cancel_armed_restores_and_markers_locked` | Cancel while armed leaves the mix as it was. Set range and seek are ignored while armed. |
| `range_edit_preserves_or_resumes_at_a` | A range edit that contains the playhead keeps its position; one that excludes it resumes at A (after a 3 ms de-click fade). Ranges under 500 ms are rejected. |
| `backing_capture_closes_loop_or_rejects_short` | Finish Backing adds the input-latency tail, closes the loop and plays from 0. A 0.3 s backing is rejected. |
| `output_peak_protection` | Two full-scale layers summed → output peak ≤ 0.95. |
| `offline_force_complete_after_disconnect` | With the stream gone, a capture finishes with exactly the frames that were already captured. |
| `wav_roundtrip_and_truncated_file` | Float WAV round trip; a truncated data chunk (interrupted write) still reads. |

### JVM tests (`./gradlew testDebugUnitTest`, Robolectric + Room + host native core)

| Test | What it asserts |
| --- | --- |
| `SessionFlowTest.firstFiveMinutes_compareTakes_overdub_undo_and_coldRestart` | The brief's "first five minutes", followed by a cold restart; details below. |
| `SessionFlowTest.notesOnlySessionIsSaved_untouchedDraftIsNot` | An untouched draft leaves no row. A notes-only session (with emoji) is saved without a backing. |
| `SessionFlowTest.shortBackingIsRejectedWithRetryPrompt` | A 0.2 s backing is rejected with a "Try again" action. |
| `SessionFlowTest.backgroundingAndDisconnectKeepPartialRecordings` | A device disconnect mid-take saves the partial take, releases the mic, reopens output and shows a message. Backgrounding mid-overdub saves it and closes both streams; returning to the foreground reopens output, stopped. |
| `SessionFlowTest.recordingFromStoppedStartsAtA_andDeleteTakeRemovesFile` | Record Take while stopped starts at A immediately. A/B edits never change the take. "Outside the selection" is shown. A confirmed delete removes the row and the file. |
| `RepositoryTest.practiceAgain_thenDeleteOriginal_keepsSharedBackingPlayable` | Practice Again: same backing and loop, fresh notes, no takes, and the original is untouched. After deleting the original, the copy reopens and plays its backing at the expected level. Deleting the copy (the last reference) deletes the backing file. |
| `RepositoryTest.reconcileRemovesInterruptedWritesAndOrphans` | At launch, `.tmp` files, stray files and orphaned asset rows are removed; referenced audio is kept. |
| `RepositoryTest.searchMatchesTitlesSessionNotesAndTakeNotes` | Search is case-insensitive, handles Unicode and matches multiple terms. |
| `LatencyCalibratorTest` (3 tests) | A simulated 2000-frame loopback measures 41.67 ms and suggests +34 ms over a reported 8 ms. A silent mic is reported as a failure. Click detection is exact on synthetic data. |
| `LoopMathTest` (4 tests) | Overlap math (half-open intervals), range validation, m:ss.mmm formatting, English date-based titles. |

Details of the first-five-minutes test: each layer has its own level (backing 0.1, take 1 0.2, take 2 0.3,
overdub 0.05), so every mix state can be checked by measuring the output level.

* Backing: Record Backing, 2 s of input, Finish Backing → loops immediately.
* Takes: Record Take while playing → armed with a countdown, then auditioned. During take 2, only the backing is heard.
* Comparing: switching between takes keeps the playhead frame-exact.
* Cancel: while armed, the mix is unchanged; during capture, the previous mix comes back.
* Overdub: hears all layers; Stop saves the partial overdub and stops playback.
* Edits: Undo/Redo, Unicode title and take names, notes, gain, A/B range with a 10 ms nudge.
* Cold restart (new DB connection, engine and controller): titles, notes, loop, names, switches,
  gains and lengths are identical. A 500 ms render from A matches the pre-restart render to within 1e-5.

**Mutation check:** with the Record Take muting removed from the C++ core, both
`record_take_…` (C++) and `firstFiveMinutes…` (JVM) failed. The source was then restored.

## 2. Checks on the physical phone (real speaker and real microphone)

Media volume was raised from index 2 to 9 only for the click-loopback runs and then
restored to 2. The microphone heard the phone's own speaker and the room: **no guitar was
played**.

### Automated: `./gradlew connectedDebugAndroidTest` → 1/1 passed (`DeviceLoopbackTest`)

| Measurement (speaker → built-in mic, 48 kHz, exclusive) | Result |
| --- | --- |
| Device-reported round trip (`calculateLatencyMillis`, out + in) | **8.0 ms** |
| Click offset with no correction | **+43.0 ms** (measured on 2 runs: 43.08, 43.02) |
| Click offset with device-reported correction only | **+35.0 ms late** |
| App calibration ("Measure latency") | measured 44.2 ms, spread 0.0 ms → offset **+37 ms** |
| Click offset of a take recorded with reported + calibrated correction | **−2.0 ms** |
| Recorded click peak at volume 9 | about −38 dBFS |

Finding: on this phone the device-reported latency misses about 35 ms of the real acoustic
round trip. This is why the app has the **Measure latency** calibration.

### Manual: driving the installed debug app with `adb` taps and screenshots

| Check | Observed |
| --- | --- |
| Launch, empty Practice Log, New Session | OK. Default title "Practice Fri Dec 25, 19:38". |
| Mic permission | The system prompt appeared only after tapping Record Backing. |
| Record Backing → Finish Backing (room sound) | 3.928 s loop, playing immediately, Position/Loop/A/B shown. Saved WAV: 48 kHz, 188,584 frames, real non-zero mic data, peak −58 dBFS (quiet room). |
| Record Take while playing | "Armed · starts in 1.5 s" countdown with Cancel; then "Recording Take" with Stop / Finish Early / Cancel; markers locked; Take 1 row with timestamp and span. |
| Second Record Take | Take 2 recorded; afterwards Take 1 Off, Take 2 On. |
| Session note typed, then `am force-stop` (process death), relaunch | The log showed "Backing 0:06.397 · 2 takes" and the note preview. Reopening restored the note, the switches (Take 1 Off, Take 2 On) and all three WAV files. |
| Audio sheet | Output "Built-in speaker"; inputs "Built-in mic (bottom)/(back)"; offset per route "Built-in speaker → Built-in mic". |
| Measure latency in the UI (first version) | Measured 61 ms against 29 ms reported. Cause: the session's own stream held the exclusive path, so calibration ran on a shared stream. **Fixed**: calibration now releases the session stream. |
| Measure latency in the UI (fixed) | "Measured 43 ms round trip (device reported 8 ms). Offset set to +35 ms." This agrees with the instrumented measurement. |
| Accessibility dump | Found and fixed: the extended "New Session" FAB exposed no label (`NAF`), so it is now a labelled full-width button. Session buttons, switches ("Take 1"), "Only Take 1", volume sliders and "More options for …" all expose labels. |
| Contrast | Found and fixed: dark-blue text on the red/amber Finish Early and Cancel buttons; it is now white or black. |

## 3. Pending physical-device checks (not done)

These need a guitarist, accessories or conditions that weren't available. None of them
has been verified:

* **Guitar tone and speaker bleed with a real guitar.** How loud the backing is in takes
  at practical speaker volumes. Whether VoicePerformance input processing colours an
  acoustic or electric guitar (via an amp).
* **Echo cancellation.** Whether the platform AEC on this phone reduces bleed, and what it
  does to guitar tone. Only its availability flag was observed.
* **USB-C headphones** with the built-in mic: whether this phone keeps the built-in mic
  when a USB headset with its own mic is plugged in, and the latency on that route.
  The offset there has to be set by ear.
* **Bluetooth output** delay and the warning text in practice.
* **Interruptions**: incoming call, alarm, another app taking audio focus, unplugging
  USB audio mid-take on real hardware. These paths were only covered by the simulated
  disconnect and background tests.
* **Low storage** and **permission denial** ("Don't allow", then the Settings action) on
  the phone. Only the permission-granted path was exercised.
* Long sessions (5-minute backing, many takes), memory use, battery and thermal behaviour.
* Checking by ear that Take 1 and Take 2 alignment on a real improvisation sounds right
  after calibration (only clicks were measured).
