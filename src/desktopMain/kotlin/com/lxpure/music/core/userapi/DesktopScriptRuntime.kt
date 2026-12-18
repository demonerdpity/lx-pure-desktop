package com.lxpure.music.core.userapi

import com.lxpure.music.domain.model.AudioQuality
import com.lxpure.music.domain.model.Track
import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import java.net.URI
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URLDecoder
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.io.path.absolutePathString

internal fun interface ScriptUtility : Callback {
    fun invoke(kind: Int, input: Pointer, output: Pointer, capacity: Int): Int
}

internal interface NativeScriptApi : Library {
    fun lxq_open(preload: String, metadata: String, script: String, key: String, callback: ScriptUtility): Pointer?
    fun lxq_call(runtime: Pointer, action: String, json: String): Int
    fun lxq_pump(runtime: Pointer): Int
    fun lxq_event_action(runtime: Pointer): Pointer?
    fun lxq_event_data(runtime: Pointer): Pointer?
    fun lxq_pop(runtime: Pointer)
    fun lxq_close(runtime: Pointer)
}

/** Only hosts individually approved at import time; permission is per script, never global. */
internal data class DesktopScript(
    val name: String, val code: String, val hosts: Set<String>, private val storedId:String?=null
) {
    val contentId = java.security.MessageDigest.getInstance("SHA-256").digest(code.toByteArray())
        .joinToString("") { "%02x".format(it) }
    val id=storedId?:contentId
}
internal fun interface ScriptRequest { fun request(source: DesktopScript, url: String, options: JsonObject): JsonObject }

internal enum class DesktopSourceFailure(val hint:String) {
    AUTHORIZATION("取流阶段：音源 API 的 HTTPS 域名未授权。请核对该音源的脚本联网权限。"),
    MEDIA_PERMISSION("音频阶段：新域名未获得本次播放授权。"),
    MEDIA_UNSAFE("音频阶段：返回地址不符合公网 HTTPS 要求，或当前代理无法确认新域名的公网连接。"),
    TIMEOUT("取流阶段：音源请求超时，未能确认这首歌是否可用。"),
    NETWORK("取流阶段：音源网络请求失败，未能确认这首歌是否可用。"),
    SERVICE_DENIED("取流阶段：音源服务拒绝了请求，未能确认这首歌是否可用。"),
    SCRIPT("脚本阶段：音源脚本返回错误，未能确认这首歌是否可用。"),
    MEDIA("音频阶段：音源已经返回地址，但音频没有成功读取或解码。"),
    UNSUPPORTED("匹配阶段：已启用的音源没有为这首歌的平台和音质提供可用地址。")
}

internal fun boundedDesktopScriptTimeout(options:JsonObject):Long =
    (options["timeout"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.coerceIn(1_000L,10_000L) ?: 6_500L

private fun JsonElement?.obj() = this as? JsonObject
private fun JsonElement?.atom() = (this as? JsonPrimitive)?.contentOrNull
private fun JsonElement?.items() = (this as? JsonArray).orEmpty()
internal fun permittedSourceUri(raw: String, hosts: Set<String>): URI? {
    val parsed = runCatching { URI(raw) }.getOrNull() ?: return null
    val host = parsed.host?.lowercase(Locale.ROOT) ?: return null
    if (raw.length > 2048 || !parsed.scheme.equals("https", true) || parsed.rawUserInfo != null ||
        parsed.rawFragment != null || parsed.port !in listOf(-1,443) || host !in hosts ||
        !host.contains('.') || host.endsWith('.') || host.all { it.isDigit() || it == '.' } ||
        !host.matches(Regex("[a-z0-9.-]+"))) return null
    return parsed
}

internal class DesktopScriptRuntime(
    private val bridge: ScriptRequest? = null, private val reuseReady:Boolean=false
) {
    private data class Held(val source:DesktopScript,val pointer:Pointer,val session:SourceSession,val epoch:Long)
    // QuickJS has a thread-local stack bound. All reused native calls, including
    // cleanup, execute on the one owner thread. Only one source is kept alive.
    private val owner = lazy { java.util.concurrent.ScheduledThreadPoolExecutor(1) { task ->
        Thread(task,"lx-source-owner").apply { isDaemon=true }
    }.apply { removeOnCancelPolicy=true; executeExistingDelayedTasksAfterShutdownPolicy=false } }
    private val epoch=java.util.concurrent.atomic.AtomicLong()
    private val ended=java.util.concurrent.atomic.AtomicBoolean()
    private var held:Held?=null
    private var expiry:java.util.concurrent.ScheduledFuture<*>?=null

    private fun dropHeld() {
        expiry?.cancel(false)
        expiry=null
        val old=held
        held=null
        old?.let {api.lxq_close(it.pointer)}
    }

    fun invalidateReady() {
        val next=epoch.incrementAndGet()
        if(owner.isInitialized()) runCatching { owner.value.execute {
            if((held?.epoch?:Long.MAX_VALUE)<next)dropHeld()
        } }
    }

    fun closeReady() {
        if(!ended.compareAndSet(false,true))return
        epoch.incrementAndGet()
        if(owner.isInitialized()) {
            owner.value.execute(::dropHeld)
            owner.value.shutdown()
        }
    }

    private val api: NativeScriptApi by lazy {
        val library = System.mapLibraryName("lxsandbox")
        val packaged = System.getProperty("compose.application.resources.dir")?.let { Path.of(it).resolve(library) }
        val local = Path.of("build", "native", library)
        val file = listOfNotNull(packaged, local).firstOrNull(Files::isRegularFile)
            ?: error("找不到本机脚本组件")
        Native.load(file.absolutePathString(), NativeScriptApi::class.java,
            mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"))
    }
    private val preload by lazy {
        requireNotNull(javaClass.getResourceAsStream("/lx/user-api-preload.js")).bufferedReader().use { it.readText() }
    }
    private val utility = ScriptUtility { kind, input, output, capacity ->
        runCatching {
            val args = Json.parseToJsonElement(input.getString(0, "UTF-8")).jsonArray
            fun arg(i: Int) = args.getOrNull(i).atom().orEmpty()
            val value = when (kind) {
                0 -> LxCrypto.str2b64(arg(0))
                1 -> LxCrypto.b64ToJsonByteArray(arg(0))
                2 -> LxCrypto.md5Hex(runCatching { URLDecoder.decode(arg(0), Charsets.UTF_8) }.getOrDefault(arg(0)))
                3 -> LxCrypto.aesEncryptBase64(arg(0), arg(1), arg(2), arg(3))
                4 -> LxCrypto.rsaEncryptBase64(arg(0), arg(1), arg(2))
                5 -> LxCrypto.zlibInflateBase64(arg(0))
                6 -> LxCrypto.zlibDeflateBase64(arg(0))
                7 -> Base64.getEncoder().encodeToString(arg(0).toByteArray(Charsets.ISO_8859_1))
                8 -> String(LxCrypto.decodeBase64Flexible(arg(0)) ?: byteArrayOf(), Charsets.ISO_8859_1)
                else -> error("不支持脚本功能")
            }.toByteArray(Charsets.UTF_8)
            require(value.size < capacity)
            output.write(0, value, 0, value.size)
            value.size
        }.getOrDefault(-1)
    }

    private data class RuntimeEvent(val action: String, val body: JsonElement)
    private fun open(source:DesktopScript):Pointer {
        val code = LxScriptParser.normalizeScript(source.code)
        require('\u0000' !in code && code.toByteArray().size <= LxScriptParser.MAX_SINGLE_SCRIPT_BYTES)
        val tags = LxScriptParser.parse(code, source.name)
        val metadata = JsonArray(listOf(tags.id, tags.name, tags.description, tags.version, tags.author, tags.homepage)
            .map { JsonPrimitive(it.take(900)) })
        val key = UUID.randomUUID().toString().replace("-", "")
        return api.lxq_open(preload, metadata.toString(), code, key, utility)
            ?: error("音源脚本未能初始化")
    }

    internal fun <T> use(source:DesktopScript, diagnose:(DesktopSourceFailure)->Unit={},
        action:SourceSession.()->T):T {
        if(!reuseReady) {
            val pointer=open(source)
            return try { SourceSession(pointer,source,diagnose).action() } finally { api.lxq_close(pointer) }
        }
        val requestedEpoch=epoch.get()
        check(!ended.get())
        val exact=source.copy(hosts=source.hosts.toSet())
        val pending=owner.value.submit<T> {
            check(!ended.get() && epoch.get()==requestedEpoch)
            expiry?.cancel(false)
            expiry=null
            val existing=held
            val active=if(existing!=null && existing.source==exact && existing.epoch==requestedEpoch) {
                existing.also { it.session.beginReuse(diagnose) }
            } else {
                dropHeld()
                val pointer=open(exact)
                Held(exact,pointer,SourceSession(pointer,exact,diagnose){
                    !ended.get() && epoch.get()==requestedEpoch
                },requestedEpoch).also {held=it}
            }
            try {
                val result=active.session.action()
                check(!ended.get() && epoch.get()==requestedEpoch)
                if(!active.session.canRetain)dropHeld()
                else expiry=owner.value.schedule({dropHeld()},90,java.util.concurrent.TimeUnit.SECONDS)
                result
            } catch(error:Throwable) {
                dropHeld()
                throw error
            }
        }
        return try {pending.get()} catch(error:java.util.concurrent.ExecutionException) {
            throw(error.cause?:error)
        } catch(error:InterruptedException) {
            pending.cancel(false)
            invalidateReady()
            Thread.currentThread().interrupt()
            throw CancellationException("音源已取消",error)
        }
    }

    private enum class ScriptPhase { Startup, OptionalAfterInit, Song }

    // A runtime is opened, used, and closed on one IO worker. No calls are made concurrently.
    internal inner class SourceSession(private val pointer: Pointer, private val source: DesktopScript,
        private var diagnose:(DesktopSourceFailure)->Unit,private val authorized:()->Boolean={true}) {
        private var healthy=true
        val canRetain:Boolean get()=healthy && capabilities?.isNotEmpty()==true
        fun beginReuse(next:(DesktopSourceFailure)->Unit) {
            diagnose=next
            // No pending timers or post-response/update events may become the next song's HTTP.
            timers.clear()
            waitFor("desktop-request-drained",System.nanoTime()+100_000_000L,phase=ScriptPhase.OptionalAfterInit)
            timers.clear()
            httpRemaining=3
        }
        private val timers = mutableMapOf<Long, Long>()
        private var httpRemaining = 3
        private var startupHttpRemaining = 2
        private var capabilities:Map<String,List<String>>?=null
        private val issuedTokens=DesktopScriptOriginTokens()
        private fun call(action: String, value: JsonElement) {
            check(api.lxq_call(pointer, action, value.toString()) == 0) { "脚本执行失败或超时" }
        }
        private fun waitFor(action:String,deadline:Long,key:String?=null,phase:ScriptPhase=ScriptPhase.Song):JsonObject? {
            var events = 0
            while (System.nanoTime() < deadline && events < 128) {
                if(!authorized())throw CancellationException("音源配置已更改")
                if (api.lxq_pump(pointer) < 0) return null
                while (events < 128) {
                    val name = api.lxq_event_action(pointer)?.getString(0, "UTF-8") ?: break
                    val data = api.lxq_event_data(pointer)?.getString(0, "UTF-8")
                    api.lxq_pop(pointer)
                    events++
                    val event = RuntimeEvent(name, runCatching { Json.parseToJsonElement(data.orEmpty()) }.getOrNull() ?: continue)
                    if (event.action == action) {
                        event.body.obj()?.let { if (key == null || it["requestKey"].atom() == key) return it }
                    }
                    when (event.action) {
                        "timer_add" -> {
                            val args = event.body.items()
                            val id = args.getOrNull(0).atom()?.toLongOrNull()
                            val milliseconds = args.getOrNull(1).atom()?.toLongOrNull()
                            if (id != null && milliseconds != null && timers.size < 12)
                                timers[id] = System.nanoTime() + milliseconds.coerceIn(0, 2000) * 1_000_000L
                        }
                        "timer_clear" -> event.body.items().firstOrNull().atom()?.toLongOrNull()?.let(timers::remove)
                        "request" -> {
                            if(!authorized())throw CancellationException("音源配置已更改")
                            val body = event.body.obj() ?: continue
                            val requestKey = body["requestKey"].atom()?.takeIf { it.length <= 128 } ?: continue
                            val url = body["url"].atom().orEmpty()
                            val options = body["options"].obj() ?: JsonObject(emptyMap())
                            val timeLeft=(deadline-System.nanoTime())/1_000_000L
                            val target=permittedSourceUri(url,source.hosts)
                            val failure=when {
                                phase==ScriptPhase.OptionalAfterInit -> DesktopSourceFailure.SCRIPT
                                target==null -> DesktopSourceFailure.AUTHORIZATION
                                timeLeft<250 -> DesktopSourceFailure.TIMEOUT
                                bridge==null -> DesktopSourceFailure.SCRIPT
                                phase==ScriptPhase.Startup && startupHttpRemaining--<=0 -> DesktopSourceFailure.SCRIPT
                                phase==ScriptPhase.Song && httpRemaining--<=0 -> DesktopSourceFailure.SCRIPT
                                else -> null
                            }
                            var requestError=failure
                            val reply=if(failure!=null) null else try {
                                val origin=requireNotNull(target)
                                val bounded=JsonObject(options+("timeout" to JsonPrimitive(minOf(boundedDesktopScriptTimeout(options),timeLeft))))
                                bridge?.request(source,url,issuedTokens.authorize(origin,bounded)).also { response->
                                    if(response?.get("statusCode").atom()?.toIntOrNull() in setOf(401,403,407,429))
                                        diagnose(DesktopSourceFailure.SERVICE_DENIED)
                                    if(response!=null)issuedTokens.observe(origin,response)
                                }
                            } catch(cancel:CancellationException) {throw cancel}
                            catch(_:InterruptedIOException) {requestError=DesktopSourceFailure.TIMEOUT;null}
                            catch(error:IOException) {
                                requestError=if(desktopProxyConnectDenial(error)!=null)DesktopSourceFailure.SERVICE_DENIED
                                    else DesktopSourceFailure.NETWORK
                                null
                            }
                            catch(_:Exception) {requestError=DesktopSourceFailure.SCRIPT;null}
                            if(phase!=ScriptPhase.OptionalAfterInit) requestError?.let(diagnose)
                            call("response", buildJsonObject {
                                put("requestKey", requestKey)
                                put("error", if (reply == null) JsonPrimitive(requestError?.hint ?: "音源请求失败") else JsonNull)
                                put("response", reply ?: JsonNull)
                            })
                        }
                    }
                }
                val timer = timers.minByOrNull { it.value }
                if (timer == null) {
                    // Non-network requests and their Promise chains are processed by the next quick pump.
                    if (events == 0) return null
                    if (api.lxq_event_action(pointer) == null) {
                        if (api.lxq_pump(pointer) < 0 || api.lxq_event_action(pointer) == null) return null
                    }
                } else if (timer.value <= System.nanoTime()) {
                    timers.remove(timer.key)
                    call("__set_timeout__", JsonPrimitive(timer.key))
                } else {
                    Thread.sleep(10)
                }
            }
            return null
        }
        fun supported(): Map<String, List<String>> {
            capabilities?.let {return it}
            val init=waitFor("init",System.nanoTime()+5_000_000_000L,phase=ScriptPhase.Startup)
            if(init?.get("status").atom()!="true") return emptyMap<String,List<String>>().also{capabilities=it}
            val listed=init?.get("info").obj()?.get("sources").obj().orEmpty().mapNotNull { (platform,item)->
                val support = item.obj() ?: return@mapNotNull null
                if (support["actions"].items().none { it.atom() == "musicUrl" }) return@mapNotNull null
                platform to support["qualitys"].items().mapNotNull { it.atom() }
            }.toMap()
            capabilities=listed
            // JS frequently queues telemetry/update pings immediately *after* emitting init.
            // An ephemeral desktop session must not let these take the song's network slots.
            // Resolve any immediate optional callbacks locally, without sending new network data.
            waitFor("desktop-init-drained",System.nanoTime()+100_000_000L,phase=ScriptPhase.OptionalAfterInit)
            return listed
        }
        fun musicUrl(track: Track, quality: AudioQuality, budgetMs:Long=4_000L, readMediaOrigin:Boolean=false): URI? {
            if(supported().isEmpty()) {diagnose(DesktopSourceFailure.SCRIPT);return null}
            healthy=false
            val deadline=System.nanoTime()+budgetMs*1_000_000L
            val key = UUID.randomUUID().toString()
            call("request", buildJsonObject {
                put("requestKey", key)
                put("data", buildJsonObject {
                    put("source", track.source.code)
                    put("action", "musicUrl")
                    put("info", buildJsonObject {
                        put("type", quality.lxType)
                        put("musicInfo", track.toLxMusicInfoJson())
                    })
                })
            })
            val reply=waitFor("response",deadline,key) ?: return null.also {
                diagnose(if(System.nanoTime()>=deadline) DesktopSourceFailure.TIMEOUT else DesktopSourceFailure.SCRIPT)
            }
            if(reply["status"].atom()!="true") return null.also { diagnose(DesktopSourceFailure.SCRIPT) }
            val url=reply["result"].obj()?.get("data").obj()?.get("url").atom()
                ?:return null.also{diagnose(DesktopSourceFailure.UNSUPPORTED)}
            permittedSourceUri(url,source.hosts)?.let{healthy=true;return it}
            val target=runCatching{ URI(url) }.getOrNull()
            val name=target?.host?.lowercase(Locale.ROOT)
            val newMedia=if(target!=null && name!=null && target.rawQuery==null)
                permittedSourceUri(url,setOf(name)) else null
            if(newMedia==null) diagnose(DesktopSourceFailure.MEDIA_UNSAFE)
            else if(readMediaOrigin){healthy=true;return newMedia}
            else diagnose(DesktopSourceFailure.MEDIA_PERMISSION)
            return null
        }
    }
}
internal data class ScriptCandidate(val source: DesktopScript, val track: Track, val quality: AudioQuality, val uri: URI, val oneTimeAudioHost:String?=null) {
    val mediaHosts:Set<String> get()=if(oneTimeAudioHost==null)source.hosts else setOf(oneTimeAudioHost)
}
/**
 * Same LX request IDs/payload and descending quality order as Android. Desktop intentionally probes
 * scripts in priority order at a given quality rather than racing many HTTP requests while gaming.
 * Like mobile, discovers authorized equivalent tracks only after primary and attached matches fail.
 */
private object DesktopMediaGrantStop:RuntimeException(null,null,false,false)
internal class DesktopSourceFallback(private val runtime: DesktopScriptRuntime) {
    fun invalidateReady()=runtime.invalidateReady()
    fun closeReady()=runtime.closeReady()
    suspend fun <T : Any> firstPlayable(
        track: Track, preferred: AudioQuality, ordered: List<DesktopScript>, allowAlternates: Boolean = true,
        preferredSourceId:String? = null, discoverAlternates: suspend (Set<String>)->List<Track> = {emptyList()},
        skipCandidate:(DesktopScript,Track)->Boolean={_,_->false},
        onFailure:(DesktopSourceFailure)->Unit={},
        approveNewMediaOrigin:(suspend (DesktopScript,URI)->Boolean)?=null,
        accept: suspend (ScriptCandidate) -> T?
    ): T? = withContext(Dispatchers.IO) {
        val started = System.nanoTime()
        fun remaining()=18_000L-(System.nanoTime()-started)/1_000_000L
        val scripts = ordered.take(30)
        val failed = mutableSetOf<String>()
        val attached=if(allowAlternates)track.alternates.distinctBy(Track::id).take(8) else emptyList()
        val candidates=listOf(track)+attached
        val preferredSources = scripts.filter { it.id==preferredSourceId }
        val others=scripts.filterNot { it.id==preferredSourceId }
        val bands=listOf(preferredSources,others).filter { it.isNotEmpty() }
        val platforms=mutableSetOf<String>()
        suspend fun resolve(rows:List<Track>):T? {
            for (candidate in rows) for (band in bands) for (quality in AudioQuality.fallbackChain(preferred)) for (source in band) {
                coroutineContext.ensureActive()
                if (remaining()<=0) { onFailure(DesktopSourceFailure.TIMEOUT);return null }
                if (source.id in failed) continue
                val result = try {
                    runtime.use(source,onFailure) {
                        val declared = supported()
                        if (declared.isEmpty()) { failed.add(source.id);onFailure(DesktopSourceFailure.SCRIPT) }
                        platforms.addAll(declared.keys)
                        val available = declared[candidate.source.code] ?: return@use null
                        if (quality.lxType !in available && !(available.isEmpty() && quality == AudioQuality.Q128K)) return@use null
                        if(skipCandidate(source,candidate))return@use null
                        musicUrl(candidate,quality,remaining().coerceIn(100L,4_000L),approveNewMediaOrigin!=null)
                    }
                } catch (stop: CancellationException) {
                    throw stop
                } catch (_: Exception) {
                    failed.add(source.id); onFailure(DesktopSourceFailure.SCRIPT);null
                } ?: continue
                val mediaHost=result.host.lowercase(Locale.ROOT)
                val added=mediaHost !in source.hosts
                if(added) {
                    if(approveNewMediaOrigin==null)continue
                    if(!DesktopSourceHttp.verifyOneTimeMediaOrigin(result)) {
                        onFailure(DesktopSourceFailure.MEDIA_UNSAFE);continue
                    }
                    // A denial is final for this attempt; do not repeatedly prompt or connect.
                    if(!approveNewMediaOrigin(source,result)) {
                        onFailure(DesktopSourceFailure.MEDIA_PERMISSION);throw DesktopMediaGrantStop
                    }
                }
                accept(ScriptCandidate(source,candidate,quality,result,mediaHost.takeIf{added}))?.let { return it }
                if(added) {onFailure(DesktopSourceFailure.MEDIA);throw DesktopMediaGrantStop}
                onFailure(DesktopSourceFailure.MEDIA)
            }
            return null
        }

        try {resolve(candidates)?.let {return@withContext it}} catch(_:DesktopMediaGrantStop) {return@withContext null}
        val supported=platforms.intersect(setOf("wy","tx","kw","kg"))
        val remainingPlatforms=(supported-candidates.map {it.source.code}.toSet()).ifEmpty {supported}
        val budget=remaining().coerceAtMost(3500)
        if(!allowAlternates || budget<=0 || remainingPlatforms.isEmpty())return@withContext null
        val alternate=withTimeoutOrNull(budget){discoverAlternates(remainingPlatforms)}.orEmpty()
            .filter { candidate -> candidates.none { it.id==candidate.id } &&
                candidate.source.code in remainingPlatforms &&
                com.lxpure.music.core.musicsdk.LxTrackMatch.isTrackMatch(track,candidate) }
            .distinctBy(Track::source).take(3)
        try {resolve(alternate)} catch(_:DesktopMediaGrantStop) {null}
    }
}
