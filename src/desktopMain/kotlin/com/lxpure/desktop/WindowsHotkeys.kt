package com.lxpure.desktop

import com.lxpure.music.core.sync.readBoundedFile
import com.lxpure.music.core.sync.writeAtomic
import com.sun.jna.Platform
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.LPARAM
import com.sun.jna.platform.win32.WinDef.WPARAM
import com.sun.jna.platform.win32.WinUser.MSG
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString

internal enum class MediaKey(val caption:String) { PREVIOUS("上一首"), TOGGLE("播放／暂停"), NEXT("下一首") }
internal data class KeyChord(val mods:Int,val key:Int)

internal object Chords {
    fun parse(text:String):KeyChord? {
        if (text.isBlank()) return null
        val parts=text.trim().split("+").map { it.trim().uppercase(Locale.ROOT) }
        require(parts.size in 2..4 && parts.distinct().size==parts.size) { "快捷键需包含且不重复地使用 Ctrl／Alt 等修饰键。" }
        val modes=mapOf("ALT" to 0x0001, "CTRL" to 0x0002, "CONTROL" to 0x0002, "SHIFT" to 0x0004)
        val flags=parts.dropLast(1).map { requireNotNull(modes[it]){"只支持 Ctrl、Alt 和 Shift 修饰键。"} }
        require(flags.distinct().size==flags.size) { "修饰键不能重复。" }
        require(flags.any { it==1||it==2 }) { "请至少使用 Ctrl 或 Alt，避免拦截日常输入。" }
        val key=parts.last()
        val virtual=when {
            key.length==1 && key[0] in 'A'..'Z' -> key[0].code
            key.length==1 && key[0] in '0'..'9' -> key[0].code
            key.matches(Regex("F([1-9]|10|11|12)")) -> 0x70+key.drop(1).toInt()-1
            else -> mapOf("SPACE" to 32,"LEFT" to 37,"UP" to 38,"RIGHT" to 39,"DOWN" to 40,
                "HOME" to 36,"END" to 35,"PAGEUP" to 33,"PAGEDOWN" to 34,"INSERT" to 45,"DELETE" to 46)[key]
                ?:error("支持字母、数字、方向键、Space、Home/End/PageUp/PageDown/Insert/Delete 和 F1–F12。")
        }
        return KeyChord(flags.reduce(Int::or) or 0x4000,virtual)
    }
    fun normalize(map:Map<MediaKey,String>):Map<MediaKey,KeyChord> {
        val values=map.mapNotNull { (action,text) -> parse(text)?.let { action to it } }.toMap()
        require(values.values.distinct().size==values.size) { "三个动作不能使用同一个快捷键。" }
        return values
    }
}

// The worker has its own Win32 message queue. It only receives messages for explicitly
// registered combinations. Nothing hooks keyboard state or injects events into other programs.
internal class WindowsHotkeys(private val handler:(MediaKey)->Unit):AutoCloseable {
    private data class Request(val wanted:Map<MediaKey,KeyChord>,val completed:CompletableFuture<Unit>)
    private val work=ConcurrentLinkedQueue<Request>()
    private val ready=CompletableFuture<Int>()
    private val keys=mutableMapOf<MediaKey,KeyChord>()
    private val pump=thread(name="LXPureDesk Win32 hotkey queue",isDaemon=true) {
        try {
            check(Platform.isWindows()) { "自定义全局快捷键仅用于 Windows。" }
            val msg=MSG()
            User32.INSTANCE.PeekMessage(msg,null,0,0,0)
            ready.complete(Kernel32.INSTANCE.GetCurrentThreadId())
            while(User32.INSTANCE.GetMessage(msg,null,0,0)>0) {
                when(msg.message) {
                    0x0312 -> MediaKey.entries.getOrNull(msg.wParam.toInt()-100)?.let {
                        runCatching { handler(it) } // one callback cannot disrupt registration
                    }
                    0x8001 -> {
                        while(true) {
                            val request=work.poll()?:break
                            try { switch(request.wanted);request.completed.complete(Unit) }
                            catch(error:Exception) { request.completed.completeExceptionally(error) }
                        }
                    }
                }
            }
        } catch(failure:Throwable) {
            ready.completeExceptionally(failure)
        } finally {
            if(Platform.isWindows()) keys.keys.forEach { User32.INSTANCE.UnregisterHotKey(null,100+it.ordinal) }
            work.forEach { it.completed.completeExceptionally(IllegalStateException("Windows 快捷键已停止。")) }
        }
    }

    // An OS collision cannot leave a partially applied new configuration.
    private fun switch(wanted:Map<MediaKey,KeyChord>) {
        val previous=keys.toMap()
        keys.keys.forEach { User32.INSTANCE.UnregisterHotKey(null,100+it.ordinal) }
        keys.clear()
        fun register(action:MediaKey,chord:KeyChord):Boolean {
            if(!User32.INSTANCE.RegisterHotKey(null,100+action.ordinal,chord.mods,chord.key)) return false
            keys[action]=chord;return true
        }
        for ((action,chord) in wanted) if(!register(action,chord)) {
            keys.keys.forEach { User32.INSTANCE.UnregisterHotKey(null,100+it.ordinal) };keys.clear()
            val restored=previous.map { (a,c)-> register(a,c) }.all { it }
            error(if(restored) "「"+action.caption+"」已被系统或其他程序占用；原设置已保留。"
                else "快捷键已被占用；部分旧组合也无法重新注册，请检查设置。")
        }
    }
    fun configure(bindings:Map<MediaKey,String>) {
        val wanted=Chords.normalize(bindings)
        val id=ready.get(3,TimeUnit.SECONDS)
        val request=Request(wanted,CompletableFuture())
        work.add(request)
        if(User32.INSTANCE.PostThreadMessage(id,0x8001,WPARAM(0L),LPARAM(0L))==0) {
            work.remove(request)
            error("无法更新 Windows 全局快捷键。")
        }
        try { request.completed.get(3,TimeUnit.SECONDS) }
        catch(error:java.util.concurrent.ExecutionException) { throw (error.cause?:error) }
    }
    override fun close() {
        val id=runCatching { ready.get(2,TimeUnit.SECONDS) }.getOrNull()?:return
        User32.INSTANCE.PostThreadMessage(id,0x0012,WPARAM(0L),LPARAM(0L))
        pump.join(1500)
    }
}

@Serializable
private data class KeyPreferences(val previous:String="",val toggle:String="",val next:String="")
internal class HotkeyPreferences(private val file:Path) {
    fun load():Map<MediaKey,String> =
        (readBoundedFile(file,4096)?.let { Json.decodeFromString<KeyPreferences>(it.decodeToString()) }?:KeyPreferences()).let {
            mapOf(MediaKey.PREVIOUS to it.previous,MediaKey.TOGGLE to it.toggle,MediaKey.NEXT to it.next)
        }
    fun save(map:Map<MediaKey,String>) {
        Chords.normalize(map)
        val options=KeyPreferences(map[MediaKey.PREVIOUS].orEmpty(),map[MediaKey.TOGGLE].orEmpty(),map[MediaKey.NEXT].orEmpty())
        writeAtomic(file,Json.encodeToString(options).encodeToByteArray())
    }
}
