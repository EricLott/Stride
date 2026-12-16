import {lstat, readFile} from 'node:fs/promises';
import {isAbsolute, join} from 'node:path';
import {isDeepStrictEqual} from 'node:util';
import {atomicWrite, readPrivateJson, RequestError, withWriterLock} from './transcript-store.mjs';

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const labels = new Set(['tap','screen','lifecycle','coach','tool','tracker','connection','audio',
  'error','feature','cue','tool_result']);
const metrics = new Set(['tool_ms','first_audio_ms','run_meters','active_seconds','pace_seconds_km','elapsed_seconds']);
const count = n => Number.isSafeInteger(n) && n >= 0 && n <= 1_000_000_000;
const valid = row => {
  if (!row || Object.keys(row).length !== 6 || typeof row.id !== 'string' || !uuid.test(row.id)
      || typeof row.session !== 'string' || !uuid.test(row.session)
      || !Number.isSafeInteger(row.atMs) || row.atMs < 0 || row.atMs > 8_640_000_000_000_000
      || typeof row.build !== 'string' || !/^\d{1,5}\.\d{1,5}(?:\.\d{1,5})?$/.test(row.build)) return false;
  const {name, value} = row;
  if (labels.has(name)) return typeof value === 'string' && /^(?:[a-z][a-z0-9_]{0,47})?$/.test(value);
  if (metrics.has(name)) return count(value);
  if (name === 'user' || name === 'assistant') return typeof value === 'string' && value.length <= 2048 && !!value.trim();
  return name === 'usage' && value && typeof value === 'object' && Object.keys(value).length > 0
    && Object.entries(value).every(([key, n]) =>
      /^(?:total|thoughts|(?:prompt|response|cached|tool)(?:_(?:audio|text|image|video))?)$/.test(key) && count(n));
};

// Rotate hourly. Lost responses and overlapping retry batches reuse the original event UUID.
async function merge(directory, hour, rows) {
  const file = join(directory, 'events-' + new Date(hour).toISOString().slice(0,13) + 'Z.json');
  const max = 32 * 1024 * 1024;
  const events = new Map();
  try {
    const stat = await lstat(file);
    if (!stat.isFile() || stat.size > max) throw Error('Invalid event file');
    const saved = JSON.parse(await readFile(file, 'utf8'));
    if (!Array.isArray(saved) || !saved.every(valid)) throw Error('Invalid events');
    for (const row of saved) events.set(row.id, row);
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
  }
  const before = events.size;
  for (const row of rows) {
    if (events.has(row.id) && !isDeepStrictEqual(events.get(row.id), row)) throw new RequestError(409);
    events.set(row.id, row);
  }
  if (events.size === before) return;
  const data = JSON.stringify([...events.values()].sort((a,b) => a.atMs - b.atMs), null, 2) + '\n';
  if (Buffer.byteLength(data) > max) throw new RequestError(413);
  await atomicWrite(directory, file, data);
}

export async function receiveTelemetry(req, send, root) {
  if (!root || !isAbsolute(root)) return send(503,{});
  try {
    const rows = await readPrivateJson(req);
    if (!Array.isArray(rows) || !rows.length || rows.length > 64 || !rows.every(valid)) return send(400,{});
    const groups = new Map();
    for (const row of rows) {
      const hour = row.atMs - row.atMs % 3600000;
      if (!groups.has(hour)) groups.set(hour, []);
      groups.get(hour).push(row);
    }
    const directory = join(root, 'telemetry');
    await withWriterLock(directory, async () => {
      for (const [hour, group] of groups) await merge(directory, hour, group);
    });
    send(200, {ok:true, ids:rows.map(row => row.id)});
  } catch (error) {
    send(error instanceof RequestError ? error.status : 503,{});
  }
}
