package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Button
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import xyz.plcliangpicup.phigrosscore.data.B30Snapshot
import xyz.plcliangpicup.phigrosscore.data.ConstantTableEntry
import xyz.plcliangpicup.phigrosscore.data.PushAdvice
import xyz.plcliangpicup.phigrosscore.data.PushApReference
import xyz.plcliangpicup.phigrosscore.data.PushChartKey
import xyz.plcliangpicup.phigrosscore.data.PushEvidence
import xyz.plcliangpicup.phigrosscore.data.PushPlan
import xyz.plcliangpicup.phigrosscore.data.PushStep
import xyz.plcliangpicup.phigrosscore.data.loadPushApReferences
import xyz.plcliangpicup.phigrosscore.data.parsePushTarget
import xyz.plcliangpicup.phigrosscore.data.planPushAdvice
import xyz.plcliangpicup.phigrosscore.data.pushChart
import xyz.plcliangpicup.phigrosscore.data.pushDisplayRks

@Composable
internal fun PushAdviceRoute(state: AppUiState, onSync: () -> Unit) {
    val store = LocalChartTags.current
    val updatedAt = state.snapshot?.saveUpdatedAt
    val catalog = store?.catalog
    val summary = store?.summary
    val analysis = store?.analysis?.takeIf { updatedAt != null && it.saveUpdatedAt == updatedAt }
    val evidence = remember(catalog, summary, analysis) { PushEvidence(catalog, summary, analysis) }
    LaunchedEffect(store, updatedAt, summary?.dataVersion, state.isOffline) {
        if (updatedAt != null && store != null && !state.isOffline &&
            (analysis == null || analysis.dataVersion != summary?.dataVersion)
        ) {
            while (store.busy) delay(50)
            store.loadAnalysis(prefetchArtwork = false)
        }
    }
    var openedSongId by rememberSaveable { mutableStateOf<String?>(null) }
    val apReferences = remember(store, updatedAt) { mutableMapOf<PushChartKey, PushApReference>() }
    val loadApReferences: (suspend (List<PushChartKey>) -> Map<PushChartKey, PushApReference>)? =
        if (store != null && state.isLoggedIn && !state.isOffline) {
            { keys ->
                apReferences.putAll(loadPushApReferences(keys.filterNot(apReferences::containsKey)) { key ->
                    store.repository.fetchChartAchievementRates(key.songId, key.difficulty)
                })
                apReferences.filterKeys { it in keys }
            }
        } else null
    PushAdviceScreen(
        snapshot = state.snapshot,
        catalog = state.constantTableEntries,
        syncing = state.isLoading,
        canSync = state.hasStoredSessionToken || state.isLoggedIn,
        onSync = onSync,
        onOpenChart = if (store != null) { key -> openedSongId = key.songId } else null,
        evidence = evidence,
        loadApReferences = loadApReferences,
    )
    openedSongId?.let { songId ->
        store?.repository?.songDetail(songId, state.snapshot)?.let { song ->
            Dialog(onDismissRequest = { openedSongId = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                Surface(Modifier.fillMaxSize()) {
                    AnalysisSongDetail(song, state) { openedSongId = null }
                }
            }
        }
    }
}

@Composable
internal fun PushAdviceScreen(
    snapshot: B30Snapshot?,
    catalog: List<ConstantTableEntry>,
    syncing: Boolean,
    canSync: Boolean,
    onSync: () -> Unit,
    onOpenChart: ((PushChartKey) -> Unit)? = null,
    evidence: PushEvidence = remember { PushEvidence() },
    loadApReferences: (suspend (List<PushChartKey>) -> Map<PushChartKey, PushApReference>)? = null,
) {
    var input by rememberSaveable { mutableStateOf("") }
    var requested by rememberSaveable { mutableStateOf<Int?>(null) }
    var attempt by remember { mutableStateOf(0) }
    var excluded by remember { mutableStateOf(setOf<PushChartKey>()) }
    var showAlternative by rememberSaveable(requested) { mutableStateOf(false) }
    var showApStretch by rememberSaveable(requested) { mutableStateOf(false) }
    val target = parsePushTarget(input)
    val submission = requested.takeIf { it == target }
    val focus = LocalFocusManager.current
    val resultKey = remember(snapshot, submission, catalog, evidence, excluded, attempt) { Any() }
    var outcome by remember(resultKey) { mutableStateOf<Result<PushAdvice>?>(null) }
    LaunchedEffect(resultKey, loadApReferences != null) {
        if (snapshot == null || submission == null) return@LaunchedEffect
        try {
            val charts = withContext(Dispatchers.Default) { catalog.map(ConstantTableEntry::pushChart) }
            val initial = withContext(Dispatchers.Default) { planPushAdvice(snapshot, charts, submission, evidence, excluded) }
            outcome = Result.success(initial)
            if (loadApReferences != null && initial.apReferenceKeys.isNotEmpty()) {
                val references = loadApReferences(initial.apReferenceKeys)
                if (references.isNotEmpty()) outcome = Result.success(withContext(Dispatchers.Default) {
                    planPushAdvice(snapshot, charts, submission, evidence, excluded, apReferences = references)
                })
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (outcome == null) outcome = Result.failure(failure)
        }
    }
    val calculate = {
        if (target != null && snapshot != null && !syncing) {
            focus.clearFocus()
            if (requested != target) excluded = emptySet()
            requested = target
            attempt++
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = AppReadableMaxWidth).fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = AppPageHorizontalPadding, vertical = AppSectionSpacing),
            verticalArrangement = Arrangement.spacedBy(AppSectionSpacing),
        ) {
            val current = snapshot?.totalRks?.takeIf { it.isFinite() }?.let(::pushDisplayRks)
            Surface(shape = MaterialTheme.shapes.medium, color = AppSurface) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            PushStatus("当前 RKS")
                            Text(current?.let(::formatPushNumber) ?: "—", fontFamily = AppNumericFont,
                                fontSize = 34.sp, lineHeight = 42.sp, fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedTextField(
                            value = input,
                            onValueChange = { if (it.length <= 6) input = it },
                            modifier = Modifier.weight(1.25f),
                            shape = MaterialTheme.shapes.small,
                            label = { Text("目标 RKS") },
                            textStyle = MaterialTheme.typography.titleLarge.copy(fontFamily = AppNumericFont),
                            singleLine = true,
                            isError = input.isNotBlank() && target == null && !input.endsWith("."),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { calculate() }),
                        )
                    }
                    if (input.isNotBlank() && target == null && !input.endsWith(".")) {
                        Text("请输入大于 0、最多两位小数的 RKS", color = AppDanger, style = MaterialTheme.typography.bodySmall)
                    }
                    if (current != null) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        for (delta in listOf(1, 5, 10)) {
                            TextButton(onClick = {
                                input = formatPushNumber(current + delta)
                                focus.clearFocus()
                            }) { Text("+" + formatPushNumber(delta), color = if (target == current + delta) AppAccent else AppTextMuted) }
                        }
                        if (canSync) TextButton(onClick = onSync, enabled = !syncing) {
                            Text(if (syncing) "同步中…" else "同步成绩")
                        }
                    }
                    if (snapshot == null && canSync) {
                        Button(onClick = onSync, enabled = !syncing, modifier = Modifier.fillMaxWidth()) { Text("同步成绩") }
                    } else Button(onClick = calculate, enabled = target != null && snapshot != null && !syncing,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp), shape = MaterialTheme.shapes.small) {
                        Text("计算建议")
                    }
                }
            }
            if (excluded.isNotEmpty()) TextButton(onClick = { excluded = emptySet() }) { Text("恢复已换谱面") }
            val result = outcome?.getOrNull()
            when {
                syncing -> LinearProgressIndicator(Modifier.fillMaxWidth())
                snapshot == null -> PushStatus(if (canSync) "同步成绩后可计算推分方案" else "登录并同步成绩后可使用")
                submission == null -> Unit
                outcome == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                result == null -> PushStatus("计算失败，请重试")
                result.insufficientSave -> PushStatus("完整成绩不足，请同步成绩后重试")
                result.reached -> PushStatus("已达到目标 RKS")
                else -> {
                    result.recommended?.let { plan ->
                        PushPlanCard("推荐方案", plan, onOpenChart) { excluded = excluded + it }
                    } ?: if (result.explore.isEmpty()) PushStatus("本次未找到可行组合") else Unit
                    result.milestone?.let { PushPlanCard("阶段目标", it, onOpenChart) { key -> excluded = excluded + key } }
                    result.alternative?.let { plan ->
                        val best = requireNotNull(result.recommended)
                        val label = when {
                            plan.apCount > best.apCount -> "备选：谱面更少，需 AP"
                            plan.apCount < best.apCount -> "备选：降低 AP 依赖"
                            else -> "备选：谱面更少，难度更高"
                        }
                        TextButton(onClick = { showAlternative = !showAlternative }) { Text(if (showAlternative) "收起备选" else label) }
                        if (showAlternative) PushPlanCard("备选方案", plan, onOpenChart)
                    }
                    result.apStretch?.let { plan ->
                        TextButton(onClick = { showApStretch = !showApStretch }) {
                            Text(if (showApStretch) "收起 AP 冲刺参考" else "AP 冲刺参考")
                        }
                        if (showApStretch) PushPlanCard("仅供冲刺参考", plan, onOpenChart)
                    }
                    if (result.explore.isNotEmpty()) {
                        Text("探新谱 · 任选一张", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        PushSteps(result.explore, onOpenChart) { excluded = excluded + it }
                    }
                }
            }
        }
    }
}

@Composable
private fun PushStatus(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun PushPlanCard(
    title: String,
    plan: PushPlan,
    onOpenChart: ((PushChartKey) -> Unit)?,
    onReplaceChart: ((PushChartKey) -> Unit)? = null,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("联合模拟 RKS ${formatPushNumber(pushDisplayRks(plan.exactRks))}",
                color = AppAccent, style = MaterialTheme.typography.titleSmall)
        }
        PushSteps(plan.steps, onOpenChart, onReplaceChart)
        if (plan.steps.any { it.limitedReference }) PushStatus("同档参考较少")
    }
}

@Composable
private fun PushSteps(steps: List<PushStep>, onOpenChart: ((PushChartKey) -> Unit)?, onReplaceChart: ((PushChartKey) -> Unit)?) {
    Surface(shape = MaterialTheme.shapes.medium, color = AppSurface) {
        Column(Modifier.fillMaxWidth()) {
            steps.forEachIndexed { index, step ->
                if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 14.dp),
                    color = MaterialTheme.colorScheme.outlineVariant)
                PushStepRow(step, onOpenChart, onReplaceChart)
            }
        }
    }
}

@Composable
private fun PushStepRow(
    step: PushStep,
    onOpenChart: ((PushChartKey) -> Unit)?,
    onReplaceChart: ((PushChartKey) -> Unit)?,
) {
    val chart = step.chart
    val key = chart.key
    val click = if (onOpenChart == null) Modifier else Modifier.clickable(onClickLabel = "查看单曲") { onOpenChart(key) }
    val context = LocalContext.current
    val artwork = remember(context, key.songId) { lowArtworkRequest(context, key.songId, illustrationUrl(key.songId)) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
        Row(Modifier.fillMaxWidth().then(click), verticalAlignment = Alignment.CenterVertically) {
            AsyncImage(artwork, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.size(96.dp, 54.dp)
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
                    .background(AppSurfaceRaised))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(chart.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("${key.difficulty} ${"%.1f".format(Locale.ROOT, chart.constant)}",
                    color = difficultyInk(key.difficulty), style = MaterialTheme.typography.labelMedium)
            }
            if (onOpenChart != null) Icon(Icons.Default.ChevronRight, null, tint = AppTextMuted)
        }
        val current = step.current?.let { "%.4f%%".format(Locale.ROOT, it.accuracy) }
        val target = (if (step.target.estimated) "%.2f%%" else "%.4f%%").format(Locale.ROOT, step.target.accuracy)
        val goal = when {
            step.target.ap -> "$target（需 AP）"
            step.target.estimated -> "$target（估算）"
            else -> target
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(androidx.compose.ui.text.buildAnnotatedString {
                    append(if (current == null) "目标 ACC " else "$current  →  ")
                    pushStyle(androidx.compose.ui.text.SpanStyle(color = AppAccent, fontWeight = FontWeight.Bold))
                    append(goal)
                    pop()
                }, color = AppTextMuted, fontFamily = AppNumericFont, fontSize = 15.sp)
            }
            if (onReplaceChart != null) TextButton(onClick = { onReplaceChart(key) }) { Text("换一张") }
        }
        if (step.reason.isNotBlank()) Text(step.reason, color = AppTextMuted, style = MaterialTheme.typography.bodySmall)
    }
}

private fun formatPushNumber(hundredths: Int) = "%.2f".format(Locale.ROOT, hundredths / 100.0)
