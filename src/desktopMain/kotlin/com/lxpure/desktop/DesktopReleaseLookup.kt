package com.lxpure.desktop

import com.lxpure.music.core.musicsdk.asBooleanOrNull
import com.lxpure.music.core.musicsdk.asJsonArrayOrNull
import com.lxpure.music.core.musicsdk.asJsonObjectOrNull
import com.lxpure.music.core.musicsdk.asLongOrNull
import com.lxpure.music.core.musicsdk.asStringOrNull
import com.lxpure.music.core.musicsdk.awaitResponse
import com.lxpure.music.core.userapi.desktopSystemProxySelector
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

internal const val MAX_INSTALLER_BYTES=512L*1024*1024
private const val MAX_METADATA_BYTES=1_000_000
private const val MAX_REDIRECTS=5
private const val USER_AGENT="LXPureDesk"
private val VERSION_REGEX=Regex("""[vV]?([0-9]{1,5})\.([0-9]{1,5})\.([0-9]{1,5})""")
private val SHA256_HEX_REGEX=Regex("""[0-9a-fA-F]{64}""")
private val REDIRECT_CODES=setOf(301,302,303,307,308)
private val OFFICIAL_ASSET_HOSTS=setOf(
    "release-assets.githubusercontent.com",
    "objects.githubusercontent.com",
    "github-production-release-asset-2e65be.s3.amazonaws.com"
)

internal data class ReleaseHttp(
    val status:Int,
    val body:String?=null,
    val location:String?=null,
    val contentLength:Long?=null
)

internal data class ReleaseInstaller(
    val tag:String,
    val name:String,
    val url:String,
    val size:Long,
    val sha256:String
)

internal interface ReleaseFetcher {
    suspend fun apiLatest():ReleaseHttp
    suspend fun latestRedirect():ReleaseHttp
    suspend fun expandedAssets(tag:String):ReleaseHttp
    suspend fun headAsset(url:String):ReleaseHttp
}

internal fun parseFormalVersion(raw:String):List<Int>? =
    VERSION_REGEX.matchEntire(raw)?.groupValues?.drop(1)?.map{it.toInt()}

private fun compareVersions(a:List<Int>,b:List<Int>):Int {
    for(index in 0..2) {
        if(a[index]!=b[index]) return a[index].compareTo(b[index])
    }
    return 0
}

internal fun compareFormalTags(a:String,b:String):Int? {
    val left=parseFormalVersion(a) ?: return null
    val right=parseFormalVersion(b) ?: return null
    return compareVersions(left,right)
}

internal fun setupInstallerName(tag:String):String? {
    val parts=parseFormalVersion(tag) ?: return null
    return "LXPureDesk-${parts.joinToString(".")}-Setup.exe"
}

internal fun parseSha256Digest(raw:String?):String? {
    if(raw==null || !raw.startsWith("sha256:")) return null
    val hex=raw.substring("sha256:".length)
    if(!SHA256_HEX_REGEX.matches(hex)) return null
    return hex.lowercase()
}

internal fun isValidSha256Hex(value:String):Boolean=SHA256_HEX_REGEX.matches(value)

internal fun officialReleasePage(tag:String):URI? {
    if(parseFormalVersion(tag)==null) return null
    return URI("https://github.com/${DesktopReleaseLookup.OWNER}/${DesktopReleaseLookup.REPOSITORY}/releases/tag/$tag")
}

internal fun isOfficialInstallerUrl(tag:String,name:String,url:String):Boolean {
    if(parseFormalVersion(tag)==null || setupInstallerName(tag)!=name) return false
    val parsed=url.toHttpUrlOrNull() ?: return false
    return parsed.isHttps && parsed.port==443 && parsed.host=="github.com" &&
        parsed.username.isEmpty() && parsed.password.isEmpty() &&
        parsed.query==null && parsed.fragment==null &&
        parsed.encodedPath=="/${DesktopReleaseLookup.OWNER}/${DesktopReleaseLookup.REPOSITORY}/releases/download/$tag/$name"
}

internal fun resolveOfficialAssetRedirect(currentUrl:String,location:String?,tag:String,name:String):String? {
    val base=currentUrl.toHttpUrlOrNull() ?: return null
    val target=location?.let{runCatching{base.resolve(it)}.getOrNull()} ?: return null
    if(!target.isHttps || target.port!=443 || target.username.isNotEmpty() || target.password.isNotEmpty()) return null
    if(target.host=="github.com") {
        if(target.query!=null || target.fragment!=null) return null
        return target.toString().takeIf{isOfficialInstallerUrl(tag,name,it)}
    }
    if(target.host !in OFFICIAL_ASSET_HOSTS || target.fragment!=null) return null
    return target.toString()
}

private fun parseTagFromOfficialLocation(location:String?):String? {
    val parsed=location?.toHttpUrlOrNull() ?: return null
    if(!parsed.isHttps || parsed.port!=443 || parsed.host!="github.com" ||
        parsed.username.isNotEmpty() || parsed.password.isNotEmpty() ||
        parsed.query!=null || parsed.fragment!=null) return null
    if(parsed.pathSegments.size!=5) return null
    val tag=parsed.pathSegments[4]
    if(parseFormalVersion(tag)==null) return null
    if(parsed.encodedPath!="/${DesktopReleaseLookup.OWNER}/${DesktopReleaseLookup.REPOSITORY}/releases/tag/$tag") return null
    return tag
}

private fun isOfficialReleaseIndexUrl(location:String?):Boolean {
    val parsed=location?.toHttpUrlOrNull() ?: return false
    return parsed.isHttps && parsed.port==443 && parsed.host=="github.com" &&
        parsed.username.isEmpty() && parsed.password.isEmpty() &&
        parsed.query==null && parsed.fragment==null &&
        parsed.encodedPath=="/${DesktopReleaseLookup.OWNER}/${DesktopReleaseLookup.REPOSITORY}/releases"
}

internal data class HtmlAsset(val name:String,val url:String,val sha256:String?)

/** Parses the public github.com expanded_assets fragment; returns null only when the fragment looks malformed. */
internal fun parseExpandedAssets(html:String,tag:String):List<HtmlAsset>? {
    val prefix="/${DesktopReleaseLookup.OWNER}/${DesktopReleaseLookup.REPOSITORY}/releases/download/$tag/"
    val rows=Regex("""(?is)<li\b[^>]*>(.*?)</li>""").findAll(html).map{it.groupValues[1]}
    val result=mutableListOf<HtmlAsset>()
    for(row in rows) {
        val href=Regex("""href="([^"]+)"""").findAll(row).map{it.groupValues[1]}
            .firstOrNull{it.startsWith(prefix)} ?: continue
        val name=href.removePrefix(prefix)
        if(name.isEmpty() || '/' in name) continue
        val sha=Regex("""sha256:([0-9a-fA-F]{64})""").find(row)?.groupValues?.get(1)
            ?.let{parseSha256Digest("sha256:$it")}
        result.add(HtmlAsset(name,"https://github.com$href",sha))
    }
    if(result.isEmpty() && html.contains("/releases/download/$tag/")) return null
    return result
}

/** The Android version-check flow adapted to the official desktop releases, never auto-executes installers. */
internal class DesktopReleaseLookup(
    private val fetch:ReleaseFetcher = OfficialGitHubReleaseFetcher
) {
    sealed interface Result {
        data object NoPublicRelease:Result
        data object Current:Result
        data class Available(val tag:String,val page:URI,val installer:ReleaseInstaller):Result
        data class AssetsPending(val tag:String,val page:URI,val detail:String):Result
        data class Unavailable(val message:String,val rateLimited:Boolean=false):Result
    }

    private data class CandidateAsset(val name:String,val url:String,val size:Long?,val sha256:String?)
    private data class Candidate(val tag:String,val page:URI,val assets:List<CandidateAsset>)
    private data class Probe(
        val candidate:Candidate?=null,
        val cleanNoRelease:Boolean=false,
        val rateLimited:Boolean=false,
        val networkError:Boolean=false,
        val serviceError:Boolean=false,
        val anomalous:Boolean=false
    ) {
        val failedAny:Boolean get()=rateLimited || networkError || serviceError || anomalous
    }
    private sealed interface SizeResult {
        data class Ready(val bytes:Long):SizeResult
        data class Problem(val detail:String):SizeResult
    }

    suspend fun check(current:String):Result {
        val local=parseFormalVersion(current)
            ?: return Result.Unavailable("当前版本号无法识别。")
        val api=readApiProbe()
        val html=readHtmlProbe()
        val candidates=listOfNotNull(api.candidate,html.candidate)
        if(candidates.isEmpty()) return failureResult(api,html)
        val chosen=candidates.reduce{a,b->if((compareFormalTags(b.tag,a.tag) ?: 0)>0) b else a}
        val remote=parseFormalVersion(chosen.tag) ?: return failureResult(api,html)
        if(compareVersions(remote,local)<=0) return Result.Current
        val page=officialReleasePage(chosen.tag) ?: return failureResult(api,html)
        val setupName=setupInstallerName(chosen.tag) ?: return Result.AssetsPending(chosen.tag,page,
            "新版本未提供可识别的安装包名称。请打开官方发布页手动下载。")
        val matching=candidates.filter{it.tag==chosen.tag}.flatMap{it.assets}.filter{it.name==setupName}
        if(matching.isEmpty()) return Result.AssetsPending(chosen.tag,page,
            "新版本已发布，但安装包尚未上传完成。请稍后重试，或打开官方发布页手动查看。")
        val official=matching.filter{isOfficialInstallerUrl(chosen.tag,setupName,it.url)}
        if(official.isEmpty()) return Result.AssetsPending(chosen.tag,page,
            "安装包下载地址未通过 GitHub 官方校验，已禁用直接下载。请打开官方发布页手动下载。")
        val sha=official.firstNotNullOfOrNull{it.sha256} ?: return Result.AssetsPending(chosen.tag,page,
            "GitHub 未提供该安装包的可信 SHA-256 摘要，已禁用直接下载。请打开官方发布页手动下载。")
        val providedSizes=official.mapNotNull{it.size}
        var size=providedSizes.firstOrNull{it in 1..MAX_INSTALLER_BYTES}
        if(size==null && providedSizes.isNotEmpty()) return Result.AssetsPending(chosen.tag,page,
            "官方安装包大小异常或超过限制，已禁用直接下载。请打开官方发布页手动下载。")
        if(size==null) {
            try {
                when(val resolved=resolveOfficialSize(official.first().url,chosen.tag,setupName)) {
                    is SizeResult.Ready -> size=resolved.bytes
                    is SizeResult.Problem -> return Result.AssetsPending(chosen.tag,page,resolved.detail)
                }
            } catch(ce:CancellationException) { throw ce }
            catch(_:Throwable) {
                return Result.Unavailable("无法连接 GitHub 下载服务器，请检查网络或代理设置后重试。")
            }
        }
        val installer=ReleaseInstaller(chosen.tag,setupName,official.first().url,size,sha)
        return Result.Available(chosen.tag,page,installer)
    }

    private fun failureResult(api:Probe,html:Probe):Result {
        if(html.cleanNoRelease) return Result.NoPublicRelease
        if(api.cleanNoRelease && !html.failedAny) return Result.NoPublicRelease
        if(api.rateLimited || html.rateLimited)
            return Result.Unavailable("GitHub 查询受到限流，请稍后重试，或打开官方发布页手动下载。",true)
        if(api.networkError || html.networkError)
            return Result.Unavailable("无法连接 GitHub，请检查网络或代理设置后重试。")
        if(api.serviceError || html.serviceError)
            return Result.Unavailable("GitHub 服务暂时不可用，请稍后重试。")
        return Result.Unavailable("GitHub 返回的发布信息异常，请前往官方发布页查看。")
    }

    private suspend fun readApiProbe():Probe {
        return try {
            val response=fetch.apiLatest()
            when(response.status) {
                200 -> {
                    val map=response.body?.let{runCatching{Json.parseToJsonElement(it).asJsonObjectOrNull()}.getOrNull()}
                        ?: return Probe(anomalous=true)
                    if(map["draft"].asBooleanOrNull()!=false || map["prerelease"].asBooleanOrNull()!=false)
                        return Probe(cleanNoRelease=true)
                    val tag=map["tag_name"].asStringOrNull()?.takeIf{parseFormalVersion(it)!=null}
                        ?: return Probe(anomalous=true)
                    val page=officialReleasePage(tag) ?: return Probe(anomalous=true)
                    val pageRaw=map["html_url"].asStringOrNull()
                    if(pageRaw!=page.toString()) return Probe(anomalous=true)
                    val assets=map["assets"].asJsonArrayOrNull().orEmpty().mapNotNull{element->
                        val asset=element.asJsonObjectOrNull() ?: return@mapNotNull null
                        val name=asset["name"].asStringOrNull() ?: return@mapNotNull null
                        val url=asset["browser_download_url"].asStringOrNull() ?: return@mapNotNull null
                        CandidateAsset(name,url,asset["size"].asLongOrNull(),
                            parseSha256Digest(asset["digest"].asStringOrNull()))
                    }
                    Probe(candidate=Candidate(tag,page,assets))
                }
                403,429 -> Probe(rateLimited=true)
                404 -> Probe(cleanNoRelease=true)
                in 500..599 -> Probe(serviceError=true)
                else -> Probe(anomalous=true)
            }
        } catch(ce:CancellationException) { throw ce }
        catch(_:Throwable) { Probe(networkError=true) }
    }

    private suspend fun readHtmlProbe():Probe {
        return try {
            val latest=fetch.latestRedirect()
            when(latest.status) {
                in REDIRECT_CODES -> {
                    if(isOfficialReleaseIndexUrl(latest.location)) return Probe(cleanNoRelease=true)
                    val tag=parseTagFromOfficialLocation(latest.location) ?: return Probe(anomalous=true)
                    val page=officialReleasePage(tag) ?: return Probe(anomalous=true)
                    val assetsResponse=fetch.expandedAssets(tag)
                    when(assetsResponse.status) {
                        200 -> {
                            val html=assetsResponse.body ?: return Probe(anomalous=true)
                            val assets=parseExpandedAssets(html,tag) ?: return Probe(anomalous=true)
                            Probe(candidate=Candidate(tag,page,assets.map{asset->CandidateAsset(asset.name,asset.url,null,asset.sha256)}))
                        }
                        403,429 -> Probe(rateLimited=true)
                        in 500..599 -> Probe(serviceError=true)
                        else -> Probe(anomalous=true)
                    }
                }
                403,429 -> Probe(rateLimited=true)
                404 -> Probe(cleanNoRelease=true)
                in 500..599 -> Probe(serviceError=true)
                else -> Probe(anomalous=true)
            }
        } catch(ce:CancellationException) { throw ce }
        catch(_:Throwable) { Probe(networkError=true) }
    }

    private suspend fun resolveOfficialSize(startUrl:String,tag:String,name:String):SizeResult {
        var current=startUrl
        var redirects=0
        while(true) {
            val response=fetch.headAsset(current)
            if(response.status in REDIRECT_CODES) {
                if(redirects++>=MAX_REDIRECTS) return SizeResult.Problem(
                    "官方安装包跳转次数过多，已禁用直接下载。请打开官方发布页手动下载。")
                current=resolveOfficialAssetRedirect(current,response.location,tag,name)
                    ?: return SizeResult.Problem(
                        "安装包跳转地址未通过 GitHub 官方校验，已禁用直接下载。请打开官方发布页手动下载。")
                continue
            }
            if(response.status!=200) return SizeResult.Problem(
                "官方安装包暂时不可下载（HTTP ${response.status}），请稍后重试或打开官方发布页。")
            val length=response.contentLength
            if(length==null || length<=0 || length>MAX_INSTALLER_BYTES) return SizeResult.Problem(
                "官方安装包大小异常或超过限制，已禁用直接下载。请打开官方发布页手动下载。")
            return SizeResult.Ready(length)
        }
    }

    companion object {
        internal const val OWNER="demonerdpity"
        internal const val REPOSITORY="lx-pure-desktop"
    }
}

private object OfficialGitHubReleaseFetcher : ReleaseFetcher {
    private val client=OkHttpClient.Builder().proxySelector(desktopSystemProxySelector)
        .connectTimeout(8,TimeUnit.SECONDS).readTimeout(12,TimeUnit.SECONDS)
        .callTimeout(20,TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(true).build()

    override suspend fun apiLatest():ReleaseHttp=fetchMetadata(Request.Builder()
        .url("https://api.github.com/repos/${DesktopReleaseLookup.OWNER}/${DesktopReleaseLookup.REPOSITORY}/releases/latest")
        .header("Accept","application/vnd.github+json").header("User-Agent",USER_AGENT)
        .header("X-GitHub-Api-Version","2022-11-28").get().build())

    override suspend fun latestRedirect():ReleaseHttp=fetchMetadata(Request.Builder()
        .url("https://github.com/${DesktopReleaseLookup.OWNER}/${DesktopReleaseLookup.REPOSITORY}/releases/latest")
        .header("Accept","text/html").header("User-Agent",USER_AGENT).get().build())

    override suspend fun expandedAssets(tag:String):ReleaseHttp=fetchMetadata(Request.Builder()
        .url("https://github.com/${DesktopReleaseLookup.OWNER}/${DesktopReleaseLookup.REPOSITORY}/releases/expanded_assets/$tag")
        .header("Accept","text/html").header("User-Agent",USER_AGENT).get().build())

    override suspend fun headAsset(url:String):ReleaseHttp=fetchMetadata(Request.Builder()
        .url(url).header("User-Agent",USER_AGENT).head().build())

    private suspend fun fetchMetadata(request:Request):ReleaseHttp=
        client.newCall(request).awaitResponse().use{response->
            val length=response.header("Content-Length")?.trim()?.toLongOrNull()
            val body=if(request.method=="GET" && response.code==200) response.body?.byteStream()?.use{stream->
                val bytes=stream.readNBytes(MAX_METADATA_BYTES+1)
                bytes.takeIf{it.size<=MAX_METADATA_BYTES}?.decodeToString(throwOnInvalidSequence=true)
            } else null
            ReleaseHttp(response.code,body,response.header("Location"),length)
        }
}
