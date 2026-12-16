import assert from 'node:assert/strict';
import {once} from 'node:events';
import {mkdtemp, readFile, rm} from 'node:fs/promises';
import {createServer} from 'node:http';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import test from 'node:test';
import {createTranscriptBridge, legacyPairingCheck} from '../windows-launcher/transcript-bridge.mjs';
import {makeTranscriptReceiver} from '../windows-launcher/transcript-store.mjs';

const token = 'synthetic-device-token-for-integration-test';
const authorization = 'Bearer ' + token;
async function start(server, t) {
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  t.after(() => new Promise(resolve => server.close(resolve)));
  return server.address().port;
}

test('a paired legacy launcher accepts the stripped private upload, denies other devices, and preserves voice', async t => {
  process.env.PORT = '0';
  process.env.OPENAI_API_KEY = 'synthetic-test-only';
  process.env.DEVICE_TOKEN = token;
  delete process.env.FITBIT_WRITE_TOKEN;
  await import('./provider-fixture.mjs');
  const {server: voice} = await import('../windows-launcher/server.mjs');
  if (!voice.listening) await once(voice, 'listening');
  t.after(() => new Promise(resolve => voice.close(resolve)));
  const voicePort = voice.address().port;
  const directory = await mkdtemp(join(tmpdir(), 'stride-bridge-test-'));
  t.after(() => rm(directory, {recursive: true, force: true}));
  let voiceAlive = true;
  const bridge = createTranscriptBridge(legacyPairingCheck(voicePort, () => voiceAlive), makeTranscriptReceiver(directory));
  const port = await start(bridge, t);
  const batch = {runId: 123, entries: [{itemId:'t1',role:'runner',text:'Synthetic turn.',atMs:100,marked:true}]};
  const post = (path, credential) => fetch(`http://127.0.0.1:${port}${path}`, {method:'POST',
    headers: {authorization:credential, 'content-type':'application/json'}, body:JSON.stringify(batch)});
  assert.equal((await post('/research/transcript', authorization)).status, 404);
  assert.equal((await post('/transcript', 'Bearer ' + 'x'.repeat(32))).status, 401);
  assert.equal((await post('/transcript', authorization)).status, 200);
  assert.equal((await post('/transcript', authorization)).status, 200);
  assert.deepEqual(JSON.parse(await readFile(join(directory, 'run-123.json'), 'utf8')), batch);
  const session = await fetch(`http://127.0.0.1:${voicePort}/realtime/session`, {method:'POST',
    headers:{authorization, 'content-type':'application/json'}, body:'{}'});
  assert.equal((await session.json()).token, 'ephemeral-test-value');
  voiceAlive = false;
  assert.equal((await post('/transcript', authorization)).status, 503);
});

test('legacy pairing check fails closed on rate limits and unrelated errors, and bounds successful auth probes', async t => {
  let status = 429;
  let body = '{}';
  let calls = 0;
  const backend = createServer(async (req, res) => {
    calls++;
    assert.equal(req.method, 'POST');
    assert.equal(req.url, '/decision');
    assert.equal(req.headers.authorization, authorization);
    let received = '';
    for await (const chunk of req) received += chunk;
    assert.equal(received, '{');
    res.writeHead(status, {'content-type': 'application/json'});
    res.end(body);
  });
  const port = await start(backend, t);
  const check = legacyPairingCheck(port, () => true);
  assert.equal(await check(undefined), 401);
  assert.equal(await check(authorization), 503);
  status = 400;
  body = '{"error":"unrelated"}';
  assert.equal(await check(authorization), 503);
  body = '{}';
  assert.equal(await check(authorization), 200);
  assert.equal(await check(authorization), 200);
  assert.equal(calls, 3);
});
