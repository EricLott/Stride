import test from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { once } from 'node:events';
import { mkdtemp, readFile, readdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createInterface } from 'node:readline';

const token = 'synthetic-device-token-for-integration-only';
const watch = 'synthetic-watch-token-for-integration-only';
const row = (itemId, atMs = 42) => ({itemId, role: 'runner', text: 'Synthetic line', atMs, marked: false});

async function start(t, module, directory) {
  const url = new URL(module, import.meta.url).href;
  const code = 'import {once} from "node:events"; const {server}=await import(process.argv[1]);'
    + 'if (!server.listening) await once(server,"listening"); console.log(server.address().port);';
  const child = spawn(process.execPath, ['--input-type=module', '-e', code, url], {
    env: {...process.env, PORT: '0', DEVICE_TOKEN: token, FITBIT_WRITE_TOKEN: watch,
      OPENAI_API_KEY: '', STRIDE_TRANSCRIPT_DIR: directory}, stdio: ['ignore', 'pipe', 'inherit']
  });
  const ended = once(child, 'exit');
  t.after(async () => { child.kill(); await ended; });
  const lines = createInterface({input: child.stdout});
  const [port] = await Promise.race([once(lines, 'line'), ended.then(() => {throw Error('Receiver failed to start');})]);
  const endpoint = 'http://127.0.0.1:' + Number(port) + '/research/transcript';
  return {
    endpoint,
    post: (body, credential = token) => fetch(endpoint, {method: 'POST',
      headers: {authorization: 'Bearer ' + credential, 'content-type': 'application/json'},
      body: typeof body === 'string' ? body : JSON.stringify(body)})
  };
}

test('private transcript receiver validates and atomically merges both backend writers', async t => {
  const directory = await mkdtemp(join(tmpdir(), 'stride-transcript-test-'));
  t.after(() => rm(directory, {recursive: true, force: true}));
  const windows = await start(t, '../windows-launcher/server.mjs', directory);
  const backend = await start(t, './server.mjs', directory);
  const post = (entries, runId = 123) => windows.post({runId, entries});
  const file = join(directory, 'run-123.json');
  const saved = async () => JSON.parse(await readFile(file, 'utf8'));
  const batch = {runId: 123, entries: [row('first', 1)]};
  for (const credential of ['', watch]) assert.equal((await windows.post(batch, credential)).status, 401);
  assert.equal((await fetch(windows.endpoint, {headers: {authorization: 'Bearer ' + token}})).status, 405);
  assert.equal((await windows.post('invalid')).status, 400);
  assert.equal((await windows.post('a'.repeat(256 * 1024 + 1))).status, 413);
  async function* oversizedStream() {
    for (let i = 0; i < 17; i++) yield Buffer.alloc(16 * 1024, 97);
  }
  const streamed = await fetch(windows.endpoint, {method: 'POST', duplex: 'half',
    headers: {authorization: 'Bearer ' + token}, body: oversizedStream()});
  assert.equal(streamed.status, 413);
  for (const invalid of [
    {...batch, runId: '../escape'}, {...batch, runId: 0}, {...batch, runId: 1.5},
    {...batch, entries: []}, {...batch, entries: Array(65).fill(row('duplicate'))},
    {...batch, entries: [{...row('a'), role: 'other'}]},
    {...batch, entries: [{...row('a'), text: ' '} ]},
    {...batch, entries: [{...row('a'), text: 'a'.repeat(32769)}]},
    {...batch, entries: [{...row('a'), atMs: -1}]},
    {...batch, entries: [{...row('a'), marked: 1}]},
    {...batch, entries: [{...row('a'), location: 'extra'}]}
  ]) assert.equal((await windows.post(invalid)).status, 400);
  assert.deepEqual(await readdir(directory), []);

  const first = await windows.post(batch);
  assert.equal(first.status, 200);
  assert.deepEqual(await first.json(), {ok: true, runId: 123});
  const original = await readFile(file, 'utf8');
  assert.equal((await backend.post(batch)).status, 200);
  assert.equal(await readFile(file, 'utf8'), original);

  const conflict = {...row('first', 1), text: 'Changed'};
  assert.equal((await post([row('would-be-new'), conflict])).status, 409);
  assert.equal(await readFile(file, 'utf8'), original);
  assert.equal((await post([row('x'), {...row('x'), marked: true}], 444)).status, 409);
  assert.ok(!(await readdir(directory)).includes('run-444.json'));

  const responses = await Promise.all(Array.from({length: 18}, (_, i) =>
    (i % 2 ? backend : windows).post({runId: 123, entries: [row('entry-' + i, 100 - i), row('first', 1)]})));
  assert.ok(responses.every(res => res.status === 200));
  const stored = await saved();
  assert.equal(stored.entries.length, 19);
  assert.deepEqual(stored.entries.map(it => it.atMs), [1, ...Array.from({length: 18}, (_, i) => 83 + i)]);
  assert.equal((await post([{...row('first', 42), role: 'coach'}, {...row('../p:q', 43), role: 'event', marked: true}])).status, 200);
  assert.equal((await saved()).entries.length, 21);
  assert.ok(!(await readdir(directory)).some(name => name.endsWith('.tmp')));

  await writeFile(file, 'corrupt fixture');
  assert.equal((await post([row('last')])).status, 503);
  assert.equal(await readFile(file, 'utf8'), 'corrupt fixture');
  const disabled = await start(t, './server.mjs', '');
  assert.equal((await disabled.post(batch)).status, 503);
});
