# Stride v1.0.0 Beta (`versionCode 22`) — Field-Test Readiness Checklist

## 1. v1.0.0 Beta Hardening Fixes & Seams

### Production Bug Fixes
1. **60-Second Spoken Audio Buffer & Clean Overflow (`ResearchSpeaker`, `GeminiLiveAudio`, `GeminiLiveTurns`)**
   - Parameterized `ResearchSpeaker(maxBufferFrames)` (keeping `MAX_BUFFER_FRAMES = 24_000L * 24` default) and configured live Gemini playback via `GeminiLiveAudio` with `maxBufferFrames = 24_000L * 60` (60s).
   - Updated `GeminiLiveTurns.receive()` so hitting the buffer ceiling sets `dropAudio = true` instead of throwing `IOException()`, avoiding mid-reply WebSocket drops during long coach briefings.
2. **Consecutive Identical Voice Commands (`GeminiLiveTurns`)**
   - Emits `runnerCaption("")` at the start of a new turn (`newTurn`) on incoming `inputTranscription` so back-to-back identical spoken commands without `ACTIVITY_START` still advance `SpokenTurn.turn`.
3. **Failed Tool Calls Do Not Poison Turn (`CoachTools`)**
   - Records `actions[name] = turn` only after `execute()` completes without `"error"`, so a rejected or invalid attempt no longer blocks a valid retry in the same turn while successful mutations remain guarded against duplicates.
4. **Natural Workout Voice Phrasing (`VoiceIntent`)**
   - Expanded `control_workout` to accept natural modifiers and conversational lead-ins (e.g., `"Start a 5K run"`, `"Start an easy run"`, `"Hey coach, pause"`, `"Okay, resume"`, `"Save my run"`, `"Hey River, pause it please"`) via a bounded modifier whitelist, while keeping denials (`"Don't start..."`), hypotheticals, future scheduling, `"Start planning my 5K run"`, `"Stop talking about my run"`, and ambiguous `"Save"`/`"Save it"` rejected.
5. **Android 12+ Background Foreground-Service Errors (`CoachService`)**
   - Wrapped `startForegroundService(intent)` / `startService(intent)` in `control` so OS background FGS restrictions raise clear user guidance (`"Open Stride on your phone to start a new workout."` / `"Open Stride on your phone to update the workout."`) instead of an unhandled `RuntimeException`.

### Test Seams & Versioning
- **Internal Seams (`GeminiLiveAudio.LiveAudioSession`, `GeminiLive`)**: Extracted `LiveAudioSession` and added optional defaulted parameters (`httpClient`, `socketRequest`, `audioFactory`, `tokenProvider`, `cuePollMs`, `retryBaseMs`) to `GeminiLive` for deterministic WebSocket + audio simulation without touching release behavior.
- **Version Bump (`app/build.gradle`)**: Updated `versionCode 22` and numeric `versionName '1.0.0'`, preserving compatibility with `windows-launcher/telemetry-store.mjs` (`^\d{1,5}\.\d{1,5}(?:\.\d{1,5})?$`) and `windows-launcher/Send-StrideToS23.ps1` (`^[0-9]+(\.[0-9]+)+$`).
- **Baseline Release Artifact Untouched**: `releases/Stride-RD-0.21.apk` was intentionally left untouched.

---

## 2. Automated Simulation & Verification Commands

Run all commands from the repository root (`Stride/`):

```bash
# Spoofed-GPS, live Gemini voice & Compose UI simulation tests (6 tests)
sh ./gradlew -PstrideSeparateInstall=true :app:testDebugUnitTest \
  --tests "run.companion.FieldWorkoutSimulationTest" \
  --tests "run.companion.FieldWorkoutUiSimulationTest" \
  --console=plain --max-workers=2

# Paired server & Windows-launcher contract tests (12 tests)
node --test backend/*.test.mjs

# Full Android & Bridge unit test suites (218 app + 9 bridge tests)
sh ./gradlew -PstrideSeparateInstall=true :app:testDebugUnitTest :bridge:testDebugUnitTest \
  --console=plain --max-workers=2

# Lint & Debug APK builds (separate R&D package `run.companion.research` + default `run.companion`)
sh ./gradlew -PstrideSeparateInstall=true :app:lintDebug :app:assembleDebug :bridge:lintDebug :bridge:assembleDebug --console=plain --max-workers=2
sh ./gradlew :app:assembleDebug --console=plain --max-workers=2
```

> Note on offline/mirrored CI builds: keep any Gradle Maven mirror configuration outside the Git tree (e.g., `~/.gradle/init.d/maven-mirror.gradle` with `robolectric.dependency.repo.url`) and invoke `./gradlew` via `sh ./gradlew` to preserve repo file modes.

---

## 3. Simulation vs. Real-Device Verification Boundary

| Scope | Covered by Automated Simulation | Still Requires Physical S23 + Headset + Live Server Check |
| --- | --- | --- |
| GPS tracking & filtering | `GpsWorkoutSimulator` (WGS84 fixes, spikes, poor accuracy, stale fixes, tunnel & provider outages, manual pause/resume, auto-pause, elevation, splits, personal bests, route matching) | Real S23 GPS antenna lock, sky obstruction / tree cover, pocket doze behavior |
| Persistence & recovery | Room workout/segment/goal/journal/meal writes, `SQLiteException` trigger + `RetrySave` recovery | In-place upgrade install on S23 from `v0.21` -> `v1.0.0` preserving real history |
| Voice session & cues | `FakeGeminiServer` + `FakeLiveAudio`: setup, `sessionResumptionUpdate` + `goAway` reconnect, `starts_moving`, 5K walk/jog/run progression, 5-min timer, 3K cue, 0-frame barge-in retry, >30s audio & 60s overflow drop, no handset fallback on headset loss | Live Gemini 4 Live acoustic latency, outdoor wind noise, accent/wake ASR accuracy, Bluetooth HFP/SCO/A2DP audio routing & physical disconnect |
| Voice intents & isolation | `VoiceIntent`, `CoachTools` turn replay & error non-poisoning, companion memory isolation, calendar approval gating | Hands-free voice ergonomics on trail |
| Phone UI & backend contract | Compose live progress `%`, `RaceCard`, `FollowedRoute` off-route transition, post-run `RunRecap` + `RunAnalysis`; Node `/health`, `/gemini/session`, `/fitbit/heart-rate`, `/rd/telemetry` (`build: 1.0.0`), `/research/transcript` | Live Windows PC Tailscale HTTPS reachability, real Fitbit Versa 2 / OAuth token refresh |

---

## 4. Pre-Workout Field-Test Runbook

### A. Windows PC (Build, Keystore & Paired Server)
1. **Pull latest changes** in the local Windows checkout (`git pull`).
2. **Build the v1.0.0 upgrade APK on your Windows PC** (must be built with the same persistent Windows debug keystore used for v0.21 so Android upgrades `run.companion.research` in place without uninstalling or wiping Room workout history):
   ```powershell
   .\gradlew.bat -PstrideSeparateInstall=true :app:assembleDebug
   Copy-Item app\build\outputs\apk\debug\app-debug.apk releases\Stride-RD-1.0.0.apk
   .\windows-launcher\Send-StrideToS23.ps1 -Version 1.0.0 -App RD
   ```
   *(If upgrading via USB ADB instead of Taildrop, run `adb install -r releases\Stride-RD-1.0.0.apk` and confirm `versionCode=22` / `versionName=1.0.0`.)*
3. **Start the paired Stride server**: run `windows-launcher\Start-Stride.cmd` (or `Start-LocalStride.ps1`) and verify `/health` responds cleanly over Tailscale.

### B. Galaxy S23 & Bluetooth Headset Pre-Flight
1. **Install Update In Place**: Accept the Taildrop APK `Stride-RD-1.0.0.apk` and tap **Update** (do **not** uninstall `Stride R&D` first). Verify your past workout history still appears in Journal/History.
2. **Location Permissions & Accuracy**: Confirm **Precise Location** is ON (`Allow all the time` or `While using the app` with FGS) and Google Location Accuracy is enabled.
3. **Battery Optimization**: Set Stride (`Stride R&D`) Battery usage to **Unrestricted** so background GPS and FGS audio are not throttled when the screen locks in a pocket/armband.
4. **Bluetooth Headset**: Pair and connect your headset before launching voice; confirm media/call audio and microphone input route to the headset.
5. **Paired Connection Check**: Open Stride **Audio** settings, confirm your HTTPS server URL and device token pass the server health check, and confirm your active companion (`River`, etc.).
6. **2-Minute Indoor / Driveway Dry Run**:
   - Tap **Start** with voice enabled (or arm Standby -> say `"Start an easy run"`).
   - Speak one quick test command (e.g., `"Hey coach, pause"`), wait for confirmation, then say `"Okay, resume"`.
   - Tap/say `"Save my run"` -> confirm the recap opens cleanly and appears in workout history (you may discard/ignore the short test entry afterward).
