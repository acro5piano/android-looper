# Guitar Practice Looper — Android implementation brief

Build a working native Android app for a guitarist who wants to record a backing, improvise over it, compare performances and remember what to practice next. Deliver a runnable project. Use English for all UI text, errors, accessibility labels and documentation. Support Unicode in user notes and titles. Keep the app offline and usable without an account.

## The first five minutes

1. Tap **New Session**, then **Record Backing**. Ask for microphone access only when needed. No title, tempo or setup form is required.
2. Play a chord progression. Tap **Finish Backing** to close the loop and immediately start repeating it.
3. Tap **Record Take**. Keep playing the backing. Start capturing the improvisation at the next loop start, finish after one pass and immediately audition the backing and new take together. Show a countdown and offer **Cancel** while armed.
4. Tap **Record Take** again. Hear the backing alone during the next attempt. Keep the first take available for comparison.
5. Switch between **Take 1** and **Take 2** without restarting playback. Write a session note such as “I rush the turnaround” and a take note such as “Better space after the first phrase.” Leave the session. Reopen it tomorrow with the same audio, notes, loop and switches.

## Screens and controls

### Practice Log

- Show saved sessions newest practice date first. Display title, local date and time, backing duration, take count and a short note preview. Provide **New Session** and search across titles and notes.
- Generate a date-based title automatically. Allow rename, reopen, and confirmed deletion. Save a notes-only session if the user writes before recording. Discard untouched empty drafts.
- Offer **Practice Again** on a saved backing. Create a new dated entry with the same backing and loop bounds, fresh notes and no takes. Keep the original entry intact. Deleting either entry must leave the other playable.

### Session

- Portrait first. Keep the primary action and **Play** / **Stop** within thumb reach while scrolling takes. Use large labeled controls, at least 48 dp touch targets and visible state text. Avoid hidden gesture requirements. Keep the display awake during playback and recording.
- Show an editable title, **Session Notes**, a single backing waveform, elapsed time, loop duration, playhead and draggable A and B markers. Provide **Set A**, **Set B** at the playhead, fine adjustment in 10 ms steps, and **Full Loop**. Show times in minutes, seconds and milliseconds. No bars, beats, grid, snapping, clip editor or arrangement view.
- Show **Backing** and numbered takes as compact rows. Each has an independent **On** / **Off** switch and volume. Each take also has an editable name, timestamp, **Notes**, **Only** and a confirmed delete action. **Only** enables this take and disables all other takes, preserving the backing switch. Switching never erases audio. Allow several takes to play together.
- Show **Ready**, **Recording Backing**, **Playing**, **Armed**, **Recording Take**, **Stopped** or **Saving** as appropriate. Disable conflicting actions. Show actionable errors. Autosave edits and indicate failures.

## Recording and mixing rules

| Action | What the player hears during capture | What plays after capture |
| --- | --- | --- |
| Record Take | Backing according to its switch, previous takes muted | Same backing setting plus only the new take |
| Overdub | All enabled layers | Previous mix plus the new layer |

Both actions create independent microphone recordings. Never digitally mix playback into a saved take. Do not monitor live mic input through the speaker. When stopped, start capture at A with playback after the audio stream is ready. While playing, arm for the next A. **Cancel** restores the previous mix. **Finish Early** saves the recorded portion with silence for the remainder. **Stop** during capture saves any valid partial recording and stops playback. Allow repeated overdubs. **Undo** disables the most recently added layer and **Redo** restores it without deleting files.

## A–B looping and alignment

- The full backing defines the timeline. Default to the whole recording. Use integer audio frames and a half-open interval [A, B). Require at least 500 ms and keep both markers inside the backing boundaries. Reject shorter backings with a retry prompt.
- Repeat the selection seamlessly until stopped. Wrap inside the audio buffer at B, even when the boundary falls mid-buffer. Use short fades where needed to suppress clicks without changing the cycle length. Never schedule loops with UI timers.
- Each take stores its original start frame and duration relative to the backing. Play only the overlap with the current selection. Outside its recorded span a take is silent. Changing A or B must never trim, stretch, move or overwrite a recording. Indicate when a take lies entirely outside the selection.
- Example test: record a 30-second backing and a take over 8–12 seconds. **Full Loop** must play that take only at 8–12 seconds. Selecting 10–14 seconds must play its last two seconds followed by two seconds of silence from that layer.
- Lock markers and seeking while armed or recording. During ordinary playback preserve playhead position on mix changes. If a range edit excludes the playhead, resume at A.

## Android audio and persistence

- Suggested stack: Kotlin, Jetpack Compose, Room and a native Oboe audio engine. Adapt to existing project conventions. Keep transport logic independently testable. Use a shared playback frame clock, float mixing with output peak protection, and lossless local PCM recordings. Keep disk access, allocation and blocking work off the real-time callback.
- The target phone has no headphone jack. Support built-in mic and speaker without requiring accessories. Show actual input and output routes where available. Warn that speaker sound may leak into takes. Provide optional echo cancellation only when supported by the active capture path. Default it off, report unavailability honestly and allow bypass because it can damage guitar tone. Do not promise clean separation.
- Support USB-C headphones with the built-in mic where routing permits. Warn about Bluetooth delay. Provide a signed recording offset in milliseconds per route. Positive correction moves late recordings earlier. Compensate capture boundaries with buffered audio so the first and last notes survive. Never shift existing takes silently.
- Store session ID, practice date, title, notes, backing reference, A/B frames and mix settings. Store take ID, session ID, name, creation time, notes, audio reference, start frame, frame count, gain and enabled state. Store sample rate with every asset. Keep audio in app-private persistent storage. Clean up shared backing files only after the last reference is removed.
- Write to temporary files, finalize safely and reconcile interrupted writes on launch. Preserve previous recordings on low storage, denied permission, audio focus loss, route changes or process death. Stop capture on backgrounding and release the mic. Allow playback and note editing without mic permission.

## Delivery and verification

Implement the core recording loop first, then take comparison and overdubs, then persistence, notes and range editing. Finish all core workflows before adding extras. Defer metronome, export, cloud sync and effects.

Provide source, Gradle wrapper, build instructions, a debug APK if the build environment permits, and a short test report. Run the build and automated tests. Clearly distinguish tests run from pending physical-device checks.

- Test transport transitions, cancellation, partial takes, overlap math, mix switching, Undo/Redo and persistence after a cold restart.
- Render 100 cycles of a loop whose length is not divisible by the buffer size. Assert exact frame count and no cumulative boundary drift.
- Verify that two overdubs remain independently audible when toggled and that comparing takes preserves playback position.
- Verify **Practice Again** followed by deleting the original session leaves the new backing intact.
- On a physical Android phone, check speaker bleed, guitar tone, USB-C routing, latency correction, interruptions and recovery. Document the device, route and observed limitations. Never report simulated audio checks as real microphone results.
