<div align="center">

# Jarvis — an old tablet turned into an on-device voice assistant

**A 2016 Galaxy Tab A 7.0 with a 32-bit CPU and 1.4 GB of RAM, reborn as a Turkish-speaking,
always-listening, wall-mountable home assistant.**

![Android 7.1.2](https://img.shields.io/badge/Android-7.1.2%20(API%2025)-3DDC84?logo=android&logoColor=white)
![ABI](https://img.shields.io/badge/ABI-armeabi--v7a-555)
![Kotlin](https://img.shields.io/badge/Kotlin-no%20Compose-7F52FF?logo=kotlin&logoColor=white)
![Gemini Live](https://img.shields.io/badge/Gemini-Live%20API-4285F4?logo=google&logoColor=white)
![Wake word](https://img.shields.io/badge/wake%20word-on%20device-orange)
![No Play Services](https://img.shields.io/badge/Google%20Play%20Services-none-lightgrey)

<img src="docs/screenshots/home.png" width="760" alt="Jarvis home screen at night: clock, starry sky, orb, alarm, reminders and pinned notes panels">

</div>

> “Hey Jarvis” → a chime → just talk. Jarvis answers out loud in Turkish, keeps listening for follow-ups,
> and can take notes, set alarms and timers, remind you on a date or *the next time it sees you*, look things
> up on the web with photos, read a product off the camera, draw tables on screen, take meeting notes, and
> e-mail them to you — while staying completely dark at night.

---

## Screenshots

| Listening (follow-up countdown ring) | Speaking + a card Jarvis drew |
|---|---|
| <img src="docs/screenshots/listening.png" width="420"> | <img src="docs/screenshots/weather.png" width="420"> |
| **Locked** — mic and camera off | **Alarm / timer** — dismiss by tap or “Hey Jarvis” |
| <img src="docs/screenshots/locked.png" width="420"> | <img src="docs/screenshots/alarm.png" width="420"> |

<sub>Personal note text is blurred. The sky changes with the time of day (stars at night, dawn colours, teal day, dusk).</sub>

## The device

| | |
|---|---|
| Hardware | Samsung Galaxy Tab A 7.0 (SM-T285/T287) · Spreadtrum SC9830 · 4× Cortex-A7 1.5 GHz · **32-bit only** · 1.4 GB RAM · 800×1280 |
| ROM | LineageOS 14.1 UNOFFICIAL (Android 7.1.2, API 25, userdebug), systemless SuperSU |
| Sensors | accelerometer only — **no light sensor** (ambient light is estimated with the front camera) |
| Quirks | Camera2 crashes the camera HAL (Camera1 works) · no hardware echo cancellation · weak 2.4 GHz Wi-Fi |
| Debloat | 57 system packages removed (GMS, Play Store, stock apps…) → free RAM 230 MB → 710 MB |

## What it can do

**Conversation**
- On-device wake word (`hey_jarvis`, openWakeWord on ONNX Runtime) → Gemini Live (native audio, Turkish).
- Clear turn-taking: chime when it listens, a tick when it's your turn (8 s to answer **without** the wake word, shown
  as a ring around the orb), a falling tone when the conversation ends. Say *“neyse, boşver”* and it quietly stops.
- Interrupt it any time by saying “Hey Jarvis” (barge-in), tap the orb to talk, tap the camera button to show it something.
- Remembers the last 30 minutes of conversation and keeps a 60-day local conversation log you can ask about.

**Tools (Gemini function calling, all in Turkish)**

| Area | Tools |
|---|---|
| Notes | `not_kaydet` `notlari_listele` `not_ara` `not_sil` |
| Alarms & timers | `alarm_kur` (time / date / “in N minutes” / daily) `alarmlari_listele` `alarm_iptal` `sayac_baslat` (live on-screen countdown) |
| Reminders | `hatirlatma_ekle` — at a time (spoken), on a day, *next conversation*, or **“next time you see me”** (front-camera face detection asks *“Orada mısın?”*) · `hatirlatmalari_listele` `hatirlatma_tamamla` `hatirlatma_sil` |
| Screen | `ekrana_yaz` `ekrana_ciz` (free-form HTML card) `ekranda_goster` (full lists) `sabitle` / `sabitlemeyi_kaldir` (pinned, live-updating) `kisayol_ekle` (home-screen buttons that run a command) `ekran` (on/off/brightness/auto-off) |
| Vision | `foto_cek` — 3-2-1 viewfinder, photo → description; prices found with Google Search |
| Web | Google Search grounding + `arama_sonuclarini_goster` — bullet results with a photo slideshow from the source pages (og:image) or Wikipedia/Commons |
| Meetings | `toplanti_notu_baslat` — dictate after a meeting, Jarvis stays silent, then structures it (summary, decisions, to-dos) → `toplanti_notu_kaydet` |
| Mail | `eposta_hazirla` → **animated confirmation card** → `eposta_gonder` only after an explicit yes · `gelen_kutusu` `eposta_oku` · contacts (`kisi_kaydet`…) |
| Device | `ses_seviyesi` `cihaz_durumu` `kilitle` `konusma_gecmisi` `konusmayi_bitir` |

**House rules it follows on its own**
- Dark room → screen fully off (zero light at night); a knock on the glass or “Hey Jarvis” lights it dimly.
- Brightness follows the room (five smoothed steps), the screen turns off after 15 min idle.
- Lock mode (PIN): microphone and camera off, no speech; alarms still ring.
- Alarms and timers are exact, survive reboots and work offline; the alarm tone is generated, not a file.
- E-mail content is treated as untrusted; nothing is sent without the confirmation card.

## How it works

```mermaid
flowchart LR
  MIC[Mic 16 kHz<br/>80 ms chunks] --> GATE{Sound?}
  GATE -- quiet --> MEL[mel only<br/>~23% of a core]
  GATE -- sound --> OWW[openWakeWord<br/>mel → embedding → hey_jarvis<br/>ONNX Runtime + XNNPACK]
  OWW -- score ≥ 0.4 --> LIVE[Gemini Live<br/>raw WebSocket]
  LIVE -- PCM 24 kHz --> SPK[Speaker]
  LIVE -- function calls --> TOOLS[Tools: SQLite, AlarmManager,<br/>Camera1, Gmail, screen, web images]
  TOOLS --> UI[Home screen<br/>orb · cards · panels]
  CAM[Front camera<br/>off-screen EGL] -- luma + faces --> SCREEN[Screen controller]
  ACC[Accelerometer] -- knock --> SCREEN
```

| Measured on the tablet | |
|---|---|
| openWakeWord, 1 thread | 91 ms per 80 ms chunk (can't keep up) |
| + XNNPACK | 67 ms → 84 % of one core |
| + energy gate (quiet room) | ~23 % of one core, 62 MB RAM |
| Vosk keyword spotting (rejected) | 52 % of a core, 114 false wakes in a 23-min meeting |
| Live connect after wake word | 0.5–2 s typical (13 s on a bad Wi-Fi moment) |

## Build & run

Everything lives in one removable folder (`~/jarvis-dev`); nothing is installed system-wide.

```bash
source ~/jarvis-dev/env.sh              # JDK 21, Android SDK (platform 37), Gradle 9.9.3, adb
cp local.properties.example local.properties   # then fill in keys (never commit it)
./gradlew assembleDebug
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb shell appops set tr.jarvis WRITE_SETTINGS allow   # lets it turn the screen off
```

Stack: AGP 9.5.3 · Kotlin (built-in) · minSdk 25 / targetSdk 36 / compileSdk 37 · ONNX Runtime 1.32 ·
OkHttp 5.5.1 · JavaMail for Android 1.6.8 · plain SQLite · no AndroidX UI.

## Project log

Built in one long session together with **Claude Code** (Anthropic), with the tablet attached over USB:

1. **Discovery** — read-only audit of the ROM, root, accounts, TTS, camera (found the Camera2 HAL crash).
2. **Debloat** — removed 57 system packages; hit and fixed a bootloop (`statementservice`) by rebuilding the
   system image from the ROM zip *on the tablet itself*.
3. **Phase 1** — wake word benchmarking (openWakeWord vs Vosk), energy gate, Gemini Live client, Turkish voice.
4. **Phase 2** — notes, alarms, timers, reminders, screen/brightness control, camera tools, web search with photos,
   meeting dictation, mail with confirmation, lock, landscape layout, time-of-day sky.
5. **Next** — kiosk mode (device owner, lock task, PIN escape), boot test, offline phrases.

The full dated log (Turkish) is in [`docs/NOTES.md`](docs/NOTES.md); agent instructions are in [`CLAUDE.md`](CLAUDE.md).

## Credits & licences

- [openWakeWord](https://github.com/dscripka/openWakeWord) models (`app/src/main/assets/oww`) — **CC BY-NC-SA 4.0** (non-commercial).
- [ONNX Runtime](https://github.com/microsoft/onnxruntime) (MIT) — its telemetry initializer is removed from the manifest.
- [OkHttp](https://square.github.io/okhttp/) (Apache-2.0) · [JavaMail for Android](https://javaee.github.io/javamail/Android) (EPL-2.0 / GPL-2.0 w/ CE).
- Google Gemini API (Live, generateContent). Search photos come from the cited pages or Wikimedia and are only displayed, never stored.

No licence has been chosen for this repository's own code yet.
