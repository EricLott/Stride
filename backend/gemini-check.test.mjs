import test from 'node:test';
import assert from 'node:assert/strict';
import {checkGemini} from '../windows-launcher/check-gemini.mjs';

test('isolated check requires a tool round trip before accepting PCM', async t => {
  process.env.GEMINI_API_KEY = 'test-only-secret';
  const provider = t.mock.method(globalThis, 'fetch', async () => Response.json({name:'auth_tokens/test'}));
  const sent = [];
  let url;
  const audio = {serverContent:{modelTurn:{parts:[{inlineData:{mimeType:'audio/pcm;rate=24000',data:'AQACAA=='}}]}}};
  class Replay {
    constructor(address) { url = address; queueMicrotask(() => this.onopen()); }
    send(raw) {
      const emit = frame => queueMicrotask(() => this.onmessage({data:Buffer.from(JSON.stringify(frame))}));
      const frame = JSON.parse(raw);
      sent.push(frame);
      if (frame.setup) emit({setupComplete:{}});
      if (frame.realtimeInput) {
        emit(audio);
        emit({toolCall:{functionCalls:[{id:'read',name:'workout_status',args:{}}]}});
      }
      if (frame.toolResponse) emit(audio);
    }
    close() {}
  }
  assert.match(await checkGemini(Replay,1000), /^PASS/);
  assert.equal(new URL(url).searchParams.get('access_token'),'auth_tokens/test');
  assert.equal(sent[0].setup.model,'models/gemini-4-live');
  assert.equal(sent[2].toolResponse.functionResponses[0].response.meters,1200);
  assert.ok(!JSON.stringify([sent,url]).includes(process.env.GEMINI_API_KEY));
  assert.match(await checkGemini(class extends Replay { send() {} },20), /timed out/);
  provider.mock.mockImplementation(async () => Response.json({message:process.env.GEMINI_API_KEY},{status:403}));
  assert.equal(await checkGemini(Replay),'Check the key and project access to Gemini Live.');
});
