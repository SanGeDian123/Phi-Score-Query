package xyz.plcliangpicup.phigrosscore.ui

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
    start: (BpRules, List<BpChart>, Long, Long, String, String, List<String>) -> Unit) {
    var levels by rememberSaveable { mutableIntStateOf(15) }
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
    val rules = BpRules(players.toIntOrNull() ?: 0, bans.toIntOrNull() ?: -1, picks.toIntOrNull() ?: -1, pickFirst, confirm,
        tiers(levels), lower.toDoubleOrNull() ?: Double.NaN, upper.toDoubleOrNull() ?: Double.NaN, from, until,
        if(sample) sampleCount.toIntOrNull() ?: -1 else null, if(draw) drawCount.toIntOrNull() ?: -1 else 0, tiers(levels and randomLevels))
    val versions = remember(catalog) { sortSongVersions(catalog.mapNotNull { it.version }, false) }
    val requestId = rememberSaveable(rules, starts, ends, password) { java.util.UUID.randomUUID().toString() }
    val pool = remember(catalog, levels, lower, upper, from, until) { catalog.filter(rules::accepts) }
    val names = if (online) emptyList() else playerNames.take(rules.players.coerceIn(0, 8)).mapIndexed { i, value ->
        value.trim().ifBlank { "选手 ${i + 1}" }
    }
    val problem = rules.problem(pool) ?: when {
        names.distinctBy(String::lowercase).size != names.size -> "请为不同选手填写不同的昵称"
        draw && rules.randomCount < 1 -> "开启随机补曲后，补曲数至少为 1"
        online && ends <= starts -> "结束时间须晚于开始时间"
        online && ends <= System.currentTimeMillis() -> "结束时间已过"
        else -> null
    }
    val playersPanel: @Composable () -> Unit = {
        if (!online) BpSection("参赛选手") {
            Text("选手昵称", style = MaterialTheme.typography.labelMedium, color = BpMuted)
            names.indices.forEach { i ->
                BpNicknameField(playerNames[i], "选手 ${i + 1}", "留空使用选手编号") { value ->
                    playerNames = ArrayList(playerNames).apply { this[i] = value }
                }
            }
        }
    }
    val scopePanel: @Composable () -> Unit = {
        BpSection("曲目范围") {
            Text("谱面难度", color = BpMuted, style = MaterialTheme.typography.labelMedium)
            BpTiers(levels) { levels = levels xor (1 shl it) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BpVersion("起始版本", from, versions, Modifier.weight(1f)) { from = it }
                BpVersion("结束版本", until, versions, Modifier.weight(1f)) { until = it }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BpNumber("最低定数", lower, Modifier.weight(1f), true) { lower = it }
                BpNumber("最高定数", upper, Modifier.weight(1f), true) { upper = it }
            }
            BpSwitch("随机抽取候选池", sample) { sample = it }
            AnimatedVisibility(sample) { BpNumber("候选谱面数", sampleCount) { sampleCount = it } }
        }
    }
    val rulesPanel: @Composable () -> Unit = {
        BpSection("禁选规则") {
            BpStepper("选手人数", players, 2..8) { players = it }
            BpStepper("每人禁用数", bans, 0..32) { bans = it }
            BpStepper("每人选择数", picks, 0..32) { picks = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!pickFirst, { pickFirst = false }, { Text("先禁后选") })
                FilterChip(pickFirst, { pickFirst = true }, { Text("先选后禁") })
            }
            BpSwitch("选后随机补曲", draw) { draw = it }
            AnimatedVisibility(draw) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BpStepper("随机补曲数", drawCount, 1..32) { drawCount = it }
                    Text("补曲难度", style = MaterialTheme.typography.labelMedium)
                    BpTiers(randomLevels and levels, levels) { randomLevels = randomLevels xor (1 shl it) }
                }
            }
            BpSwitch("全员确认最终结果", confirm) { confirm = it }
        }
    }
    val roomPanel: @Composable () -> Unit = {
        if (online) BpSection("房间设置") {
            BpTime("开始时间", starts) { starts = it }
            BpTime("结束时间", ends) { ends = it }
            BpPassword(password) { password = it }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val wide = maxWidth >= 660.dp
        Column(Modifier.widthIn(max = 1080.dp).fillMaxSize().imePadding()) {
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(if (online) "创建 BP 房间" else "面对面 BP", style = MaterialTheme.typography.headlineMedium)
                if (wide) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { scopePanel(); roomPanel() }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { playersPanel(); rulesPanel() }
                } else {
                    playersPanel()
                    scopePanel()
                    rulesPanel()
                    roomPanel()
                }
            }
            Surface(color = BpSheetColor, contentColor = BpText) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        problem ?: if (sample) "随机抽取 ${rules.sample} / ${pool.size} 张谱面" else "${pool.size} 张候选谱面",
                        style = MaterialTheme.typography.labelMedium, color = if (problem == null) BpCyan else BpRed,
                    )
                    BpPrimary(if (online) "创建房间" else "开始面对面 BP", enabled = !busy && problem == null) {
                        if (!online && replaceLocal) replace = true else start(rules, pool, starts, ends, password, requestId, names)
                    }
                }
            }
        }
    }
    if (replace) BpDialog("替换本机对局？", onDismiss = { replace = false }) {
        Text("开始新对局会覆盖上次未完成的禁选记录。")
        BpPrimary("开始新对局") { replace = false; start(rules, pool, starts, ends, password, requestId, names) }
        TextButton(onClick = { replace = false }) { Text("取消") }
    }
}

@Composable
private fun BpSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    BpPanel {
        Text(title, style = MaterialTheme.typography.titleLarge)
        content()
    }
}

@Composable
private fun BpStepper(label: String, value: String, range: IntRange, change: (String) -> Unit) {
    val current = value.toIntOrNull()
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = BpMuted, style = MaterialTheme.typography.labelMedium)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedIconButton(onClick = { change(((current ?: range.first) - 1).coerceIn(range).toString()) },
                enabled = current != range.first) { Icon(Icons.Default.Remove, "减少$label") }
            OutlinedTextField(value, { if (it.length <= 2 && it.all(Char::isDigit)) change(it) },
                Modifier.weight(1f).padding(horizontal = 6.dp).semantics { contentDescription = label },
                textStyle = MaterialTheme.typography.titleMedium.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
            OutlinedIconButton(onClick = { change(((current ?: range.first) + 1).coerceIn(range).toString()) },
                enabled = current != range.last) { Icon(Icons.Default.Add, "增加$label") }
        }
    }
}

@Composable
private fun BpTiers(selected: Int, enabled: Int = 15, click: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        bpLevels.forEachIndexed { i, level -> FilterChip(selected and (1 shl i) != 0, { click(i) }, { Text(level) }, enabled = enabled and (1 shl i) != 0) }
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
private fun BpVersion(label: String, selected: String?, versions: List<String>, modifier: Modifier, set: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    BpBlurBehindWindow(open)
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
    BpBlurBehindWindow(pickingDate || chosenDate != null)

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
