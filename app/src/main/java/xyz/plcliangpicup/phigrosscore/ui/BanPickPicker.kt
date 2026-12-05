package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import xyz.plcliangpicup.phigrosscore.data.BpChart
import xyz.plcliangpicup.phigrosscore.data.SongInfo
import xyz.plcliangpicup.phigrosscore.data.bpLevels
import java.util.Locale

private fun BpChart.rating() = String.format(Locale.ROOT, "%.1f", constant)
private val difficultyTints = listOf(BpGreen, BpCyan, BpRed, BpYellow)

@Composable
internal fun BpTag(text: String, color: Color) {
    Surface(color = color.copy(alpha = .095f), shape = BpShape, border = BorderStroke(1.dp, color.copy(alpha = .28f))) {
        Text(text, Modifier.padding(horizontal = 7.dp, vertical = 4.dp), color = color, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun BpArtwork(chart: BpChart, modifier: Modifier = Modifier.size(width = 72.dp, height = 46.dp)) {
    val context = LocalContext.current
    Box(modifier.clip(BpShape).background(Color(0xFF1B293E)), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Image, null, tint = BpMuted.copy(alpha = .65f), modifier = Modifier.size(21.dp))
        AsyncImage(remember(context, chart.id) { lowArtworkRequest(context, chart.id, illustrationUrl(chart.id)) },
            null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
internal fun BpTrackPicker(chart: BpChart?, enabled: Boolean, open: () -> Unit) {
    Surface(onClick = open, enabled = enabled, modifier = Modifier.fillMaxWidth(), shape = BpShape,
        color = BpSheetColor, border = BorderStroke(1.dp, BpCyan.copy(alpha = .4f))) {
        Row(Modifier.padding(10.dp).heightIn(min = 47.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (chart != null) BpArtwork(chart)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(chart?.name ?: "打开曲库", fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                chart?.let { Text("更换曲目", color = BpMuted, style = MaterialTheme.typography.labelMedium) }
            }
            Icon(Icons.Default.LibraryMusic, if (chart == null) null else "打开曲库", tint = BpCyan)
        }
    }
}

@Composable
internal fun BpDifficultyChoices(pool: List<BpChart>, slots: List<Int>, selected: Int?, enabled: Boolean, choose: (Int) -> Unit) {
    val byLevel = slots.associateBy { pool[it].level }
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        bpLevels.forEach { level ->
            val slot = byLevel[level] ?: return@forEach
            val chart = pool[slot]
            val tint = if (selected == slot) BpYellow else BpCyan
            Surface(
                modifier = Modifier.clip(BpShape).selectable(selected == slot, enabled, Role.RadioButton) { choose(slot) },
                shape = BpShape, color = tint.copy(alpha = if (selected == slot) .17f else .07f),
                border = BorderStroke(1.dp, tint.copy(alpha = if (selected == slot) .62f else .25f)),
            ) {
                Text("${chart.level} ${chart.rating()}", color = tint, style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.heightIn(min = 48.dp).wrapContentHeight().padding(horizontal = 9.dp, vertical = 7.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BpLibrary(
    pool: List<BpChart>, songs: Map<String, List<Int>>, catalog: Map<String, SongInfo>,
    selected: String?, wide: Boolean, initialQuery: String, onDismiss: () -> Unit, choose: (String, String?) -> Unit,
) {
    BpBlurBehindWindow()
    val content: @Composable () -> Unit = { BpLibraryContent(pool, songs, catalog, selected, initialQuery, onDismiss, choose) }
    if (wide) Dialog(onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.widthIn(max = 630.dp).fillMaxWidth(.86f).fillMaxHeight(.80f),
            color = BpSheetColor, contentColor = BpText, shape = BpShape, border = BorderStroke(1.dp, BpLine)) { content() }
    } else ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = BpSheetColor, contentColor = BpText,
        shape = BpShape, modifier = Modifier.fillMaxHeight(.94f),
    ) { content() }
}

@Composable
private fun BpLibraryContent(
    pool: List<BpChart>, songs: Map<String, List<Int>>, catalog: Map<String, SongInfo>,
    selected: String?, initialQuery: String, dismiss: () -> Unit, choose: (String, String?) -> Unit,
) {
    var query by rememberSaveable(initialQuery) { mutableStateOf(initialQuery) }
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    val matches = remember(query, filter, songs, pool, catalog) {
        val words = query.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
        songs.entries.filter { (id, slots) ->
            val info = catalog[id]
            val chart = pool[slots.first()]
            (filter == null || slots.any { pool[it].level == filter }) &&
                words.all { word ->
                    listOf(id, chart.name, info?.chapter, info?.composer).any { it?.contains(word, ignoreCase = true) == true }
                }
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("选择曲目", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text("${matches.size} 首", color = BpMuted, style = MaterialTheme.typography.labelMedium)
            IconButton(onClick = dismiss) { Icon(Icons.Default.Close, "关闭曲库", tint = BpCyan) }
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("搜索曲名、曲包或曲师") }, singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "清空搜索") }
            })
        FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (listOf<String?>(null) + bpLevels).forEach { tier ->
                FilterChip(filter == tier, { filter = tier }, label = { Text(tier ?: "全部") })
            }
        }
        if (matches.isEmpty()) Text("没有匹配的可用曲目", color = BpMuted, modifier = Modifier.padding(vertical = 16.dp))
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(matches, key = { it.key }) { (id, slots) ->
                val chart = pool[slots.first()]
                val info = catalog[id]
                val tint = if (id == selected) BpYellow else BpLine
                Surface(onClick = { choose(id, filter) }, modifier = Modifier.fillMaxWidth(), color = BpPanelColor, shape = BpShape,
                    border = BorderStroke(1.dp, tint.copy(alpha = .8f))) {
                    Row(Modifier.padding(9.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        BpArtwork(chart, Modifier.size(width = 76.dp, height = 56.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(chart.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            val metadata = listOfNotNull(info?.composer, info?.chapter).filter(String::isNotBlank).joinToString(" · ")
                            if (metadata.isNotEmpty()) Text(metadata, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = BpMuted, style = MaterialTheme.typography.labelSmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                slots.map { pool[it] }.sortedBy { bpLevels.indexOf(it.level) }.forEach {
                                    BpTag(it.level, difficultyTints.getOrElse(bpLevels.indexOf(it.level)) { BpCyan })
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BpChartRecord(chart: BpChart, subtitle: String, tint: Color) {
    Surface(Modifier.fillMaxWidth(), shape = BpShape, color = tint.copy(alpha = .055f),
        border = BorderStroke(1.dp, tint.copy(alpha = .29f))) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            BpArtwork(chart, Modifier.size(width = 52.dp, height = 39.dp))
            Column(Modifier.weight(1f)) {
                Text(chart.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                Text(subtitle, color = BpMuted, style = MaterialTheme.typography.labelSmall)
            }
            BpTag("${chart.level} ${chart.rating()}", tint)
        }
    }
}

@Composable
internal fun BpSelectionCard(chart: BpChart, player: String, chapter: String, tint: Color) {
    Surface(Modifier.fillMaxWidth(), shape = BpShape, color = Color.White.copy(alpha = .055f),
        border = BorderStroke(1.dp, tint.copy(alpha = .26f))) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text("${chart.name} [${chart.level}]", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Text(listOf(player, chapter, chart.rating()).filter(String::isNotBlank).joinToString(" · "),
                color = BpMuted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun BpDialog(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BpBlurBehindWindow()
    Dialog(onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.widthIn(max = 500.dp).fillMaxWidth(.92f),
            shape = BpShape, border = BorderStroke(1.dp, Color(0xFF385367)), color = BpSheetColor, contentColor = BpText,
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "关闭") }
                }
                content()
            }
        }
    }
}

@Composable
internal fun BpSubmitDialog(chart: BpChart, player: String, ban: Boolean, enabled: Boolean, onDismiss: () -> Unit, submit: () -> Unit) {
    val tint = if (ban) BpRed else BpCyan
    BpDialog("确认提交", onDismiss) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BpConfirmationField("操作", if (ban) "禁用谱面" else "选择谱面", tint, Modifier.weight(1f))
            BpConfirmationField("难度", "${chart.level} ${chart.rating()}", BpYellow, Modifier.weight(1f))
        }
        BpChartRecord(chart, listOfNotNull(player, chart.version?.let { "v$it" }).joinToString(" · "), tint)
        Text(if (ban) "禁用后，所有选手都无法再选择这张谱面。" else "选择后，这张谱面将计入本局选曲。", color = BpMuted,
            style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f).heightIn(min = 48.dp), shape = BpShape) { Text("取消") }
            BpPrimary("确认提交", enabled, Modifier.weight(1f), submit)
        }
    }
}

@Composable
private fun BpConfirmationField(label: String, value: String, tint: Color, modifier: Modifier) {
    Surface(modifier, shape = BpShape, color = BpPanelColor, border = BorderStroke(1.dp, tint.copy(alpha = .30f))) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(3.dp).height(44.dp).background(tint.copy(alpha = .7f)))
            Column(Modifier.padding(9.dp)) {
                Text(label, color = BpMuted, style = MaterialTheme.typography.labelMedium)
                Text(value, color = tint, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}
