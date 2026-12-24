package com.lxpure.music.ui.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lxpure.music.core.musicsdk.MobilePublicCatalogue
import com.lxpure.music.core.musicsdk.MobileCatalogueSearchResult
import com.lxpure.music.domain.model.MusicSource
import com.lxpure.music.domain.model.Track
import com.lxpure.music.ui.components.SmallActionPill
import com.lxpure.music.ui.components.TrackBatchSelectionBar
import com.lxpure.music.ui.components.TrackListItem
import com.lxpure.music.ui.components.rememberTrackSelectionState
import com.lxpure.music.ui.theme.LocalLxColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

data class PendingSearchRequest(
    val id: Long,
    val query: String
)

private enum class SearchScope(val label: String, val source: MusicSource?) {
    ALL("聚合去重", null),
    WY("网易云", MusicSource.WY),
    TX("QQ音乐", MusicSource.TX),
    KW("酷我", MusicSource.KW),
    KG("酷狗", MusicSource.KG)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchScreen(
    aggregator: MobilePublicCatalogue,
    searchHistory: List<String>,
    currentTrackId: String?,
    isPlaying: Boolean,
    bottomPadding: Dp,
    pendingSearchRequest: PendingSearchRequest? = null,
    onConsumeSearchRequest: (Long) -> Unit = {},
    onSaveSearchQuery: (String) -> Unit,
    onClearSearchHistory: () -> Unit,
    onPlayTracks: (List<Track>, Int) -> Unit,
    onTrackMore: (Track) -> Unit,
    onLocalSearch: () -> Unit,
    onBatchDownload: ((List<Track>) -> Unit)? = null,
    batchSelectSeedTrackId: String? = null,
    onConsumeBatchSelectSeed: (() -> Unit)? = null
) {
    val lxColors = LocalLxColors.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val scopeRowState = rememberLazyListState()
    val resultsListState = rememberLazyListState()

    val enabledScopes=SearchScope.entries.filter { it.source in aggregator.supportedSearchSources ||
        it.source==null && aggregator.supportedSearchSources.size>1 }
    val defaultScope=enabledScopes.firstOrNull()?:SearchScope.ALL
    var query by remember { mutableStateOf("") }
    var selectedScope by remember { mutableStateOf(defaultScope) }
    var results by remember { mutableStateOf<List<Track>>(emptyList()) }
    var isSearching by remember { mutableStateOf(false) }
    var hasSearched by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var searchWarning by remember { mutableStateOf<String?>(null) }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    var searchGen by remember { mutableLongStateOf(0L) }
    var lastConsumedRequestId by remember { mutableLongStateOf(0L) }
    val currentOnConsumeSearchRequest by rememberUpdatedState(onConsumeSearchRequest)
    val selection = rememberTrackSelectionState()

    LaunchedEffect(batchSelectSeedTrackId, results) {
        val seedId = batchSelectSeedTrackId ?: return@LaunchedEffect
        if (onBatchDownload != null && results.any { !it.isLocal && it.source != MusicSource.HTTPS }) {
            val idx = results.indexOfFirst { it.id == seedId }
            selection.enter(seedId, idx)
        }
        onConsumeBatchSelectSeed?.invoke()
    }

    fun executeSearch(keyword: String = query, targetScope: SearchScope = selectedScope) {
        val trimmed = keyword.trim().take(120)
        if (trimmed.isEmpty()) return
        focusManager.clearFocus()
        keyboardController?.hide()
        onSaveSearchQuery(trimmed)
        searchJob?.cancel()
        val gen = ++searchGen
        results = emptyList()
        isSearching = true
        hasSearched = true
        searchError = null
        searchWarning = null
        searchJob = scope.launch {
            try {
                val found = if (targetScope.source == null) {
                    aggregator.searchWithAvailability(trimmed)
                } else {
                    MobileCatalogueSearchResult(aggregator.searchSinglePlatform(targetScope.source,trimmed,1,30),emptyList())
                }
                if (searchGen == gen) {
                    results = found.tracks
                    if(found.unavailable.isNotEmpty()) {
                        val titles=found.unavailable.joinToString("、"){it.shortLabel}
                        if(found.tracks.isEmpty())searchError="搜索暂未完成：${titles}未返回结果。"
                        else searchWarning="${titles}暂未返回结果，以下为其余平台的歌曲。"
                    }
                    isSearching = false
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (searchGen == gen) {
                    results = emptyList()
                    searchError = targetScope.source?.shortLabel?.let { "${it}暂未返回结果，请稍后重试。" }
                        ?: "搜索失败，请检查网络连接后重试"
                    isSearching = false
                }
            }
        }
    }

    LaunchedEffect(pendingSearchRequest?.id) {
        val req = pendingSearchRequest ?: return@LaunchedEffect
        if (req.id == lastConsumedRequestId) return@LaunchedEffect
        lastConsumedRequestId = req.id
        currentOnConsumeSearchRequest(req.id)
        val trimmed = req.query.trim()
        if (trimmed.isNotEmpty()) {
            query = trimmed
            selectedScope = defaultScope
            scopeRowState.scrollToItem(0)
            executeSearch(trimmed, defaultScope)
        }
    }

    LaunchedEffect(searchGen) {
        if (searchGen > 0L) {
            selection.exit()
            resultsListState.scrollToItem(0)
        }
    }

    var searchFocused by remember { mutableStateOf(false) }
    val searchInteractionSource = remember { MutableInteractionSource() }
    val searchHovered by searchInteractionSource.collectIsHoveredAsState()
    val searchShape = RoundedCornerShape(16.dp)
    val searchBorderColor = if (searchFocused || searchHovered) lxColors.accent else lxColors.hairline

    Column(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (selection.active && event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                    selection.exit()
                    true
                } else false
            }
    ) {
        // Minimalist Header + Floating Pill Search Bar
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Text(
                    text = "搜索",
                    style = MaterialTheme.typography.headlineLarge,
                    color = lxColors.textPrimary,
                    modifier = Modifier.padding(horizontal = 2.dp).weight(1f)
                )
                androidx.compose.material3.TextButton(onLocalSearch){Text("本地搜索")}
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(searchShape)
                    .background(lxColors.surfaceElevated)
                    .border(BorderStroke(1.dp, searchBorderColor), searchShape)
                    .hoverable(searchInteractionSource)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = if (searchFocused || searchHovered) lxColors.accent else lxColors.textTertiary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text(
                                text = "搜索歌曲、歌手或专辑",
                                style = MaterialTheme.typography.bodyLarge,
                                color = lxColors.textTertiary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it.take(120) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = lxColors.textPrimary),
                            cursorBrush = SolidColor(lxColors.accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { executeSearch() }),
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { searchFocused = it.isFocused }
                        )
                    }
                    if (query.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "清除",
                            tint = lxColors.textTertiary,
                            modifier = Modifier
                                .size(20.dp)
                                .clickable {
                                    searchGen++
                                    searchJob?.cancel()
                                    searchJob = null
                                    query = ""
                                    results = emptyList()
                                    hasSearched = false
                                    isSearching = false
                                    searchError = null
                                    searchWarning = null
                                }
                        )
                    }
                }
            }

            // Platform Scope Chips
            LazyRow(
                state = scopeRowState,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(enabledScopes) { item ->
                    val active = item == selectedScope
                    Surface(
                        onClick = {
                            selectedScope = item
                            if (query.isNotBlank()) executeSearch(query, item)
                        },
                        shape = RoundedCornerShape(50),
                        color = if (active) lxColors.accent else lxColors.surfaceElevated,
                        border = BorderStroke(1.dp, if (active) lxColors.accent else lxColors.hairline)
                    ) {
                        Text(
                            text = item.label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold
                            ),
                            color = if (active) MaterialTheme.colorScheme.onPrimary else lxColors.textSecondary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        }

        // Body
        when {
            isSearching -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = lxColors.accent, strokeWidth = 2.4.dp)
                }
            }

            !hasSearched -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .imePadding()
                        .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = bottomPadding),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    if (searchHistory.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("最近搜索", style = MaterialTheme.typography.titleMedium, color = lxColors.textSecondary)
                            IconButton(onClick = onClearSearchHistory, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "清空历史", tint = lxColors.textTertiary, modifier = Modifier.size(18.dp))
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            searchHistory.forEach { term ->
                                Surface(
                                    onClick = {
                                        query = term
                                        executeSearch(term)
                                    },
                                    shape = RoundedCornerShape(50),
                                    color = lxColors.surfaceElevated
                                ) {
                                    Text(
                                        text = term,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = lxColors.textPrimary,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                                    )
                                }
                            }
                        }
                    } else {
                        Box(Modifier.fillMaxSize().padding(bottom = 80.dp), contentAlignment = Alignment.Center) {
                            Text(
                                text = "输入歌名或歌手搜索",
                                style = MaterialTheme.typography.bodyMedium,
                                color = lxColors.textTertiary
                            )
                        }
                    }
                }
            }

            searchError != null -> {
                Box(Modifier.fillMaxSize().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(searchError ?: "搜索失败", color = lxColors.textSecondary)
                        OutlinedButton(
                            onClick = { executeSearch(query, selectedScope) },
                            shape = RoundedCornerShape(50)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("重试")
                        }
                    }
                }
            }

            results.isEmpty() -> {
                Box(Modifier.fillMaxSize().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text("没有找到相关歌曲，换个关键词或平台试试", color = lxColors.textSecondary)
                        OutlinedButton(
                            onClick = { executeSearch(query, selectedScope) },
                            shape = RoundedCornerShape(50)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("重新搜索")
                        }
                    }
                }
            }

            else -> {
                val hasDownloadable = remember(results, onBatchDownload) {
                    onBatchDownload != null && results.any { !it.isLocal && it.source != MusicSource.HTTPS }
                }
                if (selection.active && hasDownloadable && onBatchDownload != null) {
                    TrackBatchSelectionBar(
                        tracks = results,
                        selection = selection,
                        onDownloadSelected = { chosen ->
                            onBatchDownload(chosen)
                            selection.exit()
                        }
                    )
                }
                LazyColumn(
                    state = resultsListState,
                    modifier = Modifier.imePadding(),
                    contentPadding = PaddingValues(bottom = bottomPadding)
                ) {
                    searchWarning?.let {warning->item(key="provider_availability") {
                        Text(warning,modifier=Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=8.dp),
                            style=MaterialTheme.typography.bodySmall,color=lxColors.textSecondary)
                    } }
                    item(key = "results_table_header") {
                        Column(modifier = Modifier.fillMaxWidth().padding(top = 2.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 18.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Spacer(Modifier.width(61.dp))
                                Text(
                                    text = "歌曲",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = lxColors.textTertiary,
                                    modifier = Modifier.weight(1f)
                                )
                                if (hasDownloadable) {
                                    SmallActionPill(
                                        icon = Icons.Rounded.Checklist,
                                        label = if (selection.active) "退出多选" else "多选"
                                    ) {
                                        if (selection.active) selection.exit() else selection.enter()
                                    }
                                    Spacer(Modifier.width(12.dp))
                                }
                                Text(
                                    text = "已下载 / 时长",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = lxColors.textTertiary
                                )
                                Spacer(Modifier.width(34.dp))
                            }
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 18.dp),
                                color = lxColors.hairline
                            )
                        }
                    }
                    itemsIndexed(results, key = { idx, t -> "${t.id}_$idx" }) { index, track ->
                        val canSelect = hasDownloadable && !track.isLocal && track.source != MusicSource.HTTPS
                        TrackListItem(
                            track = track,
                            isCurrent = track.id == currentTrackId,
                            isPlaying = isPlaying && track.id == currentTrackId,
                            showSourceBadge = true,
                            selectionMode = selection.active,
                            isSelected = track.id in selection.selectedIds,
                            onCtrlClick = if (canSelect) ({ selection.toggle(track.id, index) }) else null,
                            onShiftClick = if (canSelect) ({ selection.selectRange(results, index) }) else null,
                            onClick = {
                                if (selection.active) {
                                    if (canSelect) selection.toggle(track.id, index)
                                } else {
                                    onPlayTracks(results, index)
                                }
                            },
                            onMoreClick = { onTrackMore(track) }
                        )
                    }
                }
            }
        }
    }
}
