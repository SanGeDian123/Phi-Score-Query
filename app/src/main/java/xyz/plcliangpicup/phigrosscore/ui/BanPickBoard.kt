package xyz.plcliangpicup.phigrosscore.ui

import android.content.ClipData
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import xyz.plcliangpicup.phigrosscore.data.*
import java.util.Locale

private fun phaseTitle(phase: String) = when (phase) {
    "ban" -> "禁用谱面"
    "pick" -> "选择谱面"
    "confirm" -> "确认结果"
    "done" -> "禁选完成"
    "expired" -> "房间已截止"
    "archived" -> "旧规则房间 · 已归档"
    else -> "等待开始"
}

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
    var query by rememberSaveable(room.code, room.phase, actor) { mutableStateOf("") }
    var confirming by rememberSaveable(room.code, room.phase, actor) { mutableStateOf(false) }
    var sentSlot by rememberSaveable(room.code, room.phase, actor) { mutableStateOf<Int?>(null) }
    var showRules by rememberSaveable(room.code) { mutableStateOf(false) }
    val bans = remember(room.moves) { room.moves.filter { it.kind == "ban" } }
    val picks = remember(room.moves) { room.moves.filter { it.kind == "pick" } }
    val drawn = remember(room.moves) { room.moves.filter { it.kind == "random" } }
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
            Modifier.widthIn(max = 1080.dp).fillMaxSize()
                .padding(horizontal = if (wide) 18.dp else 10.dp, vertical = 10.dp)
                .clip(BpShape).background(BpPanelColor.copy(alpha = .62f)).border(1.dp, BpLine, BpShape),
            contentPadding = PaddingValues(if (wide) 18.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { BpRoomHeader(room, tint) { showRules = true } }
            item {
                BpSeats(room, actor, local && active.isNotEmpty()) { chosenSeat = it }
            }
            item {
                BpPanel(tint = tint.copy(alpha = .5f)) {
                    BpPhaseBar(room, actor, tint)
                    when {
                        room.isHost && (selecting || phase == "confirm") -> Text(
                            if (phase == "confirm") "选手已确认 ${room.confirmed.size}/${room.rules.players}" else "选手正在提交${phaseTitle(phase)}",
                            color = BpMuted,
                        )
                        selecting -> {
                            val remaining = room.quota - room.moves.count { it.kind == phase && it.seat == actor }
                            if (remaining > 0) {
                                val trackPicker: @Composable () -> Unit = {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text("谱面", style = MaterialTheme.typography.labelMedium, color = BpMuted)
                                        BpTrackPicker(chart, canAct) { library = true }
                                    }
                                }
                                if (wide) Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
                                    Box(Modifier.weight(1f)) { BpSearchField(query, canAct, { query = it }) { library = true } }
                                    Box(Modifier.weight(1f)) { trackPicker() }
                                } else {
                                    BpSearchField(query, canAct, { query = it }) { library = true }
                                    trackPicker()
                                }
                                if (chart != null) {
                                    Text("难度", style = MaterialTheme.typography.labelMedium, color = BpMuted)
                                    BpDifficultyChoices(pool, songSlots, slot, canAct) { level = pool[it].level }
                                }
                                if (unavailable && !accepted) Text("所选谱面已不可用，请重新选择", color = BpYellow,
                                    style = MaterialTheme.typography.bodySmall)
                                BpPrimary(if (phase == "ban") "提交禁用" else "提交选择", enabled = canAct && slot != null) { confirming = true }
                            } else {
                                Text("本阶段配额已用完，等待其他选手", color = BpMuted, style = MaterialTheme.typography.bodyMedium)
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
                item("summary") { BpRecords("选曲总结", picks + drawn, pool, BpGreen, room, catalog) }
            }
            if (room.rules.bans > 0) {
                item("bans") { BpRecords("禁用谱面", bans, pool, BpRed, room, catalog, room.rules.bans * room.rules.players) }
            }
            if (room.rules.picks > 0 && !summarized) {
                item("picks") { BpRecords("选择谱面", picks, pool, BpGreen, room, catalog, room.rules.picks * room.rules.players) }
            }
        }
        if (library && selecting && room.canAct(actor)) {
            BpLibrary(pool, availableSongs, catalog, song, wide, initialQuery = query, onDismiss = { library = false }) { id, preferred ->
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
            Text("${rules.players} 人 · 每人 ${rules.bans} 禁 / ${rules.picks} 选")
            Text("${if (rules.pickFirst) "先选后禁" else "先禁后选"} · ${if (rules.confirm) "全员确认" else "自动结算"}")
            Text("${rules.levels.joinToString(" / ")} · 定数 ${rules.minConstant}–${rules.maxConstant}")
            Text("上线版本 ${rules.minVersion ?: "不限"} 至 ${rules.maxVersion ?: "不限"}")
            Text(if (rules.sample == null) "候选池 ${pool.size} 张" else "随机候选池 ${rules.sample} 张")
            if (rules.randomCount > 0) Text("随机补曲 ${rules.randomCount} 张 · ${rules.randomLevels.joinToString(" / ")}")
        }
    }
}

@Composable
private fun BpRoomHeader(room: BpRoom, tint: Color, rules: () -> Unit) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val local = room.code.isEmpty()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text("Ban/Pick", color = BpCyan, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        FlowRow(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(if (local) "面对面 BP" else "在线 BP · ${room.code}",
                style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            BpTag(phaseTitle(room.phase), tint)
        }
        if (!local) Text("${bpDate(room.starts)} 至 ${bpDate(room.ends)}", color = BpMuted,
            style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val identity = if (room.isHost) " · ${room.hostRole?.label ?: "房主"}" else ""
            Text("已入座 ${room.members}/${room.rules.players} · ${room.charts.orEmpty().size} 张候选$identity",
                Modifier.weight(1f), color = BpMuted, style = MaterialTheme.typography.bodySmall)
            if (!local) IconButton(onClick = {
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("加入码", room.code))) }
            }) { Icon(Icons.Default.ContentCopy, "复制加入码", tint = BpCyan) }
            IconButton(onClick = rules) { Icon(Icons.Default.Tune, "本局规则", tint = BpMuted) }
        }
    }
}

@Composable
private fun BpSearchField(query: String, enabled: Boolean, update: (String) -> Unit, open: () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    val search = { keyboard?.hide(); open() }
    OutlinedTextField(query, update, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true,
        label = { Text("搜索曲目") }, placeholder = { Text("曲名 / 曲包 / 曲师") },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { search() }),
        trailingIcon = { IconButton(onClick = search, enabled = enabled) { Icon(Icons.Default.Search, "搜索曲库", tint = BpCyan) } })
}

@Composable
private fun BpSeats(room: BpRoom, actor: Int, selectable: Boolean, choose: (Int) -> Unit) {
    val count = room.rules.players
    val phase = room.phase
    Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        (1..count).chunked(if (count == 3) 3 else 2).forEach { seats ->
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                for (seat in seats) {
                    val selected = seat == actor
                    val enabled = selectable && room.canAct(seat)
                    val tint = if (selected) BpCyan else BpMuted
                    val shape = BpShape
                    val cell = Modifier.weight(1f).clip(shape)
                    Surface(
                        modifier = if (selectable) cell.selectable(selected, enabled, Role.RadioButton) { choose(seat) } else cell,
                        color = if (selected) Color(0xFF102633) else BpPanelColor, shape = shape,
                        border = BorderStroke(1.dp, if (selected) BpCyan.copy(alpha = .48f) else BpLine),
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
private fun BpPhaseBar(room: BpRoom, actor: Int, tint: Color) {
    val phase = room.phase
    val acting = phase == "ban" || phase == "pick"
    val completed = room.moves.count { it.kind == phase }
    val count = room.moves.count { it.kind == phase && it.seat == actor }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (room.isHost) "对局进度" else "你的操作", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        if (acting && !room.isHost) Text("${room.playerName(actor)} · $count/${room.quota}", color = BpMuted,
            style = MaterialTheme.typography.labelMedium, maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
    val progress by animateFloatAsState(
        if (acting) completed / (room.rules.players * room.quota).coerceAtLeast(1).toFloat() else 0f,
        appTween(280), label = "bp-phase-progress",
    )
    val stageGradient = when (phase) {
        "ban" -> listOf(Color(0x669F1632), Color(0x30D42D48))
        "pick" -> listOf(Color(0x66075DA8), Color(0x30168CE0))
        else -> listOf(tint.copy(alpha = .16f), tint.copy(alpha = .04f))
    }
    Box(Modifier.fillMaxWidth().clip(BpShape).background(Brush.horizontalGradient(stageGradient))) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AnimatedContent(phase, modifier = Modifier.weight(1f), transitionSpec = {
                    (fadeIn(appTween(200)) + slideInVertically(appTween(240)) { it / 2 }) togetherWith
                        (fadeOut(appTween(130)) + slideOutVertically(appTween(160)) { -it / 2 })
                }, label = "bp-phase") {
                    Text(when (it) { "ban" -> "BAN · 禁用谱面"; "pick" -> "PICK · 选择谱面"; else -> phaseTitle(it) },
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = phaseTint(it))
                }
                if (acting) Text("$completed/${room.rules.players * room.quota}", color = tint, style = MaterialTheme.typography.labelMedium)
            }
            if (acting) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(3.dp),
                color = tint, trackColor = tint.copy(alpha = .17f))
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
    title: String, moves: List<BpMove>, pool: List<BpChart>, tint: Color, room: BpRoom,
    catalog: Map<String, SongInfo>, quota: Int? = null,
) {
    var expanded by rememberSaveable(title) { mutableStateOf(false) }
    val record: @Composable (BpMove) -> Unit = { move ->
        pool.getOrNull(move.slot)?.let { chart ->
            BpSelectionCard(
                chart, if (move.kind == "random") "随机补曲" else room.playerName(move.seat),
                catalog[chart.id]?.chapter.orEmpty(), if (move.kind == "random") BpYellow else tint,
            )
        }
    }
    BpPanel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(if (quota == null) "${moves.size} 张" else "${moves.size}/$quota", color = BpMuted,
                style = MaterialTheme.typography.labelMedium)
        }
        if (moves.isEmpty()) Text(if (tint == BpRed) "暂无禁用谱面" else "暂无选曲", color = BpMuted,
            style = MaterialTheme.typography.bodySmall)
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
    BpBlurBehindWindow(expanded)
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
