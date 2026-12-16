import test from 'node:test';
import assert from 'node:assert/strict';
import {once} from 'node:events';

// Each file has an isolated test process. Only the captured local fetch can reach a socket.
const localFetch = globalThis.fetch;
const device = 'test-device-only-for-gemini-session-000000';
const watch = 'test-watch-only-for-gemini-session-0000000';
const fakeKey = 'synthetic-server-side-fixture';
process.env.PORT = '0';
process.env.DEVICE_TOKEN = device;
process.env.FITBIT_WRITE_TOKEN = watch;
delete process.env.OPENAI_API_KEY;

for (const module of ['./server.mjs', '../windows-launcher/server.mjs']) {
  test(module + ' issues only paired, one-use Gemini Live audio sessions', async t => {
    delete process.env.GEMINI_API_KEY;
    const provider = t.mock.method(globalThis, 'fetch', async () =>
      Response.json({name: 'auth_tokens/fixture', other: fakeKey}));
    const {server} = await import(module);
    if (!server.listening) await once(server, 'listening');
    t.after(() => new Promise(resolve => server.close(resolve)));
    const base = 'http://127.0.0.1:' + server.address().port;
    const post = (body = '{}', bearer = device, path = '/gemini/session') =>
      localFetch(base + path, {method: 'POST', body,
        headers: {'content-type': 'application/json', authorization: 'Bearer ' + bearer}});

    assert.equal((await post('{}', watch)).status, 401);
    assert.equal((await post()).status, 503);
    process.env.GEMINI_API_KEY = fakeKey;
    assert.equal((await post('{}', device, '/realtime/session')).status, 503);
    assert.equal((await post('{"model":"different"}')).status, 400);
    assert.equal((await post('[')).status, 400);
    assert.equal((await post('x'.repeat(257))).status, 413);
    assert.equal(provider.mock.callCount(), 0);
    const now = Date.now();
    const response = await post();
    assert.equal(response.status, 200);
    assert.equal(response.headers.get('cache-control'), 'no-store');
    assert.deepEqual(await response.json(), {token: 'auth_tokens/fixture', model: 'gemini-4-live'});
    const [url, options] = provider.mock.calls[0].arguments;
    assert.equal(url, 'https://generativelanguage.googleapis.com/v1beta/auth_tokens');
    assert.equal(options.method, 'POST');
    assert.equal(options.redirect, 'error');
    assert.equal(options.headers['x-goog-api-key'], fakeKey);
    const {expireTime, newSessionExpireTime, ...constraints} = JSON.parse(options.body);
    assert.deepEqual(constraints, {
      uses: 1, fieldMask: 'model,generationConfig.responseModalities',
      bidiGenerateContentSetup: {
        model: 'models/gemini-4-live', generationConfig: {responseModalities: ['AUDIO']}
      }
    });
    assert.ok(Date.parse(newSessionExpireTime) >= now + 60_000);
    assert.ok(Date.parse(newSessionExpireTime) <= Date.now() + 60_000);
    assert.equal(Date.parse(expireTime) - Date.parse(newSessionExpireTime), 29 * 60_000);
    assert.equal((await post()).status, 429);
    assert.equal(provider.mock.callCount(), 1);
  });
}

test('provider failures and malformed credentials stay private', async t => {
  const {geminiSession} = await import('../windows-launcher/gemini-session.mjs');
  process.env.GEMINI_API_KEY = fakeKey;
  const provider = t.mock.method(globalThis, 'fetch');
  for (const [expected, fixture] of [
    [502, () => Response.json({name: fakeKey})],
    [502, () => Response.json({name: 'auth_tokens/' + fakeKey})],
    [502, () => Response.json({reason: fakeKey}, {status: 500})],
    [503, () => Response.json({reason: fakeKey}, {status: 403})],
    [429, () => Response.json({reason: fakeKey}, {status: 429})],
    [504, () => { throw new DOMException(fakeKey, 'TimeoutError'); }]
  ]) {
    provider.mock.mockImplementation(fixture);
    const result = await geminiSession({}, (status, data) => ({status, data}), async () => ({}));
    assert.equal(result.status, expected);
    assert.equal(JSON.stringify(result.data).includes(fakeKey), false);
  }
});
