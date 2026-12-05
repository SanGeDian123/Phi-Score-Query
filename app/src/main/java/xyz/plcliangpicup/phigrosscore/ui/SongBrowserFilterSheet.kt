@file:OptIn(
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class,
)

package xyz.plcliangpicup.phigrosscore.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import xyz.plcliangpicup.phigrosscore.data.ChartTagCatalog

private enum class SongFilterField(val label: String) {
    CHAPTER("章节"),
    VERSION("上线版本"),
    CONSTANT("定数"),
}

@Composable
internal fun SongBrowserFilterSheet(
    applied: SongBrowserFilters,
    chapters: List<String>,
    versions: List<String>,
    constantOptions: List<String>,
    tagCatalog: ChartTagCatalog?,
    onDismiss: () -> Unit,
    onApply: (SongBrowserFilters) -> Unit,
) {
    var draft by rememberSaveable(stateSaver = SongBrowserFilters.saver) { mutableStateOf(applied) }
    var picker by rememberSaveable { mutableStateOf<SongFilterField?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val currentPicker = picker
    val selectedConstant = draft.constantLevel?.toString() ?: draft.constant?.toString()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = AppSurface,
    ) {
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(.9f).padding(horizontal = 20.dp),
        ) {
            if (currentPicker != null) {
                BackHandler { picker = null }
                SongFilterOptionList(
                    field = currentPicker,
                    values = when (currentPicker) {
                        SongFilterField.CHAPTER -> chapters
                        SongFilterField.VERSION -> versions
                        SongFilterField.CONSTANT -> constantOptions
                    },
                    selected = when (currentPicker) {
                        SongFilterField.CHAPTER -> draft.chapter
                        SongFilterField.VERSION -> draft.version
                        SongFilterField.CONSTANT -> selectedConstant
                    },
                    onBack = { picker = null },
                    onSelect = {
                        draft = when (currentPicker) {
                            SongFilterField.CHAPTER -> draft.copy(chapter = it)
                            SongFilterField.VERSION -> draft.copy(version = it)
                            SongFilterField.CONSTANT -> {
                                val level = it?.toIntOrNull()
                                draft.copy(constantLevel = level, constant = if (level == null) it?.toDoubleOrNull() else null)
                            }
                        }
                        picker = null
                    },
                )
                return@Column
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("筛选", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(
                    onClick = { draft = SongBrowserFilters() },
                    enabled = draft != SongBrowserFilters(),
                ) { Text("重置") }
            }
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(bottom = 12.dp),
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SongFilterChips("难度") {
                            FilterChip(draft.difficulties.isEmpty(), { draft = draft.copy(difficulties = emptyList()) }, label = { Text("全部") })
                            songBrowserDifficulties.forEach { difficulty ->
                                val selected = difficulty in draft.difficulties
                                FilterChip(selected, {
                                    val next = if (selected) draft.difficulties - difficulty else draft.difficulties + difficulty
                                    draft = draft.copy(difficulties = next.takeUnless { it.size == songBrowserDifficulties.size }.orEmpty())
                                }, label = { Text(difficulty) })
                            }
                        }
                        SongFilterOptionButton(SongFilterField.CONSTANT, selectedConstant) { picker = SongFilterField.CONSTANT }
                    }
                }
                item {
                    SongFilterChips("排序") {
                        SongBrowserOrder.entries.forEach { order ->
                            FilterChip(
                                selected = draft.order == order,
                                onClick = { draft = draft.copy(order = order) },
                                label = { Text(order.label) },
                            )
                        }
                    }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        SongFilterOptionButton(SongFilterField.CHAPTER, draft.chapter) { picker = SongFilterField.CHAPTER }
                        SongFilterOptionButton(SongFilterField.VERSION, draft.version) { picker = SongFilterField.VERSION }
                    }
                }
                if (tagCatalog != null) {
                    item { Text("谱面标签", style = MaterialTheme.typography.titleMedium) }
                    items(tagCatalog.dimensions, key = { "tag:${it.id}" }) { dimension ->
                        val tags = tagCatalog.tags.filter { it.active && dimension.id in it.weights }
                        if (tags.isNotEmpty()) SongFilterChips(dimension.name) {
                            tags.forEach { tag ->
                                val selected = tag.id in draft.tags
                                FilterChip(selected, {
                                    draft = draft.copy(tags = if (selected) draft.tags - tag.id else draft.tags + tag.id)
                                }, label = { Text(tag.name) })
                            }
                        }
                    }
                }
            }
            Button(onClick = { onApply(draft) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp)) {
                Text("应用")
            }
        }
    }
}

@Composable
private fun SongFilterChips(title: String, content: @Composable FlowRowScope.() -> Unit) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), content = content)
    }
}

private fun SongFilterField.display(value: String?): String = when {
    value == null -> "全部"
    this == SongFilterField.VERSION -> "v$value"
    this == SongFilterField.CONSTANT -> if (value.toIntOrNull() != null) "${value}级" else value
    value == "Single" -> "单曲精选集"
    else -> musicGameScopeName(value)
}

@Composable
private fun SongFilterOptionButton(field: SongFilterField, value: String?, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Text(field.label, Modifier.weight(1f))
        Text(field.display(value), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Icon(Icons.Default.ChevronRight, contentDescription = null, modifier = Modifier.size(16.dp))
    }
}

@Composable
private fun SongFilterOptionList(
    field: SongFilterField,
    values: List<String>,
    selected: String?,
    onBack: () -> Unit,
    onSelect: (String?) -> Unit,
) {
    var query by rememberSaveable(field) { mutableStateOf("") }
    val needle = query.trim()
    val matches = remember(values, needle, field) {
        values.filter { field.display(it).contains(needle, true) || it.contains(needle, true) }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回筛选") }
        Text(field.label, style = MaterialTheme.typography.titleLarge)
    }
    OutlinedTextField(
        value = query,
        onValueChange = { query = it },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text("搜索${field.label}") },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
    )
    LazyColumn(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        contentPadding = PaddingValues(vertical = 8.dp),
    ) {
        if (needle.isEmpty()) item(key = "all") { SongFilterOptionRow(field, null, selected, onSelect) }
        if (matches.isEmpty() && needle.isNotEmpty()) item { Text("没有匹配的选项", color = AppTextMuted, modifier = Modifier.padding(12.dp)) }
        items(matches, key = { "option:$it" }) { value -> SongFilterOptionRow(field, value, selected, onSelect) }
    }
}

@Composable
private fun SongFilterOptionRow(
    field: SongFilterField,
    value: String?,
    selected: String?,
    onSelect: (String?) -> Unit,
) {
    val checked = value == selected
    ListItem(
        headlineContent = { Text(field.display(value)) },
        trailingContent = {
            if (checked) Icon(Icons.Default.Check, contentDescription = null, tint = AppAccent)
        },
        colors = ListItemDefaults.colors(containerColor = AppSurface),
        modifier = Modifier.selectable(checked, onClick = { onSelect(value) }, role = Role.RadioButton),
    )
}
