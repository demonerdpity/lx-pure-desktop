// The official-server integration test uses a separate Node desktop-style WebSocket client.
// This fixture is intentionally restricted to synthetic loopback data.
const {createRequire}=require('node:module');
const {join}=require('node:path');
const {createCipheriv,createHash,generateKeyPairSync,privateDecrypt,constants}=require('node:crypto');
const {gunzipSync,gzipSync}=require('node:zlib');
const {createInterface}=require('node:readline');
const endpoint='http://127.0.0.1:19527';
if (!process.env.LX_FIXTURE_SERVER || process.env.LX_FIXTURE_URL!==endpoint) throw Error('Isolation required');
const use=createRequire(join(process.env.LX_FIXTURE_SERVER,'package.json'));
const {createMsg2call}=use('message2call');
const {WebSocket}=use('ws');
const encode=obj=>{const s=JSON.stringify(obj);return s.length>1024?'cg_'+gzipSync(s).toString('base64'):s;};
const decode=text=>JSON.parse(text.startsWith('cg_')?gunzipSync(Buffer.from(text.slice(3),'base64')):text);
const encrypt=(text,key)=>{const c=createCipheriv('aes-128-ecb',key,'');return Buffer.concat([c.update(text),c.final()]).toString('base64');};
const log=message=>process.stdout.write(JSON.stringify(message)+'\n');

async function main() {
  if ((await (await fetch(endpoint+'/hello')).text())!=='Hello~::^-^::~v4~') throw Error('Wrong fixture');
  const {publicKey,privateKey}=generateKeyPairSync('rsa',{modulusLength:2048});
  const codeKey=Buffer.from(createHash('md5').update('fixture-only-0195').digest('hex').slice(0,16),'ascii');
  const request=encrypt(['lx-music auth::',publicKey.export({format:'der',type:'spki'}).toString('base64'),
    'Independent Desktop Test','lx_music_desktop'].join('\n'),codeKey);
  const response=await fetch(endpoint+'/ah',{headers:{m:request}});
  if (!response.ok) throw Error('Fixture pair failed');
  const pair=JSON.parse(privateDecrypt({key:privateKey,padding:constants.RSA_PKCS1_OAEP_PADDING},
    Buffer.from(await response.text(),'base64')).toString());
  const query=new URLSearchParams({i:pair.clientId,t:encrypt('lx-music connect',Buffer.from(pair.key,'base64'))});
  const ws=new WebSocket('ws://127.0.0.1:19527/socket?'+query);
  const events=[];
  let initial;
  let ready;
  let errored;
  const started=new Promise((resolve,reject)=>{ready=resolve;errored=reject;});
  ws.once('error',errored);
  ws.once('close',()=>{errored(Error('Peer disconnected'));});
  const rpc=createMsg2call({timeout:5000,sendMessage:value=>ws.send(encode(value)),funcsObj:{
    getEnabledFeatures:()=>({list:{skipSnapshot:true}}),
    list_sync_get_list_data:()=>({defaultList:[],loveList:[],userList:[]}),
    list_sync_get_sync_mode:()=>'cancel',
    list_sync_set_list_data:data=>{initial=data;},
    list_sync_finished:()=>{},
    onListSyncAction:delta=>{events.push(delta);},
    finished:()=>{setTimeout(ready,40);},
  }});
  ws.on('message',data=>rpc.message(decode(data.toString())));
  const startup=setTimeout(()=>ws.terminate(),10000);
  await started;
  clearTimeout(startup);
  log({ready:true});
  const remote=rpc.createQueueRemote('list');
  try {
    for await(const line of createInterface({input:process.stdin})) {
      const cmd=JSON.parse(line);
      try {
        if(cmd.op==='send') {await remote.onListSyncAction(cmd.data);log({ok:true});}
        else if(cmd.op==='events') log({events:events.slice()});
        else if(cmd.op==='initial') log({initial});
        else if(cmd.op==='close') {log({ok:true});break;}
        else throw Error('Unknown fixture command');
      } catch(error) {log({error:error.message});}
    }
  } finally {
    rpc.destroy();
    ws.close();
  }
}
main().catch(error=>{log({error:error.message});process.exitCode=1;});
