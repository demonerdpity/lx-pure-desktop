package com.lxpure.desktop

import com.lxpure.music.core.player.PlaybackProgress
import com.lxpure.music.core.player.PlayerState
import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.PointerByReference
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch

internal data class DesktopMediaSnapshot(
    val identity:String?,val title:String,val artist:String,val status:Int,val previous:Boolean,val next:Boolean,
    val position:Long,val duration:Long,
) {
    fun metadata()=Triple(identity,title,artist)
    fun updateKey()=listOf(identity,title,artist,status,previous,next,duration,position/5000L)
}

internal fun desktopMediaSnapshot(state:PlayerState,progress:PlaybackProgress):DesktopMediaSnapshot {
    val track=state.currentTrack
    val duration=(if(state.isBuffering)0L else progress.durationMs).coerceIn(0L,86_400_000L)
    fun clean(s:String)=s.filterNot(Char::isISOControl).take(240)
    return DesktopMediaSnapshot(track?.id,clean(track?.title.orEmpty()),clean(track?.artist.orEmpty()),when {
        track==null -> 0
        state.isBuffering -> 3
        state.isPlaying -> 2
        else -> 1
    },track!=null && state.canSkipPrevious,track!=null && state.canSkipNext,
        progress.positionMs.coerceIn(0L,duration),duration)
}

internal enum class DesktopMediaAction(val native:Int) { PLAY(1),PAUSE(2),PREVIOUS(3),NEXT(4),SEEK(5) }
internal fun desktopMediaAction(native:Int,value:Long):Pair<DesktopMediaAction,Long>? {
    val action=DesktopMediaAction.entries.find {it.native==native}?:return null
    if(action==DesktopMediaAction.SEEK && value !in 0L..86_400_000L)return null
    return action to if(action==DesktopMediaAction.SEEK)value else 0L
}

internal fun interface NativeMediaCallback:Callback { fun call(action:Int,value:Long) }
internal interface NativeSystemMediaApi:Library {
    fun lx_media_open(hwnd:Pointer,receiver:NativeMediaCallback,out:PointerByReference):Int
    fun lx_media_update(handle:Pointer,status:Int,previous:Int,next:Int,metadata:Int,title:WString,artist:WString):Int
    fun lx_media_timeline(handle:Pointer,position:Long,duration:Long):Int
    fun lx_media_verify(handle:Pointer,status:Int,title:WString):Int
    fun lx_media_close(handle:Pointer)
}

internal fun findLxMediaLibraryPath():Path? {
    val packaged=System.getProperty("compose.application.resources.dir")?.let{Path.of(it).resolve("lxmedia.dll")}
    return sequenceOf(packaged,Path.of("build","native","lxmedia.dll"))
        .filterNotNull().firstOrNull(Files::isRegularFile)
}
private fun loadMediaApi():NativeSystemMediaApi {
    val library=findLxMediaLibraryPath() ?:error("Windows 媒体组件未安装。")
    return Native.load(library.toAbsolutePath().toString(),NativeSystemMediaApi::class.java)
}
private fun Int.asHr()="0x"+toUInt().toString(16).padStart(8,'0').uppercase()
private fun Boolean.native()=if(this)1 else 0

/** HWND only for our app's media registration. A never-visible owner stays alive in the
 * tray after Compose discards the visible player window. No messages are sent to games. */
private fun hiddenOwner():Frame {
    var result:Frame?=null
    val create={
        result=Frame("轻雪音乐").also {
            it.isUndecorated=true
            it.focusableWindowState=false
            it.setSize(1,1)
            it.addNotify()
        }
    }
    if(SwingUtilities.isEventDispatchThread())create() else SwingUtilities.invokeAndWait(create)
    return checkNotNull(result)
}

internal class WindowsSystemMedia private constructor(
    private val frame:Frame,private val session:DesktopSession
):AutoCloseable {
    private val closed=AtomicBoolean(false)
    private val scope=CoroutineScope(Dispatchers.Default+SupervisorJob())
    private val worker=Executors.newSingleThreadExecutor {
        Thread(it,"LX Windows media session").also {thread->thread.isDaemon=true}
    }
    private var api:NativeSystemMediaApi?=null
    private var handle:Pointer?=null
    private var current:DesktopMediaSnapshot?=null
    private val receiver=NativeMediaCallback {action,value->
        if(!closed.get())desktopMediaAction(action,value)?.let { (chosen,arg)->
            when(chosen) {
                DesktopMediaAction.PLAY -> session.setPlayingFromSystem(true)
                DesktopMediaAction.PAUSE -> session.setPlayingFromSystem(false)
                DesktopMediaAction.PREVIOUS -> session.move(false)
                DesktopMediaAction.NEXT -> session.move(true)
                DesktopMediaAction.SEEK -> session.seek(arg)
            }
        }
    }
    init {
        val hwnd=Native.getWindowPointer(frame)
        worker.execute {
            try {
                if(!closed.get()) {
                    val library=loadMediaApi()
                    val reply=PointerByReference()
                    val hr=library.lx_media_open(hwnd,receiver,reply)
                    check(hr==0 && reply.value!=null) {"Windows 媒体会话 ${hr.asHr()}"}
                    api=library
                    handle=reply.value
                    scope.launch {
                        session.state.combine(session.progress,::desktopMediaSnapshot)
                            .distinctUntilChangedBy(DesktopMediaSnapshot::updateKey).collect {view->
                                if(!closed.get())runCatching {worker.execute {update(view)}}
                            }
                    }
                }
            } catch(error:Exception) {
                System.err.println(error.message ?: "Windows 媒体会话不可用。")
            } catch(_:LinkageError) {
                System.err.println("Windows 媒体组件无法加载。")
            }
        }
    }
    private fun update(view:DesktopMediaSnapshot) {
        val library=api?:return
        val registration=handle?:return
        if(closed.get())return
        val before=current
        val metadata=before?.metadata()!=view.metadata()
        val controls=before?.let {it.status!=view.status || it.previous!=view.previous || it.next!=view.next}?:true
        if(metadata || controls) {
            val hr=library.lx_media_update(registration,view.status,view.previous.native(),view.next.native(),
                metadata.native(),WString(view.title),WString(view.artist))
            if(hr!=0) {
                System.err.println("Windows 媒体会话更新失败 ${hr.asHr()}，不影响播放器。")
                library.lx_media_close(registration)
                handle=null
                scope.cancel()
                return
            }
        }
        if(view.duration>0 && (metadata || controls || before?.duration!=view.duration || before.position/5000!=view.position/5000)) {
            // The OS advances the timeline between updates; there is no polling and no audio processing here.
            library.lx_media_timeline(registration,view.position,view.duration)
        }
        current=view
    }
    override fun close() {
        if(!closed.compareAndSet(false,true))return
        scope.cancel()
        worker.execute {
            try {handle?.let {api?.lx_media_close(it)}}
            finally {
                handle=null
                SwingUtilities.invokeLater {frame.dispose()}
            }
        }
        worker.shutdown()
    }
    companion object {
        fun install(session:DesktopSession):WindowsSystemMedia? {
            if(!Platform.isWindows() || GraphicsEnvironment.isHeadless())return null
            return try {WindowsSystemMedia(hiddenOwner(),session)}
            catch(_:Exception) {null}
        }
    }
}

internal fun verifyWindowsSystemMedia() {
    check(Platform.isWindows() && !GraphicsEnvironment.isHeadless()){"SMTC verification requires a Windows UI session."}
    val frame=hiddenOwner()
    try {
        check(!frame.isVisible && !frame.focusableWindowState)
        val api=loadMediaApi()
        val output=PointerByReference()
        val callback=NativeMediaCallback {_,_->}
        val opened=api.lx_media_open(Native.getWindowPointer(frame),callback,output)
        check(opened==0){"Windows native SMTC did not start: ${opened.asHr()}"}
        val handle=checkNotNull(output.value)
        val title=WString("合成曲目")
        try {
            check(api.lx_media_update(handle,2,0,1,1,title,WString("合成作者"))==0)
            check(api.lx_media_verify(handle,2,title)==0)
            check(api.lx_media_timeline(handle,1100L,20000L)==0)
            check(api.lx_media_update(handle,1,0,1,0,title,WString("合成作者"))==0)
            check(api.lx_media_verify(handle,1,title)==0)
            check(api.lx_media_update(handle,0,0,0,1,WString(""),WString(""))==0)
            check(api.lx_media_verify(handle,0,WString(""))==0)
        } finally {api.lx_media_close(handle);java.lang.ref.Reference.reachabilityFence(callback)}
    } finally {SwingUtilities.invokeAndWait {frame.dispose()}}
    println("PASS real Windows media session now-playing, title, pause, clear and timeline; hidden background owner, no external audio.")
}
