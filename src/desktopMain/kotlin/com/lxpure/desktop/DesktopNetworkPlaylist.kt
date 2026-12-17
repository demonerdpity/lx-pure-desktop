package com.lxpure.desktop

import com.lxpure.music.core.userapi.DesktopSourceHttp
import com.lxpure.music.core.userapi.permittedSourceUri
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import kotlinx.serialization.Serializable

internal const val MAX_NETWORK_PLAYLISTS=16
internal const val MAX_NETWORK_TRACKS=200
internal const val MAX_NETWORK_PLAYLIST_BYTES=262_144
private val audioExtensions=setOf("flac","wav","mp3")
private val listExtensions=setOf("m3u","m3u8")

@Serializable
internal data class DesktopNetworkTrack(
    val address:String,val title:String,val artist:String="",val durationMs:Long=0
) {
    val id:String get()="https_"+networkId(address)
    fun asTrack(album:String)=Track(id,title,artist,album,MusicSource.HTTPS,durationMs=durationMs)
}
@Serializable
internal data class DesktopNetworkPlaylist(
    val id:String,val title:String,val origin:String,val rows:List<DesktopNetworkTrack>,val loadLyrics:Boolean=false
) {
    fun valid():DesktopNetworkPlaylist? {
        val base=networkAddress(origin)?:return null
        if(id!="httpslist_"+networkId(base.toASCIIString()) || !title.validNetworkText(100))return null
        val validRows=rows.filter { track ->
            val address=networkAddress(track.address,base.host.lowercase(Locale.ROOT))
            address!=null && address.extension() in audioExtensions && track.title.validNetworkText(160) &&
                (track.artist.isEmpty() || track.artist.validNetworkText(160)) && track.durationMs in 0L..86_400_000L
        }.distinctBy(DesktopNetworkTrack::id).take(MAX_NETWORK_TRACKS)
        if(validRows.isEmpty())return null
        return copy(rows=validRows)
    }
    fun tracks()=rows.map{it.asTrack(title)}
}
internal data class DesktopNetworkPlaylistProposal(val playlist:DesktopNetworkPlaylist,val skipped:Int)

private fun String.validNetworkText(max:Int)=isNotBlank() && length<=max && none(Char::isISOControl)
private fun URI.extension()=path.orEmpty().substringAfterLast('/').substringAfterLast('.',"").lowercase(Locale.ROOT)
private fun networkId(input:String)=MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
    .take(12).joinToString("") { "%02x".format(it.toInt() and 255) }

internal fun networkAddress(input:String,restrictedToHost:String?=null):URI? {
    if(input.length !in 1..2048 || input.any(Char::isISOControl) || '\\' in input)return null
    val parsed=runCatching {URI(input)}.getOrNull()?:return null
    val host=parsed.host?.lowercase(Locale.ROOT)?:return null
    if(restrictedToHost!=null && host!=restrictedToHost)return null
    // Do not store tokenized links or forward credentials to a secondary document.
    if(parsed.rawQuery!=null)return null
    return permittedSourceUri(parsed.toASCIIString(),setOf(host))
}

internal fun lyricSidecarFor(address:URI,translated:Boolean=false):URI? {
    val safe=networkAddress(address.toASCIIString())?:return null
    val rawPath=safe.rawPath.orEmpty().substringBeforeLast('.', "")
    if(rawPath.isBlank())return null
    val suffix=if(translated)".tr.lrc" else ".lrc"
    return networkAddress("https://"+safe.host+rawPath+suffix,safe.host.lowercase(Locale.ROOT))
}

internal suspend fun previewNetworkPlaylist(
    address:String,read:suspend (String)->String={DesktopSourceHttp.readUserPlaylist(it)}
):DesktopNetworkPlaylistProposal {
    val base=networkAddress(address.trim())?:error("请输入不含账号、令牌或特殊端口的公网 HTTPS 地址。")
    val extension=base.extension()
    require(extension in audioExtensions || extension in listExtensions) {
        "只支持 HTTPS M3U、M3U8 歌单以及 FLAC、WAV、MP3 音频。"
    }
    if(extension in audioExtensions) return parseNetworkPlaylist(base,base.toASCIIString())
    val text=read(base.toASCIIString())
    return parseNetworkPlaylist(base,text)
}

/** Standard file playlists, not HLS. Referenced media is never fetched during preview. */
internal fun parseNetworkPlaylist(base:URI,raw:String):DesktopNetworkPlaylistProposal {
    val origin=networkAddress(base.toASCIIString())?:error("网络歌单地址无效。")
    require(raw.toByteArray().size in 1..MAX_NETWORK_PLAYLIST_BYTES && '\u0000' !in raw){"网络歌单过大或不是 UTF-8 文本。"}
    val lines=raw.removePrefix("\uFEFF").lineSequence().map(String::trim).toList()
    require(lines.none {it.startsWith("#EXT-X-",ignoreCase=true)}){"此链接是 HLS 串流，不是可导入的 M3U 歌单。"}
    require(lines.none {it.startsWith('<')}){"此链接返回的是网页，不是 M3U 歌单。"}
    val title=origin.path.orEmpty().substringAfterLast('/').substringBeforeLast('.')
        .filterNot(Char::isISOControl).trim().take(100).ifBlank{"网络歌单"}
    var metadata:Pair<Long,String>?=null
    val rows=linkedMapOf<String,DesktopNetworkTrack>()
    var skipped=0
    var entries=0
    val host=origin.host.lowercase(Locale.ROOT)
    for(line in lines) {
        if(line.startsWith("#EXTINF:",ignoreCase=true)) {
            val info=line.substringAfter(':')
            val seconds=info.substringBefore(',').trim().toLongOrNull()?.takeIf{it in 0..86_400}?:0
            metadata=seconds*1000L to info.substringAfter(',',"").trim()
            continue
        }
        if(line.isBlank()||line.startsWith('#'))continue
        require(++entries<=1000){"网络歌单超过安全读取上限。"}
        val details=metadata.also{metadata=null}
        val resolved=if(line.length<=2048 && line.none(Char::isISOControl) && '\\' !in line && !line.startsWith("//"))
            runCatching{origin.resolve(URI(line))}.getOrNull()?.toASCIIString()?.let{networkAddress(it,host)}
            else null
        if(resolved==null || resolved.extension() !in audioExtensions){skipped++;continue}
        val url=resolved.toASCIIString()
        if(url in rows){skipped++;continue}
        require(rows.size<MAX_NETWORK_TRACKS){"每个网络歌单最多导入 $MAX_NETWORK_TRACKS 首。"}
        val label=details?.second.orEmpty()
        fun clean(raw:String)=raw.filterNot(Char::isISOControl).trim().take(160)
        val name=clean(label.substringAfter(" - ",label)).ifBlank{
            clean(resolved.path.substringAfterLast('/').substringBeforeLast('.')).ifBlank{"网络音频"}
        }
        val artist=if(" - " in label)clean(label.substringBefore(" - ")) else ""
        rows[url]=DesktopNetworkTrack(url,name,artist,details?.first?:0)
    }
    require(rows.isNotEmpty()){"未找到同域名且受支持的 HTTPS 音频。"}
    val playlist=DesktopNetworkPlaylist("httpslist_"+networkId(origin.toASCIIString()),title,origin.toASCIIString(),rows.values.toList())
    return DesktopNetworkPlaylistProposal(playlist,skipped)
}
