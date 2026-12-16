package com.lxpure.music.core.userapi

import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.*
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request

class DesktopTransferCancellationTest {
    @Test fun cancellationClosesSocketAndDeletesThePartialFile() = runBlocking {
        val start=CompletableDeferred<Unit>()
        val closed=CompletableDeferred<Boolean>()
        val root=Files.createTempDirectory("lx-cancelled-transfer")
        ServerSocket(0,1,InetAddress.getByName("127.0.0.1")).use { server->
            val worker=thread(isDaemon=true,name="lxp-loopback-transfer") {
                runCatching {
                    server.accept().use { socket->
                        socket.soTimeout=4_000
                        val incoming=socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                        while(incoming.readLine()?.isNotEmpty()==true) { }
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Length: 400000\r\nContent-Type: audio/flac\r\n\r\n".toByteArray())
                            write(ByteArray(32_768))
                            flush()
                        }
                        start.complete(Unit)
                        closed.complete(incoming.read()==-1)
                    }
                }.onFailure {closed.complete(false)}
            }
            try {
                val http=OkHttpClient.Builder().callTimeout(6,TimeUnit.SECONDS).build()
                val req=Request.Builder().url("http://127.0.0.1:${server.localPort}/synthetic").build()
                val request=async {DesktopSourceHttp.receiveAuthorizedAudio(http.newCall(req),root)}
                withTimeout(4500) {
                    start.await()
                    while(Files.list(root).use { items->items.noneMatch {Files.size(it)>0L} })delay(15)
                }
                request.cancelAndJoin()
                assertTrue(withTimeout(4_500){closed.await()})
                withTimeout(4500) {
                    while(Files.list(root).use{it.findAny().isPresent})delay(15)
                }
                worker.join(250)
            } finally {root.toFile().deleteRecursively()}
        }
        Unit
    }
}
