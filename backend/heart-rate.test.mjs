import test from 'node:test';
import assert from 'node:assert/strict';
import {once} from 'node:events';
import {setTimeout as sleep} from 'node:timers/promises';

// Node's test runner isolates test files. Bind an ephemeral local port and
// exercise the same HTTP server used in deployment.
const device='test-device-read-credential-000000000000';
const writer='test-fitbit-write-credential-00000000000';
process.env.PORT='0';
process.env.DEVICE_TOKEN=device;
process.env.FITBIT_WRITE_TOKEN=writer;
delete process.env.OPENAI_API_KEY;

test('single-user watch relay works without provider credentials',async t=>{
  const {server}=await import('./server.mjs');
  if(!server.listening)await once(server,'listening');
  t.after(()=>new Promise(resolve=>server.close(resolve)));
  const base='http://127.0.0.1:'+server.address().port;
  const path='/fitbit/heart-rate';
  const request=(route,method,token,body)=>fetch(base+route,{
    method,
    headers:{authorization:'Bearer '+token,'content-type':'application/json'},
    body:body===undefined?undefined:JSON.stringify(body)
  });
  const read=async()=>{
    const result=await request(path,'GET',device);
    assert.equal(result.headers.get('cache-control'),'no-store');
    assert.equal(result.status,200);
    return result.json();
  };
  const write=body=>request(path,'POST',writer,body);

  assert.deepEqual(await read(),{sample:null});
  for(const route of ['/realtime/session','/decision']){
    assert.equal((await request(route,'POST',writer,{})).status,401);
    const result=await request(route,'POST',device,{});
    assert.equal(result.status,503);
    assert.match((await result.json()).error,/OPENAI_API_KEY/);
  }
  const sample={bpm:148, measuredAt:Date.now()-100};
  assert.equal((await request(path,'POST',device,sample)).status,401);
  assert.equal((await request(path,'GET',writer)).status,401);
  assert.equal((await request(path,'GET','')).status,401);
  assert.equal((await request(path,'PUT',writer,sample)).status,405);
  for(const body of [null,[],{}, {...sample,bpm:'148'}, {...sample,bpm:251},
    {...sample,bpm:17},{...sample,measuredAt:sample.measuredAt+0.5}]){
    assert.equal((await write(body)).status,400);
  }
  assert.equal((await write({...sample,extra:'x'.repeat(600)})).status,413);
  assert.equal((await write({...sample,measuredAt:Date.now()-15000})).status,422);
  assert.equal((await write({...sample,measuredAt:Date.now()+50000})).status,422);
  const expiring={bpm:120,measuredAt:Date.now()-14000};
  assert.equal((await write(expiring)).status,200);
  assert.deepEqual(await read(),{sample:expiring});
  await sleep(1050);
  assert.deepEqual(await read(),{sample:null});
  const newest={bpm:153,measuredAt:Date.now()-100};
  assert.equal((await write(newest)).status,200);
  assert.equal((await write({...newest,bpm:149,measuredAt:newest.measuredAt-100})).status,200);
  assert.equal((await write({...newest,bpm:151})).status,200);
  assert.deepEqual(await read(),{sample:newest});

  const sentAt=Date.now();
  const fastWatch={bpm:160,measuredAt:sentAt+2900};
  assert.equal((await write(fastWatch)).status,200);
  const normalized=(await read()).sample;
  assert.equal(normalized.bpm,160);
  assert.ok(normalized.measuredAt>=sentAt && normalized.measuredAt<=Date.now());
  assert.ok(normalized.measuredAt<fastWatch.measuredAt);
  assert.equal((await write({...fastWatch,bpm:155,measuredAt:fastWatch.measuredAt-25})).status,200);
  assert.equal((await write({...fastWatch,bpm:156})).status,200);
  assert.deepEqual(await read(),{sample:normalized});
  await sleep(normalized.measuredAt+15050-Date.now());
  assert.deepEqual(await read(),{sample:null});
  assert.equal((await write(fastWatch)).status,200);
  assert.deepEqual(await read(),{sample:null});
});
