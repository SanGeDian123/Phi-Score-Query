package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import xyz.plcliangpicup.phigrosscore.data.BpChart
import xyz.plcliangpicup.phigrosscore.data.BpMove
import xyz.plcliangpicup.phigrosscore.data.BpRoom
import kotlin.math.roundToInt

// PLC: 28 title changes, with a cubic increase in the interval between changes.
private val rollTimes = (1..28).runningFold(0) { time, step ->
    val ratio = step / 28.0
    time + 36 + (290 * ratio * ratio * ratio).roundToInt()
}

@Composable
internal fun BpRandomReveal(room: BpRoom, pool: List<BpChart>, drawn: List<BpMove>, finish: () -> Unit) {
    val titles = remember(pool, room.rules, room.moves) {
        val used = room.moves.filterNot { it.kind == "random" }.mapTo(hashSetOf()) { it.slot }
        pool.filterIndexed { slot, chart -> slot !in used && room.rules.canDraw(chart) }
            .map { it.name }.distinct().shuffled()
    }
    val clock = remember { Animatable(0f) }
    val duration = rollTimes.last() + 1100
    LaunchedEffect(Unit) {
        clock.animateTo(duration.toFloat(), appTween(duration, easing = LinearEasing))
        finish()
    }
    val step by remember { derivedStateOf { rollTimes.indexOfLast { it <= clock.value } } }
    val rolling = step < rollTimes.lastIndex
    Box(Modifier.fillMaxSize().padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
        LazyColumn(
            Modifier.widthIn(max = 540.dp).fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(if (rolling) "随机抽取中" else "抽取结果",
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
            itemsIndexed(drawn, key = { _, move -> move.slot }) { index, move ->
                val chart = pool[move.slot]
                Surface(shape = BpShape, color = if (rolling) BpYellow.copy(alpha = .10f) else BpPanelColor) {
                    Box(Modifier.fillMaxWidth().heightIn(min = 90.dp).padding(16.dp),
                        contentAlignment = Alignment.CenterStart) {
                        if (rolling) {
                            val frame = step
                            val name = if (titles.isEmpty()) "…" else titles[(frame + index) % titles.size]
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("第 ${index + 1} 首", color = BpMuted, style = MaterialTheme.typography.labelMedium)
                                Text(name, color = BpYellow, style = MaterialTheme.typography.titleLarge,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.graphicsLayer {
                                        val fraction = (clock.value - rollTimes[frame]) / (rollTimes[frame + 1] - rollTimes[frame])
                                        translationY = (1f - fraction.coerceIn(0f, 1f)) * 5.dp.toPx()
                                    })
                            }
                        } else {
                            Box(Modifier.graphicsLayer {
                                val t = ((clock.value - rollTimes.last()) / 260f).coerceIn(0f, 1f)
                                scaleX = .94f + .06f * EnterEasing.transform(t)
                                scaleY = scaleX
                                alpha = t
                            }) {
                                BpSelectionCard(chart, "随机抽曲 · 第 ${index + 1} 首", "")
                            }
                        }
                    }
                }
            }
        }
    }
}
