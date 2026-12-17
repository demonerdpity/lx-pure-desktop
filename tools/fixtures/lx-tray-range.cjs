// Hosted Windows tray benchmark only: fixed synthetic audio and loopback byte ranges.
const fs = require('node:fs')
const http = require('node:http')
const name = process.argv[2]
const audio = fs.readFileSync(name)
const flac = audio.subarray(0,4).toString() === 'fLaC'
const testWave = process.env.LX_TRAY_GAPLESS_FIXTURE === '1' &&
  require('node:path').basename(name) === 'gapless-bench-48k.wav' &&
  audio.length === 44 + 35 * 48000 * 4 &&
  audio.subarray(0,4).toString() === 'RIFF' && audio.subarray(8,16).toString() === 'WAVEfmt ' &&
  audio.readUInt16LE(20) === 1 && audio.readUInt16LE(22) === 2 &&
  audio.readUInt32LE(24) === 48000 && audio.readUInt16LE(34) === 16
if (audio.length > 10_000_000 || (!flac && !testWave)) {
  console.error('The fixed synthetic test fixture format is invalid.')
  process.exit(2)
}
http.createServer((req,res) => {
  if(req.url === '/ready') return res.end('LX_SYNTHETIC_RANGE')
  if(req.url !== '/silent.flac' || req.method !== 'GET') {res.writeHead(404);return res.end()}
  const part = /^bytes=(\d+)-(\d+)$/.exec(req.headers.range ?? '')
  if(!part) {res.writeHead(400);return res.end()}
  const begin = Number(part[1]); const end = Math.min(Number(part[2]),audio.length-1)
  if(!Number.isSafeInteger(begin) || !Number.isSafeInteger(end) ||
      begin<0 || end<begin || end-begin+1>65536) {res.writeHead(416);return res.end()}
  res.writeHead(206, {
    'Content-Type':testWave?'audio/wav':'audio/flac',
    'Content-Range':'bytes '+begin+'-'+end+'/'+audio.length,
    'Content-Length':end-begin+1,
    'ETag':testWave?'"synthetic-lx-wave-gapless"':'"synthetic-lx-flac-119"',
    'Connection':'close'
  })
  res.end(audio.subarray(begin,end+1))
}).listen(19529,'127.0.0.1')
