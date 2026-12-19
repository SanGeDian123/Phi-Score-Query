@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
    fun loadAnalysis(prefetchArtwork: Boolean = true) = run {
        if (offline || !current()) return@run
        val result = json.decodeFromString<ComprehensiveAnalysis>(repository.chartTagRequest("analysis/comprehensive"))
        if (current()) {
            analysis = result; analysisCached = false; cache("analysis", result)
            if (prefetchArtwork) {
                scope.launch {try {if(current())repository.prefetchAnalysisArtwork(result)}catch(e:CancellationException){throw e}catch(_:Exception){}}
            }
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
            if (data.algorithmVersion in setOf("best30-tags-v4-full-save", "best30-tags-v3-shares", "best30-tags-v2", "best30-tags-v1")) item {
                Text("当前为旧版参考谱面，更新服务端并刷新后生效", style = MaterialTheme.typography.labelMedium)
            }
            if (data.coveredCount == 0) item { Text("暂无有效谱面标签", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(data.axes, key = { it.id }) { axis -> AnalysisReveal(3, Modifier.animateItem()) { AbilityAxisCard(axis) { selected = it } } }
        }
    }
    if (info) AlertDialog(onDismissRequest = { info = false }, title = { Text("分析方法") }, text = {
        Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState())) {
            Text("五维图使用当前存档最佳成绩中的不同谱面，按有效标签的可信度和维度映射累计贡献，再除以该谱面有效标签的映射总量。参考谱面要求该维占谱内总权重至少 30%、达到主维权重的 60%，且该谱该维至少有两位不同支持者。主维谱优先，同档按单谱 RKS、谱内占比排序。维度数值仍为加权平均 RKS。可信权重为（赞成－反对）÷（赞成＋反对＋2）。\n\n细分词条从完整存档选取 RKS 最高的至多 5 张谱面，与本人定数差在 ±0.3 内的其他谱面比较。对照至少 3 张，使用其中 RKS 最高的至多 5 张。相对差值按标签可信度加权，并向零收缩。\n\n词条至少需要 3 张样本、3 位不同支持者，且每张样本均有同难度对照。相对差值达到 +0.05 RKS 列入擅长，达到 −0.05 RKS 列入薄弱，各最多 3 项。点击词条可查看等效 RKS 和样本谱面。\n\n倾向图围绕维度均值展开，实力图从零起算；图形展开不改变原始数值。空心节点表示初步结果。结果来自已游玩谱面的最佳成绩记录，不能代表所有谱面的表现。")
        }
    }, confirmButton = { TextButton(onClick = { info = false }) { Text("关闭") } })
    selected?.let { r -> val song = store.repository.songDetail(r.songId, state.snapshot); if (song != null) androidx.compose.ui.window.Dialog(onDismissRequest = { selected = null }, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) { Surface(Modifier.fillMaxSize()) { AnalysisSongDetail(song, state) { selected = null } } } }
    if (showImage) store.analysisImage?.let { AnalysisImagePreview(it,store.imageArtworkMissing) { showImage = false } }
}

@Composable internal fun AbilityTagRankings(data: ComprehensiveAnalysis, onOpenChart: (AbilityRepresentative) -> Unit = {}) {
    val samples = data.identifiedTags
    val strong = data.rankedTags(true)
    val weak = data.rankedTags(false)
    val hasRankings = strong.isNotEmpty() || weak.isNotEmpty()
    var showSamples by rememberSaveable { mutableStateOf(false) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (hasRankings) {
                BoxWithConstraints {
                    @Composable fun group(title: String, tags: List<AbilityTagStat>, modifier: Modifier) {
                        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                            if (tags.isEmpty()) Text(data.tagEmptyMessage(), style = MaterialTheme.typography.bodySmall)
                            tags.forEach { tag ->
                                Row(
                                    Modifier.fillMaxWidth().clickable { selectedId = tag.id }.padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(tag.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                    Text("%+.2f RKS".format(tag.rankingScore), color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                    if (maxWidth < 300.dp) Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        group("擅长词条", strong, Modifier.fillMaxWidth())
                        group("薄弱词条", weak, Modifier.fillMaxWidth())
                    } else Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        group("擅长词条", strong, Modifier.weight(1f))
                        group("薄弱词条", weak, Modifier.weight(1f))
                    }
                }
                TextButton(onClick = { showSamples = !showSamples }) {
                    Text(if (showSamples) "收起样本词条" else "查看样本词条")
                }
            } else {
                Text(data.tagEmptyMessage(), style = MaterialTheme.typography.bodyMedium)
                if (data.tagStatus == "no_tags") data.tagSuggestions.firstOrNull()?.let { chart ->
                    TextButton(onClick = { onOpenChart(chart) }) { Text("添加谱面标签") }
                }
            }
            if (samples.isNotEmpty() && (!hasRankings || showSamples)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    samples.forEach { tag ->
                        AssistChip(onClick = { selectedId = tag.id }, label = { Text(tag.name) })
                    }
                }
            }
        }
    }

    samples.firstOrNull { it.id == selectedId }?.let { tag ->
        AlertDialog(
            onDismissRequest = { selectedId = null },
            title = { Text(tag.name) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("等效 RKS · %.2f".format(tag.score))
                    if (tag.preliminary) Text("证据不足", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    tag.representatives.forEach { chart ->
                        TextButton(onClick = { selectedId = null; onOpenChart(chart) }) {
                            Text("%s · %s · %.2f RKS".format(chart.songName, chart.difficulty, chart.rks))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { selectedId = null }) { Text("关闭") } },
        )
    }
}

@Composable internal fun AbilityAxisCard(axis: AbilityAxis, onOpenChart: (AbilityRepresentative) -> Unit) {
    val remaining = remember(axis) { axis.allCharts.filterNot { it in axis.representatives } }
    var expanded by rememberSaveable(axis) { mutableStateOf(false) }
    val arrowRotation by animateFloatAsState(if (expanded) 180f else 0f, appSpring(), label = "contribution-arrow")
    Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row { Text(axis.name, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f)); Text(axis.score?.let { "%.4f".format(it) } ?: "—", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold) }
        Text("${axis.sampleCount} 张谱面" + if (axis.preliminary && axis.score != null) " · 初步结果" else "", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        @Composable fun chartRow(r: AbilityRepresentative) { Row(Modifier.fillMaxWidth().clickable { onOpenChart(r) }.padding(vertical = 8.dp)) { Text("${r.songName} · ${r.difficulty}", Modifier.weight(1f)); Text("%.4f".format(r.rks)) } }
        if (!expanded && axis.representatives.isEmpty()) Text("暂无代表谱面", style = MaterialTheme.typography.bodyMedium)
        axis.representatives.forEach { chartRow(it) }
        AnimatedVisibility(expanded, enter = fadeIn(appTween(140)) + expandVertically(appTween(220)), exit = fadeOut(appTween(100)) + shrinkVertically(appTween(180))) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { remaining.forEach { chartRow(it) } }
        }
        if (remaining.isNotEmpty()) TextButton(onClick = { expanded = !expanded }, modifier = Modifier.align(Alignment.End)) { Text(if (expanded) "收起" else "展开全部（${axis.sampleCount}）"); Icon(Icons.Default.ExpandMore, null, Modifier.graphicsLayer { rotationZ = arrowRotation }) }
    } }
}

@Composable internal fun AnalysisSongDetail(song: SongScoreResult, state: AppUiState, onBack: () -> Unit) {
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
