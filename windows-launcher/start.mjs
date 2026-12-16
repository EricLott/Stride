import {spawnSync,spawn} from 'node:child_process';
import {existsSync} from 'node:fs';
import {join} from 'node:path';
import {randomBytes} from 'node:crypto';
import {once} from 'node:events';
const cli=join(process.env.ProgramFiles || 'C:\\Program Files','Tailscale','tailscale.exe');
const exe=existsSync(cli)?cli:'tailscale.exe';
function tailscale(args){
  const result=spawnSync(exe,args,{encoding:'utf8',timeout:90000,env:cliEnv});
  if(result.error?.code==='ENOENT')throw Error('Install Tailscale on this PC from tailscale.com/download/windows, sign in, then reopen Start-Stride.');
  if(result.status!==0)throw Error(result.stderr || result.error?.message || 'Open Tailscale, sign in, then reopen Start-Stride.');
  return result.stdout;
}
const cliEnv={...process.env};
delete cliEnv.OPENAI_API_KEY;
delete cliEnv.GEMINI_API_KEY;
delete cliEnv.FITBIT_WRITE_TOKEN;
delete cliEnv.DEVICE_TOKEN;
let server;
try{
  const state=JSON.parse(tailscale(['status','--json']));
  if(state.BackendState!=='Running')throw Error('Open Tailscale and sign in on this PC, then reopen Start-Stride.');
  const dns=state.Self.DNSName.replace(/\.$/,'');
  const target='http://127.0.0.1:18187';
  const config=JSON.parse(tailscale(['serve','status','--json']) || '{}') || {};
  const existing=config.Web?.[dns+':8443']?.Handlers?.['/']?.Proxy;
  if(config.AllowFunnel?.[dns+':8443'])throw Error('Port 8443 has public Funnel enabled. Use a private Tailscale Serve port for Stride.');
  if(config.TCP?.['8443'] && existing!==target)throw Error('Another Tailscale service uses port 8443. Its settings have been preserved.');
  if(existing!==target){
    console.log('Enabling private HTTPS. Follow any Tailscale approval link shown.');
    const result=spawnSync(exe,['serve','--bg','--https=8443',target],{stdio:'inherit',env:cliEnv});
    if(result.status!==0)throw Error('Tailscale Serve setup did not complete.');
  }
  const token=randomBytes(24).toString('base64url');
  server=spawn(process.execPath,['server.mjs'],{stdio:'inherit',env:{...process.env,PORT:'18187',DEVICE_TOKEN:token}});
  let healthy=false;
  for(let i=0;i<30;i++){
    await new Promise(r=>setTimeout(r,200));
    if(server.exitCode!==null)throw Error('The backend could not start. Close any earlier launcher and retry.');
    try{healthy=(await (await fetch(target+'/health')).json()).ok===true;}catch{}
    if(healthy)break;
  }
  if(!healthy)throw Error('The local backend did not pass its health check.');
  console.log('On Android, connect Tailscale with the same account. In Stride > Settings > Audio, enable Use voice coach and save:');
  console.log('Backend HTTPS URL: https://'+dns+':8443');
  console.log('Device token: '+token);
  console.log('Leave this window open and the PC awake. Each restart generates a fresh device token.');
  const [code]=await once(server,'exit');
  process.exitCode=code??1;
}catch(e){server?.kill();console.error(e.message);process.exitCode=1;}
