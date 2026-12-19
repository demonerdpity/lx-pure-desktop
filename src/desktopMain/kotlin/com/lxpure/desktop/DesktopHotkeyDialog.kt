package com.lxpure.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lxpure.music.ui.theme.LocalLxColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun DesktopHotkeyDialog(shortcuts: WindowsHotkeys, keyPrefs: HotkeyPreferences, onDismiss: () -> Unit) {
    val colors = LocalLxColors.current
    val scope = rememberCoroutineScope()
    var draft by remember { mutableStateOf(runCatching { keyPrefs.load() }.getOrElse { emptyMap() }) }
    var recording by remember { mutableStateOf<MediaKey?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    fun handleKey(event: KeyEvent, action: MediaKey): Boolean {
        if (recording != action) return false
        if (event.type != KeyEventType.KeyDown) return true
        val key = event.key
        if (key == Key.Escape) {
            recording = null
            status = null
            return true
        }
        if (key == Key.Backspace) {
            draft = draft - action
            recording = null
            status = null
            return true
        }
        if (key in MODIFIER_KEYS) return true
        if (event.isMetaPressed) {
            status = "不支持 Windows 键作为修饰键。"
            return true
        }
        val token = HOTKEY_TOKENS[key]
        if (token == null) {
            status = "不支持该按键，请使用字母、数字、F1–F12、方向键、Space、Home/End/PageUp/PageDown/Insert/Delete。"
            return true
        }
        if (!event.isCtrlPressed && !event.isAltPressed) {
            status = "请至少使用 Ctrl 或 Alt，并按下主键。"
            return true
        }
        val mods = buildList {
            if (event.isCtrlPressed) add("Ctrl")
            if (event.isAltPressed) add("Alt")
            if (event.isShiftPressed) add("Shift")
        }
        val combo = (mods + token).joinToString("+")
        val chord = runCatching { Chords.parse(combo) }.getOrElse {
            status = it.message ?: "不支持该快捷键组合。"
            return true
        }
        val next = draft + (action to combo)
        draft = next
        recording = null
        val clash = MediaKey.entries.firstOrNull { other ->
            other != action && next[other]?.let { text -> runCatching { Chords.parse(text) }.getOrNull() } == chord
        }
        status = if (clash != null) "「$combo」与「${clash.caption}」重复，请修改。" else null
        return true
    }

    fun save() {
        if (busy) return
        busy = true
        status = null
        val edited = draft
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val previous = keyPrefs.load()
                    shortcuts.configure(edited)
                    try { keyPrefs.save(edited) }
                    catch (e: Exception) { runCatching { shortcuts.configure(previous) }; throw e }
                }
            }
            busy = false
            outcome.onSuccess { onDismiss() }.onFailure { status = it.message ?: "无法设置快捷键。" }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Windows 自定义全局快捷键") },
        text = {
            Column(Modifier.widthIn(min = 380.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("点击右侧按键录制组合键；留空即不占用按键。", color = colors.textSecondary)
                MediaKey.entries.forEach { action ->
                    val isRecording = recording == action
                    val focusRequester = remember { FocusRequester() }
                    LaunchedEffect(recording, action) {
                        if (recording == action) runCatching { focusRequester.requestFocus() }
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            action.caption,
                            modifier = Modifier.width(88.dp),
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Box(
                            Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clip(RoundedCornerShape(50))
                                .background(if (isRecording) colors.accentSoft else colors.textSecondary.copy(alpha = 0.08f))
                                .border(
                                    BorderStroke(if (isRecording) 1.5.dp else 1.dp, if (isRecording) colors.accent else colors.textSecondary.copy(alpha = 0.25f)),
                                    RoundedCornerShape(50),
                                )
                                .onPreviewKeyEvent { event -> handleKey(event, action) }
                                .focusRequester(focusRequester)
                                .focusable()
                                .clickable(enabled = !busy) {
                                    recording = if (isRecording) null else action
                                    status = null
                                }
                                .padding(horizontal = 14.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                when {
                                    isRecording -> "请按下组合键… (Esc 取消)"
                                    draft[action].isNullOrBlank() -> "未设置"
                                    else -> draft[action].orEmpty()
                                },
                                color = if (isRecording) colors.accent else colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(
                            onClick = {
                                draft = draft - action
                                if (recording == action) recording = null
                                status = null
                            },
                            enabled = !busy && !draft[action].isNullOrBlank(),
                        ) {
                            Icon(Icons.Rounded.Close, contentDescription = "清除", tint = colors.textSecondary)
                        }
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                status?.let { Text(it, color = colors.danger) }
            }
        },
        confirmButton = {
            TextButton(onClick = ::save, enabled = !busy) { Text("保存") }
        },
        dismissButton = {
            Row {
                TextButton(
                    onClick = {
                        draft = emptyMap()
                        recording = null
                        status = null
                    },
                    enabled = !busy,
                ) { Text("恢复默认") }
                TextButton(onClick = onDismiss, enabled = !busy) { Text("取消") }
            }
        },
    )
}

private val MODIFIER_KEYS = setOf(
    Key.CtrlLeft, Key.CtrlRight,
    Key.AltLeft, Key.AltRight,
    Key.ShiftLeft, Key.ShiftRight,
    Key.MetaLeft, Key.MetaRight,
)

private val HOTKEY_TOKENS: Map<Key, String> = buildMap {
    listOf(
        Key.A, Key.B, Key.C, Key.D, Key.E, Key.F, Key.G, Key.H, Key.I, Key.J, Key.K, Key.L, Key.M,
        Key.N, Key.O, Key.P, Key.Q, Key.R, Key.S, Key.T, Key.U, Key.V, Key.W, Key.X, Key.Y, Key.Z,
    ).forEachIndexed { index, key -> put(key, ('A' + index).toString()) }
    listOf(
        Key.Zero, Key.One, Key.Two, Key.Three, Key.Four, Key.Five, Key.Six, Key.Seven, Key.Eight, Key.Nine,
    ).forEachIndexed { index, key -> put(key, ('0' + index).toString()) }
    listOf(
        Key.F1, Key.F2, Key.F3, Key.F4, Key.F5, Key.F6,
        Key.F7, Key.F8, Key.F9, Key.F10, Key.F11, Key.F12,
    ).forEachIndexed { index, key -> put(key, "F${index + 1}") }
    put(Key.Spacebar, "Space")
    put(Key.DirectionLeft, "Left")
    put(Key.DirectionUp, "Up")
    put(Key.DirectionRight, "Right")
    put(Key.DirectionDown, "Down")
    put(Key.Home, "Home")
    put(Key.MoveHome, "Home")
    put(Key.MoveEnd, "End")
    put(Key.PageUp, "PageUp")
    put(Key.PageDown, "PageDown")
    put(Key.Insert, "Insert")
    put(Key.Delete, "Delete")
}
