# Looper — Android implementation brief

> Revised 2027-01-01: an overdub records until **Done** and may span several passes of the loop (see step 3).
>
> Revised 2026-12-26: renamed from "Guitar Practice Looper" (it is for any instrument), Record Take and Overdub merged into a single **Overdub**, Only/Undo/Redo and Practice Again removed, and the UI reduced to the essentials. The sections below reflect the revised scope.

Build a working native Android app for a musician who wants to record a loop, play over it, layer overdubs and remember what to practice next. Deliver a runnable project. Use English for all UI text, errors, accessibility labels and documentation. Support Unicode in user notes and titles. Keep the app offline and usable without an account.

## The first five minutes

1. Tap **+**, then **Record**. Ask for microphone access only when needed. No title, tempo or setup form is required.
2. Play a chord progression. Tap **Done** to close the loop and immediately start repeating it.
3. Tap **Overdub**. Start capturing at the next loop start while every enabled layer plays, keep recording pass after pass until **Done**, then immediately play the new layer with the rest. A layer spans a whole number of passes, so a long solo can ride a short chord loop; shorter layers repeat under longer ones. Show a countdown and offer **Cancel** while armed.
4. Tap **Overdub** again to add another layer.
5. Mute and unmute layers without restarting playback. Write a note such as “I rush the turnaround.” Leave the session. Reopen it tomorrow with the same audio, notes, loop and switches.

## Screens and controls

### Session list

- Show saved sessions newest first, one line of title and one short line (loop length; the date when the title doesn't already contain it). Provide **+** (new session) and search across titles and notes behind a search icon.
- Generate a date-based title automatically. Allow rename, reopen, and confirmed deletion. Save a notes-only session if the user writes before recording. Discard untouched empty drafts.

### Session

- Less is more: show only what is needed to loop and overdub. Portrait first. Keep **Play** / **Stop** and **Overdub** as two large labeled buttons in thumb reach. At least 48 dp touch targets. Keep the display awake during playback and recording.
- Show the title (tap to rename), a single backing waveform with playhead and draggable A and B markers, one line with position and loop length, and **Notes**. Offer **Full loop** only while a section is selected. No bars, beats, grid, snapping, clip editor or arrangement view.
- Show **Backing** and numbered overdubs as one-line rows with an **On** / **Off** switch. A ⋮ menu holds **Volume**, and for overdubs **Rename** and confirmed **Delete**. Switching never erases audio. Show a short warning only when a layer is outside the loop, missing or unsaved.
- Show the state in one line above the buttons (recording time, countdown, **Overdubbing**). Route details, speaker-bleed and Bluetooth warnings live in the audio settings sheet. Show actionable errors. Autosave edits and indicate failures.

## Recording and mixing rules

| Action | What the player hears during capture | What plays after capture |
| --- | --- | --- |
| Overdub | All enabled layers | Previous mix plus the new layer |

Each overdub is an independent microphone recording. Never digitally mix playback into a saved overdub. Do not monitor live mic input through the speaker. When stopped, start capture at A with playback after the audio stream is ready. While playing, arm for the next A. **Cancel** discards the recording and restores the previous mix. **Done** saves the recorded portion with silence for the remainder. Stopping during capture (backgrounding, focus loss) saves any valid partial recording and stops playback. Allow repeated overdubs.

## A–B looping and alignment

- The full backing defines the timeline. Default to the whole recording. Use integer audio frames and a half-open interval [A, B). Require at least 500 ms and keep both markers inside the backing boundaries. Reject shorter backings with a retry prompt.
- Repeat the selection seamlessly until stopped. Wrap inside the audio buffer at B, even when the boundary falls mid-buffer. Use short fades where needed to suppress clicks without changing the cycle length. Never schedule loops with UI timers.
- Each overdub stores its original start frame and duration relative to the backing. Play only the overlap with the current selection. Outside its recorded span an overdub is silent. Changing A or B must never trim, stretch, move or overwrite a recording. Indicate when an overdub lies entirely outside the selection.
- Example test: record a 30-second backing and an overdub over 8–12 seconds. **Full loop** must play it only at 8–12 seconds. Selecting 10–14 seconds must play its last two seconds followed by two seconds of silence from that layer.
- Lock markers and seeking while armed or recording. During ordinary playback preserve playhead position on mix changes. If a range edit excludes the playhead, resume at A.

## Android audio and persistence

- Suggested stack: Kotlin, Jetpack Compose, Room and a native Oboe audio engine. Adapt to existing project conventions. Keep transport logic independently testable. Use a shared playback frame clock, float mixing with output peak protection, and lossless local PCM recordings. Keep disk access, allocation and blocking work off the real-time callback.
- The target phone has no headphone jack. Support built-in mic and speaker without requiring accessories. Show actual input and output routes where available. Warn that speaker sound may leak into overdubs. Provide optional echo cancellation only when supported by the active capture path. Default it off, report unavailability honestly and allow bypass because it can damage the instrument's tone. Do not promise clean separation.
- Support USB-C headphones with the built-in mic where routing permits. Warn about Bluetooth delay. Provide a signed recording offset in milliseconds per route. Positive correction moves late recordings earlier. Compensate capture boundaries with buffered audio so the first and last notes survive. Never shift existing overdubs silently.
- Store session ID, practice date, title, notes, backing reference, A/B frames and mix settings. Store overdub ID, session ID, name, creation time, notes, audio reference, start frame, frame count, gain and enabled state. Store sample rate with every asset. Keep audio in app-private persistent storage. Clean up audio files only after the last reference is removed.
- Write to temporary files, finalize safely and reconcile interrupted writes on launch. Preserve previous recordings on low storage, denied permission, audio focus loss, route changes or process death. Stop capture on backgrounding and release the mic. Allow playback and note editing without mic permission.

## Delivery and verification

Implement the core recording loop first, then overdubs, then persistence, notes and range editing. Finish all core workflows before adding extras. Defer metronome, export, cloud sync and effects.

Provide source, Gradle wrapper, build instructions, a debug APK if the build environment permits, and a short test report. Run the build and automated tests. Clearly distinguish tests run from pending physical-device checks.

- Test transport transitions, cancellation, partial overdubs, overlap math, mix switching and persistence after a cold restart.
- Render 100 cycles of a loop whose length is not divisible by the buffer size. Assert exact frame count and no cumulative boundary drift.
- Verify that two overdubs remain independently audible when toggled and that toggling preserves playback position.
- On a physical Android phone, check speaker bleed, instrument tone, USB-C routing, latency correction, interruptions and recovery. Document the device, route and observed limitations. Never report simulated audio checks as real microphone results.
