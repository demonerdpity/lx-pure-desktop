package com.lxpure.music.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lxpure.music.ui.theme.LocalLxColors

@Composable
fun SimpleTextInputDialog(
    title: String,
    placeholder: String,
    confirmLabel: String = "确定",
    supportingText: String? = null,
    singleLine: Boolean = true,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var value by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!supportingText.isNullOrBlank()) {
                    Text(supportingText, style = MaterialTheme.typography.bodyMedium, color = LocalLxColors.current.textSecondary)
                }
                OutlinedTextField(
                    value = value,
                    onValueChange = { value = it },
                    placeholder = { Text(placeholder) },
                    singleLine = singleLine,
                    maxLines = if (singleLine) 1 else 6,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmed = value.trim()
                    if (!submitted && trimmed.isNotEmpty()) {
                        submitted = true
                        onConfirm(trimmed)
                    }
                },
                enabled = !submitted && value.isNotBlank()
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
