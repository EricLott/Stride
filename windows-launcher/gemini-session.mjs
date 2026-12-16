const model = 'gemini-4-live';
const tokenUrl = 'https://generativelanguage.googleapis.com/v1beta/auth_tokens';

// Both server variants authenticate and rate-limit this route before entering it.
// Client data, tool definitions and audio go directly from Android to Gemini.
export async function geminiSession(req, send, readObject) {
  const key = process.env.GEMINI_API_KEY?.trim();
  if (!key) return send(503, {error: 'Gemini Live is not configured on this server'});
  const body = await readObject(req, send, 256);
  if (!body) return;
  if (Object.keys(body).length) return send(400, {error: 'Expected an empty JSON object'});

  const now = Date.now();
  const request = {
    uses: 1,
    newSessionExpireTime: new Date(now + 60_000).toISOString(),
    expireTime: new Date(now + 30 * 60_000).toISOString(),
    // An empty mask would discard the phone's tools, instructions and resumption handle.
    fieldMask: 'model,generationConfig.responseModalities',
    bidiGenerateContentSetup: {
      model: 'models/' + model,
      generationConfig: {responseModalities: ['AUDIO']}
    }
  };
  try {
    const upstream = await fetch(tokenUrl, {
      method: 'POST',
      headers: {'x-goog-api-key': key, 'Content-Type': 'application/json'},
      body: JSON.stringify(request),
      redirect: 'error',
      signal: AbortSignal.timeout(10_000)
    });
    if (!upstream.ok) {
      await upstream.body?.cancel();
      if (upstream.status === 429) return send(429, {error: 'Gemini quota exceeded'});
      if ([401, 403].includes(upstream.status)) return send(503, {error: 'Check server access to Gemini Live'});
      return send(502, {error: 'Gemini session unavailable'});
    }
    const {name} = await upstream.json();
    if (typeof name !== 'string' || !/^auth_tokens\/\S+$/.test(name) || name.includes(key)) {
      return send(502, {error: 'Invalid Gemini session response'});
    }
    return send(200, {token: name, model});
  } catch (error) {
    // Provider exception text may contain request headers or a response body.
    return send(error?.name === 'TimeoutError' ? 504 : 502, {error: 'Gemini session unavailable'});
  }
}
