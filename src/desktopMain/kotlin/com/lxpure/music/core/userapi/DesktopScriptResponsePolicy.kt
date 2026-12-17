package com.lxpure.music.core.userapi

import java.net.URI
import java.util.Base64
import java.util.Locale
import kotlinx.serialization.json.*
import okhttp3.MediaType

internal fun desktopSourceResponseBody(bytes:ByteArray,mime:MediaType?,binary:Boolean):JsonElement {
    if(binary)return JsonPrimitive(Base64.getEncoder().encodeToString(bytes))
    val charset=runCatching {mime?.charset(Charsets.UTF_8)}.getOrNull() ?: Charsets.UTF_8
    val text=String(bytes,charset).removePrefix("\uFEFF")
    val trimmed=text.trimStart()
    if(mime?.subtype.orEmpty().contains("json",true) || trimmed.startsWith('{') || trimmed.startsWith('['))
        return runCatching{Json.parseToJsonElement(text).takeIf{strictDesktopJson(it,0)}}
            .getOrNull() ?: JsonPrimitive(text)
    return JsonPrimitive(text)
}

private val jsonNumber=Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")
private fun strictDesktopJson(node:JsonElement,depth:Int):Boolean {
    if(depth>64)return false
    return when(node) {
        is JsonObject -> node.values.all { strictDesktopJson(it,depth+1) }
        is JsonArray -> node.all { strictDesktopJson(it,depth+1) }
        is JsonNull -> true
        is JsonPrimitive -> node.isString || node.content in setOf("true","false") || jsonNumber.matches(node.content)
    }
}

/** Temporary to one authorized script session. Never mint/store tokens, adopt system
 * cookies, accept redirects for script credentials, or introduce a mobile identity. */
internal class DesktopScriptOriginTokens {
    private val tokens=linkedMapOf<String,MutableSet<String>>()
    private fun origin(url:URI):String?=
        url.host?.lowercase(Locale.ROOT)?.takeIf{url.scheme.equals("https",true) && url.port in setOf(-1,443)}
    private fun tokenIn(obj:JsonObject?)=(obj?.get("token") as? JsonPrimitive)?.takeIf{it.isString}?.content
    fun observe(url:URI,response:JsonObject) {
        val issuer=origin(url)?:return
        val status=(response["statusCode"] as? JsonPrimitive)?.intOrNull?:return
        if(status !in 200..299)return
        val effective=(response["finalUrl"] as? JsonPrimitive)?.contentOrNull?.let{runCatching{URI(it)}.getOrNull()}
            ?:return
        if(origin(effective)!=issuer)return
        val body=response["body"] as? JsonObject?:return
        val token=(tokenIn(body["data"] as? JsonObject)?:tokenIn(body))
            ?.takeIf{it.length in 8..1024 && it.all{c->c.code in 33..126}}
            ?:return
        if(tokens.size>=8 && issuer !in tokens)return
        val target=tokens.getOrPut(issuer){linkedSetOf()}
        if(target.size>=4)target.remove(target.first())
        target.add(token)
    }
    fun authorize(url:URI,options:JsonObject):JsonObject {
        val target=origin(url)
        val src=options["headers"] as? JsonObject
        val headers=linkedMapOf<String,JsonElement>()
        var accepted=false
        for((key,value) in src.orEmpty().entries.take(18)) {
            val actual=(value as? JsonPrimitive)?.contentOrNull?:continue
            val lower=key.lowercase(Locale.ROOT)
            if(lower=="x-client" || lower=="x-license")continue
            if(lower=="x-token") {
                if(target!=null && actual in tokens[target].orEmpty()) {
                    headers["X-Token"]=value
                    accepted=true
                }
            } else if(tokens.none{(origin,known)->origin!=target &&
                    known.any { actual==it || actual=="Bearer $it" }}) headers[key]=value
        }
        return JsonObject((options-"verifiedSourceToken")+mapOf(
            "headers" to JsonObject(headers),"verifiedSourceToken" to JsonPrimitive(accepted)))
    }
}
