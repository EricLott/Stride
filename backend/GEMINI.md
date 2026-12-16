# Gemini Live server setup

## Optional Windows check before setup

Open [Test-Gemini.cmd](../windows-launcher/Test-Gemini.cmd) with Node 22 or newer installed. Paste your Google AI Studio key into the hidden prompt on your PC. Press Enter with no key to cancel. Entering a key starts a short Google API check that may incur charges. The key stays in the temporary processes and is sent to Google for token issuance. The check does not save the key, change the running server, use your microphone or contact your phone.

PASS means Google accepted a restricted session, requested the workout tool and returned PCM audio after the synthetic reply. The check discards the audio. It does not verify the spoken words, recognition, the paired HTTP route or device playback. Share only the result line. [Google's constrained WebSocket guide](https://aistudio.google.com/docs/live-api/get-started-websocket) documents the short-lived access token used for this check.

## Paired server

The Android coach uses the same paired HTTPS server as Stride voice. A server that predates this change needs the updated server code before Gemini can connect.

1. Use Node.js 22 or later. Keep the sibling `windows-launcher` directory with `backend`. Both server variants use `windows-launcher/gemini-session.mjs`.
2. Set `GEMINI_API_KEY` in the server process through its secret manager. Use a Google project with access to `gemini-4-live`. Set provider quotas and spending limits for that project. Keep `OPENAI_API_KEY` set if using the original voice coach or decision API. Gemini works independently.
3. For an existing paired installation, supply the existing `DEVICE_TOKEN` (at least 32 characters) and port in that same server process. The PC server runs with `node windows-launcher/server.mjs` on loopback, typically with `PORT=18187`. The hosted server runs with `node backend/server.mjs` behind private HTTPS. Each defaults to port 8080. Keep the pairing token separate from both provider keys.
4. For a new Windows pairing, `windows-launcher/Start-Stride.cmd` supports a hidden Gemini key prompt. With no keys in the environment, press Enter at the OpenAI prompt to select Gemini. This launcher configures private Tailscale Serve and issues a new device pairing token on each start. In Stride, save the displayed HTTPS URL and device token under Settings → Audio. Enter provider keys only on the server.
5. Start a Gemini conversation on the phone, ask for current progress, and verify a spoken response. The health endpoint only checks the server. The unit tests use synthetic responses. A live turn verifies actual project access, audio and the WebSocket handshake.

## Optional R&D feedback

1. Use the updated paired server and Node 22.15 or later with `node:sqlite`. Windows writes to `setup-evidence/run-transcripts/telemetry/` by default. The hosted server requires an absolute, private directory in `STRIDE_TRANSCRIPT_DIR` and writes to its `telemetry` subfolder. Limit access to this folder. JSON files are readable by anyone with file access.
2. Open Settings → Audio → R&D feedback on the research build. Check the destination. Both switches start off. Activity diagnostics include screen and action labels, tool outcomes, timing, available token counts and workout totals. Gemini conversation text is a separate opt-in. It can include sensitive details spoken by either person. The phone limits each turn to 2,048 characters. Neither switch controls the older desktop transcript feature.
3. Enable diagnostics alone and navigate between screens. Check for a new `events-YYYY-MM-DDTHHZ.json` file after several seconds. Times in file names are UTC. Each event carries an app version, a random ID and a session ID for the current phone app process. Check that there are no `user` or `assistant` events. To test text capture, enable it separately and have a short, non-sensitive conversation.
4. Disconnect the phone briefly and navigate again. Reconnect and tap **Retry delivery**. The paired server accepts `POST /rd/telemetry` with the device bearer token and confirms the event IDs. Repeated deliveries use the same IDs. Android also schedules a periodic retry when connected. The phone retains the newest 2,048 pending events.
5. Turn off either switch to clear pending records in that category. This cannot recall data already sent. Changing the server address requires fresh consent. Keep or remove old files on the PC according to your own retention needs.

## Session behavior

The paired phone sends `POST /gemini/session` with bearer device authorization and an empty JSON object. The server allows five authenticated requests per minute per process. It asks Google for a single-use token restricted to Gemini 4 Live and audio output. The token permits one new session within 60 seconds and expires after 30 minutes. The phone can resume within this window. It sends instructions, function declarations and conversational audio directly to Google over the constrained WebSocket. The token endpoint rejects extra fields, including meal and workout data. Keep session responses and authorization headers out of logs.

| HTTP status | Action |
| --- | --- |
| 401 | Check the saved device pairing. |
| 404 | Check the server revision and HTTPS route. |
| 429 | Wait a minute and check project quota. |
| 503 | Check the server key and project access. |
| 502 or 504 | Check upstream connectivity and Google service availability. |

Google documents the [model](https://aistudio.google.com/docs/models/gemini-4-live), [token request](https://aistudio.google.com/docs/live-api/ephemeral-tokens), [field mask](https://aistudio.google.com/api-reference/generate-content#Resource:AuthToken) and [constrained WebSocket](https://aistudio.google.com/docs/live-api/get-started-websocket).
