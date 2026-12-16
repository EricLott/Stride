# Repository instructions

Read START_CODEX.md and IMPLEMENTATION.md before making changes. Preserve the single-user, local-first MVP and all explicit exclusions. Follow the target repository's established structure and build commands. Record assumptions when the brief intentionally leaves an implementation detail open.

- Kotlin and Compose for Android, Room for durable local state. Use lifecycle-aware state, an Android foreground service for active tracking, and transactional writes with migration coverage.
- Keep fitness history, goals and plans shared. Scope companion instructions, memory and overrides by profile. Rebuild voice context and invalidate old callbacks when switching profiles.
- Route all preference writes through the typed registry and validated persistence path. Guard retries and verify target scope and live session.
- Keep provider credentials server-side. Check current provider documentation before implementing Realtime and decision usage. Keep backend configuration external and sample configuration free of secrets.
- Run the decision loop at a configurable default of 3 seconds. Enforce one in-flight decision, expiration, deduplication and user-speech priority. Never let model output bypass local checks.
- Keep tracking functional offline. The optional Versa 2 companion can display live heart rate during a workout. Keep its readings ephemeral and exclude them from AI context, logs and saved workouts. Account authentication, Gemini, SMS and cloud sync remain outside scope.
- Run applicable Gradle build, lint and tests plus backend checks. Prioritize regression coverage for scope isolation, inheritance, GPS pause/resume accounting, stale responses and permission/connection failures. Report device and provider checks separately from simulated tests.
- After an approved APK upload to private Google Drive, verify the uploaded file and send its link. While the tester uses that release, start one small, local gamification experiment. Prefer offline rewards earned through running, personal progress or practice. Keep purchases and monetization out of these experiments.
