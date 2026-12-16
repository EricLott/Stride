// Loaded only in isolated backend field-simulation subprocesses.
const realFetch = globalThis.fetch;
globalThis.fetch = async (url, options) => {
  if (String(url) !== 'https://generativelanguage.googleapis.com/v1beta/auth_tokens') {
    return realFetch(url, options);
  }
  const apiKey = options?.headers?.['x-goog-api-key'];
  if (!apiKey || apiKey === 'invalid-key') {
    return new Response(JSON.stringify({ error: { message: 'API key invalid' } }), { status: 403 });
  }
  const body = JSON.parse(options.body);
  if (
    body?.uses !== 1 ||
    body?.fieldMask !== 'model,generationConfig.responseModalities' ||
    body?.bidiGenerateContentSetup?.model !== 'models/gemini-4-live'
  ) {
    return new Response(JSON.stringify({ error: { message: 'Invalid auth_tokens payload' } }), { status: 400 });
  }
  return Response.json({ name: 'auth_tokens/sim-ephemeral-token-001' });
};
