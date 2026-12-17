package com.lxpure.music.core.catalog

import com.lxpure.music.domain.model.MusicSource
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class RecognizedPlaylistShare(val site:MusicSource,val page:String,val qqId:Long?=null,val remoteId:String?=qqId?.toString())
internal data class OfficialDiscoverPage(val site:MusicSource,val name:String,val page:String)

// Fixed public web entries, not reverse-engineered catalogue endpoints. System browser, only when clicked.
internal val officialDiscoverPages=listOf(
    OfficialDiscoverPage(MusicSource.WY,"网易云 · 发现音乐","https://music.163.com/#/discover/playlist"),
    OfficialDiscoverPage(MusicSource.TX,"QQ 音乐 · 排行榜","https://y.qq.com/n/ryqq/toplist/4"),
    OfficialDiscoverPage(MusicSource.KW,"酷我 · 排行榜","https://m.kuwo.cn/newh5app/ranklist"),
    OfficialDiscoverPage(MusicSource.KG,"酷狗 · 排行榜","https://www.kugou.com/yy/rank/home/1-8888.html"),
    OfficialDiscoverPage(MusicSource.SODA,"汽水音乐 · 官网","https://qishui.douyin.com/")
)
private val numericId=Regex("[1-9][0-9]{0,18}")
private fun String.asPlaylistId()=takeIf(numericId::matches)?.takeIf{it.toLongOrNull()!=null}
private fun HttpUrl.numericalParameter(key:String):String? =
    queryParameterValues(key).singleOrNull()?.asPlaylistId()
private val shareToken=Regex("https?://[^\\s<>\"'，。；）》]+",RegexOption.IGNORE_CASE)
internal fun playlistShareTokens(raw:String):List<String> {
    val input=raw.trim().takeIf{it.length in 1..2048}?:return emptyList()
    val all=shareToken.findAll(input).take(9).map{it.value.trimEnd(')',']',',')}.toList()
    return if(all.size in 1..8) all.distinct() else emptyList()
}

/** Read only paste text and construct canonical official links. Never resolve arbitrary short URL redirects. */
internal fun recognizePlaylistShare(raw:String):RecognizedPlaylistShare? {
    return playlistShareTokens(raw).mapNotNull { hit ->
        val url=hit.toHttpUrlOrNull()?:return@mapNotNull null
        if(!url.isHttps || url.port!=443 || url.username.isNotEmpty() || url.password.isNotEmpty())
            return@mapNotNull null
        when(url.host) {
            "i2.y.qq.com","y.qq.com" -> {
                val path=url.pathSegments
                val pathId=if(path.size>=2 && path[path.lastIndex-1].lowercase() in setOf("playlist","playsquare"))
                    path.last().removeSuffix(".html").asPlaylistId() else null
                val qqAppShare=url.host=="i2.y.qq.com" &&
                    url.encodedPath=="/n3/other/pages/details/playlist.html"
                val queryIds=if(qqAppShare || path.any {it.lowercase() in setOf("playlist","playsquare")})
                    listOf("id","tid","disstid").mapNotNull(url::numericalParameter) else emptyList()
                val id=(listOfNotNull(pathId)+queryIds).distinct().singleOrNull()?.toLongOrNull()
                    ?:return@mapNotNull null
                RecognizedPlaylistShare(MusicSource.TX,"https://i2.y.qq.com/a/playlist/$id",id)
            }
            "music.163.com","y.music.163.com" -> {
                val id=when(url.encodedPath) {
                    "/playlist","/m/playlist" -> url.numericalParameter("id")
                    "/" -> url.fragment?.takeIf {it.startsWith("/playlist?") }
                        ?.let { ("https://music.163.com"+it).toHttpUrlOrNull()?.numericalParameter("id") }
                    else -> null
                }?:return@mapNotNull null
                RecognizedPlaylistShare(MusicSource.WY,"https://music.163.com/#/playlist?id=$id",remoteId=id)
            }
            "www.kuwo.cn","kuwo.cn","m.kuwo.cn" -> {
                val path=url.pathSegments.filter(String::isNotEmpty)
                val publicPaths=setOf(listOf("playlist"),listOf("playlist_detail"),
                    listOf("newh5app","playlist_detail"),listOf("h5app","playlist"))
                val knownPage=path in publicPaths
                val pathId=path.takeIf{it.dropLast(1) in publicPaths}?.last()?.asPlaylistId()
                val queryKeys=listOf("id","pid")
                if((knownPage || pathId!=null) && queryKeys.any{
                    it in url.queryParameterNames && url.numericalParameter(it)==null
                })return@mapNotNull null
                val queryIds=if(knownPage || pathId!=null)queryKeys.mapNotNull(url::numericalParameter) else emptyList()
                val id=(listOfNotNull(pathId)+queryIds).distinct().singleOrNull()?:return@mapNotNull null
                RecognizedPlaylistShare(MusicSource.KW,"https://www.kuwo.cn/playlist_detail/$id",remoteId=id)
            }
            else -> null
        }
    }.distinct().singleOrNull()
}
