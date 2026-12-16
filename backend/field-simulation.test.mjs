import test from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtemp, readFile, rm } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { randomUUID } from 'node:crypto';
import { once } from 'node:events';
import { setTimeout as sleep } from 'node:timers/promises';

async function withServer(entry, port, evidenceDir, fn) {
  const deviceToken = 'field-sim-device-token-0123456789abcdef';
  const fitbitToken = 'field-sim-fitbit-token-0123456789abcdef';
  const child = spawn(
    process.execPath,
    ['--import', './backend/gemini-fixture.mjs', entry],
    {
      env: {
        ...process.env,
        PORT: String(port),
        DEVICE_TOKEN: deviceToken,
        FITBIT_WRITE_TOKEN: fitbitToken,
        GEMINI_API_KEY: 'sim-test-gemini-key',
        STRIDE_TRANSCRIPT_DIR: evidenceDir
      }
    }
  );
  const base = `http://127.0.0.1:${port}`;
  try {
    let ready = false;
    for (let i = 0; i < 60; i++) {
      try {
        ready = (await fetch(`${base}/health`)).ok;
      } catch {}
      if (ready) break;
      await sleep(50);
    }
    assert.ok(ready, `Server ${entry} failed to become healthy`);
    await fn({ base, deviceToken, fitbitToken });
  } finally {
    const exited = once(child, 'exit');
    child.kill();
    await exited;
  }
}

for (const [label, entry, port] of [
  ['cloud backend/server.mjs', 'backend/server.mjs', 18241],
  ['desktop windows-launcher/server.mjs', 'windows-launcher/server.mjs', 18242]
]) {
  test(`field simulation end-to-end contracts on ${label}`, async () => {
    const evidenceDir = await mkdtemp(join(tmpdir(), 'stride-field-sim-'));
    try {
      await withServer(entry, port, evidenceDir, async ({ base, deviceToken, fitbitToken }) => {
        // 1. Health
        const health = await fetch(`${base}/health`);
        assert.equal(health.status, 200);
        assert.deepEqual(await health.json(), { ok: true });

        // 2. Gemini ephemeral session provisioning (auth, body validation, token issuance, rate limit)
        assert.equal((await fetch(`${base}/gemini/session`, { method: 'POST', body: '{}' })).status, 401);
        const badBody = await fetch(`${base}/gemini/session`, {
          method: 'POST',
          headers: { authorization: `Bearer ${deviceToken}` },
          body: JSON.stringify({ extra: 1 })
        });
        assert.equal(badBody.status, 400);

        for (let i = 0; i < 4; i++) {
          const okSession = await fetch(`${base}/gemini/session`, {
            method: 'POST',
            headers: { authorization: `Bearer ${deviceToken}` },
            body: '{}'
          });
          assert.equal(okSession.status, 200);
          assert.deepEqual(await okSession.json(), {
            token: 'auth_tokens/sim-ephemeral-token-001',
            model: 'gemini-4-live'
          });
        }
        const limited = await fetch(`${base}/gemini/session`, {
          method: 'POST',
          headers: { authorization: `Bearer ${deviceToken}` },
          body: '{}'
        });
        assert.equal(limited.status, 429);

        // 3. Fitbit heart-rate relay (token separation, live sample, stale timestamp rejection)
        const now = Date.now();
        assert.equal(
          (
            await fetch(`${base}/fitbit/heart-rate`, {
              method: 'POST',
              headers: { authorization: `Bearer ${deviceToken}` },
              body: JSON.stringify({ bpm: 152, measuredAt: now })
            })
          ).status,
          401
        );
        assert.equal(
          (
            await fetch(`${base}/fitbit/heart-rate`, {
              headers: { authorization: `Bearer ${fitbitToken}` }
            })
          ).status,
          401
        );

        const stale = await fetch(`${base}/fitbit/heart-rate`, {
          method: 'POST',
          headers: { authorization: `Bearer ${fitbitToken}` },
          body: JSON.stringify({ bpm: 152, measuredAt: now - 20_000 })
        });
        assert.equal(stale.status, 422);

        const writeHr = await fetch(`${base}/fitbit/heart-rate`, {
          method: 'POST',
          headers: { authorization: `Bearer ${fitbitToken}` },
          body: JSON.stringify({ bpm: 152, measuredAt: now })
        });
        assert.equal(writeHr.status, 200);

        const readHr = await fetch(`${base}/fitbit/heart-rate`, {
          headers: { authorization: `Bearer ${deviceToken}` }
        });
        assert.equal(readHr.status, 200);
        const hrJson = await readHr.json();
        assert.equal(hrJson.sample.bpm, 152);

        // 4. R&D telemetry ingestion (v1.0.0 build, tool/run/transcript/usage rows, idempotency & conflict)
        const session = randomUUID();
        const atMs = Date.UTC(2026, 11, 16, 18, 15, 0);
        const rows = [
          { id: randomUUID(), session, build: '1.0.0', atMs, name: 'tool', value: 'control_workout' },
          { id: randomUUID(), session, build: '1.0.0', atMs: atMs + 100, name: 'tool_result', value: 'control_workout_ok' },
          { id: randomUUID(), session, build: '1.0.0', atMs: atMs + 2000, name: 'run_meters', value: 5000 },
          { id: randomUUID(), session, build: '1.0.0', atMs: atMs + 2100, name: 'active_seconds', value: 1850 },
          { id: randomUUID(), session, build: '1.0.0', atMs: atMs + 2200, name: 'user', value: 'Start a 5K run' },
          { id: randomUUID(), session, build: '1.0.0', atMs: atMs + 2300, name: 'assistant', value: 'Tracking started.' },
          { id: randomUUID(), session, build: '1.0.0', atMs: atMs + 2400, name: 'usage', value: { prompt_audio: 18, response_audio: 42 } }
        ];
        const postTelemetry = payload =>
          fetch(`${base}/rd/telemetry`, {
            method: 'POST',
            headers: { authorization: `Bearer ${deviceToken}` },
            body: JSON.stringify(payload)
          });
        const telOk = await postTelemetry(rows);
        assert.equal(telOk.status, 200);
        assert.deepEqual(await telOk.json(), { ok: true, ids: rows.map(r => r.id) });

        // Idempotent retry
        assert.equal((await postTelemetry(rows)).status, 200);
        // Conflicting UUID
        assert.equal((await postTelemetry([{ ...rows[0], value: 'other_tool' }])).status, 409);

        const hourTag = new Date(atMs - (atMs % 3600_000)).toISOString().slice(0, 13);
        const savedTelemetry = JSON.parse(await readFile(join(evidenceDir, 'telemetry', `events-${hourTag}Z.json`), 'utf8'));
        assert.equal(savedTelemetry.length, rows.length);

        // 5. Research transcript upload (bookmarks + idempotency + conflict)
        const runId = 1_765_908_900_000;
        const transcriptBatch = {
          runId,
          entries: [
            { itemId: 'turn-1', role: 'runner', text: 'Start a 5K run', atMs: 1000, marked: false },
            { itemId: 'turn-2', role: 'coach', text: 'Tracking started.', atMs: 2500, marked: false },
            { itemId: 'mark-1', role: 'runner', text: 'Mark that mile split', atMs: 540_000, marked: true }
          ]
        };
        const postTranscript = payload =>
          fetch(`${base}/research/transcript`, {
            method: 'POST',
            headers: { authorization: `Bearer ${deviceToken}` },
            body: JSON.stringify(payload)
          });
        const trOk = await postTranscript(transcriptBatch);
        assert.equal(trOk.status, 200);
        assert.deepEqual(await trOk.json(), { ok: true, runId });
        assert.equal((await postTranscript(transcriptBatch)).status, 200);
        assert.equal(
          (
            await postTranscript({
              runId,
              entries: [{ ...transcriptBatch.entries[0], text: 'Tampered text' }]
            })
          ).status,
          409
        );

        const savedTranscript = JSON.parse(await readFile(join(evidenceDir, `run-${runId}.json`), 'utf8'));
        assert.equal(savedTranscript.runId, runId);
        assert.equal(savedTranscript.entries.length, 3);
        assert.equal(savedTranscript.entries[2].marked, true);
      });
    } finally {
      await rm(evidenceDir, { recursive: true, force: true });
    }
  });
}
