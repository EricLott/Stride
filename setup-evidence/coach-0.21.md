# R&D 0.21 field test · December 15, 2026

Local candidate for the full Android app. Preserve 0.20 and the running server until delivery is approved. Use the same R&D package and signer to retain the phone database. No new database migration is needed for companion settings. They use the existing Setting table.

## S23 checks

1. Check the paired address in **Settings → Audio**. Turn off **Start legacy voice with a run** and save. This switch controls the original OpenAI headset path. For the first Gemini test choose Phone in a quiet place. Repeat with Headset and the JLab GO Pop+. Check that losing the headset stops capture.
2. In **Settings → Companion**, select Cedar or Blaze. Check the style example. Select **Customize voice and timing**, try Puck and save. Open Coach and start a fresh session. Create and rename a companion. Check that its voice, private notes and run screen remain with that companion and that shared goals remain visible. Switch back. Check the previous voice and notes.
3. Choose **Coach → Talk**. Enable **Hands-free actions**, runs, and goals and notes. Grant microphone and precise location. Keep notifications visible. Ask for pace before tracking. Expect no made-up pace. Lock the phone and say “Okay, can you start a workout?” Verify one workout starts without a second app dialog. Test “Don't start a workout” separately while idle. Expect no start. Stop the conversation from the notification to close the mic independently of tracking.
4. Outdoors, stand still with good GPS. Say “Okay, let me know when I start moving.” Listen for confirmation and ask which alerts are active. Walk steadily for 20–30 seconds. Talk during the first few seconds. Expect one cue after speech ends if movement continues. Check for silence during a pause. Resume and try “Tell me when I stop moving.” Stopping needs at least nine seconds of reliable low speed. Missing speed data cannot prove a stop.
5. Say “Instead of distance, show me percent complete for a 5K.” On Run check 50% at 2.5 km and 100% at 5 km. Check **Settings → Training** to change the layout manually. The layout does not change race pacing. Try a pace band and a repeating distance reminder. List, update and cancel each. Repeat the [35-minute 5K test](coach-0.20.md) with the original clock and the final 172 m.
6. Say “Add a new goal to practice piano.” Check the tool receipt, **Coach → Goals** and persistence after reopening. Try a weekly distance goal and check the training target separately. Disable hands-free mode and check screen review. Turn off goal access and check that Gemini cannot change a goal.
7. Test a lost connection, rejected pairing, a disabled location provider and a denied permission. Check that GPS continues independently of voice. After finishing, check for one saved run. Verify that a new workout inherits no old alerts.

## Desktop evidence

After the updated server is running, follow [the paired receiver checks](../backend/GEMINI.md). Use **Settings → Audio → R&D feedback**. Turn on activity diagnostics first. With conversation text off, verify tool names, results, cue requests, playback, connection status, timing, usage and run totals. Turn on conversation text separately and use a non-sensitive phrase. Check both speakers in the hourly JSON file. Disconnect and retry. Verify no duplicate event IDs. Turn both switches off. Check that new events stop. Existing desktop copies remain. The queue retains at most 2,048 pending events. Conversation text can contain any personal details you speak.

## Limits

- English spoken action checks require a recent direct request. The model must still issue a valid function call. A spoken claim alone does not change the app. Check the receipt. Calendar drafts require screen review.
- Gemini chooses structured conditions. The phone evaluates up to eight run alerts with one or two conditions each. No second paid model polls the workout. The decision interval defaults to three seconds. A connected conversation is required for Gemini speech. Local tracking remains available offline.
- The voice editor accepts Google preset names and language tags. Advanced controls depend on [model support](https://aistudio.google.com/docs/live-api/capabilities). Reset to defaults if a provider setting is rejected. No voice cloning or voice keys. Default speech sensitivity is unchanged. The tester's earlier interruption threshold request remains open.
- Diagnostics count taps and selected actions. They cannot reconstruct every control or screen. No raw audio, route coordinates, heart rate or provider keys are included in diagnostic events. A previous missing conversation cannot be recovered by installing this version.
