package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.plcliangpicup.phigrosscore.data.AbilityAxis
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

internal data class AbilityTrendScale(val mean: Double, val halfRange: Double) {
    fun ratio(score: Double): Float = (.5 + (score - mean) / (2 * halfRange)).coerceIn(0.0, 1.0).toFloat()
}

internal fun abilityTrendScale(scores: List<Double?>): AbilityTrendScale? {
    val values = scores.filterNotNull().filter { it.isFinite() }
    if (values.size < 2) return null
    val mean = values.average()
    val deviation = values.maxOf { abs(it - mean) }
    // Keep small differences small, and leave headroom when the dimensions vary widely.
    val halfRange = (.25 * ceil(deviation * 1.15 / .25)).coerceAtLeast(.5)
    return AbilityTrendScale(mean, halfRange)
}

private fun radarNumber(value: Double) = String.format(Locale.ROOT, "%.2f", value)

@Composable
internal fun AbilityRadar(axes: List<AbilityAxis>, max: Double, initialRelative: Boolean = true) {
    var relative by rememberSaveable { mutableStateOf(initialRelative) }
    val trend = remember(axes) { abilityTrendScale(axes.map { it.score }) }
    val showTrend = relative && trend != null
    val reveal = remember { Animatable(0f) }
    LaunchedEffect(Unit) { reveal.animateTo(1f, appTween(460)) }
    val targetRatios = axes.map { axis -> axis.score?.takeIf(Double::isFinite)?.let { score ->
        if (showTrend) trend!!.ratio(score) else (score / max.coerceAtLeast(1.0)).coerceIn(0.0, 1.0).toFloat()
    } }
    val movingRatios = axes.mapIndexed { i, axis -> key(axis.id) {
        val animated by animateFloatAsState(targetRatios[i] ?: 0f, appSpring(), label = "ability-${axis.id}")
        if (targetRatios[i] == null) null else animated.coerceIn(0f, 1f)
    } }
    val color = MaterialTheme.colorScheme.primary
    val textColor = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val grid = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .75f)
    val measurer = rememberTextMeasurer()
    val nameStyle = MaterialTheme.typography.labelMedium.copy(fontFamily = AppNumericFont, color = textColor, fontSize = 12.sp)
    val valueStyle = MaterialTheme.typography.labelLarge.copy(fontFamily = AppNumericFont, color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    val deltaStyle = MaterialTheme.typography.labelSmall.copy(fontFamily = AppNumericFont, color = muted, fontSize = 10.sp)
    val description = (if (showTrend) "能力倾向图，均值 ${radarNumber(trend!!.mean)}，展示范围正负 ${radarNumber(trend.halfRange)} RKS。" else "绝对实力图，从零起算。") +
        axes.joinToString { "${it.name} ${it.score?.takeIf(Double::isFinite)?.let { value -> String.format(Locale.ROOT, "%.4f", value) } ?: "暂无数据"}${if (it.preliminary && it.score != null) " 初步结果" else ""}" }
    Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("能力分布", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            FilterChip(showTrend, { relative = true }, enabled = trend != null, label = { Text("倾向") })
            Spacer(Modifier.width(6.dp))
            FilterChip(!showTrend, { relative = false }, label = { Text("实力") })
        }
        Canvas(Modifier.fillMaxWidth().aspectRatio(1f).semantics { contentDescription = description }) {
            if (axes.size !in 3..8 || !max.isFinite() || max <= 0) return@Canvas
            val center = Offset(size.width / 2, size.height / 2)
            val radius = size.minDimension * .27f
            fun point(i: Int, ratio: Float): Offset {
                val angle = -Math.PI / 2 + i * Math.PI * 2 / axes.size
                return center + Offset((cos(angle) * radius * ratio).toFloat(), (sin(angle) * radius * ratio).toFloat())
            }
            fun polygon(ratios: List<Float>) = Path().apply {
                ratios.forEachIndexed { i, r -> val p = point(i, r); if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }
                close()
            }
            val dashed = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))
            listOf(.25f, .5f, .75f, 1f).forEach { ratio ->
                val baseline = showTrend && ratio == .5f
                drawPath(polygon(List(axes.size) { ratio }), if (baseline) muted.copy(alpha = .65f) else grid,
                    style = Stroke(if (baseline) 1.2.dp.toPx() else .8.dp.toPx(), pathEffect = if (baseline) dashed else null))
            }
            axes.indices.forEach { drawLine(grid, center, point(it, 1f), .8.dp.toPx()) }
            val ratios = movingRatios.map { it?.times(reveal.value) }
            if (ratios.all { it != null }) {
                val path = polygon(ratios.filterNotNull())
                drawPath(path, color.copy(alpha = .15f))
                drawPath(path, color, style = Stroke(2.dp.toPx()))
            } else {
                // Show only observed neighbouring segments; never bridge a missing dimension.
                axes.indices.forEach { i -> val next = (i + 1) % axes.size
                    val a = ratios[i]; val b = ratios[next]
                    if (a != null && b != null) drawLine(color, point(i, a), point(next, b), 2.dp.toPx())
                }
            }
            axes.forEachIndexed { i, axis ->
                ratios[i]?.let { ratio -> drawCircle(color, 3.5.dp.toPx(), point(i, ratio),
                    style = if (axis.preliminary) Stroke(1.8.dp.toPx()) else androidx.compose.ui.graphics.drawscope.Fill) }
                val score = axis.score?.takeIf(Double::isFinite)
                val width = (size.width * .25f).toInt().coerceAtLeast(1)
                val name = measurer.measure(axis.name, style = nameStyle, maxLines = if (axes.size > 6) 1 else 2,
                    overflow = TextOverflow.Ellipsis, constraints = Constraints(maxWidth = width))
                val value = measurer.measure(score?.let(::radarNumber) ?: "—", style = valueStyle)
                val delta = if (showTrend && score != null) measurer.measure(String.format(Locale.ROOT, "%+.2f", score - trend!!.mean), style = deltaStyle) else null
                val gap = 1.dp.toPx()
                val height = name.size.height + value.size.height + gap + (delta?.size?.height ?: 0)
                val anchor = point(i, 1.4f)
                var y = (anchor.y - height / 2f).coerceIn(0f, (size.height - height).coerceAtLeast(0f))
                fun centered(layout: androidx.compose.ui.text.TextLayoutResult) {
                    val x = (anchor.x - layout.size.width / 2f).coerceIn(0f, (size.width - layout.size.width).coerceAtLeast(0f))
                    drawText(layout, topLeft = Offset(x, y)); y += layout.size.height + gap
                }
                centered(name); centered(value); delta?.let { centered(it) }
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 32.dp).padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (showTrend) {
                Canvas(Modifier.width(18.dp).height(12.dp)) { drawLine(muted, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))) }
                Spacer(Modifier.width(6.dp))
                Text("均值 ${radarNumber(trend!!.mean)}", style = MaterialTheme.typography.labelSmall, color = muted)
            }
        }
    }
}
