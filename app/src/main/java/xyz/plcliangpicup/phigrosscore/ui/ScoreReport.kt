package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import xyz.plcliangpicup.phigrosscore.data.*
import java.util.Locale
import java.util.UUID

private val reportControls = Regex("""[\p{Cc}\p{Zl}\p{Zp}\u202A-\u202E\u2066-\u2069]""")
private fun String.reportField() = replace(reportControls, " ").trim().take(128)

internal val LeaderboardEntry.reportName: String
    get() = nickname?.reportField()?.ifBlank { null } ?: alias?.reportField()?.ifBlank { null } ?: "Phigros Player"

internal enum class ScoreReason(val label: String) {
    RKS("RKS 异常增长"), CHALLENGE("课题模式成绩异常"), OTHER("其他异常")
}

internal fun LeaderboardEntry.reportDraft(id: String, reason: ScoreReason, note: String): FeedbackDraft {
    require(user.isNotBlank() && rank > 0 && score.isFinite())
    require(note.length <= 500 && (reason != ScoreReason.OTHER || note.isNotBlank()))
    val body = buildString {
        appendLine("公开标识：" + user.reportField())
        appendLine("玩家：$reportName")
        appendLine("排名：#$rank · RKS " + "%.4f".format(Locale.US, score))
        appendLine("成绩更新时间：" + updatedAt.reportField().ifBlank { "未知" })
        if (reason == ScoreReason.CHALLENGE) {
            appendLine("课题模式：" + (challengeModeLabel(challengeModeRank) ?: "榜单未显示"))
        }
        appendLine("原因：" + reason.label)
        if (note.isNotBlank()) append("补充说明：" + note.trim())
    }
    return FeedbackDraft(id, "【排行榜举报】" + reason.label, body.trim(), emptyList())
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ScoreReportSheet(entry: LeaderboardEntry, repository: AppRepository, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var reason by rememberSaveable { mutableStateOf<ScoreReason?>(null) }
    var note by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }
    var sent by rememberSaveable { mutableStateOf(false) }
    // Preserve the request ID on retries after a lost response.
    val id = rememberSaveable(reason, note.trim()) { UUID.randomUUID().toString() }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { !busy || it != SheetValue.Hidden })
    ModalBottomSheet(onDismissRequest = { if (!busy) close() }, sheetState = sheet, containerColor = AppSurface) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
            .padding(horizontal = AppPageHorizontalPadding).padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (sent) "举报已提交" else "举报异常成绩", style = MaterialTheme.typography.headlineSmall)
            Row(Modifier.fillMaxWidth().background(AppSurfaceRaised, MaterialTheme.shapes.medium).padding(14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("#" + entry.rank, color = AppAccent, style = MaterialTheme.typography.titleMedium)
                Text(entry.reportName, Modifier.weight(1f).padding(horizontal = 10.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("%.4f RKS".format(Locale.US, entry.score), style = MaterialTheme.typography.labelLarge)
            }
            if (sent) {
                Text("管理员将核查这条成绩。可在「设置 → 我的反馈」查看进度和回复。", color = AppTextMuted)
                Button(close, Modifier.fillMaxWidth()) { Text("完成") }
                return@Column
            }
            if (reason == ScoreReason.CHALLENGE) {
                Text("课题模式 · " + (challengeModeLabel(entry.challengeModeRank) ?: "榜单未显示"),
                    color = AppAccent, style = MaterialTheme.typography.labelLarge)
            }
            Column(Modifier.selectableGroup()) {
                ScoreReason.entries.forEach { option ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(reason == option, enabled = !busy, role = Role.RadioButton,
                            onClick = { reason = option; failed = false }),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(reason == option, onClick = null, enabled = !busy)
                        Text(option.label, Modifier.padding(start = 12.dp))
                    }
                }
            }
            OutlinedTextField(note, { if (it.length <= 500) { note = it; failed = false } },
                Modifier.fillMaxWidth(), enabled = !busy, minLines = 3, maxLines = 5,
                label = { Text(if (reason == ScoreReason.OTHER) "补充说明（必填）" else "补充说明（选填）") },
                placeholder = { Text(if (reason == ScoreReason.CHALLENGE) "可填写课题等级变化或异常发生时间" else "请描述异常情况或发生时间") },
                supportingText = { Text(note.length.toString() + " / 500") }, shape = MaterialTheme.shapes.small)
            Text("将附上玩家公开标识、昵称、排名、RKS 和成绩更新时间，供管理员核查。", style = MaterialTheme.typography.bodySmall, color = AppTextMuted)
            if (failed) Text("未能确认提交结果，内容已保留，请重试。", color = AppDanger)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(close, Modifier.weight(1f).heightIn(min = 48.dp), enabled = !busy) { Text("取消") }
                Button(onClick = {
                    val selected = reason ?: return@Button
                    if (busy) return@Button
                    busy = true
                    failed = false
                    scope.launch {
                        try {
                            repository.createFeedback(entry.reportDraft(id, selected, note))
                            sent = true
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            busy = false
                        }
                    }
                }, modifier = Modifier.weight(1.5f).heightIn(min = 48.dp),
                    enabled = !busy && reason != null && (reason != ScoreReason.OTHER || note.isNotBlank())) {
                    Text(if (busy) "提交中…" else if (failed) "重新提交" else "提交举报")
                }
            }
        }
    }
}