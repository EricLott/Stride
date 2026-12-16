import test from 'node:test';
import assert from 'node:assert/strict';
import vm from 'node:vm';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { once } from 'node:events';
import { randomBytes } from 'node:crypto';

const archive = process.env.FITBIT_BUNDLE || 'StridePulse.fba';
function compiled(zip, file) {
  const dir = mkdtempSync(join(tmpdir(), 'stride-pulse-'));
  try {
    const path = join(dir, zip);
    writeFileSync(path, execFileSync('unzip', ['-p', archive, zip]));
    return execFileSync('unzip', ['-p', path, file], { encoding: 'utf8' });
  } finally { rmSync(dir, { recursive: true }); }
}

const deviceCode = compiled('device-mira.zip', 'app/index.js');
const companionCode = compiled('companion.zip', 'companion.js');
function launch(code, modules, globals = {}) {
  vm.runInNewContext(code, { require: name => modules[name], ...globals });
}
function phone(fetchImpl, overrides = {}) {
  const settings = { relay: 'https://stride.example', writeToken: process.env.FITBIT_WRITE_TOKEN || randomBytes(32).toString('hex'), ...overrides };
  const replies = [];
  const socket = { readyState: 1, OPEN: 1, send: data => replies.push(data) };
  const deadlines = new Set();
  launch(companionCode, {
    messaging: { peerSocket: socket },
    settings: { settingsStorage: { getItem: key => JSON.stringify({ name: settings[key] }) } }
  }, {
    fetch: fetchImpl,
    setTimeout: fn => { deadlines.add(fn); return fn; },
    clearTimeout: fn => deadlines.delete(fn)
  });
  return {
    receive: data => socket.onmessage({ data }),
    timeOut: () => { for (const fn of deadlines) fn(); deadlines.clear(); },
    replies
  };
}

test('compiled Versa 2 sensor and companion deliver an opted-in reading to the real relay', async t => {
  process.env.PORT = '0';
  process.env.DEVICE_TOKEN = randomBytes(32).toString('hex');
  process.env.FITBIT_WRITE_TOKEN = randomBytes(32).toString('hex');
  const { server } = await import('../../backend/server.mjs');
  if (!server.listening) await once(server, 'listening');
  t.after(() => server.close());
  const origin = 'http://127.0.0.1:' + server.address().port;
  let submitted;
  const companion = phone((url, init) => {
    assert.equal(url, 'https://stride.example/fitbit/heart-rate');
    return fetch(origin + '/fitbit/heart-rate', init);
  });
  const socket = { OPEN: 1, readyState: 1, bufferedAmount: 0, send(data) { submitted = companion.receive(data); } };
  const elements = new Map(['rate', 'status', 'action', 'toggle'].map(id => [id, {}]));
  let sensor;
  class Sensor {
    start() { sensor = this; }
    stop() { this.stopped = true; }
  }
  const me = { permissions: { granted: () => true } };
  let now = Date.now() - 2000;
  launch(deviceCode, {
    document: { getElementById: id => elements.get(id) },
    'heart-rate': { HeartRateSensor: Sensor }, appbit: { me }, messaging: { peerSocket: socket }
  }, { Date: { now: () => now }, setInterval: () => 1 });
  assert.equal(sensor, undefined);
  elements.get('toggle').onclick();
  assert.equal(me.appTimeoutEnabled, false);
  const read = (timestamp, bpm) => { sensor.timestamp = timestamp; sensor.heartRate = bpm; sensor.onreading(); };
  read(500, 125);
  assert.equal(submitted, undefined);
  now += 1000;
  read(1500, 126);
  assert.ok(submitted);
  await submitted;
  const reply = companion.replies[0];
  assert.equal(reply.status, 'live');
  socket.onmessage({ data: reply });
  assert.equal(elements.get('status').text, 'Relay connected');
  const response = await fetch(origin + '/fitbit/heart-rate', { headers: { Authorization: 'Bearer ' + process.env.DEVICE_TOKEN } });
  assert.deepEqual(await response.json(), { sample: { bpm: 126, measuredAt: now } });
  submitted = undefined;
  now += 9000;
  read(2500, 160);
  assert.equal(submitted, undefined);
  socket.readyState = 0;
  socket.onclose();
  assert.equal(elements.get('status').text, 'Open Fitbit on phone');
  elements.get('toggle').onclick();
  assert.equal(me.appTimeoutEnabled, true);
  assert.equal(sensor.stopped, true);
  read(11500, 131);
  assert.equal(submitted, undefined);
});

test('stale samples, cleartext endpoints and hung relay calls are bounded', async () => {
  const sample = { bpm: 132, measuredAt: Date.now(), session: 0 };
  const bad = phone(() => assert.fail('must not fetch'), { relay: 'http://stride.example' });
  await bad.receive({ ...sample, measuredAt: Date.now() - 12000 });
  assert.equal(bad.replies.length, 0);
  await bad.receive(sample);
  assert.equal(bad.replies[0].status, 'config');

  const resolves = [];
  const stalled = phone(() => new Promise(resolve => resolves.push(resolve)));
  const first = stalled.receive(sample);
  await stalled.receive(sample);
  assert.equal(resolves.length, 1);
  stalled.timeOut();
  const next = stalled.receive(sample);
  stalled.timeOut();
  await stalled.receive(sample);
  assert.equal(resolves.length, 2);
  assert.equal(stalled.replies.at(-1).status, 'stalled');
  for (const resolve of resolves) resolve({ ok: true, status: 200 });
  await Promise.all([first, next]);
  assert.equal(stalled.replies.filter(reply => reply.status === 'live').length, 0);
});
