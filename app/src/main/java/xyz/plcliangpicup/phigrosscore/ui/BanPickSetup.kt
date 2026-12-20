package xyz.plcliangpicup.phigrosscore.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import xyz.plcliangpicup.phigrosscore.data.*
import java.time.*
import java.time.format.DateTimeFormatter

internal fun bpDate(epoch: Long): String = Instant.ofEpochMilli(epoch).atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

@Composable
internal fun BpSetup(catalog: List<BpChart>, online: Boolean, busy: Boolean, replaceLocal: Boolean,
    start: (BpRules, List<BpChart>, Long, Long, String, String, List<String>, Boolean) -> Unit) {
    var allowSpectators by rememberSaveable { mutableStateOf(true) }
    var participate by rememberSaveable { mutableStateOf(false) }
    var hostName by rememberSaveable { mutableStateOf("") }
    var songList by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    var drawList by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    val songIds = remember(songList) { songList?.toSet() }
    val drawIds = remember(drawList) { drawList?.toSet() }
    var levels by rememberSaveable { mutableIntStateOf(15) }
    var customDraw by rememberSaveable { mutableStateOf(false) }
    var drawLower by rememberSaveable { mutableStateOf("0") }
    var drawUpper by rememberSaveable { mutableStateOf("18") }
    var drawFrom by rememberSaveable { mutableStateOf<String?>(null) }
    var drawUntil by rememberSaveable { mutableStateOf<String?>(null) }
    var randomLevels by rememberSaveable { mutableIntStateOf(15) }
    var lower by rememberSaveable { mutableStateOf("0") }
    var upper by rememberSaveable { mutableStateOf("18") }
    var from by rememberSaveable { mutableStateOf<String?>(null) }
    var until by rememberSaveable { mutableStateOf<String?>(null) }
    var players by rememberSaveable { mutableStateOf("2") }
    var playerNames by rememberSaveable { mutableStateOf(ArrayList(List(8) { "" })) }
    var bans by rememberSaveable { mutableStateOf("2") }
    var picks by rememberSaveable { mutableStateOf("1") }
    var pickFirst by rememberSaveable { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf(true) }
    var sample by rememberSaveable { mutableStateOf(false) }
    var sampleCount by rememberSaveable { mutableStateOf("16") }
    var draw by rememberSaveable { mutableStateOf(false) }
    var drawCount by rememberSaveable { mutableStateOf("1") }
    var starts by rememberSaveable { mutableLongStateOf(System.currentTimeMillis() / 60000 * 60000) }
    var ends by rememberSaveable { mutableLongStateOf(starts + 3600000L) }
    var password by remember { mutableStateOf("") }
    var replace by remember { mutableStateOf(false) }
    fun tiers(mask: Int) = bpLevels.filterIndexed { i, _ -> mask and (1 shl i) != 0 }
    val scope = if (draw && customDraw) DrawScope(tiers(randomLevels), drawLower.toDoubleOrNull() ?: Double.NaN,
        drawUpper.toDoubleOrNull() ?: Double.NaN, drawFrom, drawUntil, drawIds) else null
    val rules = BpRules(players.toIntOrNull() ?: 0, bans.toIntOrNull() ?: -1, picks.toIntOrNull() ?: -1, pickFirst, confirm,
        tiers(levels), lower.toDoubleOrNull() ?: Double.NaN, upper.toDoubleOrNull() ?: Double.NaN, from, until,
        if(sample) sampleCount.toIntOrNull() ?: -1 else null, if(draw) drawCount.toIntOrNull() ?: -1 else 0, if (scope == null) tiers(levels) else emptyList(), scope, songIds)
    val versions = remember(catalog) { sortSongVersions(catalog.mapNotNull { it.version }, false) }
    val requestId = rememberSaveable(rules, starts, ends, password, participate, hostName, allowSpectators) { java.util.UUID.randomUUID().toString() }
    val pool = remember(catalog, levels, lower, upper, from, until, scope, songIds) { rules.candidates(catalog) }
    val bpSize = remember(pool) { pool.count { !it.drawOnly } }
    val songCount = remember(pool) { pool.filterNot { it.drawOnly }.distinctBy { it.id }.size }
    val names = if (online) {
        if (participate) listOf(hostName.trim().ifBlank { "选手 1" }) else emptyList()
    } else playerNames.take(rules.players.coerceIn(0, 8)).mapIndexed { i, value ->
        value.trim().ifBlank { "选手 ${i + 1}" }
    }
    val problem = rules.problem(pool) ?: when {
        names.distinctBy(String::lowercase).size != names.size -> "请为不同选手填写不同的昵称"
        draw && rules.randomCount < 1 -> "开启随机抽曲后，抽曲数至少为 1"
        online && ends <= starts -> "结束时间须晚于开始时间"
        online && ends <= System.currentTimeMillis() -> "结束时间已过"
        else -> null
    }
    val playersPanel: @Composable () -> Unit = {
        if (!online) BpDisclosure("选手昵称", if (playerNames.all { it.isBlank() }) "使用编号" else "已自定义") {
            names.indices.forEach { i ->
                BpNicknameField(playerNames[i], "选手 ${i + 1}", "留空使用选手编号") { value ->
                    playerNames = ArrayList(playerNames).apply { this[i] = value }
                }
            }
        }
    }
    val scopePanel: @Composable () -> Unit = {
        BpSettingsGroup {
            BpSongRange(catalog, songIds) { songList = it?.let { ids -> ArrayList(ids) } }
            HorizontalDivider(color = BpLine)
            BpDisclosure("谱面筛选", if (levels == 15 && lower == "0" && upper == "18" && from == null && until == null && !sample) "全部难度" else "${tiers(levels).joinToString("/")} · $lower–$upper") {
                BpTiers(levels) { levels = levels xor (1 shl it) }
                BpVersionRange("版本筛选", from, until, versions) { min, max -> from = min; until = max }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    BpNumber("最低定数", lower, Modifier.weight(1f), true) { lower = it }
                    BpNumber("最高定数", upper, Modifier.weight(1f), true) { upper = it }
                }
                BpSwitch("随机抽取候选池", sample) { sample = it }
                AnimatedVisibility(sample) { BpNumber("候选谱面数", sampleCount) { sampleCount = it } }
            }
        }
    }
    val rulesPanel: @Composable () -> Unit = {
        BpSettingsGroup {
            if (online) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("房主身份", Modifier.weight(1f))
                    FilterChip(!participate, { participate = false }, { Text("裁判") })
                    FilterChip(participate, { participate = true }, { Text("选手") })
                }
                BpSwitch("允许观战", allowSpectators) { allowSpectators = it }
                if (participate) BpNicknameField(hostName, "参赛昵称", "留空使用选手 1") { hostName = it }
            }
            BpStepper(if (participate) "选手人数（含你）" else "选手人数", players, 2..8) { players = it }
            BpStepper("每人禁用数", bans, 0..32) { bans = it }
            BpStepper("每人选择数", picks, 0..32) { picks = it }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("顺序", Modifier.weight(1f))
                FilterChip(!pickFirst, { pickFirst = false }, { Text("先禁后选") })
                FilterChip(pickFirst, { pickFirst = true }, { Text("先选后禁") })
            }
        }
    }
    val extras: @Composable () -> Unit = {
        BpSettingsGroup {
            playersPanel()
            BpSwitch("随机抽曲", draw) { draw = it }
            AnimatedVisibility(draw) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BpStepper("随机抽曲数", drawCount, 1..32) { drawCount = it }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!customDraw, { customDraw = false }, { Text("沿用 BP 范围") })
                        FilterChip(customDraw, { customDraw = true }, { Text("自定义范围") })
                    }
                    if (customDraw) {
                        BpSongRange(catalog, drawIds, true) { drawList = it?.let { ids -> ArrayList(ids) } }
                        Text("抽曲难度", style = MaterialTheme.typography.labelMedium)
                        BpTiers(randomLevels) { randomLevels = randomLevels xor (1 shl it) }
                        BpVersionRange("抽曲版本筛选", drawFrom, drawUntil, versions) { min, max -> drawFrom = min; drawUntil = max }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            BpNumber("抽曲最低定数", drawLower, Modifier.weight(1f), true) { drawLower = it }
                            BpNumber("抽曲最高定数", drawUpper, Modifier.weight(1f), true) { drawUpper = it }
                        }
                    }
                    Text(if (scope == null) "从本局 BP 候选池中抽取，排除已禁选谱面。"
                        else "独立匹配 ${pool.count(rules::canDraw)} 张谱面，抽取时排除已禁选谱面。",
                        color = BpMuted, style = MaterialTheme.typography.bodySmall)
                }
            }
            BpSwitch("全员确认最终结果", confirm) { confirm = it }
            if (online) BpDisclosure("房间设置", if (password.isBlank()) "时间与密码" else "已设密码") {
                BpTime("开始时间", starts) { starts = it }
                BpTime("结束时间", ends) { ends = it }
                BpPassword(password) { password = it }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= 660.dp
        Column(Modifier.widthIn(max = 1080.dp).fillMaxSize().imePadding()) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (online) "创建房间" else "面对面 BP", style = MaterialTheme.typography.headlineSmall)
                if (wide) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { rulesPanel() }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { scopePanel(); extras() }
                } else {
                    rulesPanel()
                    scopePanel()
                    extras()
                }
            }
            Surface(shape = MaterialTheme.shapes.large, color = BpSheetColor, contentColor = BpText) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        problem ?: if (sample) "随机抽取 ${rules.sample} / ${bpSize} 张谱面" else "$songCount 首曲目 · ${bpSize} 张候选谱面",
                        style = MaterialTheme.typography.labelMedium, color = if (problem == null) BpCyan else BpRed,
                    )
                    BpPrimary(if (online) "创建房间" else "开始面对面 BP", enabled = !busy && problem == null) {
                        if (!online && replaceLocal) replace = true else start(rules, pool, starts, ends, password, requestId, names, allowSpectators)
                    }
                }
            }
        }
    }
    if (replace) BpDialog("替换本机对局？", onDismiss = { replace = false }) {
        Text("开始新对局会覆盖上次未完成的禁选记录。")
        BpPrimary("开始新对局") { replace = false; start(rules, pool, starts, ends, password, requestId, names, allowSpectators) }
        TextButton(onClick = { replace = false }) { Text("取消") }
    }
}

@Composable
private fun BpSettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = BpShape, color = BpPanelColor) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
    }
}

@Composable
private fun BpDisclosure(title: String, summary: String, content: @Composable ColumnScope.() -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().clickable { expanded = !expanded }.heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontWeight = FontWeight.Medium)
        Spacer(Modifier.weight(1f))
        Text(summary, color = BpMuted, style = MaterialTheme.typography.bodySmall)
        Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null, tint = BpMuted)
    }
    if (expanded) Column(verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
private fun BpStepper(label: String, value: String, range: IntRange, change: (String) -> Unit) {
    val current = value.toIntOrNull()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Row(Modifier.background(AppSurfaceRaised, BpShape), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { change(((current ?: range.first) - 1).coerceIn(range).toString()) },
                enabled = current != range.first) { Icon(Icons.Default.Remove, "减少$label", Modifier.size(18.dp)) }
            BasicTextField(value, { if (it.length <= 2 && it.all(Char::isDigit)) change(it) },
                Modifier.width(38.dp).semantics { contentDescription = label }.padding(vertical = 12.dp),
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                cursorBrush = androidx.compose.ui.graphics.SolidColor(BpCyan),
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = BpText,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center, fontWeight = FontWeight.Bold))
            IconButton(onClick = { change(((current ?: range.first) + 1).coerceIn(range).toString()) },
                enabled = current != range.last) { Icon(Icons.Default.Add, "增加$label", Modifier.size(18.dp)) }
        }
    }
}

@Composable
private fun BpTiers(selected: Int, enabled: Int = 15, click: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        bpLevels.forEachIndexed { i, level ->
            BpLevelFilter(level, selected and (1 shl i) != 0, enabled and (1 shl i) != 0) { click(i) }
        }
    }
}

@Composable
private fun BpNumber(label: String, value: String, modifier: Modifier = Modifier.fillMaxWidth(), decimal: Boolean = false, change: (String) -> Unit) {
    OutlinedTextField(value, { if (it.length <= 6 && it.all { c -> c in '0'..'9' || decimal && c == '.' }) change(it) },
        modifier, label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Number))
}

@Composable
private fun BpSwitch(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, change, modifier = Modifier.semantics { contentDescription = label })
    }
}

@Composable
private fun BpVersionRange(label: String, from: String?, until: String?, versions: List<String>, change: (String?, String?) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    if (expanded || from != null || until != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BpVersion("起始版本", from, versions, Modifier.weight(1f)) { change(it, until) }
            BpVersion("结束版本", until, versions, Modifier.weight(1f)) { change(from, it) }
        }
        TextButton(onClick = { change(null, null); expanded = false }) { Text("取消$label") }
    } else {
        TextButton(onClick = { expanded = true }) { Text(label, color = BpMuted) }
    }
}

@Composable
private fun BpVersion(label: String, selected: String?, versions: List<String>, modifier: Modifier, set: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small,
            contentPadding = PaddingValues(8.dp)) {
            Column { Text(label, style = MaterialTheme.typography.labelSmall); Text(selected ?: "不限") }
        }
        DropdownMenu(open, { open = false }, modifier = Modifier.heightIn(max = 320.dp)) {
            (listOf<String?>(null) + versions).forEach { v -> DropdownMenuItem(text = { Text(v ?: "不限") }, onClick = { set(v); open = false }) }
        }
    }
}

@Composable
private fun BpTime(label: String, epoch: Long, change: (Long) -> Unit) {
    val context = LocalContext.current
    val onTimeChanged by rememberUpdatedState(change)
    var pickingDate by remember { mutableStateOf(false) }
    var chosenDate by remember { mutableStateOf<LocalDate?>(null) }

    OutlinedButton(onClick = { pickingDate = true }, modifier = Modifier.fillMaxWidth()) { Text("$label   ${bpDate(epoch)}") }

    if (pickingDate) DisposableEffect(context) {
        val current = Instant.ofEpochMilli(epoch).atZone(ZoneId.systemDefault())
        val dialog = DatePickerDialog(context, { _, year, month, day ->
            chosenDate = LocalDate.of(year, month + 1, day)
            pickingDate = false
        }, current.year, current.monthValue - 1, current.dayOfMonth)
        dialog.setOnDismissListener { pickingDate = false }
        dialog.show()
        onDispose {
            dialog.setOnDismissListener(null)
            dialog.dismiss()
        }
    }
    chosenDate?.let { date ->
        DisposableEffect(context, date) {
            val zone = ZoneId.systemDefault()
            val current = Instant.ofEpochMilli(epoch).atZone(zone)
            val dialog = TimePickerDialog(context, { _, hour, minute ->
                onTimeChanged(date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli())
            }, current.hour, current.minute, true)
            dialog.setOnDismissListener { chosenDate = null }
            dialog.show()
            onDispose {
                dialog.setOnDismissListener(null)
                dialog.dismiss()
            }
        }
    }
}
