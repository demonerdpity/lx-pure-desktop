package com.lxpure.desktop

import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.COM.Unknown
import com.sun.jna.platform.win32.Guid.CLSID
import com.sun.jna.platform.win32.Guid.IID
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.security.MessageDigest

/** Read-only platform information, never a remote probe. Device identity is in-memory only. */
internal interface DesktopConnectivity {
    fun hasInternet():Boolean?
    fun outputFingerprint():String?
}
internal object WindowsDesktopConnectivity:DesktopConnectivity {
    private const val CLSCTX_ALL=23
    private const val CONNECTED_TO_INTERNET=0x440
    private const val NETWORK_CLASS="DCB00C01-570F-4A9B-8D69-199FDBA5723B"
    private const val NETWORK_INTERFACE="DCB00000-570F-4A9B-8D69-199FDBA5723B"
    private const val OUTPUT_CLASS="BCDE0395-E52F-467C-8E3D-C4579291692E"
    private const val OUTPUT_INTERFACE="A95664D2-9614-4F35-A746-DE8DB63617E6"

    private class ComObject(pointer:Pointer):Unknown(pointer) {
        fun call(slot:Int,vararg args:Any?):Int=_invokeNativeInt(slot,arrayOf(pointer,*args))
    }
    private inline fun <T> withComClass(clsid:String,iid:String,work:(ComObject)->T?):T? {
        if(!Platform.isWindows())return null
        val ole=Ole32.INSTANCE
        val init=ole.CoInitializeEx(null,Ole32.COINIT_MULTITHREADED).toInt()
        if(init<0 && init!=0x80010106.toInt())return null
        try {
            val pointer=PointerByReference()
            val hr=ole.CoCreateInstance(CLSID(clsid),null,CLSCTX_ALL,IID(iid),pointer).toInt()
            if(hr<0 || pointer.value==null)return null
            val obj=ComObject(pointer.value)
            return try {work(obj)} finally {obj.Release()}
        } finally {if(init>=0)ole.CoUninitialize()}
    }
    override fun hasInternet():Boolean?=runCatching {
        withComClass(NETWORK_CLASS,NETWORK_INTERFACE) {network->
            // INetworkListManager is IDispatch-based; GetConnectivity is slot 13.
            val state=IntByReference()
            if(network.call(13,state)<0)null else state.value and CONNECTED_TO_INTERNET!=0
        }
    }.getOrNull()
    override fun outputFingerprint():String?=runCatching {
        withComClass(OUTPUT_CLASS,OUTPUT_INTERFACE) {enumerator->
            val devices=ArrayList<String>()
            // Require both possible playback roles to remain unchanged. Unknown means no auto-resume.
            for(role in listOf(0,1)) {
                val result=PointerByReference()
                // IMMDeviceEnumerator::GetDefaultAudioEndpoint(eRender, role, ...).
                if(enumerator.call(4,0,role,result)<0 || result.value==null)return@withComClass null
                val device=ComObject(result.value)
                try {
                    val address=PointerByReference()
                    // IMMDevice::GetId, allocated by the COM task allocator.
                    if(device.call(5,address)<0 || address.value==null)return@withComClass null
                    try {
                        val id=address.value.getWideString(0)
                        if(id.length !in 1..4096)return@withComClass null
                        devices+=id
                    } finally {Ole32.INSTANCE.CoTaskMemFree(address.value)}
                } finally {device.Release()}
            }
            val fingerprint=MessageDigest.getInstance("SHA-256").digest(devices.joinToString("\\n").encodeToByteArray())
            fingerprint.joinToString(""){"%02x".format(it)}
        }
    }.getOrNull()
}
