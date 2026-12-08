# CLAUDE.md — Jarvis on-device

Guidance for Claude (or any agent) continuing work on this repo. Read this file and `docs/NOTES.md`
(the running, dated development log, in Turkish) before doing anything.

## What this is

An old **Samsung Galaxy Tab A 7.0 (SM-T285/T287, LineageOS 14.1, Android 7.1.2, API 25, 32-bit
armeabi-v7a, 1.4 GB RAM)** turned into a single-purpose, wall-mountable voice assistant called **Jarvis**.
The Mac is only used to build and install; the tablet runs on its own over Wi-Fi.

- Wake word **on device**: openWakeWord `hey_jarvis` (ONNX Runtime + XNNPACK) with an energy gate.
- Everything after the wake word: **Gemini Live API** over a raw WebSocket (audio in, audio out, function
  calling, Google Search). No Google Play Services anywhere.
- Native Android UI (plain Views, no Compose), Turkish everywhere: UI text, system prompt, tool names.

## The user

- Speaks Turkish; **answer in Turkish**. Wants short, plain explanations and to see each step tested on the tablet.
- Ask before anything irreversible or that could lock the device (device owner, kiosk, deleting packages).
- **Zero trash**: no backups or leftovers on the Mac. All tooling lives in `~/jarvis-dev/toolchain`
  (JDK 21, Android SDK, Gradle home) and is removed by deleting that folder plus `~/.android`.
- Secrets live only in `local.properties` (git-ignored): `GEMINI_API_KEY`, `JARVIS_PIN`, `GMAIL_USER`,
  `GMAIL_KEY`, `JARVIS_OWNER_EMAIL`, `JARVIS_OWNER_ICLOUD`. **Never print, log or commit their values.**
  Check presence with `grep -oE "^[A-Z_]+=" local.properties` (names only).

## Build, install, debug

```bash
source ~/jarvis-dev/env.sh            # JAVA_HOME, ANDROID_HOME, GRADLE_USER_HOME, adb on PATH, ANDROID_SERIAL
cd ~/jarvis-dev/jarvis
./gradlew -q assembleDebug; echo "exit=$?"   # ALWAYS check the exit code (a grep once hid 30 min of failed builds)
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n tr.jarvis/.ui.MainActivity
```

Debug hooks (the service is exported; remove before calling it "done"):

```bash
# typed request instead of speech (sent as clientContent turn)
adb shell "am startservice -n tr.jarvis/.JarvisService --ez talk true --es text 'Menemen tarifini ekrana yaz.'"
adb shell am startservice -n tr.jarvis/.JarvisService --es model gemini-3.8-live     # try another Live model
adb shell am startservice -n tr.jarvis/.JarvisService --ez lightprobe true          # one ambient-light sample
adb shell am startservice -n tr.jarvis/.JarvisService --ez lock true|false
adb logcat | grep -E "Jarvis(Live|Wake|Screen|Tools|Alarm|Web|Net|Light)"
adb shell run-as tr.jarvis cat databases/jarvis.db > /tmp/j.db               # notes, alarms, reminders, turns
```

Screenshots: `adb exec-out screencap -p > x.png` — the tablet is often upside down/landscape, rotate with `sips -r 180`.

## Architecture (app/src/main/java/tr/jarvis)

| File | Role |
|---|---|
| `JarvisService.kt` | Foreground service: mic loop (16 kHz, 80 ms chunks), wake word, barge-in, knock-to-wake (accelerometer), lock, presence greeting, timed reminders, network state, wake/Wi-Fi locks |
| `wake/WakeWordEngine.kt` | openWakeWord pipeline (mel → embedding → `hey_jarvis`), energy gate + 1.6 s backfill; threshold 0.4 |
| `Assistant.kt` | One conversation: Live session, pre-roll, half-duplex playback, follow-up window (8 s), answer wait (30 s), dictation mode, reminders in the prompt, turn log, `wrapUp()` on every end path |
| `live/GeminiLiveSession.kt` | Raw BidiGenerateContent WebSocket (OkHttp 5), setup, audio/text/image in, tool calls on a worker thread, grounding metadata |
| `tools/Tools.kt` | All function-calling tools (Turkish names) — notes, alarms/timers, reminders (time/talk/seen), screen, volume, device status, photo, HTML/text cards, lists, shortcuts, history, dictation, mail, contacts, search card, lock |
| `tools/Lists.kt` | Renders full lists (notes, reminders, alarms, today's turns) for cards / live pinned panel |
| `data/JarvisDb.kt` | SQLite v3: `notes`, `alarms` (+`timer`), `reminders` (+`trigger`), `turns` (60 days) |
| `data/Prefs.kt` | Voice-controlled settings, lock, pinned card, shortcuts, contacts |
| `alarm/*` | `setAlarmClock` alarms, exact reminder wake-ups, boot/time-change re-arm, full-screen alarm, generated alarm tone |
| `screen/ScreenController.kt` | Screen on/off + brightness policy (dark room, idle, touch/knock, conversation, manual), camera light sampling |
| `screen/LightSampler.kt` | No light sensor on this tablet: front-camera still via off-screen EGL SurfaceTexture → mean luma + FaceDetector |
| `ui/MainActivity.kt` | Portrait/landscape home: sky, orb, clock, timers, panels, pinned panel, cards (text/photo/HTML/slideshow), confirm card, viewfinder (3-2-1), PIN pad |
| `ui/OrbView.kt`, `ui/SkyView.kt` | State orb (with follow-up countdown ring) and time-of-day sky (cached bitmap, twinkling stars) |
| `audio/*` | Gemini audio player (24 kHz), earcons (listen / your turn / end / error) |
| `vision/VisionClient.kt` | Photo → `gemini-3.5-flash-lite` (REST) description |
| `vision/WebImages.kt` | Photos for search results: og:image of grounding sources → tr/en Wikipedia → Commons (title must match) |
| `mail/Mailer.kt` | Gmail SMTP/IMAP with an app password (JavaMail for Android) |

## Hard-won facts (do not relearn these)

- **Never remove `com.android.statementservice`** — package manager crash → bootloop. Recovery is in NOTES
  (rebuild `system.img` from the ROM zip on `/data/media/0` with `toybox dd`, loop-mount, copy the APK back).
- The ROM zips in `/data/media/0` (LineageOS, OpenGApps, SuperSU) are the recovery source: never delete them.
- **Camera2 crashes the camera HAL** (`camera.sc8830.so`, `prev_assist_th`). Use **Camera1** with a TextureView
  or an off-screen `SurfaceTexture` on an EGL pbuffer (frames must be consumed). No preview callbacks / face detection API.
- Opening the camera makes this panel's backlight flicker; very low window brightness (≈1 %) also flickers.
- No hardware AEC (`audio_effects.conf` pre-processing is commented out): playback is half-duplex; barge-in = wake word.
- Live models: `gemini-4-live`, `gemini-3.8-live`, `gemini-3.1-flash-live-preview` → 1011 "quota exceeded" on this
  key; **`gemini-2.5-flash-native-audio-latest` works** (current default). REST Google Search grounding → 429 on free tier;
  Live `googleSearch` works and sends `groundingMetadata`.
- Kotlin gotcha: classes have `private val tr = Locale("tr","TR")` which shadows the package `tr.jarvis…` —
  **import** classes instead of writing `tr.jarvis.x.Y` inline.
- OkHttp 5.5.1 needs compileSdk 37. AGP 9.5.3 (built-in Kotlin), Gradle 9.9.3, JDK 21.
- Wi-Fi to the router is poor (RSSI −65…−72, pings up to 500 ms): Live connects in 0.5–13 s.
- `adb root` works (userdebug). `/system` remount: `mount -o rw,remount /system`.
- System changes made for the app: `appops WRITE_SETTINGS allow`, `screen_off_timeout=10000`, 57 system packages
  removed (list in NOTES).

## Roadmap / open items

See the checklist at the end of `docs/NOTES.md`. Big ones: Gmail address + mail test, voice tests of dictation /
knock / presence, phase 3 kiosk (HOME app, device owner with `testOnly`, lock task, status bar/keyguard off, PIN escape —
ask before each step), boot test, turning off network ADB, prerecorded offline phrases, warm spare Live session.
