package com.lxpure.music.core.userapi

import java.io.IOException
import java.net.URI
import java.util.Locale

internal open class DesktopScriptImportFailure(message:String):IllegalArgumentException(message)

internal class DesktopScriptRouteUnavailable(message:String):DesktopScriptImportFailure(message)

internal sealed interface DesktopScriptResponse {
    data class Document(val text:String):DesktopScriptResponse
    data class Redirect(val location:String?,val viaSystemProxy:Boolean=false):DesktopScriptResponse
}
internal data class DesktopScriptDownload(val text:String,val origin:URI)
internal data class DesktopScriptImportReceipt(val matched:Int,val saved:Int,val originHost:String)
internal data class DesktopScriptLinkProposal(val entries:List<PendingSource>,val address:String,val originHost:String)
internal data class DesktopScriptUpdateSummary(val updated:Int,val current:Int,val failed:Int,val localOnly:Int)

/**
 * The UI and the installed-app proof share this complete link-to-library entry point.
 * Downloaded text is parsed, never run, and a new source is stored disabled.
 */
internal class DesktopScriptLinkImport(
    private val library:DesktopSourceLibrary,
    private val load:(String)->DesktopScriptDownload=DesktopSourceHttp::fetchUserChosenScript
) {
    fun prepare(address:String):DesktopScriptLinkProposal {
        val original=desktopScriptImportAddress(address).toASCIIString()
        val file=load(original)
        return DesktopScriptLinkProposal(library.parse(file.text),original,file.origin.host)
    }
    fun addDisabled(address:String):DesktopScriptImportReceipt {
        val found=prepare(address)
        val count=library.import(found.entries,emptySet(),activate=false,sourceUrl=found.address)
        return DesktopScriptImportReceipt(found.entries.size,count,found.originHost)
    }
    fun refresh(source:StoredSource):Boolean {
        val address=source.sourceUrl?:error("该本地脚本未绑定在线更新链接。")
        return library.replaceFromUpdate(source,prepare(address).entries)
    }
    fun refreshAll():DesktopScriptUpdateSummary {
        val local=library.sources.value
        val downloads=mutableMapOf<String,Result<List<PendingSource>>>()
        var updated=0;var current=0;var failed=0;var localOnly=0
        for(source in local) {
            val address=source.sourceUrl
            if(address==null){localOnly++;continue}
            val found=downloads.getOrPut(address){runCatching{prepare(address).entries}}
            found.mapCatching{library.replaceFromUpdate(source,it)}.fold(
                onSuccess={if(it)updated++ else current++},
                onFailure={failed++})
        }
        return DesktopScriptUpdateSummary(updated,current,failed,localOnly)
    }
}

/** HTTPS text only. A GitHub source-view URL denotes the same public bytes as its raw view. */
internal fun desktopScriptImportAddress(raw:String):URI {
    val text=raw.trim()
    if(text.length !in 1..2048 || text.any(Char::isISOControl)) {
        throw DesktopScriptImportFailure("请输入有效的 HTTPS 脚本链接。")
    }
    val input=runCatching {URI(text)}.getOrNull()
        ?:throw DesktopScriptImportFailure("请输入有效的 HTTPS 脚本链接。")
    val host=input.host?.lowercase(Locale.ROOT)
        ?:throw DesktopScriptImportFailure("请输入有效的 HTTPS 脚本链接。")
    val target=permittedSourceUri(input.toString(),setOf(host))
        ?:throw DesktopScriptImportFailure("只支持公网 HTTPS 链接，不允许账号、IP 或非标准端口。")
    if(host!="github.com") return target
    val visiblePath=input.rawPath.orEmpty().split('/').drop(1)
    if(visiblePath.size<5 || visiblePath[2]!="blob") return target
    val safe=Regex("[A-Za-z0-9_.@-]+")
    if(visiblePath.any { !it.matches(safe) || it=="." || it==".." }) {
        throw DesktopScriptImportFailure("此 GitHub 路径无法转换，请点击 Raw 后复制完整链接。")
    }
    val names=visiblePath.take(2)+visiblePath.drop(3)
    return URI("https://raw.githubusercontent.com/"+names.joinToString("/"))
}

private val mirrorSegment=Regex("[A-Za-z0-9_.@-]+")
private const val GITHUB_RAW="raw.githubusercontent.com"

/** An unambiguous public GitHub file address, not an alternative host for a restricted response. */
internal fun desktopOfficialRawOrigin(mirror:URI):URI? {
    if(!mirror.host.equals("gh-proxy.org",ignoreCase=true) || mirror.rawQuery!=null) return null
    val parts=mirror.rawPath.orEmpty().split('/').drop(1)
    if(parts.size<5 || parts[0]!=GITHUB_RAW || parts.drop(1).any {
            !it.matches(mirrorSegment) || it=="." || it==".."
        }) return null
    return URI("https://"+parts.joinToString("/"))
}

/** Never delegate arbitrary/user-controlled names or signed query strings to a system proxy. */
internal fun desktopSystemProxyImportAllowed(url:URI):Boolean {
    if(url.rawQuery!=null || url.rawUserInfo!=null || url.rawFragment!=null ||
        !url.scheme.equals("https",true) || url.port !in setOf(-1,443)) return false
    if(desktopOfficialRawOrigin(url)!=null) return true
    return url.host.equals(GITHUB_RAW,ignoreCase=true) &&
        url.rawPath.orEmpty().split('/').drop(1).let {parts->
            parts.size>=4 && parts.all { it.matches(mirrorSegment) && it !in setOf(".","..") }
        }
}

internal fun desktopProxyConnectDenial(error:IOException):String? {
    // Exact error messages used by the checksum-pinned OkHttp 4.12.0 CONNECT tunnel.
    // Never expose raw exceptions: they can contain local proxy or query information.
    val message=error.message.orEmpty()
    if(message=="Failed to authenticate with proxy") return "系统代理要求身份验证（HTTP 407）。未导入音源。"
    val code=Regex("Unexpected response code for CONNECT: ([0-9]{3})").matchEntire(message)?.groupValues?.get(1)
        ?: return null
    return "系统代理未建立 HTTPS 连接（HTTP $code）。未导入音源。"
}

internal fun receiveDesktopScriptLink(
    input:String,
    retrieve:(URI)->DesktopScriptResponse
):DesktopScriptDownload {
    fun follow(first:URI):DesktopScriptDownload {
        val seen=mutableSetOf<URI>()
        var address=first
        repeat(4) {
            if(!seen.add(address)) throw DesktopScriptImportFailure("音源链接循环跳转，已停止。")
            when(val fetched=retrieve(address)) {
                is DesktopScriptResponse.Document -> return DesktopScriptDownload(fetched.text,address)
                is DesktopScriptResponse.Redirect -> {
                    val location=fetched.location?.takeIf { it.isNotBlank() && it.length<=2048 && it.none(Char::isISOControl) }
                        ?:throw DesktopScriptImportFailure("网站没有提供有效的 HTTPS 跳转地址。")
                    val next=runCatching { address.resolve(URI(location)) }.getOrNull()
                        ?:throw DesktopScriptImportFailure("网站没有提供有效的 HTTPS 跳转地址。")
                    val candidate=desktopScriptImportAddress(next.toString())
                    if(fetched.viaSystemProxy && !desktopSystemProxyImportAllowed(candidate))
                        throw DesktopScriptImportFailure("系统代理返回的跳转不属于可验证的 GitHub 脚本地址，已停止。")
                    address=candidate
                }
            }
        }
        throw DesktopScriptImportFailure("音源链接跳转次数过多，已停止。")
    }
    val first=desktopScriptImportAddress(input)
    try { return follow(first) }
    catch(error:DesktopScriptRouteUnavailable) {
        val original=desktopOfficialRawOrigin(first) ?:throw error
        try { return follow(original) }
        catch(originError:DesktopScriptRouteUnavailable) {
            throw DesktopScriptRouteUnavailable("音源链接：${error.message}\nGitHub 原始地址：${originError.message}")
        }
    }
}

/** The supplied body is never evaluated and HTTP errors never get interpreted as scripts. */
internal fun validateDesktopScriptDocument(
    status:Int,declaredMime:String?,length:Long,body:()->ByteArray
):String {
    if(status in 300..399) throw DesktopScriptImportFailure("网站未返回有效的 HTTPS 脚本跳转。")
    if(status==401 || status==403 || status==429)
        throw DesktopScriptImportFailure("网站拒绝了请求（HTTP $status）。应用不会代登录、绕过限制或自动重试。")
    if(status!=200) throw DesktopScriptImportFailure("网站未返回完整脚本（HTTP $status）。")
    if(declaredMime?.lowercase(Locale.ROOT)?.let {it.startsWith("text/html") || it.startsWith("application/xhtml")}==true)
        throw DesktopScriptImportFailure("此地址返回网页，不是脚本。请输入原始脚本链接。")
    val max=LxScriptParser.MAX_BUNDLE_PAYLOAD_BYTES
    if(length>max) throw DesktopScriptImportFailure("音源文件超过 4 MB 上限。")
    val raw=body()
    if(raw.size !in 1..max) throw DesktopScriptImportFailure(if(raw.isEmpty())"链接没有返回内容。" else "音源文件超过 4 MB 上限。")
    val text=try {raw.decodeToString(throwOnInvalidSequence=true).removePrefix("\uFEFF")}
        catch(_:Exception){throw DesktopScriptImportFailure("脚本不是有效的 UTF‑8 编码。")}
    if('\u0000' in text || text.trimStart().startsWith("<"))
        throw DesktopScriptImportFailure("链接返回了网页或其他非脚本文档。请使用 .js 原始链接。")
    return text
}
