import test from 'node:test';
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {setTimeout as sleep} from 'node:timers/promises';
import {once} from 'node:events';
test('health, device access, request validation and bounded credential issuance',async()=>{
 const token='test-only-device-credential-0000000000';
 const server=spawn(process.execPath,['--import','./backend/provider-fixture.mjs','backend/server.mjs'],{env:{...process.env,PORT:'18231',OPENAI_API_KEY:'unused',DEVICE_TOKEN:token,FITBIT_WRITE_TOKEN:''}});
 const base='http://127.0.0.1:18231';
 try{
  let ready=false;
  for(let i=0;i<60;i++){try{ready=(await fetch(base+'/health')).ok}catch{} if(ready)break;await sleep(50)}
  assert.ok(ready);
  const disabled=await fetch(base+'/fitbit/heart-rate',{headers:{authorization:'Bearer '+token}});
  assert.equal(disabled.status,503);
  assert.deepEqual(await disabled.json(),{error:'Fitbit relay is disabled'});
  assert.equal((await fetch(base+'/decision',{method:'POST'})).status,401);
  const post=(path,body)=>fetch(base+path,{method:'POST',headers:{authorization:'Bearer '+token},body:JSON.stringify(body)});
  assert.equal((await (await post('/realtime/session',{context:'coaching'})).json()).token,'ephemeral-test-value');
  assert.equal((await (await post('/realtime/session',{context:'research',researchMode:true})).json()).token,'research-test-value');
  assert.equal((await (await post('/decision',{meters:550})).json()).cue,'Keep a steady rhythm.');
  for(const meters of [600,601,602,603]){
    const result=await post('/decision',{meters});
    assert.equal(result.status,200);
    assert.deepEqual(await result.json(),{cue:''});
  }
  const failed=await post('/decision',{meters:700});
  assert.equal(failed.status,502);
  assert.deepEqual(await failed.json(),{error:'upstream unavailable'});
  assert.equal((await post('/decision',null)).status,400);
  const invalid=()=>fetch(base+'/realtime/session',{method:'POST',headers:{authorization:'Bearer '+token},body:'invalid'});
  for(let i=0;i<3;i++)assert.equal((await invalid()).status,400);
  assert.equal((await invalid()).status,429);
 }finally{const exited=once(server,'exit');server.kill();await exited}
});
