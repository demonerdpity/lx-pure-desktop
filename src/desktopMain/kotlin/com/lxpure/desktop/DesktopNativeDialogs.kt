package com.lxpure.desktop

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.WString
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.io.File
import java.nio.file.Path
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

internal interface NativeDialogApi:Library {
    fun lx_set_window_chrome(hwnd:Pointer,darkMode:Int,roundCorners:Int):Int
    fun lx_dialog_open_files(owner:Pointer?,title:WString,filterName:WString,filterSpec:WString,
        multiSelect:Int,outBuf:Pointer,outCap:Int):Int
    fun lx_dialog_pick_folder(owner:Pointer?,title:WString,outBuf:Pointer,outCap:Int):Int
    fun lx_dialog_save_file(owner:Pointer?,title:WString,defaultName:WString,filterName:WString,
        filterSpec:WString,outBuf:Pointer,outCap:Int):Int
    fun lx_trim_working_set():Int
}

/** Win11 native COM dialogs and DWM window chrome from lxmedia.dll, with JFileChooser fallback. */
internal object DesktopNativeDialogs {
    private const val BUFFER_CHARS=65536
    private const val BUFFER_BYTES=BUFFER_CHARS.toLong()*2L

    private val api:NativeDialogApi? by lazy {
        if(!Platform.isWindows() || GraphicsEnvironment.isHeadless())null
        else runCatching {
            findLxMediaLibraryPath()?.let {Native.load(it.toAbsolutePath().toString(),NativeDialogApi::class.java)}
        }.getOrNull()
    }

    private fun windowPointer(owner:Frame?):Pointer? =
        owner?.takeIf {it.isDisplayable}?.let {runCatching {Native.getWindowPointer(it)}.getOrNull()}

    private fun readPaths(buffer:Memory,multiline:Boolean):List<Path> {
        val text=buffer.getWideString(0)
        val parts=if(multiline)text.split('\n') else listOf(text)
        return parts.filter {it.isNotBlank()}.map {Path.of(it)}
    }

    fun applyWindowChrome(frame:Frame,isDark:Boolean,rounded:Boolean=true) {
        if(!Platform.isWindows() || !frame.isDisplayable)return
        runCatching {
            val hwnd=Native.getWindowPointer(frame)
            api?.lx_set_window_chrome(hwnd,if(isDark)1 else 0,if(rounded)1 else 0)
        }
    }

    fun trimWorkingSet() {
        runCatching { api?.lx_trim_working_set() }
    }

    fun openFiles(owner:Frame?,title:String,filterName:String,filterSpec:String,multiSelect:Boolean=true):List<Path> {
        val nativeApi=api
        if(nativeApi!=null) {
            val buffer=Memory(BUFFER_BYTES)
            val count=runCatching {
                nativeApi.lx_dialog_open_files(windowPointer(owner),WString(title),WString(filterName),
                    WString(filterSpec),if(multiSelect)1 else 0,buffer,BUFFER_CHARS)
            }.getOrNull()
            if(count!=null) {
                if(count>0)return readPaths(buffer,multiline=true)
                if(count==0)return emptyList()
            }
        }
        val chooser=JFileChooser().apply {
            dialogTitle=title
            fileSelectionMode=JFileChooser.FILES_ONLY
            isMultiSelectionEnabled=multiSelect
            extensionFilter(filterName,filterSpec)?.let(::setFileFilter)
        }
        if(chooser.showOpenDialog(owner)!=JFileChooser.APPROVE_OPTION)return emptyList()
        return if(multiSelect)chooser.selectedFiles.map {it.toPath()} else listOfNotNull(chooser.selectedFile?.toPath())
    }

    fun pickFolder(owner:Frame?,title:String):Path? {
        val nativeApi=api
        if(nativeApi!=null) {
            val buffer=Memory(BUFFER_BYTES)
            val result=runCatching {
                nativeApi.lx_dialog_pick_folder(windowPointer(owner),WString(title),buffer,BUFFER_CHARS)
            }.getOrNull()
            if(result==1)return readPaths(buffer,multiline=false).firstOrNull()
            if(result==0)return null
        }
        val chooser=JFileChooser().apply {
            dialogTitle=title
            fileSelectionMode=JFileChooser.DIRECTORIES_ONLY
        }
        if(chooser.showOpenDialog(owner)!=JFileChooser.APPROVE_OPTION)return null
        return chooser.selectedFile?.toPath()
    }

    fun saveFile(owner:Frame?,title:String,defaultName:String,filterName:String,filterSpec:String):Path? {
        val nativeApi=api
        if(nativeApi!=null) {
            val buffer=Memory(BUFFER_BYTES)
            val result=runCatching {
                nativeApi.lx_dialog_save_file(windowPointer(owner),WString(title),WString(defaultName),
                    WString(filterName),WString(filterSpec),buffer,BUFFER_CHARS)
            }.getOrNull()
            if(result==1)return readPaths(buffer,multiline=false).firstOrNull()
            if(result==0)return null
        }
        val chooser=JFileChooser().apply {
            dialogTitle=title
            if(defaultName.isNotBlank())selectedFile=File(defaultName)
            extensionFilter(filterName,filterSpec)?.let(::setFileFilter)
        }
        if(chooser.showSaveDialog(owner)!=JFileChooser.APPROVE_OPTION)return null
        return chooser.selectedFile?.toPath()
    }

    private fun extensionFilter(name:String,spec:String):FileNameExtensionFilter? {
        val extensions=spec.split(';').mapNotNull {part->
            part.trim().removePrefix("*.").takeIf {it.isNotEmpty() && it.none {ch->ch=='*' || ch=='?' || ch=='.'}}
        }
        return if(extensions.isEmpty())null else FileNameExtensionFilter(name,*extensions.toTypedArray())
    }
}
