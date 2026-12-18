package com.lxpure.music.core.userapi

import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.QualityInfo
import com.lxpure.music.domain.model.Track
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import kotlin.test.*

class DesktopScriptHttpsCallbackTest {
    @Test fun jsonObjectAndTextRetainDifferentRepresentationsLikeAndroid() {
        val json=desktopSourceResponseBody("\uFEFF  {\"ok\":true}".toByteArray(),"application/json".toMediaType(),false)
        assertEquals("{\"ok\":true}",json.toString())
        assertEquals(JsonPrimitive("not-json"),desktopSourceResponseBody("not-json".toByteArray(),"application/json".toMediaType(),false))
        assertEquals(JsonPrimitive("good"),desktopSourceResponseBody("good".toByteArray(),"text/plain".toMediaType(),false))
        val latin="ä".toByteArray(Charsets.ISO_8859_1)
        assertEquals(JsonPrimitive("ä"),desktopSourceResponseBody(latin,"text/plain; charset=iso-8859-1".toMediaType(),false))
        assertEquals(JsonPrimitive("YWJj"),desktopSourceResponseBody("abc".toByteArray(),null,true))
    }

    @Test fun realLocalTlsChainSupportsComputedDomainsPassThroughHeadersAndFollowMax()=runBlocking {
        val room=Files.createTempDirectory("lx-callback-local-tls")
        val first="yy.kxwa.top" // TLS sockets are pinned to the loopback fixture below, never the real origin.
        val other="sibling.synthetic.example"
        val token="synthetic-issuer-only-01460"
        val records=CopyOnWriteArrayList<Pair<String,String?>>()
        val observedAgents=CopyOnWriteArrayList<String>()
        val observedIdentity=CopyOnWriteArrayList<String>()
        val observedLicenses=CopyOnWriteArrayList<String>()
        val observedCustom=CopyOnWriteArrayList<String>()
        val observedReferer=CopyOnWriteArrayList<String>()
        val observedOrigin=CopyOnWriteArrayList<String>()
        var server:HttpsServer?=null
        try {
            val keys=makeTestKeys(room,first,other)
            val password="fixture-only-passphrase".toCharArray()
            val keyManagers=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply{init(keys,password)}
            val trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply{init(keys)}
            val managers=trust.trustManagers
            val trustManager=managers.filterIsInstance<X509TrustManager>().single()
            val tls=SSLContext.getInstance("TLS").apply{init(keyManagers.keyManagers,managers,SecureRandom())}
            val endpoint=HttpsServer.create(InetSocketAddress("127.0.0.1",0),0).apply{
                httpsConfigurator=HttpsConfigurator(tls)
                createContext("/") { req->
                    try {
                        val path=req.requestURI.path
                        val header=req.requestHeaders.getFirst("X-Token")
                        records.add(path to header)
                        req.requestHeaders.getFirst("User-Agent")?.let(observedAgents::add)
                        req.requestHeaders.getFirst("X-Client")?.let(observedIdentity::add)
                        req.requestHeaders.getFirst("X-License")?.let(observedLicenses::add)
                        req.requestHeaders.getFirst("X-Custom")?.let(observedCustom::add)
                        req.requestHeaders.getFirst("Referer")?.let(observedReferer::add)
                        req.requestHeaders.getFirst("Origin")?.let(observedOrigin::add)
                        val reply=when(path) {
                            "/lx/api/token.php" -> {
                                req.responseHeaders.set("Location","https://$other/redirected")
                                302 to """{"notFollowed":true}"""
                            }
                            "/redirected" -> 200 to """{"redirected":true}"""
                            "/issue" -> 200 to """{"data":{"token":"$token"}}"""
                            "/foreign" -> if(header==token) 200 to """{"ok":true}""" else 403 to """{"ok":false}"""
                            "/metadata" -> if(header==token) 200 to """{"ok":true,"stream":"https://$first/play.flac"}"""
                                else 403 to """{"ok":false}"""
                            "/headers" -> {
                                req.responseHeaders.add("Set-Cookie","fixture=1")
                                req.responseHeaders.add("X-Custom-Reply","custom")
                                200 to """{"ok":true}"""
                            }
                            else ->404 to """{"ok":false}"""
                        }
                        val data=reply.second.toByteArray()
                        req.responseHeaders.set("Content-Type","application/json; charset=utf-8")
                        req.sendResponseHeaders(reply.first,data.size.toLong())
                        req.responseBody.use{it.write(data)}
                    } finally {req.close()}
                }
                start()
            }
            server=endpoint
            val client=OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
                .dns(object:Dns {override fun lookup(hostname:String):List<InetAddress>{
                    require(hostname in setOf(first,other))
                    return listOf(InetAddress.getByName("127.0.0.1"))
                }})
                .socketFactory(LoopbackTlsSocketFactory(endpoint.address.port))
                .sslSocketFactory(tls.socketFactory,trustManager)
                .connectTimeout(2,TimeUnit.SECONDS).readTimeout(3,TimeUnit.SECONDS).callTimeout(4,TimeUnit.SECONDS)
                .build()
            val script=DesktopScript("authorized callback fixture","""
                /** @name authorized callback fixture */
                lx.on(lx.EVENT_NAMES.request,function(req){
                  if(req.source!=="tx" || req.action!=="musicUrl" || req.info.type!=="flac" ||
                     req.info.musicInfo.songmid!=="tx-fixture" || req.info.musicInfo.meta.songId!=="tx-fixture" ||
                     req.info.musicInfo.meta._qualitys.flac.hash!=="synthetic-quality-hash") throw Error("catalog fields");
                  const first=['yy','kxwa','top'].join('.');
                  const other=['sibling','synthetic','example'].join('.');
                  function get(host,path,token) {
                    return new Promise(function(ok,bad){
                      lx.request('https://'+host+path,{headers:{'X-Token':token,'X-Client':'Pretend private mobile client',
                        'X-License':'fixture-license','User-Agent':'Pretend private mobile client'}},
                       function(err,reply,body){
                         if(err || reply.statusCode!==200 || typeof body!=='object' || body!==reply.body) bad(Error('callback shape'));
                         else ok(body);
                       });
                    });
                  }
                  return get(first,'/issue','unissued-test-token').then(function(body) {
                    const token=body.data.token;
                    return get(other,'/foreign',token).then(function(foreign) {
                      if(!foreign.ok) throw Error('unexpected cross-origin token');
                      return get(first,'/metadata',token);
                    });
                  }).then(function(body){ return body.stream; });
                });
                lx.send(lx.EVENT_NAMES.inited,{sources:{tx:{type:'music',actions:['musicUrl'],qualitys:['flac']}}});
            """.trimIndent(),setOf(first,other))
            val track=Track("tx_fixture","Synthetic title","Synthetic artist",source=MusicSource.TX,
                songmid="tx-fixture",qualities=listOf(QualityInfo("flac",hash="synthetic-quality-hash")))
            val bridgeErrors=mutableListOf<String>()
            val diagnoses=linkedSetOf<DesktopSourceFailure>()
            val bridge=ScriptRequest { source,url,options ->
                try { DesktopSourceHttp.requestWithTransport(source,url,options,client) }
                catch(error:Exception) {
                    bridgeErrors.add("${error::class.simpleName}: ${error.message}; cause=${error.cause?.message}")
                    throw error
                }
            }
            try {
                val played=DesktopSourceFallback(DesktopScriptRuntime(bridge)).firstPlayable(track,AudioQuality.FLAC,listOf(script),
                    onFailure={diagnoses.add(it)}){it}
                assertNotNull(played,"HTTPS steps=${records.map{it.first}}; error=$bridgeErrors; diagnosis=$diagnoses")
                assertEquals("https://$first/play.flac",played.uri.toString())
                assertEquals(listOf("/issue" to "unissued-test-token","/foreign" to token,"/metadata" to token),records.toList())
                assertEquals(3,observedAgents.size)
                assertTrue(observedAgents.all{it=="Pretend private mobile client"})
                assertEquals(3,observedIdentity.size)
                assertTrue(observedIdentity.all{it=="Pretend private mobile client"})
                assertEquals(3,observedLicenses.size)
                assertTrue(observedLicenses.all{it=="fixture-license"})
                val anonymous="XingHaiMusicSource/v3.2.23 (unknown)"
                fun options(headers:JsonObject?,followMax:Int?=null)=buildJsonObject {
                    if(headers!=null)put("headers",headers)
                    if(followMax!=null)put("follow_max",JsonPrimitive(followMax))
                }
                val anonymousHeaders=buildJsonObject {
                    put("X-Client",JsonPrimitive(anonymous))
                }
                val stop=DesktopSourceHttp.requestWithTransport(script,"https://$first/lx/api/token.php",
                    options(anonymousHeaders,0),client)
                assertEquals("302",(stop["statusCode"] as? JsonPrimitive)?.content)
                assertEquals("/lx/api/token.php",records.last().first)
                assertEquals(anonymous,observedIdentity.last())
                assertTrue(observedAgents.last().startsWith("LX-Pure-Desktop/"))
                val beforeFollow=records.size
                val follow=DesktopSourceHttp.requestWithTransport(script,"https://$first/lx/api/token.php",
                    options(anonymousHeaders),client)
                assertEquals("200",(follow["statusCode"] as? JsonPrimitive)?.content)
                assertEquals("https://$other/redirected",(follow["finalUrl"] as? JsonPrimitive)?.content)
                assertEquals(listOf("/lx/api/token.php","/redirected"),records.drop(beforeFollow).map{it.first})
                val custom=buildJsonObject {
                    put("X-Token",JsonPrimitive(token))
                    put("X-Client",JsonPrimitive(anonymous))
                    put("X-License",JsonPrimitive("any-license"))
                    put("X-Custom",JsonPrimitive("value-123"))
                    put("Referer",JsonPrimitive("https://$first/page"))
                    put("Origin",JsonPrimitive("https://$first"))
                }
                val foreign=DesktopSourceHttp.requestWithTransport(script,"https://$other/foreign",options(custom),client)
                assertEquals("200",(foreign["statusCode"] as? JsonPrimitive)?.content)
                assertEquals(anonymous,observedIdentity.last())
                assertEquals("any-license",observedLicenses.last())
                assertEquals("value-123",observedCustom.last())
                assertEquals("https://$first/page",observedReferer.last())
                assertEquals("https://$first",observedOrigin.last())
                val headersReply=DesktopSourceHttp.requestWithTransport(script,"https://$first/headers",options(null),client)
                val replyHeaders=headersReply["headers"] as? JsonObject
                fun JsonObject?.header(name:String)=this?.entries
                    ?.firstOrNull{it.key.equals(name,true)}?.value?.let{(it as? JsonPrimitive)?.content}
                assertEquals("fixture=1",replyHeaders.header("Set-Cookie"))
                assertEquals("custom",replyHeaders.header("X-Custom-Reply"))
            } finally {client.connectionPool.evictAll();client.dispatcher.executorService.shutdownNow()}
        } finally {server?.stop(0);room.toFile().deleteRecursively()}
    }

    private fun makeTestKeys(folder:Path,first:String,other:String):KeyStore {
        val file=folder.resolve("disposable.p12")
        val name=if(com.sun.jna.Platform.isWindows())"keytool.exe" else "keytool"
        val executable=Path.of(System.getProperty("java.home"),"bin",name)
        val log=folder.resolve("keytool.txt")
        val proc=ProcessBuilder(executable.toString(),"-genkeypair","-alias","fixture","-keyalg","RSA","-keysize","2048",
            "-validity","1","-storetype","PKCS12","-keystore",file.toString(),"-storepass","fixture-only-passphrase",
            "-keypass","fixture-only-passphrase","-dname","CN=$first","-ext","SAN=dns:$first,dns:$other","-noprompt")
            .redirectErrorStream(true).redirectOutput(log.toFile()).start()
        if(!proc.waitFor(30,TimeUnit.SECONDS)) {proc.destroyForcibly();fail("Key generation timed out")}
        assertEquals(0,proc.exitValue(),"Failed to configure disposable TLS fixture")
        return KeyStore.getInstance("PKCS12").apply{
            Files.newInputStream(file).use{load(it,"fixture-only-passphrase".toCharArray())}
        }
    }

    /** This adapter never exists in production. Actual TLS, parser and hostname
     * validation are used with a synthetic CA and two private in-process fixtures. */
    private class LoopbackTlsSocketFactory(private val listenerPort:Int):SocketFactory(){
        override fun createSocket():Socket=object:Socket(){
            override fun connect(endpoint:SocketAddress?,timeout:Int){
                val expected=endpoint as InetSocketAddress
                require(expected.address.isLoopbackAddress && expected.port==443)
                super.connect(InetSocketAddress(expected.address,listenerPort),timeout)
            }
        }
        override fun createSocket(host:String?,port:Int):Socket=error("unexpected socket")
        override fun createSocket(host:String?,port:Int,local:InetAddress?,localPort:Int):Socket=error("unexpected socket")
        override fun createSocket(host:InetAddress?,port:Int):Socket=error("unexpected socket")
        override fun createSocket(host:InetAddress?,port:Int,local:InetAddress?,localPort:Int):Socket=error("unexpected socket")
    }
}
