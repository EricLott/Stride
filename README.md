# Stride for Android

## First run

Download the latest Stride APK from Drive and open it on an Android 9 or newer phone. For an existing installation, choose Update to keep saved workouts. Drive distributes each APK as a manual update. Open Stride, tap Start run, grant precise location while using the app, and allow notifications. Wait outdoors for GPS accuracy to appear, then lock the phone. The workout notification reopens the controls. Pause, Resume and Finish & save stay above the bottom navigation while you scroll. Pause excludes stopped time. Finish & save writes the run to History. If storage is unavailable, Stride stops tracking and keeps the final metrics in memory. Free space and tap Retry save before closing the app. The Run screen shows average and recent pace per kilometer. Settings → Audio can enable spoken kilometer splits using the phone’s installed speech engine during offline runs. Offline tracking works immediately.

## Gemini 4 Live in R&D 0.21

1. Open **Coach** to log meals, add a personal goal or check in offline. Record the next step and what helped or got in the way. Open **Memory** to review or remove notes for the selected companion. Runs, meals, goals and training schedules are shared on this phone. Memory is separate for each companion.
2. To talk, use the [paired server setup](backend/GEMINI.md). Keep the Google key on the server. Turn off **Start legacy voice with a run** in **Settings → Audio** to use only Gemini.
3. Choose **Talk** or a topic. Select **Phone** or **Headset** and review the sources for this conversation. Allow runs to use pacing, workouts and training schedules. Allow meals to review nutrition estimates. Allow goals and notes for check-ins and memory. Calendar access is optional. **End voice** closes the conversation without stopping GPS. A new conversation gives you a new review of what to share.
4. Try “Find me twenty minutes for my next step tomorrow.” If enabled, Stride checks visible calendars on the phone from 7 am to 10 pm, up to fourteen days ahead. Only available windows go to Gemini. Review the proposed step, time and duration in Stride. Choose the destination account and save in Calendar yourself. Opening the calendar can end an idle voice session.
5. To start by voice, select **Hands-free actions** and **Runs, effort, training & pacing**. Grant precise location. Say “Start a workout.” The microphone stays on with the screen locked until you end voice or the session disconnects. Disable hands-free actions for screen review. See the [pacing test](setup-evidence/coach-0.20.md).
6. In **Settings → Companion**, select Cedar for relaxed coaching or Blaze for a stronger push. Use **Create companion** to make your own. Customize the voice and timing before the next conversation. The **Instructions** and **Memory** fields are shared with Gemini only when you enable goals and notes.
7. See the [0.21 S23 checks](setup-evidence/coach-0.21.md) for alerts, run screens and optional R&D desktop feedback.

## Original live voice on a run

Deploy this source as a private repository to your Render account using the included render.yaml Blueprint. The Starter service incurs a monthly charge. Set OPENAI_API_KEY in Render's secret environment settings. Copy the generated DEVICE_TOKEN privately from the service environment. Open the deployed HTTPS /health endpoint and check for {"ok":true}.

In Stride, open Settings → Audio, enable Use voice coach, enter the HTTPS service URL and device token, and tap Save connection. Choose the companion, connect a communication-capable headset, and start the workout from the visible app. Allow microphone access. Look for Listening before locking. If the headset disconnects, reconnect it and use the headset control to retry. Switching profiles during a workout reconnects voice with the selected profile context. The app sends PCM audio directly to OpenAI over a TLS WebSocket with an expiring session credential. Keep a billing limit or alert on the OpenAI project. Recent shared workout summaries, the shared goal and plan, and selected profile settings are sent to the provider for voice.

## Stride R&D test runs

Choose **Settings → Companion → Stride R&D**, confirm transcript capture, enable voice and connect a headset. Conversation mode supports ordinary conversation. For quiet note-taking, turn off **Conversation mode** before the run. Say “mark that” to bookmark an exchange. Ask “Watch my pace and tell me if I slow down” to enable a run-specific pace alert. You can give a cutoff or ask Stride to stop watching. The companion receives distance, active time, current and average pace, GPS status, recent run summaries, notes, goals and plan.

**Settings → Audio → Desktop transcripts** shows the destination, unsent entry count and last copy status. This tester build automatically copies saved and new R&D conversations to the previously paired Stride PC over HTTPS. Other destinations need explicit selection. Text and bookmarks stay on the phone while offline and retry on reconnect. The Windows receiver writes one JSON file per run in `setup-evidence/run-transcripts`. Each entry has a speaker, text, elapsed time and bookmark flag. Audio streams directly to OpenAI. Use **History → View transcript** for local review or a text export.

In the local 0.17 build, say “Remind me in five minutes,” “Tell me when I reach 3K,” or “Which cues are active?” Timers count active time. Distance reminders use the total distance recorded for this run. Say “Change my timer to two minutes” or “Cancel my timer.” If two timers are active, use the cue number from the list. Pausing keeps the cues. Finishing the run clears them. Spoken cues need the R&D voice connection and headset.

The transcript includes the model’s generated reply and separate playback events. If you interrupt a reply, its text can include words you never heard.

On this PC, the Windows launcher serves `POST /research/transcript` with the existing phone pairing. If a 0.13–0.15 voice server is already running under the masked-key launcher, `windows-launcher/Start-StrideTranscriptBridge.ps1` can add the transcript path to the same private Tailscale service without restarting voice. This bridge stays tied to the running voice process. On a fresh launch, the updated Windows server handles the path directly. A hosted backend accepts transcripts only when an absolute `STRIDE_TRANSCRIPT_DIR` is configured.

To build a test APK alongside an installation with a different signing certificate, use `gradlew.bat :app:assembleDebug -PstrideSeparateInstall=true`. This installs **Stride R&D** as a separate app with its own settings and run history. Configure its backend URL and device token once.

## Optional Versa 2 heart rate

Install Stride Pulse on the paired Versa 2 using the [watch installation guide](fitbit/README.md). The setup uses a private single-user HTTPS relay. Run a single backend process and set separate random secrets of at least 32 characters for `DEVICE_TOKEN` and `FITBIT_WRITE_TOKEN`. Heart rate works without an OpenAI API key.

In Stride, open Settings → Audio, enable **Show Versa 2 heart rate**, and enter the relay URL and device token. For a heart-rate-only run, turn off **Use voice coach**. Tap **Save connection**. Configure Stride Pulse in Fitbit with the same URL and the write token. On your wrist, open Stride Pulse and tap **Start sharing**. Start the Android run and look for a bpm reading. At the end, tap **Stop sharing** on the watch and **Finish & save** on Android.

Stride displays live readings during a run. The relay holds the latest sample in memory for up to 15 seconds. Heart rate stays out of workout history and voice requests. If pairing, internet access or the relay drops, GPS tracking continues. Before relying on bpm outdoors, check that a reading updates with your screen locked and clears when you stop sharing.

## Rebuild

Use Android Studio with JDK 17, Android SDK 35 and Build Tools 34.0.0. Open the directory containing settings.gradle or run ./gradlew assembleDebug. The debug APK is under app/build/outputs/apk/debug. To update the supplied test APK, Android requires the same signing certificate. Independently rebuilt debug versions may require uninstalling the previous version, which clears its data.

Run the backend using Node 22 or newer with a randomly generated DEVICE_TOKEN of at least 32 characters in the environment. Add OPENAI_API_KEY to enable live voice and decisions. Start with node backend/server.mjs. PORT defaults to 8080. Use HTTPS at the hosting edge. VOICE_MODEL and DECISION_MODEL override provider models. No hosted database is required.

## Your trail

Finish at least one active minute to earn 10 XP plus 1 XP per full active minute, up to 40 XP per workout. Each 100 XP earns a level. The weekly quest counts three distinct local workout days starting Monday. One qualifying day sustains the weekly streak. A week in progress gives you time to return. Progress uses saved workouts across all companions, including earlier versions.

After Finish & save, Run recap shows the saved distance, active time, average pace and earned XP. The recap marks the run that earned a level or completed the three-day weekly quest. Open History to revisit a completed workout. The Run, History and Settings tabs stay visible while scrolling.
