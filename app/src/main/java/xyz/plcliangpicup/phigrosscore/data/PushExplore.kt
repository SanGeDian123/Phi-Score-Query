package xyz.plcliangpicup.phigrosscore.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs
import kotlin.math.roundToInt

// Keep the sample rules and scoring in sync with psq-web/src/beta/plan.ts.
internal suspend fun explorePushCharts(
    save: PushSave,
    catalog: Collection<PushChart>,
    line: Double,
    recent: Set<PushChartKey>,
    evidence: PushEvidence,
    excluded: Set<PushChartKey>,
): List<PushStep> {
    val records = save.recordsByKey.values.filter { (it.chartConstant ?: 0.0) > 0.0 }
    val anchors = records.filter { it.pushKey() in save.bestKeys }.map { requireNotNull(it.chartConstant) }.sorted()
    if (anchors.size < 3) return emptyList()
    val ceiling = minOf(anchors[(anchors.lastIndex * .80).roundToInt()] + .30, save.exactRks + 1.20)
    val byDifficulty = records.groupBy { it.pushKey().difficulty }
    val candidates = mutableListOf<PushStep>()
    for (chart in catalog) {
        currentCoroutineContext().ensureActive()
        val key = chart.key
        if (key in excluded || key in save.recordsByKey || chart.unlocked == false) continue
        val near = byDifficulty[key.difficulty].orEmpty().filter {
            abs(requireNotNull(it.chartConstant) - chart.constant) <= .30001
        }
        if (near.size < 3) continue
        // An outlier or a few easy ATs are insufficient evidence to extend the range.
        if (chart.constant > ceiling + .00001 && near.count {
                requireNotNull(it.chartConstant) >= chart.constant - .10001 && it.accuracy >= 95
            } < 5) continue
        if (key.difficulty == "AT" && chart.unlocked != true &&
            (near.size < 5 || (save.recordsByKey[pushKey(key.songId, "IN")]?.score ?: 0) < 920000)) continue

        val samples = near.map { it.accuracy }.sorted()
        val typical = samples[(samples.lastIndex * .75).roundToInt()]
        val improving = near.count { it.pushKey() in recent && it.accuracy >= typical }
        val trend = (improving / 3.0).coerceAtMost(1.0)
        val fit = evidence.fit(evidence.chartWeights(key))?.delta?.coerceIn(-.6, .6) ?: 0.0
        val predicted = (typical + trend * .12 + fit * .25).coerceIn(0.0, 100.0)
        val limit = minOf(99.9999, predicted + .80)
        fun project(acc: Double) = save.project(listOf(PushChange(key, normalChartRks(chart.constant, acc), false)))
        if (project(limit) < line) continue

        // Each option must reach the goal independently, without requiring a first-play AP.
        val values = PushAccuracyLadder(null, chart.noteCount).nonAp
        var low = 0
        var high = values.size
        while (low < high) {
            val middle = (low + high) / 2
            if (project(values[middle].conservativeAccuracy) >= line) high = middle else low = middle + 1
        }
        val target = values.getOrNull(low)?.takeIf { it.accuracy <= limit + 1e-8 } ?: continue
        val gap = target.accuracy - predicted
        val attainable = when {
            gap <= 0 -> 1.0
            gap <= .30 -> 1.0 - gap
            else -> .70 - (gap - .30) * 1.4
        }
        val distance = near.map { abs(requireNotNull(it.chartConstant) - chart.constant) }.average()
        val match = (1.0 - distance / .60 - (chart.constant - ceiling).coerceAtLeast(0.0)).coerceIn(0.0, 1.0)
        val gain = ((project(minOf(predicted, 99.9999)) - save.exactRks) / (line - save.exactRks)).coerceIn(0.0, 1.0)
        val score = .40 * attainable + .25 * match + .20 * (.5 + fit / 1.2) + .10 * gain + .05 * trend
        candidates += PushStep(chart, null, target, "", 1.0 - score, fit, false)
    }
    return candidates.sortedWith(compareBy<PushStep> { it.burden }.thenBy { it.chart.constant }
        .thenBy { it.chart.key.songId }.thenBy { it.chart.key.difficulty }).take(4)
}
