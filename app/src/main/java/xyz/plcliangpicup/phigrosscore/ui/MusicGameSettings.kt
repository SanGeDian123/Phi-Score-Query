package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal fun musicGameScopeName(id: String): String = when {
    id == "Legacy" -> "过去的章节"
    id == "Single" -> "单曲精选集 (Single)"
    id == "Rizline" -> "Rizline 精选集"
    id.startsWith("Chapter ") -> "第 ${id.removePrefix("Chapter ")} 章"
    else -> id
}

@Composable
internal fun DefaultLetterCountDialog(defaultCount: Int, onDismiss: () -> Unit, onSave: (Int) -> Unit) {
    var count by rememberSaveable { mutableIntStateOf(defaultCount) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("默认曲目数量") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                for (row in (1..20).chunked(4)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (value in row) {
                            FilterChip(
                                selected = count == value,
                                onClick = { count = value },
                                modifier = Modifier.weight(1f),
                                label = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Text(value.toString()) } },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(count) }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun MusicGameScopeDialog(
    ui: MusicGameUiState, scopes: List<String>, onRetry: () -> Unit,
    onDismiss: () -> Unit, onApply: (List<String>) -> Unit,
) {
    var selected by rememberSaveable { mutableStateOf(ArrayList(scopes)) }
    val options = ui.scopes.orEmpty()
    val available = options.filter { it.id in selected }.sumOf { it.songCount }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("限定范围") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (ui.scopesLoading && options.isEmpty()) {
                    CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).size(26.dp), strokeWidth = 2.dp)
                }
                ui.scopesError?.let { error ->
                    Text(error, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = onRetry, enabled = !ui.scopesLoading) { Text("重试") }
                }
                if (ui.scopes?.isEmpty() == true) Text("暂无可选章节或精选集")
                for ((isMain, label) in listOf(true to "主线章节", false to "精选集")) {
                    val group = options.filter { it.isMain == isMain }.let { entries ->
                        if (isMain) entries.sortedBy { it.id.removePrefix("Chapter ").toIntOrNull() ?: 0 } else entries
                    }
                    if (group.isEmpty()) continue
                    Text(label, Modifier.padding(top = 10.dp, bottom = 4.dp),
                        color = AppAccent, style = MaterialTheme.typography.titleSmall)
                    for (scope in group) {
                        val checked = scope.id in selected
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(checked, role = Role.Checkbox) { value ->
                                    selected = ArrayList(if (value) selected + scope.id else selected - scope.id)
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked, onCheckedChange = null)
                            Text(musicGameScopeName(scope.id), Modifier.weight(1f).padding(horizontal = 10.dp))
                            Text("${scope.songCount} 首", color = AppTextMuted, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onApply(selected) }, enabled = selected.isEmpty() || available >= 5) {
                Text(if (selected.isNotEmpty() && available < 5) "至少 5 首" else "应用")
            }
        },
        dismissButton = {
            TextButton(onClick = { onApply(emptyList()) }) { Text("不限") }
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
