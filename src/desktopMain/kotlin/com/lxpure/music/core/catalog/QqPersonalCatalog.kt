package com.lxpure.music.core.catalog

import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only documented user-requested metadata actions. No platform playback, scraping, auth guessing, or raw URL fetch. */
internal enum class QqCatalogAction(val path:String) {
    Search("/discover/search"), Daily("/discover/daily-mix"), Radio("/discover/radio"), Charts("/charts"),
    ChartDetail("/charts/detail"), PlaylistDetail("/playlists/detail")
}
internal fun interface QqCatalogTransport {
    suspend fun query(action:QqCatalogAction,request:JsonObject):JsonObject
}
internal data class CatalogSong(val track:Track,val officialPage:String)
internal data class CatalogPage(val title:String,val songs:List<CatalogSong>,val more:Boolean)
internal data class CatalogChart(val group:String,val id:Int,val name:String)
internal data class CatalogPlaylistHit(val id:Long,val name:String,val creator:String)
internal data class CatalogPlaylists(val items:List<CatalogPlaylistHit>,val more:Boolean)
internal class CatalogUnavailable(text:String):Exception(text)
internal class QqPersonalCatalog(private val wire:QqCatalogTransport) {
    suspend fun songs(query:String,page:Int=0):CatalogPage {
        val clean=query.trim()
        require(clean.length in 1..160 && clean.none(Char::isISOControl))
        val rows=call(QqCatalogAction.Search,buildJsonObject {
            put("keyword",clean);put("type","0");put("page",validPage(page))
        })
        return CatalogPage("QQ 音乐搜索",trackRows(rows,"songs"),rows.more())
    }
    /** The public personal-query contract documents search type 2 and these specific fields. */
    suspend fun playlists(query:String,page:Int=0):CatalogPlaylists {
        val clean=query.trim()
        require(clean.length in 1..160 && clean.none(Char::isISOControl))
        val rows=call(QqCatalogAction.Search,buildJsonObject {
            put("keyword",clean);put("type","2");put("page",validPage(page))
        })
        val entries=objects(rows,"playlists",100).mapNotNull { row ->
            val id=row.l("dissId")?.takeIf { it>0 }?:return@mapNotNull null
            val title=row.cleanText("dissName",120)?:return@mapNotNull null
            CatalogPlaylistHit(id,title,row.cleanText("creatorName",100).orEmpty())
        }.distinctBy(CatalogPlaylistHit::id)
        return CatalogPlaylists(entries,rows.more())
    }

    /** Account-based recommendations only when explicitly requested. */
    suspend fun daily():CatalogPage {
        val rows=call(QqCatalogAction.Daily)
        return CatalogPage("每日推荐",trackRows(rows,"songlist"),false)
    }
    suspend fun radio():CatalogPage {
        val rows=call(QqCatalogAction.Radio)
        return CatalogPage("猜你喜欢",trackRows(rows,"songlist"),false)
    }
    suspend fun charts():List<CatalogChart> {
        val data=call(QqCatalogAction.Charts)
        return objects(data,"groupList",24).flatMap { group ->
            val name=group.cleanText("groupName",80)?:return@flatMap emptyList()
            objects(group,"groupTopList",50).mapNotNull { row ->
                val id=row.i("topId")?.takeIf { it>0 }?:return@mapNotNull null
                CatalogChart(name,id,row.cleanText("topName",100)?:return@mapNotNull null)
            }
        }.distinctBy(CatalogChart::id).take(100)
    }
    suspend fun chart(id:Int,page:Int=0):CatalogPage {
        require(id>0)
        val data=call(QqCatalogAction.ChartDetail,buildJsonObject { put("topId",id);put("page",validPage(page)) })
        if(data.i("topId")!=id) throw CatalogUnavailable("QQ 音乐返回的不是请求的榜单。")
        return CatalogPage(data.cleanText("topName",120)?:"QQ 音乐榜单",trackRows(data,"trackList"),data.more())
    }
    suspend fun sharedPlaylist(input:String,page:Int=0):CatalogPage {
        val id=playlistId(input)?:throw CatalogUnavailable("请输入 QQ 音乐歌单 ID 或官方歌单链接。")
        val data=call(QqCatalogAction.PlaylistDetail,buildJsonObject { put("dissId",id);put("page",validPage(page)) })
        if(data.l("dissId")!=id) throw CatalogUnavailable("QQ 音乐返回的不是该分享歌单。")
        return CatalogPage(data.cleanText("dissName",120)?:"QQ 音乐歌单",trackRows(data,"trackList"),data.more())
    }
    private suspend fun call(action:QqCatalogAction,params:JsonObject=buildJsonObject {}):JsonObject {
        // Public QQ Music skill contract: keep common and business fields separate.
        val body=buildJsonObject { put("params",params);put("comm",buildJsonObject { put("skill_version","0.0.4") }) }
        val data=wire.query(action,body)
        if(listOf("ret","sub_ret").any { key -> data[key]?.let { it!=JsonNull && data.i(key)!=0 }==true })
            throw CatalogUnavailable("QQ 音乐没有完成请求，请检查授权、服务状态或稍后再试。")
        return data
    }
    private fun validPage(page:Int)=page.also { require(it in 0..49) }
    private fun trackRows(response:JsonObject,key:String):List<CatalogSong> =
        objects(response,key,250).mapNotNull { row ->
            val id=row.cleanText("songMid",32)?.takeIf { it.matches(Regex("[A-Za-z0-9]{1,32}")) } ?: return@mapNotNull null
            val title=row.cleanText("songName",200) ?: return@mapNotNull null
            val artist=row.cleanText("singerName",200).orEmpty()
            CatalogSong(Track("tx_"+id,title,artist,source=MusicSource.TX,songmid=id),
                "https://i2.y.qq.com/a/song/"+id)
        }.distinctBy { it.track.id }
    private fun JsonObject.cleanText(key:String,max:Int):String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
            ?.filterNot(Char::isISOControl)?.take(max)?.takeIf { it.isNotBlank() }
    private fun JsonObject.i(key:String)=(this[key] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.l(key:String)=(this[key] as? JsonPrimitive)?.longOrNull
    private fun JsonObject.more()=(this["hasMore"] as? JsonPrimitive)?.booleanOrNull ?: false
    private fun objects(parent:JsonObject,key:String,max:Int)=
        (parent[key] as? JsonArray)?.take(max)?.mapNotNull { it as? JsonObject }.orEmpty()

    companion object {
        /** Accept an explicit documented QQ share form; never follow a pasted link or suffix-match a domain. */
        fun playlistId(input:String):Long? {
            val candidate=input.trim().takeIf { it.length in 1..2048 } ?: return null
            fun id(text:String)=text.takeIf { it.matches(Regex("[1-9][0-9]{0,18}")) }?.toLongOrNull()
            id(candidate)?.let { return it }
            fun allowedLink(token:String):Long? {
                val url=token.toHttpUrlOrNull() ?: return null
                if(!url.isHttps || url.port!=443 || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
                val root=when(url.host) {
                    "i2.y.qq.com" -> listOf("a","playlist")
                    "y.qq.com" -> listOf("n","ryqq","playlist")
                    else -> return null
                }
                val parts=url.pathSegments
                return if(parts.size==root.size+1 && parts.dropLast(1)==root) id(parts.last()) else null
            }
            allowedLink(candidate)?.let { return it }
            // Paste-copy text can contain a title and an official link. Never resolve a short redirect or a foreign host.
            val tokens=Regex("https://[^\\s<>\"，。；）》]+",RegexOption.IGNORE_CASE).findAll(candidate).take(6).toList()
            return tokens.mapNotNull { allowedLink(it.value.trimEnd(')',']',',','。','；')) }.distinct().singleOrNull()
        }
    }
}
