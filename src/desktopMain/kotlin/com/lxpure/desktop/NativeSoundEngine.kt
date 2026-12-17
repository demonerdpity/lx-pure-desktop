package com.lxpure.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Platform
import com.sun.jna.WString
import com.sun.jna.ptr.LongByReference
import com.lxpure.music.core.userapi.DesktopAudioRanges
import com.lxpure.music.core.userapi.NativeReadAt
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.absolutePathString

internal interface NativeAudioApi: Library {
    fun lx_audio_abi(): Int
    fun lx_audio_supports_vorbis():Int
    fun lx_audio_supports_opus():Int
    fun lx_audio_new(silent: Int): Pointer?
    fun lx_audio_free(audio: Pointer)
    fun lx_audio_open(audio: Pointer, path: String): Int
    fun lx_audio_open_w(audio: Pointer, path: WString): Int
    fun lx_audio_open_range(audio:Pointer,format:Int,length:Long,read:NativeReadAt,user:Pointer?):Int
    fun lx_audio_queue_path(audio:Pointer,path:String,duration:LongByReference):Int
    fun lx_audio_queue_path_w(audio:Pointer,path:WString,duration:LongByReference):Int
    fun lx_audio_prepare_next_range(audio:Pointer,format:Int,length:Long,read:NativeReadAt,
        user:Pointer?,duration:LongByReference):Int
    fun lx_audio_commit_next_range(audio:Pointer,lane:Int):Int
    fun lx_audio_drop_inactive_lane(audio:Pointer):Int
    fun lx_audio_active_lane(audio:Pointer):Int
    fun lx_audio_cancel_queue(audio:Pointer):Int
    fun lx_audio_unload(audio: Pointer)
    fun lx_audio_play(audio: Pointer): Int
    fun lx_audio_pause(audio: Pointer): Int
    fun lx_audio_rate(audio: Pointer): Int
    fun lx_audio_channels(audio: Pointer): Int
    fun lx_audio_length(audio: Pointer): Long
    fun lx_audio_position(audio: Pointer): Long
    fun lx_audio_seek(audio: Pointer, ms: Long): Int
    fun lx_audio_ended(audio: Pointer): Int
    fun lx_audio_output_rerouted(audio:Pointer):Int
    fun lx_audio_volume(audio: Pointer, v: Float)
}

internal object DesktopAudioRuntime {
    val library:NativeAudioApi by lazy {
        val library = System.mapLibraryName("lxaudio")
        val fromPackage = System.getProperty("compose.application.resources.dir")
            ?.let { Path.of(it).resolve(library) }
        val fromBuild = Path.of("build","native",library)
        val file = sequenceOf(fromPackage,fromBuild).filterNotNull().firstOrNull { Files.isRegularFile(it) }
            ?: error("找不到本机音频组件")
        Native.load(file.absolutePathString(),NativeAudioApi::class.java,
            mapOf(Library.OPTION_STRING_ENCODING to "UTF-8")).also { require(it.lx_audio_abi()==1) }
    }
    val supportsVorbis:Boolean by lazy {runCatching{library.lx_audio_supports_vorbis()==1}.getOrDefault(false)}
    val supportsOpus:Boolean by lazy {runCatching{library.lx_audio_supports_opus()==1}.getOrDefault(false)}
}

internal class NativeSoundEngine(private val silent:Boolean):AutoCloseable {
    private val api get()=DesktopAudioRuntime.library
    private var pointer: Pointer?=null
    private var retainedReader:NativeReadAt?=null
    private val retainedLanes=mutableMapOf<Int,NativeReadAt>()
    private fun current() = pointer ?: (api.lx_audio_new(if(silent)1 else 0)
        ?: error("找不到可用的本机输出设备")).also { pointer=it }
    @Synchronized fun open(path: Path): Long {
        require(Files.isRegularFile(path)) { "音频文件不存在" }
        unload()
        val item=current()
        val code = if(Platform.isWindows()) api.lx_audio_open_w(item,WString(path.absolutePathString()))
            else api.lx_audio_open(item,path.absolutePathString())
        check(code==0) { "无法打开音频（当前验证 WAV / MP3 / FLAC）" }
        return api.lx_audio_length(item)
    }
    @Synchronized fun openRange(transport:DesktopAudioRanges):Long {
        unload()
        val item=current()
        retainedReader=transport.callback
        check(api.lx_audio_open_range(item,transport.format,transport.length,transport.callback,null)==0) { "无法打开分段音频。" }
        val lane=api.lx_audio_active_lane(item)
        if(lane>=0) {
            retainedLanes[lane]=transport.callback
            retainedReader=null
        }
        return api.lx_audio_length(item)
    }
    internal data class QueuedLane(val lane:Int,val duration:Long)
    @Synchronized fun queueLocal(path:Path):QueuedLane? {
        if(!Files.isRegularFile(path))return null
        val item=pointer?:return null
        val duration=LongByReference()
        val lane=if(Platform.isWindows())api.lx_audio_queue_path_w(item,WString(path.absolutePathString()),duration)
            else api.lx_audio_queue_path(item,path.absolutePathString(),duration)
        return if(lane in 0..1 && duration.value>0)QueuedLane(lane,duration.value) else null
    }
    @Synchronized fun prepareRange(transport:DesktopAudioRanges):QueuedLane? {
        val item=pointer?:return null
        val duration=LongByReference()
        val callback=transport.callback
        val lane=api.lx_audio_prepare_next_range(item,transport.format,transport.length,callback,null,duration)
        if(lane<0)return null
        retainedLanes[lane]=callback
        return if(duration.value>0)QueuedLane(lane,duration.value) else {
            dropInactiveLane();null
        }
    }
    @Synchronized fun commitRange(lane:QueuedLane):Boolean {
        val item=pointer?:return false
        return api.lx_audio_commit_next_range(item,lane.lane)==lane.lane
    }
    @Synchronized fun discardRangePreparation(lane:QueuedLane,callback:NativeReadAt) {
        val item=pointer?:return
        if(api.lx_audio_active_lane(item)==lane.lane || retainedLanes[lane.lane]!==callback)return
        val dropped=api.lx_audio_drop_inactive_lane(item)
        if(dropped>=0)retainedLanes.remove(dropped)
    }
    @Synchronized fun activeLane():Int = pointer?.let(api::lx_audio_active_lane)?:-1
    @Synchronized fun dropInactiveLane() {
        val lane=pointer?.let(api::lx_audio_drop_inactive_lane)?:-1
        if(lane>=0)retainedLanes.remove(lane)
    }
    @Synchronized fun cancelQueue():Boolean {
        val item=pointer?:return false
        return api.lx_audio_cancel_queue(item)!=0
    }
    @Synchronized fun unload() {
        pointer?.let(api::lx_audio_unload)
        retainedReader=null
        retainedLanes.clear()
    }
    @Synchronized fun play() = check(api.lx_audio_play(current())==0) { "无法播放音频" }
    @Synchronized fun pause() { pointer?.let(api::lx_audio_pause) }
    @Synchronized fun seek(ms: Long) = check(api.lx_audio_seek(current(),ms.coerceAtLeast(0))==0) { "无法跳转音频" }
    @Synchronized fun position(): Long=pointer?.let(api::lx_audio_position)?:0
    @Synchronized fun rate(): Int=pointer?.let(api::lx_audio_rate)?:0
    @Synchronized fun ended(): Boolean=pointer?.let { api.lx_audio_ended(it)!=0 }?:false
    @Synchronized fun needsOutputPause():Boolean=pointer?.let {api.lx_audio_output_rerouted(it)!=0}?:false
    @Synchronized fun volume(value: Float) { pointer?.let { api.lx_audio_volume(it,value.coerceIn(0f,1f)) } }
    @Synchronized override fun close() {
        val p=pointer
        pointer=null
        if(p!=null) api.lx_audio_free(p)
        retainedReader=null
        retainedLanes.clear()
    }
}
