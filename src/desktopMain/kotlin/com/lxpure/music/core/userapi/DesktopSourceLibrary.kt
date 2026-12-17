package com.lxpure.music.core.userapi

import com.lxpure.music.core.sync.DesktopProfileProtection
import com.lxpure.music.core.sync.privateRoot
import com.lxpure.music.core.sync.readBoundedFile
import com.lxpure.music.core.sync.writeAtomic
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import com.lxpure.music.domain.model.UserApiSource
import java.util.Locale

@Serializable internal data class StoredSource(
    val name: String, val code: String, val hosts: Set<String>, val enabled: Boolean = true,
    val sourceUrl:String?=null, val stableId:String?=null
) {
    val script by lazy { DesktopScript(name, code, hosts,stableId) }
}
internal data class PendingSource(val name: String, val version: String, val raw: String)
internal class DesktopSourceLibrary(profile: Path) {
    private val root = privateRoot(profile)
    private val protection = DesktopProfileProtection(root)
    private val file = root.resolve("sources.v1.protected")
    val staged = privateRoot(root.resolve("staged-audio"))
    private val maxStored = 12_750_000L  // JSON escaping can expand the source text.
    private val json = Json { ignoreUnknownKeys=true }
    private val state = MutableStateFlow(load())
    val sources = state.asStateFlow()

    init {
        Files.newDirectoryStream(staged,"playing-*.audio").use { items ->
            items.filter { !Files.isSymbolicLink(it) && Files.isRegularFile(it,NOFOLLOW_LINKS) }
                .forEach { runCatching { Files.deleteIfExists(it) } }
        }
    }
    fun active() = state.value.asSequence().filter { it.enabled && it.hosts.isNotEmpty() }.map { it.script }.toList()

    fun read(path: Path): List<PendingSource> {
        require(Files.isRegularFile(path,NOFOLLOW_LINKS)) {"只接受本机 .js／音源包文件。"}
        val fileName=path.fileName.toString()
        val raw=readBoundedFile(path,LxScriptParser.MAX_BUNDLE_PAYLOAD_BYTES.toLong())
            ?.decodeToString(throwOnInvalidSequence=true) ?: error("文件不存在。")
        return parse(raw,fileName)
    }
    fun writeExport(path:Path,ids:Set<String>):Int {
        val chosen=state.value.mapIndexedNotNull { order,source ->
            if(source.script.id !in ids) null else {
                val meta=LxScriptParser.parse(source.code,source.name)
                UserApiSource(meta.id,meta.name,meta.description,meta.version,meta.author,meta.homepage,
                    source.code,null,source.enabled,order)
            }
        }
        val outgoing=LxScriptParser.buildExportBundle(chosen).getOrThrow()
        try { Files.writeString(path,outgoing.json,CREATE_NEW,WRITE,NOFOLLOW_LINKS) }
        catch (_:java.nio.file.FileAlreadyExistsException) {error("此文件已存在，请另选名称。")}
        return outgoing.exportedCount
    }
    fun parse(raw: String, fallback: String = "自定义音源"): List<PendingSource> {
        require(raw.toByteArray().size <= LxScriptParser.MAX_BUNDLE_PAYLOAD_BYTES) {"音源文件过大。"}
        return when(val bundle=LxScriptParser.parseScriptBundle(raw)) {
            is ScriptBundleParseResult.ValidBundle -> bundle.entries.map { entry -> pending(entry.script,entry.fallbackName) }
            is ScriptBundleParseResult.InvalidBundle -> error(bundle.errorMessage)
            ScriptBundleParseResult.NotBundle -> listOf(pending(raw,fallback))
        }
    }

    private fun pending(raw: String, fallback: String): PendingSource {
        val normalized=LxScriptParser.normalizeScript(raw)
        require('\u0000' !in normalized && normalized.toByteArray().size <= LxScriptParser.MAX_SINGLE_SCRIPT_BYTES &&
            LxScriptParser.hasLxScriptMarkers(normalized)) {"不是有效的洛雪音源脚本。"}
        val meta=LxScriptParser.parse(normalized,fallback)
        return PendingSource(meta.name.take(60),meta.version.take(24),normalized)
    }

    @Synchronized fun import(items:List<PendingSource>,hosts:Set<String>,activate:Boolean=true,
        sourceUrl:String?=null):Int {
        val boundUrl=sourceUrl?.let {desktopScriptImportAddress(it).toASCIIString()}
        require(items.isNotEmpty() && items.size<=30) {"一次最多导入 30 个音源。"}
        require((hosts.isNotEmpty() || !activate) && hosts.size<=24 && hosts.all(::admissibleHost)) {
            "请明确授权音源能访问的 HTTPS 域名。"
        }
        val prior=state.value
        val prepared=items.map { first -> StoredSource(first.name,first.raw,hosts,activate,boundUrl) }
            .distinctBy { it.script.contentId }
        val hashes=prepared.map {it.script.contentId}.toSet()
        val incoming=prepared.filter { item -> prior.none { it.script.contentId==item.script.contentId } }
        require(prior.size+incoming.size<=30) {"最多保存 30 个音源。"}
        // Old imports can acquire their missing update link when the user pastes it again.
        // Do not silently replace an existing update link or remove an existing authorization.
        val rebound=prior.map { item ->
            if(item.script.contentId !in hashes) item else item.copy(
                sourceUrl=item.sourceUrl?:boundUrl,
                enabled=item.enabled || activate,
                hosts=if(activate && !item.enabled)hosts else item.hosts
            )
        }
        if(incoming.isNotEmpty() || rebound!=prior) save(rebound+incoming)
        return incoming.size
    }
    @Synchronized fun replaceFromUpdate(original:StoredSource,downloaded:List<PendingSource>):Boolean {
        val entries=state.value.toMutableList()
        val index=entries.indexOfFirst{it.script.id==original.script.id}
        require(index>=0) {"该音源已被移除。"}
        val live=entries[index]
        require(live.sourceUrl==original.sourceUrl && live.code==original.code) {"音源已发生变化，请重新检查。"}
        val eligible=if(downloaded.size==1)downloaded.single()
        else {
            val expected=LxScriptParser.parse(live.code,live.name).id
            downloaded.filter {LxScriptParser.parse(it.raw,it.name).id==expected}.singleOrNull()
                ?:error("更新包中没有唯一对应的脚本，未替换现有音源。")
        }
        if(LxScriptParser.normalizeScript(live.code).trim()==eligible.raw.trim())return false
        val candidate=live.copy(name=eligible.name,code=eligible.raw,stableId=live.script.id)
        require(entries.none {it.script.id!=live.script.id && it.script.contentId==candidate.script.contentId}) {
            "相同脚本已经保存在另一个音源中，未替换现有音源。"
        }
        entries[index]=candidate
        save(entries)
        return true
    }
    @Synchronized fun order(id: String, delta: Int) {
        val list=state.value.toMutableList()
        val from=list.indexOfFirst { it.script.id==id }
        val to=from+delta
        if(from !in list.indices || to !in list.indices) return
        val entry=list.removeAt(from);list.add(to,entry);save(list)
    }
    @Synchronized fun enabled(id:String,active:Boolean) {
        save(state.value.map { source->
            if(source.script.id!=id) source else {
                require(!active || source.hosts.isNotEmpty()) {"请先配置这个音源的授权域名。"}
                source.copy(enabled=active)
            }
        })
    }
    @Synchronized fun configure(id:String,hosts:Set<String>,activate:Boolean) {
        require((hosts.isNotEmpty() || !activate) && hosts.size<=24 && hosts.all(::admissibleHost)) {
            "请先明确授权音源可访问的 HTTPS 域名。"
        }
        save(state.value.map { if(it.script.id==id) it.copy(hosts=hosts,enabled=activate) else it })
    }
    @Synchronized fun remove(id: String) { save(state.value.filter { it.script.id!=id }) }
    private fun load():List<StoredSource> {
        val encrypted=readBoundedFile(file,maxStored) ?: return emptyList()
        val raw=protection.protect(encrypted,false)
        return try { json.decodeFromString<List<StoredSource>>(raw.decodeToString()).also { require(it.size<=30) } }
        finally { raw.fill(0) }
    }
    private fun save(list: List<StoredSource>) {
        val raw=json.encodeToString(list).encodeToByteArray()
        try {
            require(raw.size+1024<=maxStored) {"音源合计体积超限。"}
            writeAtomic(file,protection.protect(raw,true))
            state.value=list
        } finally { raw.fill(0) }
    }

    companion object {
        private fun admissibleHost(value:String) =
            value.length in 4..253 && value.count { it=='.' }>0 && value.split('.').all {
                it.length in 1..63 && it.matches(Regex("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?"))
            } && !value.all { it.isDigit() || it=='.' } &&
                value.substringAfterLast('.').any { it in 'a'..'z' }
        fun suggestHosts(items:List<PendingSource>):List<String> = items.asSequence()
            .flatMap { item ->
                val explicit=Regex("""https://([a-zA-Z0-9.-]+)""").findAll(item.raw).take(24)
                    .map { match->match.groupValues[1] }
                // Suggest only quoted literal values in a shallow domains object, never
                // execute the file or grant anything automatically.
                val domainMap=Regex("""\bdomains\s*:\s*\{([^{}]{1,1600})\}""").find(item.raw)?.groupValues?.get(1)
                val literal=Regex("""(?m)^\s*[A-Za-z][A-Za-z0-9_]{0,24}\s*:\s*['"]([A-Za-z0-9.-]{4,253})['"]\s*(?:,|$)""")
                    .findAll(domainMap.orEmpty()).take(20).map { it.groupValues[1] }
                (explicit+literal).map { it.lowercase(Locale.ROOT) } }
            .filter(::admissibleHost).distinct().take(16).toList()
        fun parseHosts(raw:String):Set<String> = raw.lowercase(Locale.ROOT).split(Regex("[\\s,，]+"))
            .filter(String::isNotBlank).toSet().also {
                require(it.isNotEmpty() && it.size<=24 && it.all(::admissibleHost)) {
                    "只填真实 HTTPS 域名，用逗号或换行分开，不填网址、IP 或通配符。"
                }
            }
    }
}
