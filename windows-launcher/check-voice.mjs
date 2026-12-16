import { once } from 'node:events';

// Test the same server and provider request that the Android app uses.
process.env.PORT = '0';
const { server } = await import('./server.mjs');
try {
  if (!server.listening) await once(server, 'listening');
  const response = await fetch('http://127.0.0.1:' + server.address().port + '/realtime/session', {
    method: 'POST',
    headers: { Authorization: 'Bearer ' + process.env.DEVICE_TOKEN, 'Content-Type': 'application/json' },
    body: JSON.stringify({ context: 'Stride connection check.' }),
    signal: AbortSignal.timeout(15000),
  });
  const session = await response.json();
  if (!response.ok || !session.token || !session.model) process.exitCode = 1;
} finally {
  server.closeAllConnections();
  server.close();
}
