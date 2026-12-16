package com.lxpure.music.core.sync

import com.sun.jna.Platform
import com.sun.jna.platform.win32.Crypt32Util
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.*
import java.nio.file.StandardOpenOption.*
import java.nio.file.attribute.PosixFilePermission.*
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString

internal fun privateRoot(path: Path): Path {
    if (Files.isSymbolicLink(path)) throw LxSyncException("不能使用链接作为本机资料目录。")
    if (!Files.exists(path,NOFOLLOW_LINKS)) {
        if (Platform.isWindows()) Files.createDirectories(path)
        else Files.createDirectories(path, PosixFilePermissions.asFileAttribute(setOf(OWNER_READ,OWNER_WRITE,OWNER_EXECUTE)))
    }
    if (!Files.isDirectory(path,NOFOLLOW_LINKS)) throw LxSyncException("本机资料目录不可用。")
    if (!Platform.isWindows()) {
        val permissions = Files.getPosixFilePermissions(path,NOFOLLOW_LINKS)
        if (permissions.any { it !in setOf(OWNER_READ,OWNER_WRITE,OWNER_EXECUTE) })
            throw LxSyncException("本机资料目录需要仅当前用户可访问的权限。")
    }
    return path
}
internal fun writeAtomic(path: Path, raw: ByteArray) {
    val root=privateRoot(path.parent)
    // Never follow a profile path that became a symlink; replace the actual path entry instead.
    val tmp=if(Platform.isWindows()) Files.createTempFile(root,".lx-", ".tmp")
        else Files.createTempFile(root,".lx-", ".tmp",PosixFilePermissions.asFileAttribute(setOf(OWNER_READ,OWNER_WRITE)))
    try {
        FileChannel.open(tmp,WRITE,NOFOLLOW_LINKS).use { out ->
            val data=ByteBuffer.wrap(raw)
            while(data.hasRemaining()) out.write(data)
            out.force(true)
        }
        // Do not fall back to a non-atomic update: preserving the last committed library matters.
        Files.move(tmp,path,ATOMIC_MOVE,REPLACE_EXISTING)
    } finally { Files.deleteIfExists(tmp) }
}
internal fun readBoundedFile(path:Path, limit:Long): ByteArray? {
    if (!Files.exists(path,NOFOLLOW_LINKS)) return null
    if(!Files.isRegularFile(path,NOFOLLOW_LINKS) || Files.size(path)>limit)
        throw LxSyncException("本机同步文件不可安全读取。")
    return Files.newInputStream(path,READ,NOFOLLOW_LINKS).use { input ->
        val bytes=input.readNBytes(limit.toInt()+1)
        if(bytes.size>limit) throw LxSyncException("本机同步文件超过限制。")
        bytes
    }
}

@Serializable
private data class PersistedDevice(
    val address: String, val serverId: String,val clientId: String,val secret: String,val serverName: String
)

internal interface DesktopDeviceStore {
    fun load():LxSyncDevice?
    fun save(device:LxSyncDevice)
    fun forget()
}

internal class DesktopSyncDeviceStore(private val home:Path): DesktopDeviceStore {
    private val profile=privateRoot(home)
    private val data = profile.resolve(if(Platform.isWindows())"device.dpapi" else "device.aes")
    private val protection = DesktopProfileProtection(profile)
    private val json=Json { ignoreUnknownKeys=true }
    override fun load(): LxSyncDevice? {
        val encrypted=readBoundedFile(data,64*1024)?:return null
        val bytes=protection.protect(encrypted,false)
        return try {
            val source=json.decodeFromString<PersistedDevice>(bytes.decodeToString())
            LxSyncDevice(source.address,source.serverId,source.clientId,source.secret,source.serverName)
        } finally { bytes.fill(0) }
    }
    override fun save(device: LxSyncDevice) {
        val encoded=json.encodeToString(PersistedDevice(device.address,device.serverId,device.clientId,device.secret,device.serverName))
            .encodeToByteArray()
        try { writeAtomic(data,protection.protect(encoded,true)) }
        finally { encoded.fill(0) }
    }
    override fun forget() { Files.deleteIfExists(data) }
}

internal class DesktopProfileProtection(profile: Path) {
    private val key = privateRoot(profile).resolve("desktop.key")
    private val random=SecureRandom()
    fun protect(value:ByteArray, encrypt:Boolean):ByteArray {
        if (Platform.isWindows()) return if(encrypt) Crypt32Util.cryptProtectData(value) else Crypt32Util.cryptUnprotectData(value)
        check(Platform.isLinux()) { "该平台未配置安全密钥存储。" }
        val k=readBoundedFile(key,32) ?: if(encrypt) ByteArray(32).also { random.nextBytes(it);writeAtomic(key,it) }
            else throw LxSyncException("找不到本机密钥。")
        try {
            if(k.size!=32 || Files.getPosixFilePermissions(key,NOFOLLOW_LINKS)!=setOf(OWNER_READ,OWNER_WRITE))
                throw LxSyncException("本机密钥权限不安全。")
            val aes=Cipher.getInstance("AES/GCM/NoPadding")
            if(encrypt) {
                val nonce=ByteArray(12).also(random::nextBytes)
                aes.init(Cipher.ENCRYPT_MODE,SecretKeySpec(k,"AES"),GCMParameterSpec(128,nonce))
                return nonce+aes.doFinal(value)
            }
            if(value.size<28) throw LxSyncException("本机密钥文件无效。")
            aes.init(Cipher.DECRYPT_MODE,SecretKeySpec(k,"AES"),GCMParameterSpec(128,value.copyOfRange(0,12)))
            return aes.doFinal(value,12,value.size-12)
        } finally { k.fill(0) }
    }
}
