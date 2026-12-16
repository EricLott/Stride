import {createHash} from 'node:crypto';
import {createServer} from 'node:http';
import {resolve} from 'node:path';
import {fileURLToPath} from 'node:url';
import {makeTranscriptReceiver} from './transcript-store.mjs';

// This bridge is for the already-running 0.13 launcher. Its device token
// and OpenAI key stay in that process. A normal 0.16 server checks auth itself.
export function legacyPairingCheck(voicePort, isVoiceAlive) {
  let cachedHash;
  let expiresAt = 0;
  return async authorization => {
    if (!isVoiceAlive()) return 503;
    if (!/^Bearer [^\s]{32,512}$/.test(authorization ?? '')) return 401;
    const hash = createHash('sha256').update(authorization).digest('hex');
    if (hash === cachedHash && Date.now() < expiresAt) return 200;
    try {
      // The legacy handler authenticates before parsing JSON. A truncated
      // object always fails before provider(), and uses one decision quota slot.
      const result = await fetch(`http://127.0.0.1:${voicePort}/decision`, {
        method: 'POST',
        headers: {authorization, 'content-type': 'application/json'},
        body: '{',
        redirect: 'error',
        signal: AbortSignal.timeout(2500)
      });
      if (result.status === 401) return 401;
      if (result.status !== 400 || result.headers.get('content-type') !== 'application/json'
          || await result.text() !== '{}' || !isVoiceAlive()) return 503;
      cachedHash = hash;
      expiresAt = Date.now() + 30_000;
      return 200;
    } catch {
      return 503;
    }
  };
}

export function createTranscriptBridge(checkPairing, receive) {
  return createServer({requestTimeout: 30_000, headersTimeout: 10_000}, async (req, res) => {
    const send = (status, data = {}) => {
      res.writeHead(status, {'Content-Type': 'application/json', 'Cache-Control': 'no-store'});
      res.end(JSON.stringify(data));
    };
    // Tailscale Serve strips /research before forwarding to this listener.
    if (req.method === 'GET' && req.url === '/health') return send(200, {service: 'stride-transcript-bridge'});
    if (req.method !== 'POST' || req.url !== '/transcript') return send(404);
    try {
      const status = await checkPairing(req.headers.authorization);
      if (status !== 200) return send(status);
      await receive(req, res);
    } catch {
      if (!res.headersSent) send(503);
      else res.destroy();
    }
  });
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const voicePid = Number(process.argv[2]);
  if (!Number.isSafeInteger(voicePid) || voicePid <= 0) throw Error('The original voice PID is required.');
  const isVoiceAlive = () => {
    try { process.kill(voicePid, 0); return true; } catch { return false; }
  };
  const directory = fileURLToPath(new URL('../setup-evidence/run-transcripts/', import.meta.url));
  const server = createTranscriptBridge(legacyPairingCheck(18187, isVoiceAlive), makeTranscriptReceiver(directory));
  server.listen(18188, '127.0.0.1');
  setInterval(() => {
    if (!isVoiceAlive()) {
      server.close();
      server.closeAllConnections();
    }
  }, 500).unref();
}
