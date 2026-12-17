package com.lxpure.desktop

import com.lxpure.music.core.catalog.MobileShareResolver
import com.lxpure.music.core.musicsdk.MobilePlaylistDetail
import com.lxpure.music.core.musicsdk.MobilePublicCatalogue
import com.lxpure.music.core.sync.DesktopLxLedger
import com.lxpure.music.core.sync.LxBackupList
import com.lxpure.music.core.sync.LxBackupPreview
import com.lxpure.music.core.sync.toLxTrack
import com.lxpure.music.domain.model.MusicSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun readMobileSharedPlaylist(raw:String,catalogue:MobilePublicCatalogue,
    shareResolver:MobileShareResolver=MobileShareResolver()):MobilePlaylistDetail {
    val recognized=shareResolver.resolve(raw)?:error("没有识别到唯一可导入的公开歌单。请粘贴一个平台的分享链接。")
    val id=recognized.remoteId?:error("这一平台还没有可直接读取的歌单接口。")
    return catalogue.getPlaylistDetail(recognized.site,id)
}

internal suspend fun saveMobileSharedPlaylist(ledger:DesktopLxLedger,detail:MobilePlaylistDetail,
    chart:Boolean=false):String?=withContext(Dispatchers.IO) {
    require(!detail.hasMore) {"曲目未完整读取，未导入歌单。"}
    val songs=detail.tracks.map { toLxTrack(it)?:error("歌单包含不能安全保存的曲目，未导入内容。") }
    require(songs.isNotEmpty()) {"这份歌单没有可公开读取的曲目。"}
    val platform=if(detail.playlist.source==MusicSource.TX)"qq" else detail.playlist.source.code
    val tag=if(chart)platform+"_chart_" else platform+"_"
    ledger.importBackup(LxBackupPreview(listOf(LxBackupList(
        tag+detail.playlist.id,detail.playlist.name,songs)),0)).created.firstOrNull()
}
