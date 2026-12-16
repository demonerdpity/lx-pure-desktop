package com.lxpure.music.core.userapi

import java.net.URI
import java.util.Locale

internal class DesktopScriptImportFailure(message:String):IllegalArgumentException(message)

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

/** The supplied body is never evaluated and HTTP errors never get interpreted as scripts. */
internal fun validateDesktopScriptDocument(
    status:Int,declaredMime:String?,length:Long,body:()->ByteArray
):String {
    if(status in 300..399) throw DesktopScriptImportFailure("链接返回重定向。为保护本机不会跟随，请用最终的 HTTPS 原始脚本链接。")
    if(status==401 || status==403 || status==429)
        throw DesktopScriptImportFailure("网站拒绝了请求（HTTP $status）。应用不会代登录、绕过限制或自动重试。")
    if(status!=200) throw DesktopScriptImportFailure("网站未返回完整脚本（HTTP $status）。")
    if(declaredMime?.lowercase(Locale.ROOT)?.let {it.startsWith("text/html") || it.startsWith("application/xhtml")}==true)
        throw DesktopScriptImportFailure("此地址返回网页，不是脚本。请打开文件的 Raw 页面，或改为文件导入。")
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
