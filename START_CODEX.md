# Start here

Build the single-user Android fitness companion described in [IMPLEMENTATION.md](IMPLEMENTATION.md). Follow [AGENTS.md](AGENTS.md) in the implementation repository. This archive contains a project brief. The original ZIP and older chat turns were unavailable, so the requirements come from the current request. Transport, schema names, UI defaults and operational thresholds below are proposed engineering choices wherever the request left them open.

## Build order

1. Inspect the target repository and preserve its conventions. If empty, create a Gradle Kotlin Android app with Jetpack Compose, Room and coroutines. Keep the backend independently runnable.
2. Implement Room, the profile selector, shared fitness views, typed settings and profile isolation.
3. Implement workout controls, GPS foreground service, ongoing notification and offline history.
4. Add the minimal backend and Realtime voice through Bluetooth earbuds. Verify mic input, playback and interruption on an actual Android device.
5. Connect the decision loop and conversational preference updates. Add telemetry and verify the release checklist.

Deliver the Android source, runnable backend, setup instructions and verification results. Configure provider model IDs and secrets at deployment. A fake voice and decision provider may support local development but cannot establish real integration acceptance.
