const fs=require('node:fs')
const net=require('node:net')
const http=require('node:http')
const [portFile,stageFile,logFile,denyFile]=process.argv.slice(2)
const allowed='raw.githubusercontent.com:443'
const proxy=http.createServer((req,res)=>res.writeHead(405).end())
proxy.on('connect',(req,client,head)=>{
  if(req.url!==allowed){client.end('HTTP/1.1 400 Bad Request\r\n\r\n');return}
  const stage=fs.existsSync(stageFile)?fs.readFileSync(stageFile,'utf8').slice(0,240).trim():'unlabelled'
  fs.appendFileSync(logFile,JSON.stringify({stage,destination:allowed})+'\n')
  if(fs.existsSync(denyFile) && (stage.startsWith('TEST mobile source test') || stage==='TEST installed cover')){
    const status=fs.readFileSync(denyFile,'utf8').trim()==='407'?'407 Proxy Authentication Required':'403 Forbidden'
    client.end('HTTP/1.1 '+status+'\r\nContent-Length: 0\r\n\r\n')
    return
  }
  const remote=net.connect({host:'raw.githubusercontent.com',port:443})
  remote.once('connect',()=>{
    client.write('HTTP/1.1 200 Connection Established\r\n\r\n')
    if(head.length) remote.write(head)
    client.pipe(remote).pipe(client)
  })
  client.on('error',()=>remote.destroy());remote.on('error',()=>client.destroy())
  client.on('close',()=>remote.destroy());remote.on('close',()=>client.destroy())
})
proxy.listen(0,'127.0.0.1',()=>fs.writeFileSync(portFile,String(proxy.address().port)))
