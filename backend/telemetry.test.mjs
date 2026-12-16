import {test} from 'node:test';
import assert from 'node:assert/strict';
import {once} from 'node:events';
import {mkdtemp, readFile, rm} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {randomUUID} from 'node:crypto';

test('both paired servers validate and merge overlapping R&D batches', async t => {
  const root=await mkdtemp(join(tmpdir(),'stride-telemetry-'));
  t.after(()=>rm(root,{recursive:true,force:true}));
  const token='synthetic-device-token-for-integration-only';
  Object.assign(process.env,{PORT:'0',DEVICE_TOKEN:token,STRIDE_TRANSCRIPT_DIR:root,
    FITBIT_WRITE_TOKEN:'',OPENAI_API_KEY:'',GEMINI_API_KEY:''});
  const session=randomUUID();
  const item=(name,value,atMs=32)=>({name,value,session,id:randomUUID(),build:'0.20',atMs});
  const row=item('tap','touch_up');
  const transcript=item('user','Synthetic turn');
  const usage=item('usage',{prompt_audio:14,response_text:8,total:28},3600001);
  for (const module of ['./server.mjs','../windows-launcher/server.mjs']){
    const {server}=await import(module);
    if(!server.listening)await once(server,'listening');
    t.after(()=>new Promise(resolve=>server.close(resolve)));
    const url='http://127.0.0.1:'+server.address().port+'/rd/telemetry';
    const post=(rows,credential=token)=>fetch(url,{method:'POST',
      headers:{authorization:'Bearer '+credential},body:JSON.stringify(rows)});
    assert.equal((await fetch(url)).status,405);
    assert.equal((await post([row],'unauthorized')).status,401);
    for(const invalid of [[],[item('gps',55)],[item('tool','Meal note.')],[item('usage',{secret:1})],
      [item('tool_ms',-1)],[{...row,private:'notes'}],[item('user','a'.repeat(2049))]]){
      assert.equal((await post(invalid)).status,400);
    }
    assert.equal((await post([item('user','a'.repeat(270000))])).status,413);
    const rows=[row,transcript,usage];
    const reply=await post(rows);
    assert.equal(reply.headers.get('cache-control'),'no-store');
    assert.deepEqual(await reply.json(),{ok:true,ids:rows.map(r=>r.id)});
    assert.equal((await post([row,usage])).status,200);
    assert.equal((await post([{...row,value:'different'}])).status,409);
  }
  const read=async hour=>JSON.parse(await readFile(join(root,'telemetry','events-1970-01-01T'+hour+'Z.json'),'utf8'));
  assert.deepEqual(await read('00'),[row,transcript]);
  assert.deepEqual(await read('01'),[usage]);
});
