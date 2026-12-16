// Hosted Windows tray benchmark only: a fixed, synthetic FLAC and loopback byte ranges.
const fs = require('node:fs')
const http = require('node:http')
const audio = fs.readFileSync(process.argv[2])
if (audio.length > 10_000_000 || audio.subarray(0,4).toString() !== 'fLaC') process.exit(2)
http.createServer((req,res) => {
  if(req.url === '/ready') return res.end('LX_SYNTHETIC_RANGE')
  if(req.url !== '/silent.flac' || req.method !== 'GET') {res.writeHead(404);return res.end()}
  const part = /^bytes=(\d+)-(\d+)$/.exec(req.headers.range ?? '')
  if(!part) {res.writeHead(400);return res.end()}
  const begin = Number(part[1]); const end = Math.min(Number(part[2]),audio.length-1)
  if(!Number.isSafeInteger(begin) || !Number.isSafeInteger(end) ||
      begin<0 || end<begin || end-begin+1>65536) {res.writeHead(416);return res.end()}
  res.writeHead(206, {
    'Content-Type':'audio/flac',
    'Content-Range':'bytes '+begin+'-'+end+'/'+audio.length,
    'Content-Length':end-begin+1,
    'ETag':'"synthetic-lx-flac-119"',
    'Connection':'close'
  })
  res.end(audio.subarray(begin,end+1))
}).listen(19529,'127.0.0.1')
