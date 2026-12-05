package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal fun musicGameRankValue(value: Long?, board: String): String = when {
    value == null -> "—"
    board == "wins" -> "$value 胜"
    else -> "${value / 1000}.${(value % 1000).toString().padStart(3, '0')} 秒"
}

@Composable
internal fun MusicGameLeaderboardCard(
    kind: String,
    board: String,
    songCount: Int,
    ui: MusicGameUiState,
    canRefresh: Boolean,
    onBoardChange: (String) -> Unit,
    onRefresh: () -> Unit,
) {
    val data = ui.leaderboard?.takeIf {
        it.kind == kind && it.board == board && (board != "time" || it.songCount == songCount)
    }
    var expanded by remember(kind, board, songCount) { mutableStateOf(false) }
    Card(
        Modifier.fillMaxWidth().animateContentSize(appTween(180)),
        colors = CardDefaults.cardColors(containerColor = AppSurface),
        shape = RoundedCornerShape(18.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (kind == "letter") {
                    listOf("wins" to "胜场榜", "time" to "用时榜").forEach { (value, label) ->
                        FilterChip(selected = board == value, onClick = { onBoardChange(value) }, label = { Text(label) })
                    }
                } else {
                    Text("胜场榜", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onRefresh, enabled = canRefresh && !ui.boardLoading) {
                    Icon(Icons.Default.Refresh, "刷新排行榜", tint = AppAccent)
                }
            }
            if (board == "time") Text("单人 · ${if (songCount in 1..20) songCount else "—"} 首", color = AppTextMuted)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (board == "wins") "我的胜场" else "我的最佳用时", Modifier.weight(1f), color = AppTextMuted)
                Text(musicGameRankValue(data?.myValue, board), color = AppAccent, fontWeight = FontWeight.SemiBold)
            }
            if (ui.boardLoading) LinearProgressIndicator(Modifier.fillMaxWidth())
            ui.boardError?.let { Text(it, color = AppDanger, style = MaterialTheme.typography.bodySmall) }
            if (data?.items?.isEmpty() == true) Text("暂无记录", color = AppTextMuted)
            data?.items?.take(if (expanded) 100 else 3)?.forEach { row ->
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${row.rank}", color = AppAccent)
                    SponsorNickname(row.nickname, row.sponsorHighlight, Modifier.weight(1f))
                    Text(musicGameRankValue(row.value, board), color = AppAccent)
                }
            }
            if ((data?.items?.size ?: 0) > 3) TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
                Text(if (expanded) "收起榜单" else "查看完整榜单")
            }
        }
    }
}
