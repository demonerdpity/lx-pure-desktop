package com.lxpure.desktop

import com.lxpure.music.core.musicsdk.asBooleanOrNull
import com.lxpure.music.core.musicsdk.asJsonArrayOrNull
import com.lxpure.music.core.musicsdk.asJsonObjectOrNull
import com.lxpure.music.core.musicsdk.asStringOrNull
import com.lxpure.music.core.musicsdk.awaitResponse
import com.lxpure.music.core.userapi.DesktopSourceHttp
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** The Android version-check flow adapted to the official desktop releases, never auto-executes installers. */
internal class DesktopReleaseLookup(
    private val request:suspend ()->Pair<Int,String?> = ::readLatestDesktopRelease
) {
    sealed interface Result {
        data object NoPublicRelease:Result
        data object Current:Result
        data class Available(val tag:String,val page:URI):Result
        data class Unavailable(val message:String):Result
    }

    suspend fun check(current:String):Result {
        val (status,payload)=request()
        if(status==404)return Result.NoPublicRelease
        if(status!=200 || payload==null)return Result.Unavailable("暂时无法查询 GitHub 正式发布。")
        val map=runCatching{Json.parseToJsonElement(payload).asJsonObjectOrNull()}.getOrNull()
            ?:return Result.Unavailable("GitHub 未返回可识别的正式版本。")
        if(map["draft"].asBooleanOrNull()!=false || map["prerelease"].asBooleanOrNull()!=false)
            return Result.NoPublicRelease
        val tag=map["tag_name"].asStringOrNull()?.takeIf{VERSION_REGEX.matches(it)} ?:return Result.NoPublicRelease
        val remote=parts(tag)
        val local=parts(current)
        if((0..2).firstOrNull{remote[it]!=local[it]}?.let {remote[it]>local[it]}!=true) return Result.Current
        val page=map["html_url"].asStringOrNull()?.toHttpUrlOrNull()?:return Result.NoPublicRelease
        if(!page.isHttps || page.port!=443 || page.host!="github.com" ||
            page.query!=null || page.fragment!=null || page.username.isNotEmpty() || page.password.isNotEmpty() ||
            page.pathSegments!=listOf(OWNER,REPOSITORY,"releases","tag",tag)) return Result.NoPublicRelease
        val assets=map["assets"].asJsonArrayOrNull().orEmpty()
        val version=remote.joinToString(".")
        val names=setOf("LXPureDeskKotlin-$version-win-x64-Setup.exe","LXPureDeskKotlin-$version.exe")
        if(assets.none { it.asJsonObjectOrNull()?.get("name").asStringOrNull() in names })return Result.NoPublicRelease
        return Result.Available(tag,page.toUri())
    }

    private fun parts(raw:String):List<Int> {
        val version=VERSION_REGEX.matchEntire(raw)?.groupValues?:return listOf(0,0,0)
        return version.drop(1).map{it.toInt()}
    }
    companion object {
        internal const val OWNER="demonerdpity"
        internal const val REPOSITORY="lx-pure-desktop"
        private val VERSION_REGEX=Regex("[vV]?([0-9]{1,5})\\.([0-9]{1,5})\\.([0-9]{1,5})(?:[-+][A-Za-z0-9.-]{1,32})?")
    }
}
private object DesktopReleaseHttp {
    val client=OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns(object:Dns {
        override fun lookup(hostname:String)=DesktopSourceHttp.requirePublicSourceAddresses(Dns.SYSTEM.lookup(hostname))
    }).connectTimeout(4000L,TimeUnit.MILLISECONDS).callTimeout(9000L,TimeUnit.MILLISECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
}
private suspend fun readLatestDesktopRelease():Pair<Int,String?> {
    val path="https://api.github.com/repos/"+DesktopReleaseLookup.OWNER+"/"+DesktopReleaseLookup.REPOSITORY+"/releases/latest"
    val request=Request.Builder().url(path).header("Accept","application/vnd.github+json")
        .header("User-Agent","LXPureDesk").header("X-GitHub-Api-Version","2022-11-28").get().build()
    return DesktopReleaseHttp.client.newCall(request).awaitResponse().use{response->
        val body=if(response.code==200) response.body?.byteStream()?.use{stream->
            stream.readNBytes(1_000_001).takeIf{it.size<=1_000_000}?.decodeToString(throwOnInvalidSequence=true)
        } else null
        response.code to body
    }
}
