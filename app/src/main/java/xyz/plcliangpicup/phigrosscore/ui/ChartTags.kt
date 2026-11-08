@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package xyz.plcliangpicup.phigrosscore.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import xyz.plcliangpicup.phigrosscore.data.*

internal class ChartTagUiStore(val repository: AppRepository, private val owner: String?, private val scope: CoroutineScope) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    var catalog by mutableStateOf(read<ChartTagCatalog>("catalog")); private set
    var summary by mutableStateOf(read<ChartTagSummary>("summary")); private set
    var analysis by mutableStateOf(read<ComprehensiveAnalysis>("analysis")); private set
    private var generatedImage by mutableStateOf(owner?.let { repository.cachedAnalysisImage(it, analysis) })
    private var imageRevision by mutableStateOf(analysis?.imageRevision())
    val analysisImage get() = generatedImage?.takeIf { current() && imageRevision == analysis?.imageRevision() && !repository.timeRewindMode && it.exists() }
    var imageBusy by mutableStateOf(false); private set
    var analysisCached by mutableStateOf(analysis != null); private set
    var available by mutableStateOf(true); private set
    var busy by mutableStateOf(false); private set
    var offline by mutableStateOf(false)
    var error by mutableStateOf<String?>(null); private set
    val votes = mutableStateMapOf<String, List<ChartTagTally>>()
    private inline fun <reified T> read(key: String): T? = owner?.let { runCatching { repository.readChartTagCache(it, key)?.let { value -> json.decodeFromString<T>(value) } }.getOrNull() }
    private suspend inline fun <reified T> cache(key: String, value: T) { owner?.let { repository.writeChartTagCache(it, key, json.encodeToString(value)) } }
    private fun current() = owner != null && repository.chartTagOwner == owner
    private suspend fun refreshNow() {
        if (!current() || repository.timeRewindMode || offline) return
        val c = json.decodeFromString<ChartTagCatalog>(repository.chartTagRequest("chart-tags/catalog"))
        val s = json.decodeFromString<ChartTagSummary>(repository.chartTagRequest("chart-tags/summary"))
        if (current() && c.version == s.version) { catalog = c; summary = s; available = true; cache("catalog", c); cache("summary", s) }
    }
    fun run(block: suspend () -> Unit) { if (busy) return; scope.launch { busy = true; error = null; try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { if (e is ApiException && e.statusCode == 404) { available = false; error = "请更新服务器以使用谱面标签与综合分析" } else error = e.message ?: "请求失败" } finally { busy = false } } }
    fun refresh() = run { refreshNow() }
    private fun voteKey(songId: String) = "votes-" + android.util.Base64.encodeToString(songId.toByteArray(), android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING)
    fun loadChart(songId: String) = run {
        read<List<ChartTagTally>>(voteKey(songId))?.let { votes[songId] = it }
        if (!offline && current()) { val s = json.decodeFromString<ChartTagSummary>(repository.chartTagRequest("chart-tags/chart?song_id=" + java.net.URLEncoder.encode(songId, "UTF-8"))); if (current()) { votes[songId] = s.items; cache(voteKey(songId), s.items) } }
    }
    fun vote(songId: String, difficulty: String, tagId: String, value: Int) = run {
        if (offline || !current()) return@run
        val s = json.decodeFromString<ChartTagSummary>(repository.chartTagRequest("chart-tags/vote", json.encodeToString(ChartTagVote(songId, difficulty, tagId, value)), "PUT"))
        if (current()) { votes[songId] = s.items; cache(voteKey(songId), s.items); analysisCached = true; refreshNow() }
    }
    fun propose(songId: String, difficulty: String, name: String, dimension: String, onDone: () -> Unit) = run {
        if (offline || !current()) return@run
        repository.chartTagRequest("chart-tags/proposals", json.encodeToString(ChartTagProposal(songId, difficulty, name.trim(), dimension)), "POST")
        if (current()) onDone()
    }
    fun loadAnalysis() = run {
        if (offline || !current()) return@run
        val result = json.decodeFromString<ComprehensiveAnalysis>(repository.chartTagRequest("analysis/comprehensive"))
        if (current()) {
            analysis = result; analysisCached = false; cache("analysis", result)
            scope.launch {try {if(current())repository.prefetchAnalysisArtwork(result)}catch(e:CancellationException){throw e}catch(_:Exception){}}
        }
    }
    var imageProgress by mutableFloatStateOf(0f); private set
    var imageArtworkMissing by mutableStateOf(owner?.let { repository.analysisImageArtworkMissing(it) } ?: false); private set
    fun generateImage(snapshot: B30Snapshot?, onDone: () -> Unit) {
        val data = analysis ?: return
        if (imageBusy || busy || !current() || repository.timeRewindMode) return
        if (snapshot == null) { error = "请先刷新成绩"; return }
        imageBusy = true; imageProgress = 0f; error = null
        scope.launch {
            try {
                val result = repository.renderComprehensiveAnalysis(owner!!, data, snapshot, offline) { imageProgress = it }
                if (current() && analysis?.imageRevision() == data.imageRevision()) {
                    generatedImage = result.file; imageArtworkMissing = result.artworkMissing
                    imageRevision = data.imageRevision(); onDone()
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (current()) error = e.message ?: "图片生成失败"
            } finally { imageBusy = false }
        }
    }
}
internal val LocalChartTags = staticCompositionLocalOf<ChartTagUiStore?> { null }
@Composable internal fun ChartTagScope(repository: AppRepository, state: AppUiState, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val owner = if (state.isLoggedIn) repository.chartTagOwner else null
    val store = remember(repository, owner) { ChartTagUiStore(repository, owner, scope) }
    SideEffect { store.offline = state.isOffline }
    LaunchedEffect(owner, state.timeRewindMode, state.isOffline) { if (owner != null && !state.timeRewindMode) store.refresh() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, store, state.timeRewindMode) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && owner != null && !repository.timeRewindMode) store.refresh()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    CompositionLocalProvider(LocalChartTags provides store, content = content)
}

@Composable internal fun ChartTagChips(songId: String, difficulty: String) {
    val store = LocalChartTags.current ?: return
    if (!store.available || store.repository.timeRewindMode) return
    val context = LocalContext.current
    val catalog = store.catalog
    val tallies = (store.votes[songId] ?: store.summary?.items.orEmpty()).filter { it.songId == songId && it.difficulty == difficulty }.associateBy { it.tagId }
    var open by remember(songId, difficulty) { mutableStateOf(false) }
    var newTag by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var dimension by remember { mutableStateOf("") }
    var search by remember { mutableStateOf("") }
    var definition by remember { mutableStateOf<ChartTag?>(null) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        catalog?.tags?.filter { it.active && (tallies[it.id]?.let { v -> v.agree > v.disagree } == true) }?.forEach { tag ->
            AssistChip(onClick = { open = true }, label = { Text(tag.name + " " + ((tallies[tag.id]?.agree ?: 0) - (tallies[tag.id]?.disagree ?: 0))) })
        }
        TextButton(onClick = { open = true; store.loadChart(songId) }, enabled = catalog != null) { Icon(Icons.Default.Add, null, Modifier.size(16.dp)); Text("谱面标签") }
    }
    if (open && !newTag && definition == null && catalog != null) AlertDialog(onDismissRequest = { if (!store.busy) open = false }, title = { Text("$difficulty 谱面标签") }, text = {
        Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(search, { search = it }, label = { Text("搜索标签") }, singleLine = true)
            if (store.offline) Text("离线查看")
            store.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            catalog.dimensions.forEach { d ->
                val tags = catalog.tags.filter { it.active && it.weights.containsKey(d.id) && it.name.contains(search, true) }
                if (tags.isNotEmpty()) {
                    Text(d.name, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    tags.forEach { tag -> val tally = tallies[tag.id]; val mine = tally?.mine ?: 0
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(tag.name, Modifier.weight(1f))
                            IconButton(onClick = { definition = tag }, Modifier.size(36.dp)) { Icon(Icons.Default.Info, "${tag.name}定义", Modifier.size(16.dp)) }
                            FilterChip(selected = mine == 1, enabled = !store.busy && !store.offline, onClick = { store.vote(songId, difficulty, tag.id, if (mine == 1) 0 else 1) }, label = { Text((tally?.agree ?: 0).toString()) }, leadingIcon = { Icon(Icons.Default.ThumbUp, "赞成${tag.name}", Modifier.size(14.dp)) })
                            Spacer(Modifier.width(4.dp))
                            FilterChip(selected = mine == -1, enabled = !store.busy && !store.offline, onClick = { store.vote(songId, difficulty, tag.id, if (mine == -1) 0 else -1) }, label = { Text((tally?.disagree ?: 0).toString()) }, leadingIcon = { Icon(Icons.Default.ThumbDown, "反对${tag.name}", Modifier.size(14.dp)) })
                        }
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = { open = false }, enabled = !store.busy) { Text("完成") } }, dismissButton = { TextButton(onClick = { newTag = true; dimension = catalog.dimensions.first().id }, enabled = !store.busy && !store.offline) { Text("新增标签") } })
    if (newTag && catalog != null) AlertDialog(onDismissRequest = { if (!store.busy) newTag = false }, title = { Text("新增标签") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { if (it.length <= 24) name = it }, label = { Text("标签名称") }, singleLine = true)
            Text("建议归属", style = MaterialTheme.typography.labelMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { catalog.dimensions.forEach { d -> FilterChip(dimension == d.id, { dimension = d.id }, label = { Text(d.name) }) } }
            store.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        TextButton(onClick = {
            store.propose(songId, difficulty, name, dimension) {
                newTag = false
                name = ""
                android.widget.Toast.makeText(context, "标签申请已提交，等待审核", android.widget.Toast.LENGTH_SHORT).show()
            }
        }, enabled = !store.busy && !store.offline && name.isNotBlank()) {
            Text(if (store.busy) "提交中…" else "提交审核")
        }
    }, dismissButton = { TextButton(onClick = { newTag = false }, enabled = !store.busy) { Text("取消") } })
    definition?.let { tag -> AlertDialog(onDismissRequest = { definition = null }, title = { Text(tag.name) }, text = { Text(tag.description) }, confirmButton = { TextButton(onClick = { definition = null }) { Text("关闭") } }) }
}

@Composable internal fun UnifiedSongPage(state: AppUiState, onOpenSong: (String) -> SongScoreResult?, onEnsureSongImage: (SongScoreResult) -> Unit, onGenerateSongImage: (SongScoreResult) -> Unit) {
    val store = LocalChartTags.current
    var query by rememberSaveable { mutableStateOf("") }
    var level by rememberSaveable { mutableStateOf<Int?>(null) }
    var mask by rememberSaveable { mutableIntStateOf(15) }
    var view by rememberSaveable { mutableStateOf("谱面") }
    var selectedTags by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var tagPicker by remember { mutableStateOf(false) }
    var remoteIds by remember { mutableStateOf(emptySet<String>()) }
    val chartList = rememberLazyListState(); val songList = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val difficulties = listOf("EZ", "HD", "IN", "AT")
    LaunchedEffect(query) { remoteIds = emptySet(); if (query.isNotBlank()) { delay(350); try { remoteIds = store?.repository?.searchAchievementSongs(query)?.map { it.id }?.toSet().orEmpty() } catch (e: CancellationException) { throw e } catch (_: Exception) {} } }
    val entries = remember(state.constantTableEntries, query, level, mask, selectedTags, remoteIds, store?.summary, store?.available, state.timeRewindMode) {
        state.constantTableEntries.filter { entry ->
            val song = entry.song; val chart = entry.chart
            (chart.chartConstant?.let { it.isFinite() && it > 0 } == true) &&
            (query.isBlank() || song.id in remoteIds || listOf(song.id, song.name, song.composer).any { it.contains(query.trim(), true) }) &&
                (level == null || chart.chartConstant?.toInt() == level) && (mask and (1 shl difficulties.indexOf(chart.difficulty).coerceAtLeast(0)) != 0) &&
                (state.timeRewindMode || store?.available == false || matchesChartTags(song.id, chart.difficulty, selectedTags, store?.summary))
        }.sortedWith(compareByDescending<ConstantTableEntry> { it.chart.chartConstant }.thenBy { it.song.name }.thenBy { it.chart.difficulty })
    }
    val selected = selectedId?.let { onOpenSong(it) }
    if (selected != null) {
        BackHandler { selectedId = null }
        SongDetailPage(selected, { selectedId = null }, state.songImageFile.takeIf { state.songImageSongId == selected.songId }, state.isGeneratingSongImage && state.songImageSongId == selected.songId, state.songImageGenerationElapsedSeconds, { onEnsureSongImage(selected) }, { onGenerateSongImage(selected) }, backDescription = "返回单曲")
        return
    }
    val groups = entries.groupBy { it.chart.chartConstant }
    val songIds = entries.map { it.song.id }.distinct()
    fun resetScroll() { scope.launch { chartList.scrollToItem(0); songList.scrollToItem(0) } }
    Column(Modifier.fillMaxSize()) {
        PageHeader("单曲")
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf("谱面", "曲目").forEach { title -> FilterChip(view == title, { view = title }, label = { Text(title) }, modifier = Modifier.padding(end = 6.dp)) }
            Spacer(Modifier.weight(1f))
            if (!state.timeRewindMode && store?.catalog != null && store.available) TextButton(onClick = { tagPicker = true }) { Text("标签" + if (selectedTags.isEmpty()) "" else " · ${selectedTags.size}") }
        }
        OutlinedTextField(query, { query = it; resetScroll() }, label = { Text("搜索曲目") }, placeholder = { Text("曲名、别名、曲师或 ID") }, singleLine = true, leadingIcon = { Icon(Icons.Default.Search, null) }, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { FilterChip(level == null, { level = null; resetScroll() }, label = { Text("全部") }) }
            items(state.constantTableEntries.mapNotNull { it.chart.chartConstant?.takeIf { value -> value.isFinite() && value > 0 }?.toInt() }.distinct().sortedDescending()) { v -> FilterChip(level == v, { level = v; resetScroll() }, label = { Text(v.toString()) }) }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { FilterChip(mask == 15, { mask = 15; resetScroll() }, label = { Text("全部") }) }
            items(difficulties) { d -> val bit = 1 shl difficulties.indexOf(d); FilterChip(mask and bit != 0, { mask = mask xor bit; resetScroll() }, label = { Text(d) }) }
        }
        if (selectedTags.isNotEmpty() && !state.timeRewindMode && store?.available == true) FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) { selectedTags.forEach { id -> InputChip(true, { selectedTags = selectedTags - id; resetScroll() }, label = { Text((store?.catalog?.tags?.find { it.id == id }?.name ?: id) + " ×") }) } }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val columns = if (maxWidth >= 1000.dp) 3 else if (maxWidth >= 600.dp) 2 else 1
            LazyColumn(state = if (view == "谱面") chartList else songList, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (entries.isEmpty()) item { Text("没有匹配的谱面", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                if (view == "谱面") groups.forEach { (constant, charts) ->
                    item(key = "constant-$constant") { Text("%.1f".format(constant), color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 6.dp)) }
                    items(charts.chunked(columns), key = { row -> row.joinToString { it.song.id + it.chart.difficulty } }) { row -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { row.forEach { entry -> Box(Modifier.weight(1f)) { ConstantChartCard(entry) { selectedId = entry.song.id } } }; if (row.size < columns) Spacer(Modifier.weight(1f)) } }
                } else items(songIds.chunked(columns), key = { it.joinToString() }) { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { id -> Box(Modifier.weight(1f)) { onOpenSong(id)?.let { song -> SongScoreCard(song) { selectedId = id } } } }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
    if (tagPicker && store?.catalog != null) AlertDialog(onDismissRequest = { tagPicker = false }, title = { Text("谱面标签") }, text = {
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) { store.catalog!!.dimensions.forEach { d ->
            Text(d.name, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { store.catalog!!.tags.filter { it.active && it.weights.containsKey(d.id) }.forEach { tag -> FilterChip(tag.id in selectedTags, { selectedTags = if (tag.id in selectedTags) selectedTags - tag.id else selectedTags + tag.id; resetScroll() }, label = { Text(tag.name) }) } }
        } }
    }, confirmButton = { TextButton(onClick = { tagPicker = false }) { Text("完成") } }, dismissButton = { TextButton(onClick = { selectedTags = emptyList(); resetScroll() }) { Text("清除") } })
}

@Composable internal fun ComprehensiveAnalysisScreen(state: AppUiState) {
    val store = LocalChartTags.current ?: return
    var info by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<AbilityRepresentative?>(null) }
    var showImage by remember { mutableStateOf(false) }
    LaunchedEffect(state.snapshot?.saveUpdatedAt, store.summary?.dataVersion) { while (store.busy) delay(50); store.loadAnalysis() }
    val result = store.analysis
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "header") { AnalysisReveal { Row(verticalAlignment = Alignment.CenterVertically) { Text((result?.let { "已覆盖 ${it.coveredCount} / ${it.sampleCount} 张谱面" } ?: "") + if (store.analysisCached) " · 缓存" else "", modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium); IconButton(onClick = { info = true }) { Icon(Icons.Default.Info, "分析方法") }; IconButton(onClick = { store.loadAnalysis() }, enabled = !store.busy && !store.offline) { Icon(Icons.Default.Refresh, "刷新分析") } } } }
        store.error?.let { message -> item { Text(message, color = MaterialTheme.colorScheme.error) } }
        if (store.busy && result == null) item { CircularProgressIndicator() }
        result?.let { data ->
            item(key = "export") { AnalysisReveal(1) { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onClick = { if (store.analysisImage != null) showImage = true else store.generateImage(state.snapshot) { showImage = true } }, enabled = !store.imageBusy && !store.busy) {
                    if (store.imageBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Icon(Icons.Default.Image, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp)); Text(if (store.imageBusy) "生成中 ${(store.imageProgress * 100).toInt()}%" else if (store.analysisImage != null) "查看图片" else "生成图片")
                }
                if (store.analysisImage != null) IconButton(onClick = { store.generateImage(state.snapshot) { showImage = true } }, enabled = !store.imageBusy && !store.busy) { Icon(Icons.Default.Refresh, "重新生成分析图片") }
            } } }
            item(key = "radar") { AnalysisReveal(2) { Card { AbilityRadar(data.axes, data.axisMax) } } }
            item(key = "terms") { AnalysisReveal(3) { AbilityTagRankings(data) { selected = it } } }
            if (data.strengths.isNotEmpty()) item(key = "strengths") { AnalysisReveal(3) { Text("相对优势 · " + data.axes.filter { it.id in data.strengths }.joinToString { it.name }, fontWeight = FontWeight.Bold) } }
            if (data.weaknesses.isNotEmpty()) item(key = "weaknesses") { AnalysisReveal(4) { Text("相对短板 · " + data.axes.filter { it.id in data.weaknesses }.joinToString { it.name }, fontWeight = FontWeight.Bold) } }
            if (data.coveredCount == 0) item { Text("暂无有效谱面标签", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(data.axes, key = { it.id }) { axis -> AnalysisReveal(3, Modifier.animateItem()) { AbilityAxisCard(axis) { selected = it } } }
        }
    }
    if (info) AlertDialog(onDismissRequest = { info = false }, title = { Text("分析方法") }, text = {
        Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState())) {
            Text("五维图使用当前存档最佳成绩中的不同谱面，按有效标签的可信度和维度映射累计贡献，再除以该谱面有效标签的映射总量。多个同维度技巧增加该谱面的能力占比；维度数值仍为加权平均 RKS。可信权重为（赞成－反对）÷（赞成＋反对＋2）。\n\n细分词条从完整存档选取各自表现最好的最多 5 张谱面，展示可信加权平均 RKS。排序比较本人在相近定数（±0.3）其他技巧谱面上的表现，以最多 5 张成绩的 RKS/定数均值作为基准；不足 3 张对照时退回本人前 30 张平均 RKS，并限制在谱面定数以内。相对差值按可信度加权，以两个中性样本向零收缩，减少偶然成绩影响。\n\n两侧各最多 3 项且不重复。少于 3 张谱面、3 位不同支持者或缺少同定数对照时仍展示，标为初步或待验证，不直接认定明确短板。持平时展示已识别词条，差异较小时标记表现接近。缺少标签不代表能力为零。\n\n倾向图围绕维度均值展开，实力图从零起算；图形展开不改变原始数值。空心节点表示初步结果。结果来自已游玩谱面的最佳成绩记录，不能代表所有谱面的表现。")
        }
    }, confirmButton = { TextButton(onClick = { info = false }) { Text("关闭") } })
    selected?.let { r -> val song = store.repository.songDetail(r.songId, state.snapshot); if (song != null) androidx.compose.ui.window.Dialog(onDismissRequest = { selected = null }, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) { Surface(Modifier.fillMaxSize()) { AnalysisSongDetail(song, state) { selected = null } } } }
    if (showImage) store.analysisImage?.let { AnalysisImagePreview(it,store.imageArtworkMissing) { showImage = false } }
}

@Composable internal fun AbilityTagRankings(data: ComprehensiveAnalysis, onOpenChart: (AbilityRepresentative) -> Unit = {}) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement=Arrangement.spacedBy(12.dp)) {
        if (data.tagStatus in listOf("single", "tied")) {
            Text(if(data.tagStatus=="tied") "表现接近" else "已识别词条",fontWeight=FontWeight.Bold,style=MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                data.identifiedTags.forEach { tag ->
                    AssistChip(onClick={tag.representatives.firstOrNull()?.let(onOpenChart)},label={Text(tag.name+" · %.2f".format(tag.score)+if(tag.preliminary) " · 初步" else "")})
                }
            }
            if(data.tagStatus=="single") Text(data.tagEmptyMessage(),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (data.identifiedTags.isEmpty()) {
            Text(data.tagEmptyMessage(),style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(data.tagStatus=="no_tags")data.tagSuggestions.firstOrNull()?.let { chart -> TextButton(onClick={onOpenChart(chart)}) {Text("添加谱面标签")} }
        } else {
        BoxWithConstraints {
            @Composable fun group(strong: Boolean, modifier: Modifier) {
                val tags=data.rankedTags(strong)
                Column(modifier, verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text(if(strong)"擅长词条" else "薄弱词条",fontWeight=FontWeight.Bold,style=MaterialTheme.typography.titleSmall)
                    if(tags.isEmpty())Text(data.tagEmptyMessage(),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    tags.forEach {tag->
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(tag.name,style=MaterialTheme.typography.bodyMedium)
                                if(tag.preliminary) Text(if(strong) "初步" else "待验证",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text("%.2f".format(tag.score),color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
            if(maxWidth<300.dp)Column(verticalArrangement=Arrangement.spacedBy(24.dp)) {group(true,Modifier.fillMaxWidth());group(false,Modifier.fillMaxWidth())}
            else Row(horizontalArrangement=Arrangement.spacedBy(24.dp)) {group(true,Modifier.weight(1f));group(false,Modifier.weight(1f))}
        }
        if(data.tagStatus=="close")Text("表现接近",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        }
    }
}

@Composable internal fun AbilityAxisCard(axis: AbilityAxis, onOpenChart: (AbilityRepresentative) -> Unit) {
    val charts = remember(axis) { axis.allCharts }
    var expanded by rememberSaveable(axis.id, charts) { mutableStateOf(false) }
    val arrowRotation by animateFloatAsState(if (expanded) 180f else 0f, appSpring(), label = "contribution-arrow")
    Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row { Text(axis.name, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f)); Text(axis.score?.let { "%.4f".format(it) } ?: "—", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold) }
        Text("${axis.sampleCount} 张谱面" + if (axis.preliminary && axis.score != null) " · 初步结果" else "", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        @Composable fun chartRow(r: AbilityRepresentative) { Row(Modifier.fillMaxWidth().clickable { onOpenChart(r) }.padding(vertical = 8.dp)) { Text("${r.songName} · ${r.difficulty}", Modifier.weight(1f)); Text("%.4f".format(r.rks)) } }
        charts.take(3).forEach { chartRow(it) }
        AnimatedVisibility(expanded, enter = fadeIn(appTween(140)) + expandVertically(appTween(220)), exit = fadeOut(appTween(100)) + shrinkVertically(appTween(180))) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { charts.drop(3).forEach { chartRow(it) } }
        }
        if (charts.size > 3) TextButton(onClick = { expanded = !expanded }, modifier = Modifier.align(Alignment.End)) { Text(if (expanded) "收起" else "展开全部（${charts.size}）"); Icon(Icons.Default.ExpandMore, null, Modifier.graphicsLayer { rotationZ = arrowRotation }) }
    } }
}

@Composable private fun AnalysisSongDetail(song: SongScoreResult, state: AppUiState, onBack: () -> Unit) {
    val store = LocalChartTags.current ?: return
    val scope = rememberCoroutineScope()
    var file by remember(song.songId) { mutableStateOf(store.repository.cachedSongImage(song.songId, state.songScoreImageStyle).takeIf { it.exists() }) }
    var generating by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val generate: () -> Unit = {
        if (!generating && !store.offline) scope.launch {
            generating = true
            try { file = store.repository.renderSongScoreImage(song, state.songScoreImageStyle) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "成绩图生成失败" }
            finally { generating = false }
        }
    }
    SongDetailPage(song, onBack, file, generating, 0, { if (file == null) generate() }, generate)
    error?.let { message -> AlertDialog(onDismissRequest = { error = null }, text = { Text(message) }, confirmButton = { TextButton(onClick = { error = null }) { Text("关闭") } }) }
}
