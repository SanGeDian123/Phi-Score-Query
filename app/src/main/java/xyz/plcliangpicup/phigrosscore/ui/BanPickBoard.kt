package xyz.plcliangpicup.phigrosscore.ui

import android.content.ClipData
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import xyz.plcliangpicup.phigrosscore.data.*
import java.util.Locale

private fun phaseTitle(phase: String) = when (phase) {
    "ban" -> "禁用阶段"
    "pick" -> "选曲阶段"
    "confirm" -> "确认结果"
    "done" -> "禁选完成"
    "expired" -> "房间已截止"
    "archived" -> "旧规则房间 · 已归档"
    else -> "等待开始"
}

@Composable
private fun phaseTint(phase: String) = when (phase) {
    "ban" -> BpRed
    "done" -> BpGreen
    "confirm" -> BpYellow
    else -> BpCyan
}

@Composable
internal fun BpBoard(room: BpRoom, busy: Boolean, catalog: Map<String, SongInfo> = emptyMap(), submit: (Int, Int?) -> Unit) {
    val pool = room.charts.orEmpty()
    val local = room.code.isEmpty()
    val active = (1..room.members).filter(room::canAct)
    var chosenSeat by rememberSaveable(room.code) { mutableIntStateOf(1) }
    val actor = if (!local) room.seat else chosenSeat.takeIf { it in active } ?: active.firstOrNull() ?: chosenSeat
    val canAct = room.canAct(actor) && !busy
    val selecting = room.phase in setOf("ban", "pick")
    val slots = remember(pool, room.moves, room.rules) { room.availableSlots() }
    val availableSongs = remember(pool, slots) { slots.groupBy { pool[it].id } }
    var song by rememberSaveable(room.code, room.phase, actor) { mutableStateOf<String?>(null) }
    var level by rememberSaveable(room.code, room.phase, actor) { mutableStateOf<String?>(null) }
    val songSlots = availableSongs[song].orEmpty()
    val slot = songSlots.firstOrNull { pool[it].level == level }
    val chart = (slot ?: songSlots.firstOrNull())?.let(pool::get)
    var library by rememberSaveable(room.code, room.phase, actor) { mutableStateOf(false) }
    var confirming by rememberSaveable(room.code, room.phase, actor) { mutableStateOf(false) }
    var sentSlot by rememberSaveable(room.code, room.phase, actor) { mutableStateOf<Int?>(null) }
    var showRules by rememberSaveable(room.code) { mutableStateOf(false) }
    val bans = remember(room.moves) { room.moves.filter { it.kind == "ban" } }
    val picks = remember(room.moves) { room.moves.filter { it.kind == "pick" } }
    val drawn = remember(room.moves) { room.moves.filter { it.kind == "random" } }
    // Only reveal a newly received draw. Opening an existing result skips the roll.
    var revealed by remember(room.code, room.starts) { mutableStateOf(drawn.isNotEmpty()) }
    if (!revealed && drawn.isNotEmpty() && drawn.all { it.slot in pool.indices }) {
        BpRandomReveal(room, pool, drawn) { revealed = true }
        return
    }
    val phase = room.phase
    val tint = phaseTint(phase)

    val unavailable = song != null && (songSlots.isEmpty() || level != null && slot == null)
    val accepted = sentSlot != null && room.moves.any { it.slot == sentSlot && it.seat == actor && it.kind == phase }
    LaunchedEffect(unavailable) { if (unavailable) confirming = false }
    LaunchedEffect(accepted) {
        if (accepted) {
            sentSlot = null
            song = null
            level = null
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= 660.dp
        LazyColumn(
            Modifier.widthIn(max = 850.dp).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (selecting) {
                item { BpTurnHeader(room, tint) { showRules = true } }
                item { BpTurnSeats(room, actor, local, tint) { chosenSeat = it } }
            } else {
                item { BpRoomHeader(room, tint) { showRules = true } }
                item {
                    BpSeats(room, if (active.isEmpty()) 0 else actor, local && active.isNotEmpty()) { chosenSeat = it }
                }
            }
            if (phase != "done" && !(selecting && room.readOnly)) item {
                BpPanel {
                    if (!selecting) Text("对局进度", style = MaterialTheme.typography.titleLarge)
                    when {
                        room.readOnly && phase == "confirm" ->
                            Text("选手已确认 ${room.confirmed.size}/${room.rules.players}", color = BpMuted)
                        selecting -> {
                            val remaining = room.quota - room.moves.count { it.kind == phase && it.seat == actor }
                            if (remaining > 0) {
                                BpTrackPicker(chart, chart?.let { catalog[it.id]?.composer }.orEmpty(), canAct, tint) { library = true }
                                if (chart != null) {
                                    BpDifficultyChoices(pool, songSlots, slot, canAct) { level = pool[it].level }
                                }
                                if (unavailable && !accepted) Text("所选谱面已不可用，请重新选择", color = BpYellow,
                                    style = MaterialTheme.typography.bodySmall)
                                if (chart != null || unavailable) Button(
                                    onClick = { confirming = true }, enabled = canAct && slot != null,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = tint),
                                    shape = MaterialTheme.shapes.small,
                                ) { Text(if (phase == "ban") "提交禁用" else "提交选择", fontWeight = FontWeight.SemiBold) }
                            } else {
                                Text("已提交，等待其他选手", color = BpMuted, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        phase == "confirm" -> {
                            Text("已确认 ${room.confirmed.size} / ${room.rules.players}", color = BpYellow)
                            BpPrimary(if (room.canAct(actor)) "确认选曲总结" else "已确认 · 等待其他选手", enabled = canAct) {
                                submit(actor, null)
                            }
                        }
                        phase == "waiting" -> BpWaiting(room)
                        phase == "expired" -> Text("截止前提交的记录见下方", color = BpMuted)
                        phase == "archived" -> Text("可查看历史禁选记录", color = BpMuted)
                        else -> Text("选曲总结见下方", color = BpMuted)
                    }
                }
            }
            val summarized = phase in setOf("confirm", "done") ||
                phase in setOf("expired", "archived") && (picks.isNotEmpty() || drawn.isNotEmpty())
            if (summarized) {
                item("summary") { BpRecords("选曲总结", picks + drawn, pool, room, catalog) }
            }
            if (bans.isNotEmpty() || selecting && room.rules.bans > 0) {
                item("bans") { BpRecords("禁用谱面", bans, pool, room, catalog, room.rules.bans * room.rules.players) }
            }
            if (!summarized && (picks.isNotEmpty() || selecting && room.rules.picks > 0)) {
                item("picks") { BpRecords("选择谱面", picks, pool, room, catalog, room.rules.picks * room.rules.players) }
            }
        }
        if (library && selecting && room.canAct(actor)) {
            BpLibrary(pool, availableSongs, catalog, song, wide, initialQuery = "", onDismiss = { library = false }) { id, preferred ->
                song = id
                level = preferred ?: availableSongs[id]?.singleOrNull()?.let { pool[it].level }
                library = false
            }
        }
        if (confirming && slot != null && selecting && room.canAct(actor)) {
            BpSubmitDialog(pool[slot], room.playerName(actor), phase == "ban", canAct, onDismiss = { confirming = false }) {
                confirming = false
                sentSlot = slot
                submit(actor, slot)
            }
        }
        if (showRules) BpDialog("本局规则", onDismiss = { showRules = false }) {
            val rules = room.rules
            if (!local) {
                Text("${bpDate(room.starts)} 至 ${bpDate(room.ends)}")
                if (room.isHost) Text(room.hostRole?.label ?: "房主")
                Text(if (room.allowSpectators) "允许观战" else "未开放观战")
            }
            Text("${rules.players} 人 · 每人 ${rules.bans} 禁 / ${rules.picks} 选")
            Text("${if (rules.pickFirst) "先选后禁" else "先禁后选"} · ${if (rules.confirm) "全员确认" else "自动结算"}")
            rules.songIds?.let { Text("指定曲目 · ${it.size} 首") }
            BpLevelText(rules.levels, suffix = " · 定数 ${rules.minConstant}–${rules.maxConstant}")
            if (rules.minVersion != null || rules.maxVersion != null) Text("版本 ${rules.minVersion ?: "不限"} 至 ${rules.maxVersion ?: "不限"}")
            Text(if (rules.sample == null) "候选池 ${pool.count { !it.drawOnly }} 张" else "随机候选池 ${rules.sample} 张")
            if (rules.randomCount > 0) {
                val scope = rules.randomScope
                val prefix = "随机抽曲 ${rules.randomCount} 张 · "
                when {
                    scope != null -> Text(prefix + "自定义范围")
                    rules.randomLevels.toSet() == rules.levels.toSet() -> Text(prefix + "沿用 BP 范围")
                    else -> BpLevelText(rules.randomLevels, prefix)
                }
                if (scope != null) {
                    scope.songIds?.let { Text("抽曲指定曲目 · ${it.size} 首") }
                    BpLevelText(scope.levels, suffix = " · 定数 ${scope.minConstant}–${scope.maxConstant}")
                    if (scope.minVersion != null || scope.maxVersion != null) Text("版本 ${scope.minVersion ?: "不限"} 至 ${scope.maxVersion ?: "不限"}")
                }
            }
        }
    }
}

@Composable
internal fun BpWatchStatus(room: BpRoom) {
    if (room.spectator) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Default.Visibility, null, tint = BpGreen, modifier = Modifier.size(18.dp))
            Text("观战中", color = BpGreen, style = MaterialTheme.typography.labelLarge)
        }
    } else if (room.isHost && room.allowSpectators) {
        val context = LocalContext.current
        var copied by remember(room.code) { mutableStateOf(false) }
        LaunchedEffect(copied) { if (copied) { delay(1800); copied = false } }
        TextButton(onClick = {
            copied = BpClipboard.share(context, room.code)
        }) {
            Icon(Icons.Default.Share, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (copied) "已复制" else "复制观战口令")
        }
    }
}

@Composable
private fun BpRoomHeader(room: BpRoom, tint: Color, rules: () -> Unit) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val local = room.code.isEmpty()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        FlowRow(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(if (local) "面对面 BP" else "在线 BP · ${room.code}",
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            BpTag(phaseTitle(room.phase), tint)
        }
        if (!local) Text("${bpDate(room.starts)} 至 ${bpDate(room.ends)}", color = BpMuted,
            style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val identity = if (room.isHost) " · ${room.hostRole?.label ?: "房主"}" else ""
            Text("已入座 ${room.members}/${room.rules.players} · ${room.charts.orEmpty().count { !it.drawOnly }} 张候选$identity",
                Modifier.weight(1f), color = BpMuted, style = MaterialTheme.typography.bodySmall)
            if (!local) IconButton(onClick = {
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("加入码", room.code))) }
            }) { Icon(Icons.Default.ContentCopy, "复制加入码", tint = BpCyan) }
            IconButton(onClick = rules) { Icon(Icons.Default.Tune, "本局规则", tint = BpMuted) }
        }
    }
}

@Composable
private fun BpSeats(room: BpRoom, actor: Int, selectable: Boolean, choose: (Int) -> Unit) {
    val count = room.rules.players
    val phase = room.phase
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        (1..count).chunked(if (count == 3) 3 else 2).forEach { seats ->
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                for (seat in seats) {
                    val selected = seat == actor && room.canAct(seat)
                    val enabled = selectable && room.canAct(seat)
                    val tint = if (selected) AppAccent else BpText
                    val shape = BpShape
                    val cell = Modifier.weight(1f).clip(shape)
                    Surface(
                        modifier = if (selectable) cell.selectable(selected, enabled, Role.RadioButton) { choose(seat) } else cell,
                        color = if (selected) AppAccent.copy(alpha = .10f) else BpPanelColor, shape = shape,
                        border = if (selected) BorderStroke(1.dp, AppAccent.copy(alpha = .48f)) else null,
                    ) {
                        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                            Text(
                                when {
                                    selected && room.code.isNotEmpty() -> "我"
                                    selected && selectable -> "当前选手"
                                    else -> "选手 $seat"
                                },
                                color = BpMuted, style = MaterialTheme.typography.labelSmall,
                            )
                            Text(if (seat > room.members) "等待入座" else room.playerName(seat),
                                color = tint, style = MaterialTheme.typography.titleMedium,
                                maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            Text(when {
                                seat > room.members -> "等待选手加入"
                                phase == "confirm" -> if (seat in room.confirmed) "已确认" else "待确认"
                                else -> {
                                    val ban = room.moves.count { it.kind == "ban" && it.seat == seat }
                                    val pick = room.moves.count { it.kind == "pick" && it.seat == seat }
                                    "${ban}/${room.rules.bans} 禁 · ${pick}/${room.rules.picks} 选"
                                }
                            }, color = BpMuted, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BpTurnHeader(room: BpRoom, tint: Color, rules: () -> Unit) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val completed = room.moves.count { it.kind == room.phase }
    val total = room.rules.players * room.quota
    val progress by animateFloatAsState(completed / total.coerceAtLeast(1).toFloat(),
        appTween(280), label = "bp-phase-progress")
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(phaseTitle(room.phase), style = MaterialTheme.typography.titleLarge,
                color = tint, fontWeight = FontWeight.Bold)
            Text("$completed / $total", Modifier.padding(start = 10.dp).weight(1f),
                style = MaterialTheme.typography.labelLarge, color = BpMuted)
            if (room.code.isNotEmpty()) TextButton(onClick = {
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("加入码", room.code))) }
            }) {
                Text(room.code, color = BpMuted)
                Spacer(Modifier.width(5.dp))
                Icon(Icons.Default.ContentCopy, "复制加入码", Modifier.size(16.dp), tint = BpMuted)
            }
            IconButton(onClick = rules) { Icon(Icons.Default.Tune, "本局规则", tint = BpMuted) }
        }
        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(4.dp),
            color = tint, trackColor = BpLine)
    }
}

@Composable
private fun BpTurnSeats(room: BpRoom, actor: Int, local: Boolean, tint: Color, choose: (Int) -> Unit) {
    val scroll = rememberLazyListState()
    val count = room.rules.players
    LaunchedEffect(actor, count) {
        if (actor in 1..count) scroll.scrollToItem(actor - 1)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = minOf(count, if (maxWidth >= 620.dp) 4 else 2)
        val peek = if (count > columns) 28.dp else 0.dp
        val width = (maxWidth - peek - 8.dp * (columns - 1)) / columns
        LazyRow(Modifier.fillMaxWidth().selectableGroup(), state = scroll,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(count) { index ->
                val seat = index + 1
                val selected = actor == seat
                val used = room.moves.count { it.seat == seat && it.kind == room.phase }
                val cell = Modifier.width(width).clip(BpShape)
                Row(
                    (if (local) cell.selectable(selected, room.canAct(seat), Role.RadioButton) { choose(seat) } else cell)
                        .background(if (selected) tint.copy(alpha = .11f) else BpPanelColor)
                        .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val name = room.playerName(seat)
                    Text(if (selected && !local) "我 · $name" else name, Modifier.weight(1f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        color = if (selected) tint else BpText)
                    Text("$used/${room.quota}", color = if (selected) tint else BpMuted,
                        style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun BpWaiting(room: BpRoom) {
    var now by remember(room.starts) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(room.starts) {
        while (now < room.starts) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }
    if (room.members < room.rules.players) Text("等待 ${room.rules.players - room.members} 位选手入座", color = BpMuted)
    if (now < room.starts) {
        val seconds = ((room.starts - now + 999) / 1000).coerceAtLeast(0)
        Text(String.format(Locale.ROOT, "%02d:%02d:%02d", seconds/3600, seconds/60%60, seconds%60),
            color = BpYellow, style = MaterialTheme.typography.titleLarge)
    } else if (room.members == room.rules.players) Text("正在同步开始状态", color = BpMuted)
}

@Composable
private fun BpRecords(
    title: String, moves: List<BpMove>, pool: List<BpChart>, room: BpRoom,
    catalog: Map<String, SongInfo>, quota: Int? = null,
) {
    var expanded by rememberSaveable(title) { mutableStateOf(false) }
    val record: @Composable (BpMove) -> Unit = { move ->
        pool.getOrNull(move.slot)?.let { chart ->
            BpSelectionCard(
                chart, if (move.kind == "random") "随机抽曲" else room.playerName(move.seat),
                catalog[chart.id]?.chapter.orEmpty(),
            )
        }
    }
    BpPanel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                color = when (title) { "禁用谱面" -> BpRed; "选择谱面" -> BpCyan; else -> BpText })
            Text(if (quota == null) "${moves.size} 张" else "${moves.size}/$quota", color = BpMuted,
                style = MaterialTheme.typography.labelMedium)
        }
        moves.takeLast(4).forEach { move ->
            key(move.slot) {
                var visible by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) { visible = true }
                AnimatedVisibility(visible, enter = fadeIn(appTween(230)) + slideInVertically(appTween(260)) { -it / 4 }) {
                    record(move)
                }
            }
        }
        if (moves.size > 4) TextButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
            Text("查看全部 ${moves.size} 张")
        }
    }
    if (expanded) Dialog(onDismissRequest = { expanded = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BpPanel(Modifier.widthIn(max = 580.dp).fillMaxWidth(.92f).fillMaxHeight(.80f)) {
            Text(title, style = MaterialTheme.typography.titleLarge)
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                items(moves, key = { it.slot }) { record(it) }
            }
            BpPrimary("关闭") { expanded = false }
        }
    }
}
