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
│                         [ ⌫ ] │  backspace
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
