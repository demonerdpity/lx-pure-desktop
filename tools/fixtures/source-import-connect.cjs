// Local-only HTTP CONNECT relay for the disposable Windows runner. Tunnel TLS
// untouched to strictly two public hosts; never log the URL, request headers, or body.
const http = require('node:http')
const net = require('node:net')
const fs = require('node:fs')
const [portPath, logPath, denyPath] = process.argv.slice(2)
const permitted = new Set(['gh-proxy.org:443','raw.githubusercontent.com:443'])
const server = http.createServer((req, res) => { res.writeHead(405).end() })
server.on('connect', (req, downstream, head) => {
  if (!permitted.has(req.url)) { downstream.end('HTTP/1.1 400 Bad Request\r\n\r\n'); return }
  fs.appendFileSync(logPath, req.url + '\n')
  if (fs.existsSync(denyPath)) {
    downstream.end('HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\n\r\n')
    return
  }
  const host = req.url.split(':')[0]
  const upstream = net.connect({host, port: 443})
  upstream.once('connect', () => {
    downstream.write('HTTP/1.1 200 Connection Established\r\n\r\n')
    if (head.length) upstream.write(head)
    downstream.pipe(upstream).pipe(downstream)
  })
  upstream.on('error', () => downstream.destroy())
  downstream.on('error', () => upstream.destroy())
  downstream.on('close', () => upstream.destroy())
  upstream.on('close', () => downstream.destroy())
})
server.listen(0, '127.0.0.1', () => fs.writeFileSync(portPath, String(server.address().port)))
