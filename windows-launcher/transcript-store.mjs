import { randomUUID } from 'node:crypto';
import { lstat, mkdir, open, readFile, rename, unlink } from 'node:fs/promises';
import { isAbsolute, join } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';

const maxBody = 256 * 1024;
const maxFile = 16 * 1024 * 1024;
const roles = new Set(['runner', 'coach', 'event']);
export class RequestError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

function validEntry(entry) {
  return entry && typeof entry === 'object' && Object.keys(entry).length === 5
    && typeof entry.itemId === 'string' && entry.itemId.trim().length > 0 && entry.itemId.length <= 256
    && roles.has(entry.role) && typeof entry.text === 'string' && entry.text.trim().length > 0
    && entry.text.length <= 32768 && typeof entry.marked === 'boolean'
    && Number.isSafeInteger(entry.atMs) && entry.atMs >= 0;
}

export async function readPrivateJson(req) {
  if (Number(req.headers['content-length']) > maxBody) {
    req.resume();
    throw new RequestError(413, 'Batch too large');
  }
  const chunks = [];
  let size = 0;
  for await (const chunk of req.iterator({destroyOnReturn: false})) {
    size += chunk.length;
    if (size > maxBody) {
      req.resume();
      throw new RequestError(413, 'Batch too large');
    }
    chunks.push(chunk);
  }
  let batch;
  try {
    batch = JSON.parse(new TextDecoder('utf-8', {fatal: true}).decode(Buffer.concat(chunks)));
  } catch {
    throw new RequestError(400, 'Invalid JSON');
  }
  return batch;
}

async function readBatch(req) {
  const batch = await readPrivateJson(req);
  if (!batch || typeof batch !== 'object' || Object.keys(batch).length !== 2
      || !Number.isSafeInteger(batch.runId) || batch.runId < 1
      || !Array.isArray(batch.entries) || batch.entries.length === 0 || batch.entries.length > 64
      || !batch.entries.every(validEntry)) {
    throw new RequestError(400, 'Invalid transcript batch');
  }
  return batch;
}

async function readSaved(file, runId) {
  let info;
  try {
    info = await lstat(file);
  } catch (error) {
    if (error.code === 'ENOENT') return [];
    throw error;
  }
  if (!info.isFile() || info.size > maxFile) throw Error('Invalid saved transcript file');
  const saved = JSON.parse(await readFile(file, 'utf8'));
  if (saved.runId !== runId || !Array.isArray(saved.entries) || !saved.entries.every(validEntry)) {
    throw Error('Invalid saved transcript');
  }
  return saved.entries;
}

async function writeBatch(directory, batch) {
  const file = join(directory, 'run-' + batch.runId + '.json');
  const entries = await readSaved(file, batch.runId);
  const key = entry => entry.role + ':' + entry.itemId;
  const index = new Map(entries.map(entry => [key(entry), entry]));
  if (index.size !== entries.length) throw Error('Duplicate saved turn');
  let changed = false;
  for (const {itemId, role, text, atMs, marked} of batch.entries) {
    const entry = {itemId, role, text, atMs, marked};
    const old = index.get(key(entry));
    if (old) {
      if (old.text !== text || old.atMs !== atMs || old.marked !== marked) {
        throw new RequestError(409, 'Transcript entry conflicts with an existing entry');
      }
    } else {
      index.set(key(entry), entry);
      entries.push(entry);
      changed = true;
    }
  }
  if (!changed) return;
  entries.sort((a, b) => a.atMs - b.atMs || (key(a) < key(b) ? -1 : 1));
  const data = JSON.stringify({runId: batch.runId, entries}, null, 2) + '\n';
  if (Buffer.byteLength(data) > maxFile) throw new RequestError(413, 'Run transcript too large');
  await atomicWrite(directory, file, data);
}

export async function atomicWrite(directory, file, data) {
  const temp = join(directory, '.private-' + randomUUID() + '.tmp');
  const handle = await open(temp, 'wx', 0o600);
  try {
    try {
      await handle.writeFile(data);
      await handle.sync();
    } finally {
      await handle.close();
    }
    await rename(temp, file);
    if (process.platform !== 'win32') {
      const dir = await open(directory, 'r');
      try { await dir.sync(); } finally { await dir.close(); }
    }
  } finally {
    await unlink(temp).catch(error => { if (error.code !== 'ENOENT') throw error; });
  }
}

// A SQLite transaction supplies a crash-released OS writer lock across Node processes.
// The JSON file is the only transcript store. SQLite never receives transcript content.
export async function withWriterLock(directory, write) {
  await mkdir(directory, {recursive: true, mode: 0o700});
  const {DatabaseSync} = await import('node:sqlite');
  const lock = new DatabaseSync(join(directory, '.writer.sqlite'));
  try {
    const deadline = Date.now() + 5000;
    for (;;) {
      try {
        lock.exec('BEGIN IMMEDIATE');
        break;
      } catch (error) {
        if (error.errcode !== 5 || Date.now() >= deadline) throw error;
        await delay(30);
      }
    }
    await write();
  } finally {
    lock.close();
  }
}

// Caller checks the HTTP method, route and device bearer token before invoking this handler.
export function makeTranscriptReceiver(directory) {
  return async (req, res) => {
    const send = (status, body) => {
      res.writeHead(status, {'Content-Type': 'application/json', 'Cache-Control': 'no-store'});
      res.end(JSON.stringify(body));
    };
    try {
      if (!directory || !isAbsolute(directory)) {
        throw new RequestError(503, 'Private transcript directory is not configured');
      }
      const batch = await readBatch(req);
      await withWriterLock(directory, () => writeBatch(directory, batch));
      send(200, {ok: true, runId: batch.runId});
    } catch (error) {
      if (error instanceof RequestError) send(error.status, {error: error.message});
      else send(503, {error: 'Private transcript storage is unavailable'});
    }
  };
}
