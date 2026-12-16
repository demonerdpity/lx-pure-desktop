package com.lxpure.music.ui.settings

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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.lxpure.music.core.sync.LxAutoSync
import com.lxpure.music.ui.theme.LocalLxColors

@Composable
internal fun LxSyncSettingsRow(sync: LxAutoSync) {
    val colors = LocalLxColors.current
    val status by sync.status.collectAsState()
    var open by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().clickable { open = true }.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("洛雪同步服务", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
            Text(if (status.configured) status.detail else "兼容洛雪同步方案，自动同步歌单和收藏。",
                style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = colors.textTertiary)
    }
    if (!open) return
    val pending by sync.queued.collectAsState(initial = 0)
    var address by remember { mutableStateOf(status.address) }
    var code by remember { mutableStateOf("") }
    var disconnect by remember { mutableStateOf(false) }
    var discard by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(status.address) {
        if (address.isBlank()) address = status.address
    }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("洛雪同步服务") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("连接一次，歌单和收藏会直接显示在音乐库。应用运行期间（含托盘）自动双向更新；离线修改在重连时发送。")
                OutlinedTextField(
                    value = address, onValueChange = { address = it }, singleLine = true,
                    enabled = !status.configured && !status.connecting,
                    label = { Text("服务器 HTTPS 地址") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth()
                )
                if (!status.configured) {
                    OutlinedTextField(
                        value = code, onValueChange = { code = it }, singleLine = true,
                        enabled = !status.connecting, label = { Text("连接码") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Text(status.detail, style = MaterialTheme.typography.bodyMedium)
                if (pending > 0) Text("待同步修改：" + pending, style = MaterialTheme.typography.labelMedium)
                status.conflict?.let { key ->
                    TextButton(onClick = { discard = key }) { Text("处理这条冲突") }
                }
                if (status.configured) TextButton(onClick = { disconnect = true }) { Text("断开同步") }
            }
        },
        confirmButton = {
            if (status.configured) TextButton(onClick = { open = false }) { Text("完成") }
            else Button(
                enabled = address.isNotBlank() && code.isNotBlank() && !status.connecting,
                onClick = { sync.connect(address, code); code = "" }
            ) { Text(if (status.connecting) "正在连接…" else "连接并同步") }
        },
        dismissButton = {
            if (!status.configured) TextButton(onClick = { open = false }) { Text("取消") }
        }
    )
    if (disconnect) {
        AlertDialog(
            onDismissRequest = { disconnect = false },
            title = { Text("断开同步？") },
            text = { Text("本机和服务器现有歌单不变，尚未上传的修改不再发送。") },
            confirmButton = {
                TextButton(onClick = { disconnect = false; sync.disconnect() }) { Text("断开") }
            },
            dismissButton = { TextButton(onClick = { disconnect = false }) { Text("取消") } }
        )
    }
    discard?.let { key ->
        AlertDialog(
            onDismissRequest = { discard = null },
            title = { Text("跳过此修改并继续同步？") },
            text = { Text("保留服务器当前内容，不发送这条本机修改。若仍想修改，可在同步完成后重新操作。") },
            confirmButton = { TextButton(onClick = { discard = null; sync.discardConflict(key) }) { Text("跳过") } },
            dismissButton = { TextButton(onClick = { discard = null }) { Text("取消") } }
        )
    }
}
