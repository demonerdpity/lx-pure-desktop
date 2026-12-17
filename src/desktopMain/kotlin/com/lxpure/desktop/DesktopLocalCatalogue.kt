package com.lxpure.desktop

import com.lxpure.music.core.sync.readBoundedFile
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import com.sun.jna.Platform
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.time.LocalDate
import kotlin.io.path.extension
import kotlin.io.path.nameWithoutExtension
import kotlin.random.Random
import kotlinx.serialization.Serializable

internal const val MAX_LOCAL_PLAYLISTS=24
internal const val MAX_LOCAL_PLAYLIST_TRACKS=500
private const val MAX_LOCAL_PLAYLIST_BYTES=196_608L
private val reservedNames=Regex("(?i)(?:CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?")
private val localTrackId=Regex("local_[0-9a-f]{20}")

@Serializable
internal data class DesktopLocalPlaylist(val id:String,val title:String,val trackIds:List<String>,
    val publicTracks:List<Track> = emptyList(),val artwork:String?=null) {
    val isPrivateCatalogue:Boolean get()=publicTracks.isNotEmpty()
    fun valid():DesktopLocalPlaylist? {
        if(title.isBlank() || title.length>100 || title.any(Char::isISOControl)) return null
        if(id.matches(Regex("soda_(?:chart_)?[1-9][0-9]{0,18}"))) {
            if(publicTracks.isEmpty() || publicTracks.size>MAX_LOCAL_PLAYLIST_TRACKS ||
                publicTracks.map(Track::id)!=trackIds || trackIds.toSet().size!=trackIds.size ||
                publicTracks.any {it.source!=MusicSource.SODA || it.isLocal || it.localUri!=null ||
                    !it.id.matches(Regex("soda_[1-9][0-9]{0,18}")) || it.id!="soda_"+it.songmid ||
                    it.title.isBlank() || it.title.length>512})return null
            return this
        }
        if(!id.matches(Regex("m3u_[0-9a-f]{24}")) || publicTracks.isNotEmpty())return null
        val rows=trackIds.filter(localTrackId::matches).distinct().take(MAX_LOCAL_PLAYLIST_TRACKS)
        return if(rows.isNotEmpty()) copy(trackIds=rows) else null
    }
}
internal data class LocalPlaylistProposal(val playlist:DesktopLocalPlaylist,val songs:List<Track>,val skipped:Int)

private fun Path.directAttributes():BasicFileAttributes =
    Files.readAttributes(this,BasicFileAttributes::class.java,NOFOLLOW_LINKS)
private fun BasicFileAttributes.ordinaryDirectory()=isDirectory && !isSymbolicLink && !isOther
private fun BasicFileAttributes.ordinaryFile()=isRegularFile && !isSymbolicLink && !isOther

// Do not compare the user's path string to toRealPath: Windows can lawfully expand 8.3
// names. Inspect each component before traversing it instead, including junctions/reparse points.
private fun checkDirectDirectory(directory:Path,localDriveOnly:Boolean):Path {
    val absolute=directory.toAbsolutePath().normalize()
    var current=requireNotNull(absolute.root)
    require(!localDriveOnly || !current.toString().startsWith("\\\\")) {"不支持网络共享目录。"}
    if(localDriveOnly && Platform.isWindows()) {
        val type=Kernel32.INSTANCE.GetDriveType(current.toString())
        require(type in setOf(WinBase.DRIVE_FIXED,WinBase.DRIVE_REMOVABLE,WinBase.DRIVE_CDROM,WinBase.DRIVE_RAMDISK)) {
            "请选择本机磁盘，不支持映射的网络盘。"
        }
    }
    for(segment in absolute) {
        current=current.resolve(segment)
        require(current.directAttributes().ordinaryDirectory()) {"不能通过目录链接读取本机歌单。"}
    }
    return current.toRealPath(NOFOLLOW_LINKS)
}

internal fun directLocalAudioPath(selection:Path):Path {
    val input=selection.toAbsolutePath().normalize()
    val verified=checkDirectDirectory(requireNotNull(input.parent),localDriveOnly=false).resolve(input.fileName)
    require(verified.directAttributes().ordinaryFile()) {"本地文件不再可用。"}
    return verified.toRealPath(NOFOLLOW_LINKS)
}

/** This is a local file selection, never an M3U/HLS HTTP client or a network/disk crawler. */
internal fun readLocalPlaylist(selection:Path):LocalPlaylistProposal {
    val input=selection.toAbsolutePath().normalize()
    require(input.extension.lowercase() in setOf("m3u","m3u8")) {"请选择 .m3u 或 .m3u8 文件。"}
    val root=checkDirectDirectory(requireNotNull(input.parent),localDriveOnly=true)
    val path=root.resolve(input.fileName)
    require(path.directAttributes().ordinaryFile()) {"请选择本机普通歌单文件，而不是网络位置或链接。"}
    val bytes=readBoundedFile(path,MAX_LOCAL_PLAYLIST_BYTES) ?: error("找不到该歌单文件。")
    val text=try { bytes.decodeToString(throwOnInvalidSequence=true).removePrefix("\uFEFF") }
        catch(_:Exception) { error("歌单不是 UTF-8 编码，请先导出为 UTF-8 M3U8。") }
    val entries=text.lineSequence().map(String::trim).filter { it.isNotEmpty() && !it.startsWith('#') }.take(1_501).toList()
    require(entries.size<=1500) {"歌单条目超过本机导入上限。"}
    val tracks=linkedMapOf<String,Track>()
    var skipped=0
    for(line in entries) {
        val relative=line.replace('\\','/').split('/')
        val valid=line.length<=1000 && line.none { it.isISOControl() || it in ":<>\"|?*" } &&
            relative.size in 1..12 && relative.all {
                it.isNotBlank() && it!="." && it!=".." && !it.endsWith('.') && !it.endsWith(' ') &&
                    !reservedNames.matches(it) && it.none { ch -> ch in "\u00b9\u00b2\u00b3" }
            }
        if(!valid) { skipped++;continue }
        val item=runCatching {
            var parent=root
            for(dir in relative.dropLast(1)) {
                parent=parent.resolve(dir)
                if(!parent.directAttributes().ordinaryDirectory()) return@runCatching null
            }
            val candidate=parent.resolve(relative.last())
            if(!candidate.directAttributes().ordinaryFile()) null
            else LocalMusicReader.track(candidate.toRealPath(NOFOLLOW_LINKS))
        }.getOrNull()
        if(item==null || item.id in tracks){skipped++;continue}
        require(tracks.size<MAX_LOCAL_PLAYLIST_TRACKS) {"本地歌单最多导入 $MAX_LOCAL_PLAYLIST_TRACKS 首，未修改音乐库。"}
        tracks[item.id]=item
    }
    require(tracks.isNotEmpty()) {"没有可读取的本机曲目。请使用歌单同目录或子目录内的相对音频路径。"}
    val title=path.nameWithoutExtension.filterNot(Char::isISOControl).trim().take(100).ifBlank {"本地歌单"}
    val ids=tracks.keys.toList()
    val id=MessageDigest.getInstance("SHA-256").digest((title+"\n"+ids.joinToString("\n")).encodeToByteArray())
        .take(12).joinToString(""){"%02x".format(it.toInt() and 255)}
    return LocalPlaylistProposal(DesktopLocalPlaylist("m3u_"+id,title,ids),tracks.values.toList(),skipped)
}

internal data class LocalDiscoverySection(val label:String,val detail:String,val tracks:List<Track>)
/** Pure, date-stable discovery over music already available in the user's library; zero network. */
internal fun desktopLocalDiscovery(
    local:List<Track>,recent:List<Track>,liked:List<Track>,cloud:List<Track>,today:LocalDate
):List<LocalDiscoverySection> {
    val shared=cloud.filterNot(Track::isLocal).distinctBy(Track::id)
    val own=local.filter { it.source==MusicSource.LOCAL }.distinctBy(Track::id)
    val all=(own+shared).distinctBy(Track::id).sortedBy(Track::id)
    return listOf(
        LocalDiscoverySection("今日混音","从已有本机与同步歌单选取，不是平台推荐",
            all.shuffled(Random(today.toEpochDay())).take(30)),
        LocalDiscoverySection("最近听过","由本机播放记录整理",recent.distinctBy(Track::id).take(30)),
        LocalDiscoverySection("我的收藏","本地收藏与已同步收藏",liked.distinctBy(Track::id).take(30)),
        LocalDiscoverySection("来自同步歌单","不查询第三方曲库",shared.take(30))
    ).filter { it.tracks.isNotEmpty() }
}
