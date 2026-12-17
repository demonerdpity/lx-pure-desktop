package com.lxpure.desktop

import com.lxpure.music.domain.model.AudioQuality
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.COM.Unknown
import com.sun.jna.platform.win32.Guid.CLSID
import com.sun.jna.platform.win32.Guid.IID
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.util.concurrent.TimeUnit

internal data class DesktopQualityDecision(val quality:AudioQuality,val downgradedForMetered:Boolean)

/** Same priority decision as Android NetworkQualityAdvisor, with Windows reporting the cost. */
internal fun decideDesktopQuality(preferred:AudioQuality, enabled:Boolean, isMetered:Boolean):DesktopQualityDecision =
    if(enabled && isMetered && preferred.priority>AudioQuality.Q128K.priority)
        DesktopQualityDecision(AudioQuality.Q128K,true)
    else DesktopQualityDecision(preferred,false)

internal object DesktopNetworkCost {
    const val FIXED=0x2
    const val VARIABLE=0x4
    const val OVER_LIMIT=0x10000
    const val ROAMING=0x40000
    const val APPROACHING_LIMIT=0x80000
    internal fun metered(flags:Int)=flags and (FIXED or VARIABLE or OVER_LIMIT or ROAMING or APPROACHING_LIMIT)!=0
    @Volatile private var sampled:Pair<Long,Boolean>?=null

    /** No persistent watcher or extra network requests. Called only when resolving online audio. */
    fun currentIsMetered():Boolean {
        if(!Platform.isWindows())return false
        val now=System.nanoTime()
        sampled?.let{if(now-it.first<TimeUnit.SECONDS.toNanos(15))return it.second}
        val result=runCatching{probeWindowsCost().flags}.getOrNull()?.let(::metered)?:false
        sampled=now to result
        return result
    }

    // Microsoft netlistmgr.h, INetworkCostManager::GetCost. A null destination is the machine's default Internet cost.
    internal enum class Stage { PLATFORM, COM_INITIALIZATION, CREATE_COST_MANAGER, QUERY_CONNECTION_COST }
    internal data class Probe(val flags:Int?,val stage:Stage,val hresult:Int=0) {
        // E_NOINTERFACE or REGDB_E_CLASSNOTREG when the NLM feature is absent.
        val interfaceUnavailable get()=stage==Stage.CREATE_COST_MANAGER &&
            hresult in setOf(0x80004002.toInt(),0x80040154.toInt())
    }
    private class CostManager(pointer:Pointer):Unknown(pointer) {
        fun getDefaultCost():Probe {
            val flags=IntByReference()
            val hresult=_invokeNativeInt(3,arrayOf(pointer,flags,null))
            return Probe(flags.value.takeIf{hresult>=0},Stage.QUERY_CONNECTION_COST,hresult)
        }
    }

    internal fun probeWindowsCost():Probe {
        if(!Platform.isWindows())return Probe(null,Stage.PLATFORM)
        val ole=Ole32.INSTANCE
        val init=ole.CoInitializeEx(null,Ole32.COINIT_MULTITHREADED).toInt()
        // RPC_E_CHANGED_MODE means COM is already initialized in the existing apartment.
        if(init<0 && init!=0x80010106.toInt())return Probe(null,Stage.COM_INITIALIZATION,init)
        try {
            val objectPointer=PointerByReference()
            val result=ole.CoCreateInstance(CLSID("DCB00C01-570F-4A9B-8D69-199FDBA5723B"),null,23,
                IID("DCB00008-570F-4A9B-8D69-199FDBA5723B"),objectPointer).toInt()
            if(result<0 || objectPointer.value==null)return Probe(null,Stage.CREATE_COST_MANAGER,result)
            val manager=CostManager(objectPointer.value)
            return try {manager.getDefaultCost()} finally {manager.Release()}
        } finally {if(init>=0)ole.CoUninitialize()}
    }
}
