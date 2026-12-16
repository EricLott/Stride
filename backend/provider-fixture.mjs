// Loaded only in the isolated test server subprocess.
const realFetch=globalThis.fetch;
globalThis.fetch=async(url,options)=>{
 if(!String(url).startsWith('https://api.openai.com/v1/'))return realFetch(url,options);
 const body=JSON.parse(options.body);
 if(url.endsWith('/client_secrets') && body.session?.tools?.[0]?.name==='set_preference'){
   const input=body.session.audio.input;
   if(input.turn_detection.create_response && !input.transcription)
     return Response.json({value:'ephemeral-test-value'});
   if(input.turn_detection.create_response===false && input.turn_detection.interrupt_response &&
       input.transcription?.model==='gpt-4o-mini-transcribe'){
     return Response.json({value:'research-test-value'});
   }
 }
 if(url.endsWith('/responses') && body.store===false && body.text?.format?.strict){
   const meters=JSON.parse(body.input).meters;
   if(meters===700)return Response.json({error:'capacity'},{status:503});
   const text=meters===601?'bad json':JSON.stringify({action:meters===602?'hold':'speak',cue:'Keep a steady rhythm.'});
   return Response.json({status:meters===600?'incomplete':'completed',
     output:[{type:'message',content:[meters===603?{type:'refusal',refusal:'Declined'}:{type:'output_text',text}]}],
     usage:{input_tokens:60,output_tokens:12}});
 }
 return Response.json({error:'Invalid request'},{status:400});
};
