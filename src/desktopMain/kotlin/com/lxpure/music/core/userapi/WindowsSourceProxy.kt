package com.lxpure.music.core.userapi

import com.sun.jna.Platform
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.Locale

private const val settings = "Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings"
private const val policy = "Software\\Policies\\Microsoft\\Windows\\CurrentVersion\\Internet Settings"

/** Java 17's Windows selector can prefer unsuccessful WPAD over an enabled manual
 * proxy. Read only the user's narrow manual setting; never enumerate profile/network
 * data, and defer to the OS selector for policy-owned or explicit PAC settings. */
internal fun windowsManualSourceProxy(destination:URI):Proxy? {
    if(!Platform.isWindows())return null
    val user=WinReg.HKEY_CURRENT_USER
    fun text(name:String):String?=runCatching {
        Advapi32Util.registryGetStringValue(user,settings,name)
    }.getOrNull()
    val machinePolicy=runCatching {
        Advapi32Util.registryGetIntValue(WinReg.HKEY_LOCAL_MACHINE,policy,"ProxySettingsPerUser")
    }.getOrNull()
    if(machinePolicy==0 || !text("AutoConfigURL").isNullOrBlank())return null
    val enabled=runCatching { Advapi32Util.registryGetIntValue(user,settings,"ProxyEnable") }.getOrDefault(0)
    if(enabled!=1)return null
    return parseWindowsManualSourceProxy(destination,text("ProxyServer"),text("ProxyOverride"))
}

internal fun parseWindowsManualSourceProxy(destination:URI,server:String?,bypass:String?):Proxy {
    val host=destination.host.lowercase(Locale.ROOT)
    if(bypass.orEmpty().split(';').take(200).any {raw->
        val key=raw.trim().lowercase(Locale.ROOT).removePrefix("https://")
        when {
            key.length !in 1..253 -> false
            key=="<local>" -> !host.contains('.')
            else -> {
                val name=key.removeSuffix(":443")
                val pattern=name.map {character ->
                    when(character){'*'->".*";'?'->".";else->Regex.escape(character.toString())}
                }.joinToString("")
                Regex(pattern).matches(host)
            }
        }
    })return Proxy.NO_PROXY
    val options=server.orEmpty().split(';').map(String::trim).filter(String::isNotEmpty).take(16)
    val endpoint=options.firstOrNull{it.substringBefore('=').equals("https",true) && '=' in it}
        ?.substringAfter('=')?.trim() ?: options.firstOrNull{'=' !in it} ?: return Proxy.NO_PROXY
    val value=endpoint.takeIf{it.length in 1..300 && it.none(Char::isISOControl)}
        ?.let{runCatching {URI(if(it.contains("://"))it else "http://"+it)}.getOrNull()}
    if(value==null || !value.scheme.equals("http",true) || value.host.isNullOrBlank() ||
        value.rawUserInfo!=null || value.rawPath.orEmpty() !in setOf("","/") || value.rawQuery!=null ||
        value.rawFragment!=null || value.port !in -1..65535 || value.port==0)
        throw DesktopScriptImportFailure("Windows 手动代理地址无效或使用了应用不支持的代理协议。未绕过系统代理。")
    return Proxy(Proxy.Type.HTTP,InetSocketAddress.createUnresolved(value.host.removePrefix("[").removeSuffix("]"),
        if(value.port==-1)80 else value.port))
}
