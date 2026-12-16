import {pathToFileURL} from 'node:url';
import {geminiSession} from './gemini-session.mjs';

// No local HTTP listener. Exercise the same restricted token broker as the phone.
export async function checkGemini(Socket = globalThis.WebSocket, timeout = 30000) {
  if (!Socket) return 'Use Node.js 22 or newer.';
  if (!process.env.GEMINI_API_KEY?.trim()) return 'No key entered.';
  let grant;
  try {
    grant = await geminiSession(null, (status, body) => ({status, body}), async () => ({}));
  } catch { return 'Could not request a session.'; }
  if (grant.status !== 200) return ({
    503: 'Check the key and project access to Gemini Live.',
    429: 'Check Google project quota or retry later.',
    504: 'Google token request timed out.'
  })[grant.status] || 'Token request failed. Check the network and project configuration.';

  const endpoint = 'wss://generativelanguage.googleapis.com/ws/' +
    'google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContentConstrained';
  return new Promise(resolve => {
    let ws, ready = false, replied = false, done = false;
    const finish = result => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      resolve(result);
      try { ws?.close(); } catch {}
    };
    const timer = setTimeout(() => finish(!ready ? 'Live setup timed out.' :
      !replied ? 'Connected, but no workout call arrived.' : 'Tool answered, but no audio arrived.'), timeout);
    try {
      ws = new Socket(endpoint + '?access_token=' + encodeURIComponent(grant.body.token));
      ws.binaryType = 'arraybuffer';
      ws.onerror = () => finish('Live connection failed. Check network and project access.');
      ws.onclose = () => finish('Google closed the session before the check completed.');
      const send = frame => ws.send(JSON.stringify(frame));
      ws.onopen = () => {
        if (done) return;
        try {
          send({setup: {
            model: 'models/' + grant.body.model,
            generationConfig: {responseModalities: ['AUDIO']},
            tools: [{functionDeclarations: [{name: 'workout_status', behavior: 'NON_BLOCKING',
              description: 'Read the active workout distance and duration.'}]}]
          }});
        } catch { finish('Could not send Live setup.'); }
      };
      ws.onmessage = ({data}) => {
        if (done) return;
        try {
          const frame = JSON.parse(typeof data === 'string' ? data : Buffer.from(data).toString('utf8'));
          if (frame.error) return finish('Google rejected the Live request.');
          if (!ready && frame.setupComplete) {
            ready = true;
            send({realtimeInput: {text: 'Call workout_status once. Wait for the result, then say only the distance in metres.'}});
            return;
          }
          if (!ready) return;
          if (frame.toolCall) {
            const calls = frame.toolCall.functionCalls;
            const call = calls?.[0];
            if (replied || calls?.length !== 1 || call?.name !== 'workout_status' ||
                typeof call.id !== 'string' || !call.id || Object.keys(call.args ?? {}).length)
              return finish('Unexpected tool request. Check stopped.');
            send({toolResponse: {functionResponses: [{id: call.id, name: call.name,
              response: {status: 'Running', meters: 1200, activeSeconds: 480}, scheduling: 'WHEN_IDLE'}]}});
            replied = true;
            return;
          }
          if (!replied) return;
          for (const part of frame.serverContent?.modelTurn?.parts ?? []) {
            const pcm = part.inlineData;
            if (!part.thought && /^audio\/pcm(?:;\s*rate=24000)?$/i.test(pcm?.mimeType) && typeof pcm.data === 'string') {
              const bytes = Buffer.from(pcm.data, 'base64');
              if (bytes.length && bytes.length % 2 === 0) return finish('PASS - Gemini 4 Live connected, called workout_status and returned audio after the tool reply.');
            }
          }
        } catch { finish('Could not process the Live response.'); }
      };
    } catch { finish('Could not open the Live connection.'); }
  });
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const result = await checkGemini().catch(() => 'Check failed.');
  delete process.env.GEMINI_API_KEY;
  console.log(result);
  process.exitCode = result.startsWith('PASS') ? 0 : 1;
}
