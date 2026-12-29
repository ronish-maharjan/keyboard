# Voice Keyboard

Minimal Android voice keyboard (IME) for the local **pi-speech-stt** server
(Silero VAD + Parakeet TDT 0.6B v3, 16 kHz mono PCM16 over WebSocket).

## Layout

```
┌───────────────────────────────┐
│          [ ⌨ Switch ]         │  open keyboard picker
│   status / live interim line  │
│                               │
│           (  🎤  )            │  tap to record / tap to stop (red + pulsing)
│ [ 🔊 ]                  [ ⌫ ] │  read selected screen text / backspace
│                         [ ⏎ ] │  enter / send
│                               │
│        [ Mode: Room ]         │  toggle Room ↔ Listen
└───────────────────────────────┘
```

- **Room** mode connects to `/room` with the required room headers and shows live
  `interim` text in the status area.
- **Listen** mode connects to `/listen` (final transcripts only, lower CPU).
- Each `final` transcript is committed to the focused field with a trailing space.
- The record button changes to a red pulsing stop button while recording.
- The keyboard stops recording when hidden.

## Screen reading (text to speech)

The speaker button on the left of the keyboard opens a full-screen drag-select
overlay:

1. Drag a rectangle over the text you want to hear.
2. Release — **Send** (play) and **Edit** (drag again) buttons appear, plus **X** to cancel.
3. **Send** extracts the text under the rectangle from the accessibility tree and
   asks the pi-speech engine (`POST /speak`) to read it aloud. Tap the keyboard's
   speaker button again to stop playback.

This uses an AccessibilityService, so it must be enabled once:
**Settings → Accessibility → Voice Keyboard screen reader** (also available from
the **Enable screen reading (accessibility)** button in the app). Android does
not allow apps to grant accessibility automatically at install time.

Notes:
- TTS needs the real Supertonic 3 models. The stock `models/` folder only has
  zero-filled TTS placeholders, so run the server with `testrun.sh`
  (`testing-models/`) until real TTS files are placed in `models/`.
- Text is read from the accessibility tree, so canvas/game/image text is not
  captured; secure (`FLAG_SECURE`) windows may expose nothing.

## Setup on the phone

1. Start the server in Termux:
   ```sh
   cd ~/pi-speech-stt && bash run.sh
   ```
2. Install the APK from GitHub Actions (Actions → latest run → Artifacts →
   `voice-keyboard-debug`, or download the artifact zip and extract `app-debug.apk`).
3. Open **Voice Keyboard**:
   - Grant microphone permission.
   - Tap **Enable keyboard** and enable **Voice Keyboard**.
   - Paste the token from `cat ~/pi-speech-stt/voice-token`.
   - Server URL defaults to `ws://127.0.0.1:8000` (change for LAN, e.g.
     `ws://192.168.1.10:8000`; start the server with `HOST=0.0.0.0 bash run.sh`).
   - Tap **Save settings**.
4. Tap **Switch keyboard** (or the keyboard's `⌨ Switch keyboard` button) and choose
   **Voice Keyboard**.

## Notes

- Cleartext WebSocket (`ws://`) is allowed for localhost/LAN use.
- The app cannot read Termux's private `voice-token` file, so the token is pasted
  once and stored in the app's private SharedPreferences.
- The CI-built debug APK is signed with a fresh debug key each run, so uninstall
  the previous copy before installing a newer build (settings will need to be
  entered again).

## Build locally / in CI

GitHub Actions workflow: `.github/workflows/android.yml` builds `assembleDebug`
with JDK 17, Gradle 8.9, AGP 8.7.3 and uploads `app-debug.apk`.
