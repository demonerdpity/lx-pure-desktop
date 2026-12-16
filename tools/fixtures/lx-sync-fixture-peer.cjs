// Use only with the disposable upstream fixture on 127.0.0.1.
const { createRequire } = require('node:module');
const { join } = require('node:path');
const { createCipheriv, createHash, generateKeyPairSync, privateDecrypt, constants } = require('node:crypto');
const { gunzipSync, gzipSync } = require('node:zlib');
const use = createRequire(join(process.env.LX_FIXTURE_SERVER, 'package.json'));
const { createMsg2call } = use('message2call');
const { WebSocket } = use('ws');

const HELLO = 'Hello~::^-^::~v4~';
const endpoint = 'http://127.0.0.1:19527';
const empty = { defaultList: [], loveList: [], userList: [] };
const encrypt = (text, key) => {
  const c = createCipheriv('aes-128-ecb', key, '');
  return Buffer.concat([c.update(text), c.final()]).toString('base64');
};
const parse = (str) => JSON.parse(str.startsWith('cg_') ? gunzipSync(Buffer.from(str.slice(3), 'base64')).toString() : str);
const encode = (obj) => {
  const str = JSON.stringify(obj);
  return str.length > 1024 ? 'cg_' + gzipSync(str).toString('base64') : str;
};
const makeTrack = (id) => ({ id: 'wy_' + id, name: '测试 ' + id, singer: 'Fixture', source: 'wy', interval: null,
  meta: { songId: String(id), albumName: 'Fixture', qualitys: [], _qualitys: {}, testField: 'preserved' } });

async function main() {
  if (!process.env.LX_FIXTURE_SERVER || process.env.LX_FIXTURE_URL !== endpoint) throw Error('Not a fixture');
  if ((await (await fetch(endpoint + '/hello')).text()) !== HELLO) throw Error('Wrong fixture version');
  const codeKey = Buffer.from(createHash('md5').update('fixture-only-0195').digest('hex').slice(0, 16), 'ascii');
  const { publicKey, privateKey } = generateKeyPairSync('rsa', { modulusLength: 2048 });
  const pub = publicKey.export({ format: 'der', type: 'spki' }).toString('base64');
  const m = encrypt(['lx-music auth::', pub, 'Desktop Test Peer', 'lx_music_desktop'].join('\n'), codeKey);
  const reply = await fetch(endpoint + '/ah', { headers: { m } });
  if (!reply.ok) throw Error('Fixture pairing failed: ' + reply.status);
  const pair = JSON.parse(privateDecrypt({ key: privateKey, padding: constants.RSA_PKCS1_OAEP_PADDING },
      Buffer.from(await reply.text(), 'base64')).toString());
  const token = encrypt('lx-music connect', Buffer.from(pair.key, 'base64'));
  const ws = new WebSocket('ws://127.0.0.1:19527/socket?' + new URLSearchParams({ i: pair.clientId, t: token }));
  const id = process.argv[2];
  if (!/^lx_fixture_[0-9a-f]+$/.test(id)) throw Error('Invalid fixture list ID');

  let completed;
  const start = new Promise((resolve, reject) => {
    completed = resolve;
    ws.once('error', reject);
  });
  const rpc = createMsg2call({
    timeout: 5000,
    funcsObj: {
      getEnabledFeatures: () => ({ list: { skipSnapshot: true } }),
      list_sync_get_list_data: () => empty,
      list_sync_get_sync_mode: () => 'cancel',
      list_sync_set_list_data: () => {},
      list_sync_finished: () => {},
      onListSyncAction: () => {},
      // Let the library send the response before starting mutations.
      finished: () => { setTimeout(completed, 40); }
    },
    sendMessage: (value) => ws.send(encode(value))
  });
  ws.on('message', (data) => rpc.message(parse(data.toString())));
  const timer = setTimeout(() => { ws.terminate(); process.exitCode = 1; }, 10000);
  try {
    await start;
    const calls = rpc.createQueueRemote('list');
    const action = (a, data) => calls.onListSyncAction({ action: a, data });
    await action('list_create', {position: 0, listInfos: [{ id, name: '重命名前', locationUpdateTime: null }]});
    await action('list_music_add', { id, musicInfos: [makeTrack(101), makeTrack(102), makeTrack(103)], addMusicLocationType: 'bottom' });
    await action('list_music_update_position', { listId: id, position: 0, ids: ['wy_103'] });
    await action('list_update', [{ id, name: '桌面已重命名', locationUpdateTime: null }]);
    await action('list_music_remove', { listId: id, ids: ['wy_101'] });
  } finally {
    clearTimeout(timer);
    rpc.destroy();
    ws.close();
  }
}

main().catch(error => { console.error(error.message); process.exitCode = 1; });
