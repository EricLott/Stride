# Android fitness companion MVP

## Product scope

A single local Android user can select a companion profile, start/pause/resume/end a workout, see pace/distance/duration while the screen is locked or the app is backgrounded, and speak with and hear the companion through earbuds using OpenAI Realtime. All profiles share fitness history, goals and plans. Each profile owns its instructions, memory and preference overrides. Settings expose chattiness and tone sliders and support conversational edits. Provide local notifications. The optional Versa 2 companion can display live heart rate during a workout. Account authentication, Gemini, SMS and cloud sync remain outside scope.

## Android and Room

Use Kotlin, Compose, lifecycle-aware view models and coroutines. The foreground workout service owns tracking and voice session lifecycle while the UI observes state through the existing architecture or a repository. Suggested views are Active Workout, History, Goals/Plans and Companion Settings. Show selected companion, recording/connection state, GPS availability and current workout controls. Allow viewing and editing shared goals and plans locally.

Room is the source of truth. Suggested tables:

| Table | Ownership and contents |
| --- | --- |
| Workout | Shared. ID, lifecycle state, start/end, active duration, distance and optional companion attribution |
| WorkoutSample | Workout-owned. Ordered accepted GPS samples and timestamps, if needed for recovery or display |
| Goal and Plan | Shared. Local editable goal, plan and schedule state |
| CompanionProfile | Profile ID, label and instructions |
| CompanionMemory | Profile ID, memory text, timestamps and optional provenance |
| PreferenceValue | Unique scope + owner + key, typed value and revision |
| TelemetryEvent | Bounded operational events and usage summaries |

Persist the selected profile locally. Seed at least two distinguishable profiles with stable IDs so selection and isolation can be exercised. Build context from bounded shared fitness summaries and only the active profile's instructions, memory and resolved preferences. Tear down old voice context and invalidate pending decisions on profile switch, including in-flight callbacks. Keep old workout results shared. Use Room transactions for coordinated writes and preserve user data on schema upgrades. Disable Android cloud backup of these records to preserve local-only storage.

## Workout tracking and notifications

Start tracking from a visible, user-initiated action using a foreground service with the location service type and a persistent local notification. Request Android location permissions in context and apply foreground-service permissions and start restrictions for the target SDK. Request microphone access when enabling voice and declare the microphone service type if recording in the service. Start microphone capture from an eligible visible interaction before continuing in the background. Handle notification permission separately where required. Ordinary screen-off tracking should use the user-started foreground service. Evaluate additional location permissions only if a supported flow actually needs them.

Drive elapsed active duration from monotonic time. Exclude pauses from duration and distance, reset the next segment baseline on resume, and ignore stale, inaccurate or implausible fixes. Sum accepted geodesic segments. Display smoothed recent pace where enough valid data exists, with an unavailable state for inadequate signal. Use active elapsed time and total distance for summary pace. Save enough state to recover or explicitly mark an interrupted workout after process death. Never infer movement across a pause or process gap. Checkpoint counters and finalize idempotently. GPS and history continue through network and voice failures. Stop resources when the workout ends. Post local workout status notifications and optional locally scheduled plan reminders, respecting user notification settings.

## Optional Versa 2 companion

When the runner enables the watch app and configures its companion, the Versa 2 sends timestamped heart-rate readings through the paired phone to a single-user HTTPS relay. The relay holds only the latest fresh sample in memory. Stride displays it during active runs and clears expired readings. Keep reads and writes separately authorized. Exclude readings from history, telemetry and AI requests. Verify sideloading, pairing, screen-off delivery, reconnects and battery use on real hardware.

## Voice and backend

Use OpenAI Realtime for low-latency bidirectional audio. Prefer WebRTC with an ephemeral client credential issued by the backend if supported by the current Android integration. Verify the current OpenAI session, credentials, event and tool schemas before coding. Route input and output through the Android communication audio path and support compatible Bluetooth headset routes. Observe route changes, handle disconnects and audio focus, and visibly expose the mic state. Avoid silently switching a disconnected headset's open microphone to the handset. Support mute, interruption of assistant playback by user speech, and bounded reconnects. Voice never blocks tracking.

Keep the OpenAI API key server-side. The backend creates short-lived Realtime sessions and proxies bounded requests to the lightweight decision model. Use TLS outside local development, server-side allowlisted model/configuration, input validation, timeouts, rate limits and spending limits. Keep the service private or restricted at the deployment/network layer so an anonymous public endpoint cannot mint credentials or incur charges. There is no product login or user account. Keep the backend stateless for fitness and preference data. Send only context necessary to fulfill each request, such as derived pace and duration in place of raw location traces. Do not persist audio/transcripts by default or log credentials, exact coordinates, prompts or memory content. The app may retain user-selected profile memories locally.

Suggested contracts are POST /realtime/session for a short-lived session credential and POST /decision for a bounded snapshot and structured advisory result. Use typed failures and correlate requests by opaque IDs. Never grant arbitrary model access to Room or backend operations.

## Preferences and conversational writes

Define preferences in a typed registry. Each entry declares a stable key, value type, default, allowed scopes and constraints, plus a normalizer or migration where applicable. Scope choices for this implementation are global and profile. Resolve profile override → global stored value → registry default for definitions that allow both scopes. For single-scope definitions, use only the declared scope and its default. Clearing an override restores inheritance. Store typed values, validate at the write boundary, and reject unknown keys or invalid scopes and values. Instructions and memory remain strictly profile-specific.

Use 0–100 integer sliders as a proposed UI default. Chattiness controls proactive frequency and cooldown within app guardrails. Tone controls how the companion phrases responses, from gentler to more direct, and should not change the shared workout data. Show inherited versus overridden values and provide reset. Apply edits to subsequent turns and decisions. Prefer profile scope for conversational edits unless the user explicitly requests a global change. Ask a short clarification when the requested value, intent or target is ambiguous. A tool call should propose a whitelisted typed mutation, bound to the profile/session that heard the request. Validate and transact it through the same path as slider edits, deduplicate retries and acknowledge the actual stored result. Do not accept mutations from stale sessions or let decision polling write preferences.

## Proactive decision loop

Run the lightweight decision model only during eligible active workouts. Default cadence is 3 seconds and configurable. Poll on monotonic time and skip ticks while a call is in flight or while prerequisites are unavailable. Do not queue missed ticks. Send a compact snapshot with correlation ID, workout ID, active profile ID, generation/revision, snapshot timestamp, recent metrics/quality, conversation state, resolved preferences and cooldown state. Allow only structured advisory actions such as hold or suggest speaking with a bounded cue and reason code. Realtime generates audio from a validated cue.

Before accepting a response and again just before requesting audio, verify the workout/profile generation, snapshot freshness, meaningful state changes, user speech, existing playback, cooldown and duplicate cue ID. Treat the 3-second interval as scheduling cadence, independent of freshness and timeout. Minor GPS updates should not invalidate every in-flight decision. Invalidate when workout/profile, preference revision, or material cue eligibility changes. Cancel or discard on pause, end, profile switch or service shutdown. User speech wins over proactive playback. Keep at most one proactive response in progress and drop stale results rather than replaying them after reconnect. Back off on repeated provider/network errors and resume from a fresh snapshot.

Measure end-to-end from event eligibility to first audible output, including poll wait, model, dispatch and audio startup. Preferred latency is under 10 seconds and acceptable latency is under 30 seconds. Treat any cue that cannot arrive within the useful window as expired, with cue-specific shorter windows where appropriate. Propose a 10-second decision request timeout and configurable cue expiry bounded by the 30-second target. Measure user-turn end to first audio separately.

## Telemetry and cost

Record workout/service and permission transitions, location quality summaries, route and session state, network errors, poll scheduling, decision outcomes, skipped/stale/overlap reasons, cooldowns and latency segments. Capture actual provider token/audio usage where available by model, session/request and direction, including cached usage if reported. Estimate costs from a configurable versioned rate table. Preserve the unit, currency and rate-table version. Report missing usage as unknown and distinguish cost estimates from provider billing. Bound retention and support inspection from a developer build or local export. Avoid duplicate usage on retries and avoid logging content or secrets.

## Acceptance

- Start, pause, resume and end on a device with screen locking and app backgrounding. Verify local notification, monotonic duration, distance, pace and persisted history.
- Deny permissions, lose GPS/network, disconnect earbuds and kill/relaunch the app. Verify explicit status, no invented track segment, and consistent recovered or interrupted records.
- Speak and hear responses through real earbuds. Verify mute, barge-in, routing changes, screen-lock behavior and no overlapping prompts.
- Switch between two profiles. Verify shared workouts/goals/plans and isolated instructions, memories and overrides. Verify reset/inheritance and both slider and spoken updates, including retries and a profile switch mid-write.
- Simulate slow, duplicate and out-of-order decisions, concurrent user speech and lifecycle changes. Verify one request in flight, no backlog, stale drop, and current-state playback gates.
- Measure latency and usage against a real provider session. Verify app packaging and logs contain no long-lived provider secret and that local data remains usable without the backend.
