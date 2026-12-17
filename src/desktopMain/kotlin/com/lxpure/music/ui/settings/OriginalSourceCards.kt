package com.lxpure.music.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.lxpure.music.core.userapi.LxScriptParser
import com.lxpure.music.domain.model.UserApiRuntimeStatus
import com.lxpure.music.domain.model.UserApiSource
import com.lxpure.music.ui.components.GlassCard
import com.lxpure.music.ui.components.SmallPillBadge
import com.lxpure.music.ui.theme.LocalLxColors

@Composable
internal fun ImportActionTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val lxColors = LocalLxColors.current
    GlassCard(modifier = modifier, cornerRadius = 16.dp, onClick = if (enabled) onClick else null) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) lxColors.accent else lxColors.textTertiary,
                modifier = Modifier.size(22.dp)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = if (enabled) lxColors.textPrimary else lxColors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelMedium,
                color = lxColors.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SourceItemCard(
    source: UserApiSource,
    isTopPriority: Boolean,
    isTesting: Boolean,
    isUpdating: Boolean,
    canUpdateOnline: Boolean,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    onToggleSelect: () -> Unit = {},
    onToggleEnabled: (Boolean) -> Unit,
    onMoveUp: () -> Unit,
    onTestHealth: () -> Unit,
    onUpdateSource: () -> Unit,
    onDelete: () -> Unit,
    onManageDomains: () -> Unit,
    busy:Boolean=false
) {
    val lxColors = LocalLxColors.current
    val statusColor = when (source.status) {
        UserApiRuntimeStatus.READY -> lxColors.success
        UserApiRuntimeStatus.INITIALIZING -> lxColors.warning
        UserApiRuntimeStatus.ERROR -> lxColors.danger
        UserApiRuntimeStatus.IDLE -> lxColors.textTertiary
    }
    val statusText = when (source.status) {
        UserApiRuntimeStatus.READY -> source.errorMessage ?: source.latencyMs?.let { "就绪 · ${it}ms" } ?: "已就绪"
        UserApiRuntimeStatus.INITIALIZING -> "初始化中…"
        UserApiRuntimeStatus.ERROR -> source.errorMessage ?: "初始化失败"
        UserApiRuntimeStatus.IDLE -> if(source.enabled)"已启用 · 未测速" else "已停用"
    }

    GlassCard(
        cornerRadius = 18.dp,
        onClick = if (isSelectionMode) onToggleSelect else null
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isSelectionMode) {
                    Icon(
                        imageVector = if (isSelected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = if (isSelected) "已选择" else "未选择",
                        tint = if (isSelected) lxColors.accent else lxColors.textTertiary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(statusColor)
                        )
                        Text(
                            text = source.name,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = lxColors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        SmallPillBadge(
                            text = LxScriptParser.formatVersionBadge(source.version),
                            background = lxColors.hairline,
                            contentColor = lxColors.textSecondary
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "$statusText · 作者 ${source.author}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (source.status == UserApiRuntimeStatus.ERROR) lxColors.danger else lxColors.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (!isSelectionMode) {
                    Spacer(Modifier.width(8.dp))

                    Switch(
                        checked = source.enabled,
                        enabled=!busy,
                        onCheckedChange = onToggleEnabled,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                            checkedTrackColor = lxColors.accent
                        )
                    )
                }
            }

            if (source.supportedPlatforms.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    source.supportedPlatforms.forEach { (platform, qualities) ->
                        val maxQ = qualities.lastOrNull()?.uppercase().orEmpty()
                        SmallPillBadge(
                            text = "${platform.uppercase()} ${if (maxQ.isNotEmpty()) "· $maxQ" else ""}".trim(),
                            background = lxColors.accentSoft,
                            contentColor = lxColors.accent
                        )
                    }
                }
            }

            if (!isSelectionMode) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onManageDomains,enabled=!busy) {Text("授权域名",maxLines=1)}
                    if (!isTopPriority) {
                        TextButton(
                            onClick = onMoveUp,
                            enabled = !busy,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Icon(Icons.Rounded.ArrowUpward, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("上移", maxLines = 1)
                        }
                    }
                    TextButton(
                        onClick = onTestHealth,
                        enabled = source.enabled && !busy && !isTesting && !isUpdating,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        if (isTesting) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(Modifier.width(3.dp))
                        Text("测速", maxLines = 1)
                    }
                    if (canUpdateOnline) {
                        TextButton(
                            onClick = onUpdateSource,
                            enabled = !busy && !isUpdating && !isTesting,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            if (isUpdating) {
                                CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(3.dp))
                            Text("更新", maxLines = 1)
                        }
                    }
                    IconButton(onClick = onDelete,enabled=!busy) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除", tint = lxColors.danger, modifier = Modifier.size(19.dp))
                    }
                }
            }
        }
    }
}
