package com.lxpure.music.ui.karaoke

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lxpure.music.core.karaoke.KaraokeLocalAiRunner
import com.lxpure.music.core.karaoke.KaraokeLocalStore
import com.lxpure.music.core.karaoke.KaraokeServerClient
import com.lxpure.music.core.karaoke.KaraokeServerConfig
import com.lxpure.music.core.musicsdk.FormatUtils
import com.lxpure.music.ui.theme.LocalLxColors
import java.nio.file.Files
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun KaraokeSettingsRow(
    store: KaraokeLocalStore,
    serverClient: KaraokeServerClient = remember { KaraokeServerClient() },
) {
    val colors = LocalLxColors.current
    val scope = rememberCoroutineScope()
    var config by remember { mutableStateOf(KaraokeServerConfig()) }
    var open by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf<Boolean?>(null) }
    var saving by remember { mutableStateOf(false) }
    val modelPath = remember(store) { runCatching { store.localAiModelPath() }.getOrNull() }
    var useLocalAi by remember { mutableStateOf(false) }
    var autoUploadLocal by remember { mutableStateOf(false) }
    var modelReady by remember { mutableStateOf(false) }
    var modelBusy by remember { mutableStateOf(false) }
    var modelProgressText by remember { mutableStateOf<String?>(null) }
    var modelActionError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(store) {
        config = withContext(Dispatchers.IO) {
            runCatching { store.loadConfig() }.getOrDefault(KaraokeServerConfig())
        }
        modelReady = withContext(Dispatchers.IO) {
            modelPath?.let { KaraokeLocalAiRunner.isModelReady(it) } ?: false
        }
    }

    val subtitle = when {
        config.useLocalAiCompute && config.autoUploadLocalStems && config.isConfigured -> "本机 AI + 云端同步"
        config.useLocalAiCompute -> "本机 AI 模式"
        config.isConfigured -> "云端 · ${config.serverUrl}"
        else -> "未配置 · 离线模式"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                address = config.serverUrl
                token = config.apiToken
                useLocalAi = config.useLocalAiCompute
                autoUploadLocal = config.autoUploadLocalStems
                testResult = null
                testOk = null
                modelProgressText = null
                modelActionError = null
                open = true
                scope.launch {
                    modelReady = withContext(Dispatchers.IO) {
                        modelPath?.let { KaraokeLocalAiRunner.isModelReady(it) } ?: false
                    }
                }
            }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("K 歌服务（可选）", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = colors.textTertiary)
    }
    if (!open) return

    val busy = testing || saving
    val trimmedUrl = address.trim()
    val trimmedToken = token.trim()
    val candidateConfigured = trimmedUrl.isNotBlank() && trimmedToken.isNotBlank()
    val candidate = KaraokeServerConfig(
        serverUrl = trimmedUrl,
        apiToken = trimmedToken,
        useLocalAiCompute = useLocalAi,
        cloudAiExplicit = !useLocalAi,
        autoUploadLocalStems = useLocalAi && candidateConfigured && autoUploadLocal,
        monitorEnabled = config.monitorEnabled,
        monitorGain = config.monitorGain,
        monitorReverbWet = config.monitorReverbWet,
        monitorPreset = config.monitorPreset,
        singingAccGain = config.singingAccGain,
    )
    AlertDialog(
        onDismissRequest = { if (!busy) open = false },
        title = { Text("K 歌服务（可选）") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("连接自建 K 歌服务后可启用 AI 人声分离、跨设备成绩同步与耳机延迟档案；不配置时仍可使用本机离线实时伴奏。")
                OutlinedTextField(
                    value = address,
                    onValueChange = {
                        address = it
                        testResult = null
                        testOk = null
                    },
                    singleLine = true,
                    enabled = !busy,
                    label = { Text("服务地址（HTTPS / IP:端口）") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = {
                        token = it
                        testResult = null
                        testOk = null
                    },
                    singleLine = true,
                    enabled = !busy,
                    label = { Text("访问密钥（Token）") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Button(
                        onClick = {
                            if (!busy) {
                                testing = true
                                testResult = null
                                testOk = null
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        serverClient.testHealth(candidate)
                                    }
                                    testing = false
                                    result.onSuccess { health ->
                                        testOk = health.ok
                                        val model = health.model.ifBlank { "未知" }
                                        val cache = if (health.maxCacheBytes > 0L) {
                                            val used = FormatUtils.formatSize(health.cacheUsedBytes).ifBlank { "0MB" }
                                            "$used / ${FormatUtils.formatSize(health.maxCacheBytes)}"
                                        } else {
                                            FormatUtils.formatSize(health.cacheUsedBytes).ifBlank { "0MB" }
                                        }
                                        val base = "模型 $model · 缓存 $cache · 成绩 ${health.recordCount} 条"
                                        testResult = if (health.ok) {
                                            "连接成功 · $base" + if (health.version.isNotBlank()) " · v${health.version}" else ""
                                        } else {
                                            "服务返回异常 · $base"
                                        }
                                    }.onFailure { error ->
                                        testOk = false
                                        testResult = "连接失败：${error.message ?: error.javaClass.simpleName}"
                                    }
                                }
                            }
                        },
                        enabled = candidate.isConfigured && !busy,
                    ) { Text(if (testing) "测试中…" else "测试连接") }
                    Button(
                        onClick = {
                            if (!busy) {
                                saving = true
                                scope.launch {
                                    withContext(Dispatchers.IO) { store.saveConfig(candidate) }
                                    config = candidate
                                    saving = false
                                    open = false
                                }
                            }
                        },
                        enabled = (candidate.isConfigured || candidate.useLocalAiCompute ||
                            config.isConfigured || config.useLocalAiCompute) && !busy,
                    ) { Text(if (saving) "保存中…" else "保存") }
                    if (config.isConfigured || config.useLocalAiCompute) {
                        TextButton(
                            onClick = {
                                if (!busy) {
                                    saving = true
                                    scope.launch {
                                        val cleared = KaraokeServerConfig(
                                            monitorEnabled = config.monitorEnabled,
                                            monitorGain = config.monitorGain,
                                            monitorReverbWet = config.monitorReverbWet,
                                            monitorPreset = config.monitorPreset,
                                            singingAccGain = config.singingAccGain,
                                        )
                                        withContext(Dispatchers.IO) { store.saveConfig(cleared) }
                                        config = cleared
                                        address = ""
                                        token = ""
                                        useLocalAi = cleared.useLocalAiCompute
                                        autoUploadLocal = false
                                        testResult = null
                                        testOk = null
                                        saving = false
                                    }
                                }
                            },
                            enabled = !busy,
                        ) { Text("清除配置", color = colors.danger) }
                    }
                }
                testResult?.let { message ->
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = when (testOk) {
                            true -> colors.success
                            false -> colors.danger
                            null -> colors.textSecondary
                        },
                    )
                }
                if (config.isConfigured) {
                    Text(
                        text = "当前已配置：${config.serverUrl}",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text("本机电脑算力（可选）", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Checkbox(
                        checked = useLocalAi,
                        onCheckedChange = { useLocalAi = it },
                        enabled = !busy,
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(top = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            "使用本机电脑 AI 进行人声分离（默认开启，取消勾选则使用云端服务）",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textPrimary,
                        )
                        Text(
                            KaraokeLocalAiRunner.hardwareEstimateText(),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "UVR-MDX-NET-Inst_Main + CREPE Small（约 53 MB）· ${if (modelReady) "已就绪" else "未下载"}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (modelReady) colors.success else colors.textSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    if (modelReady) {
                        TextButton(
                            onClick = {
                                val path = modelPath
                                if (path != null && !busy && !modelBusy) {
                                    modelBusy = true
                                    modelActionError = null
                                    modelProgressText = "正在删除模型…"
                                    scope.launch {
                                        val removed = withContext(Dispatchers.IO) {
                                            runCatching { Files.deleteIfExists(path) }.isSuccess
                                        }
                                        modelReady = withContext(Dispatchers.IO) {
                                            KaraokeLocalAiRunner.isModelReady(path)
                                        }
                                        modelProgressText = null
                                        modelBusy = false
                                        if (!removed) modelActionError = "删除模型失败，请稍后重试"
                                    }
                                }
                            },
                            enabled = !busy && !modelBusy,
                        ) { Text("删除模型", color = colors.danger) }
                    } else {
                        TextButton(
                            onClick = {
                                val path = modelPath
                                if (path != null && !busy && !modelBusy) {
                                    modelBusy = true
                                    modelActionError = null
                                    modelProgressText = "准备下载模型…"
                                    scope.launch {
                                        try {
                                            KaraokeLocalAiRunner.ensureModelDownloaded(path) { message, fraction ->
                                                withContext(Dispatchers.Main) {
                                                    modelProgressText = "$message ${(fraction * 100).roundToInt()}%"
                                                }
                                            }
                                            modelReady = true
                                            modelProgressText = null
                                        } catch (cancel: CancellationException) {
                                            throw cancel
                                        } catch (error: Throwable) {
                                            modelReady = false
                                            modelProgressText = null
                                            modelActionError = "模型下载失败：${error.message ?: error.javaClass.simpleName}"
                                        } finally {
                                            modelBusy = false
                                        }
                                    }
                                }
                            },
                            enabled = !busy && !modelBusy && modelPath != null,
                        ) { Text(if (modelBusy) "下载中…" else "立即下载") }
                    }
                }
                modelProgressText?.let { message ->
                    Text(message, style = MaterialTheme.typography.labelMedium, color = colors.textSecondary)
                }
                modelActionError?.let { message ->
                    Text(message, style = MaterialTheme.typography.labelMedium, color = colors.danger)
                }
                if (useLocalAi && candidateConfigured) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        Checkbox(
                            checked = autoUploadLocal,
                            onCheckedChange = { autoUploadLocal = it },
                            enabled = !busy,
                        )
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(top = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                "本机算完自动上传伴奏到云端缓存",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.textPrimary,
                            )
                            Text(
                                "让手机唱同一首歌时 0 秒秒开",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { open = false }, enabled = !busy) { Text("关闭") }
        },
    )
}
