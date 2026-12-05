package xyz.plcliangpicup.phigrosscore.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import xyz.plcliangpicup.phigrosscore.data.ChartTagSummary
import xyz.plcliangpicup.phigrosscore.data.ConstantTableEntry
import xyz.plcliangpicup.phigrosscore.data.SongScoreResult
import xyz.plcliangpicup.phigrosscore.data.constantTableLevels
import xyz.plcliangpicup.phigrosscore.data.matchesChartTags

internal val songBrowserDifficulties = listOf("EZ", "HD", "IN", "AT")

internal enum class SongBrowserOrder(val label: String, val byVersion: Boolean = false) {
    CONSTANT_DESCENDING("定数倒序"),
    CONSTANT_ASCENDING("定数正序"),
    VERSION_ASCENDING("上线版本正序", byVersion = true),
    VERSION_DESCENDING("上线版本倒序", byVersion = true),
}

@Serializable
internal data class SongBrowserFilters(
    val order: SongBrowserOrder = SongBrowserOrder.CONSTANT_DESCENDING,
    val chapter: String? = null,
    val version: String? = null,
    val constant: Double? = null,
    val constantLevel: Int? = null,
    val difficulties: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
) {
    fun activeCount(tagsAvailable: Boolean): Int = listOf(
        order != SongBrowserOrder.CONSTANT_DESCENDING,
        chapter != null,
        version != null,
        constant != null || constantLevel != null,
        difficulties.isNotEmpty(),
        tagsAvailable && tags.isNotEmpty(),
    ).count { it }

    companion object {
        private val savedFiltersJson = Json { ignoreUnknownKeys = true }
        val saver = Saver<SongBrowserFilters, String>(
            save = { savedFiltersJson.encodeToString(it) },
            restore = { savedFiltersJson.decodeFromString<SongBrowserFilters>(it) },
        )
    }
}

internal fun sortSongVersions(versions: Collection<String>, descending: Boolean): List<String> {
    val parts = versions.distinct().associateWith { version -> version.split('.').map { it.toIntOrNull() ?: 0 } }
    val ascending = Comparator<String> { left, right ->
        val a = parts.getValue(left)
        val b = parts.getValue(right)
        (0 until maxOf(a.size, b.size)).firstNotNullOfOrNull { index ->
            (a.getOrNull(index) ?: 0).compareTo(b.getOrNull(index) ?: 0).takeIf { it != 0 }
        } ?: left.compareTo(right)
    }
    return parts.keys.sortedWith(if (descending) ascending.reversed() else ascending)
}

internal fun browseSongCharts(
    source: List<ConstantTableEntry>,
    query: String,
    remoteIds: Set<String>,
    filters: SongBrowserFilters,
    tagSummary: ChartTagSummary?,
): List<ConstantTableEntry> {
    val needle = query.trim()
    val entries = source.filter { (song, chart) ->
        val constant = chart.chartConstant ?: return@filter false
        constant.isFinite() && constant > 0.0 &&
            (needle.isEmpty() || song.id in remoteIds || song.name.contains(needle, true) ||
                song.composer.contains(needle, true) || song.id.contains(needle, true)) &&
            (filters.chapter == null || song.chapter == filters.chapter) &&
            (filters.version == null || song.release?.version == filters.version) &&
            (filters.constant == null || constant == filters.constant) &&
            (filters.constantLevel == null || constant.toInt() == filters.constantLevel) &&
            (filters.difficulties.isEmpty() || chart.difficulty in filters.difficulties) &&
            (tagSummary == null || matchesChartTags(song.id, chart.difficulty, filters.tags, tagSummary))
    }
    val constantOrder = compareBy<ConstantTableEntry> { it.chart.chartConstant }
    val byConstant = if (filters.order == SongBrowserOrder.CONSTANT_ASCENDING) constantOrder else constantOrder.reversed()
    val primaryOrder = if (filters.order.byVersion) {
        val versionOrder = sortSongVersions(
            entries.mapNotNull { it.song.release?.version },
            descending = filters.order == SongBrowserOrder.VERSION_DESCENDING,
        ).withIndex().associate { (index, version) -> version to index }
        compareBy<ConstantTableEntry> { versionOrder[it.song.release?.version] ?: Int.MAX_VALUE }.then(byConstant)
    } else {
        byConstant
    }
    return entries.sortedWith(primaryOrder.thenBy { it.song.name }.thenBy { it.song.id }.thenBy { it.chart.difficulty })
}

@Composable
internal fun UnifiedSongPage(
    state: AppUiState,
    onOpenSong: (String) -> SongScoreResult?,
    onEnsureSongImage: (SongScoreResult) -> Unit,
    onGenerateSongImage: (SongScoreResult) -> Unit,
) {
    val store = LocalChartTags.current
    val tagCatalog = store?.catalog?.takeIf { store.available && !state.timeRewindMode && store.summary != null }
    val tagSummary = store?.summary?.takeIf { tagCatalog != null }
    var query by rememberSaveable { mutableStateOf("") }
    var chartView by rememberSaveable { mutableStateOf(true) }
    var filters by rememberSaveable(stateSaver = SongBrowserFilters.saver) { mutableStateOf(SongBrowserFilters()) }
    var showFilters by rememberSaveable { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    val chartList = rememberLazyGridState()
    val songList = rememberLazyGridState()
    fun resetScroll() {
        chartList.requestScrollToItem(0)
        songList.requestScrollToItem(0)
    }

    val repository = store?.repository
    var remoteResults by remember(repository) { mutableStateOf<Pair<String, Set<String>>?>(null) }
    val needle = query.trim()
    LaunchedEffect(needle, repository, state.isOffline) {
        if (needle.isEmpty() || repository == null || state.isOffline) return@LaunchedEffect
        delay(350)
        try {
            remoteResults = needle to repository.searchAchievementSongs(needle).map { it.id }.toSet()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Local matches are already visible while alias search is unavailable.
        }
    }
    val remoteIds = remoteResults?.takeIf { it.first == needle }?.second.orEmpty()
    val source = state.constantTableEntries
    val entries = remember(source, needle, remoteIds, filters, tagSummary) {
        browseSongCharts(source, needle, remoteIds, filters, tagSummary)
    }
    val selected = selectedId?.let(onOpenSong)
    if (selected != null) {
        BackHandler { selectedId = null }
        SongDetailPage(
            selected,
            onBack = { selectedId = null },
            songImageFile = state.songImageFile.takeIf { state.songImageSongId == selected.songId },
            isGeneratingSongImage = state.isGeneratingSongImage && state.songImageSongId == selected.songId,
            songImageGenerationElapsedSeconds = state.songImageGenerationElapsedSeconds,
            onEnsureSongImage = { onEnsureSongImage(selected) },
            onGenerateSongImage = { onGenerateSongImage(selected) },
            backDescription = "返回单曲",
        )
        return
    }

    val groups = remember(entries, chartView, filters.order) {
        val visibleEntries = if (chartView) entries else entries.distinctBy { it.song.id }
        visibleEntries.groupBy { entry ->
            when {
                filters.order.byVersion -> entry.song.release?.let { "v${it.version}" } ?: "上线版本未知"
                chartView -> "%.1f".format(entry.chart.chartConstant)
                else -> null
            }
        }
    }
    val constantsByLevel = remember(source) {
        source.mapNotNull { it.chart.chartConstant?.takeIf { value -> value.isFinite() && value > 0 } }
            .distinct().sortedDescending().groupBy(Double::toInt)
    }
    val quickLevels = remember(constantsByLevel) { constantsByLevel.keys.toList() }
    fun selectLevel(level: Int?) {
        filters = filters.copy(constantLevel = level, constant = null)
        resetScroll()
    }

    val activeCount = filters.activeCount(tagCatalog != null)
    Column(Modifier.fillMaxSize()) {
        PageHeader("单曲")
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(chartView, { chartView = true }, label = { Text("谱面") }, modifier = Modifier.padding(end = 6.dp))
            FilterChip(!chartView, { chartView = false }, label = { Text("曲目") })
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { showFilters = true }) {
                Icon(Icons.Default.FilterList, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (activeCount == 0) "筛选" else "筛选 · $activeCount")
            }
        }
        OutlinedTextField(
            query,
            { query = it; resetScroll() },
            label = { Text("搜索曲目") },
            placeholder = { Text("曲名、别名、曲师或 ID") },
            singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item {
                FilterChip(
                    selected = filters.constantLevel == null && filters.constant == null,
                    onClick = { selectLevel(null) },
                    label = { Text("全部") },
                )
            }
            items(quickLevels, key = { it }) { level ->
                FilterChip(
                    selected = filters.constantLevel == level && filters.constant == null,
                    onClick = { selectLevel(level) },
                    label = { Text(level.toString()) },
                )
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val columns = if (maxWidth >= 1_000.dp) 3 else if (maxWidth >= 600.dp) 2 else 1
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = if (chartView) chartList else songList,
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (groups.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(if (chartView) "没有匹配的谱面" else "没有匹配的曲目", color = AppTextMuted)
                }
                groups.forEach { (heading, members) ->
                    if (heading != null) item(key = "section:$heading", span = { GridItemSpan(maxLineSpan) }) {
                        Text(heading, color = AppAccent, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 6.dp))
                    }
                    items(members, key = { if (chartView) "chart:${it.song.id}:${it.chart.difficulty}" else "song:${it.song.id}" }) { entry ->
                        if (chartView) {
                            ConstantChartCard(entry) { selectedId = entry.song.id }
                        } else {
                            onOpenSong(entry.song.id)?.let { song -> SongScoreCard(song) { selectedId = entry.song.id } }
                        }
                    }
                }
            }
        }
    }
    if (showFilters) {
        val chapters = remember(source) { source.map { it.song.chapter }.filter(String::isNotBlank).distinct().sorted() }
        val versions = remember(source) { sortSongVersions(source.mapNotNull { it.song.release?.version }, descending = true) }
        val constantOptions = remember(source, constantsByLevel) {
            constantTableLevels(source).flatMap { level ->
                listOf(level.toString()) + constantsByLevel[level].orEmpty().map(Double::toString)
            }
        }
        SongBrowserFilterSheet(
            filters,
            chapters,
            versions,
            constantOptions,
            tagCatalog,
            onDismiss = { showFilters = false },
            onApply = {
                filters = it
                resetScroll()
                showFilters = false
            },
        )
    }
}
