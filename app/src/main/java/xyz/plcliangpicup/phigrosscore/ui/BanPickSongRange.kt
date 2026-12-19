package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import xyz.plcliangpicup.phigrosscore.data.BpChart

@Composable
internal fun BpSongRange(catalog: List<BpChart>, selected: Set<String>?, draw: Boolean = false,
    change: (Set<String>?) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val songs = remember(catalog) { catalog.groupBy { it.id }.values.sortedBy { it.first().name.lowercase() } }
    val caption = if (draw) "指定抽曲曲目" else "指定曲目"
    Row(Modifier.fillMaxWidth().clickable { open = true }.heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(caption, Modifier.weight(1f), fontWeight = FontWeight.Medium)
        Text(if (selected == null) "全部曲目" else "已选 ${selected.size} 首", color = BpCyan)
        Icon(Icons.Default.KeyboardArrowRight, null, tint = BpMuted)
    }
    if (!open) return
    Dialog({ open = false }, DialogProperties(usePlatformDefaultWidth = false)) {
        var query by rememberSaveable { mutableStateOf("") }
        var chosen by rememberSaveable { mutableStateOf(ArrayList(selected.orEmpty())) }
        val ids = remember(chosen) { chosen.toSet() }
        var only by rememberSaveable { mutableStateOf(false) }
        val aliasIds = rememberBpAliasIds(query)
        val filtered = remember(songs, query, aliasIds) {
            val term = query.trim()
            songs.filter { charts ->
                val song = charts.first()
                song.id in aliasIds || song.name.contains(term, true) || song.id.contains(term, true)
            }
        }
        val visible = if (only) filtered.filter { it.first().id in ids } else filtered
        Surface(Modifier.fillMaxSize(), color = AppBackground, contentColor = BpText) {
            Column(Modifier.statusBarsPadding().navigationBarsPadding().imePadding()
                .padding(horizontal = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(caption, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    TextButton(onClick = { change(null); open = false }) { Text("恢复全部") }
                    IconButton(onClick = { open = false }) { Icon(Icons.Default.Close, "取消选曲") }
                }
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                    shape = BpShape, placeholder = { Text("搜索曲名、别名或曲目 ID") },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Default.Close, "清除搜索") } })
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(only, { only = !only }, { Text("已选 ${ids.size}") })
                    Spacer(Modifier.weight(1f))
                    TextButton({ chosen = ArrayList(ids + filtered.map { it.first().id }) },
                        enabled = !only && filtered.isNotEmpty()) { Text(if (query.isBlank()) "全选" else "全选搜索结果") }
                    TextButton({ chosen = arrayListOf(); only = false }, enabled = ids.isNotEmpty()) { Text("清空") }
                }
                if (visible.isEmpty()) Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(if (only && ids.isEmpty()) "还没有选择曲目" else "没有匹配的曲目", color = BpMuted)
                } else key(query, only) {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(visible, key = { it.first().id }) { charts ->
                            val song = charts.first()
                            val checked = song.id in ids
                            Row(Modifier.fillMaxWidth().background(if (checked) BpCyan.copy(alpha = .09f) else BpPanelColor, BpShape)
                                .toggleable(checked, role = Role.Checkbox) {
                                    chosen = ArrayList(if (it) ids + song.id else ids - song.id)
                                }.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                BpArtwork(song)
                                Column(Modifier.weight(1f)) {
                                    Text(song.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                    Text(song.id.substringAfter('.', song.id), style = MaterialTheme.typography.labelSmall,
                                        color = BpMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Checkbox(checked, null)
                            }
                        }
                    }
                }
                BpPrimary("确认选择 · ${ids.size} 首", ids.isNotEmpty(), Modifier.padding(vertical = 12.dp)) {
                    change(ids); open = false
                }
            }
        }
    }
}
