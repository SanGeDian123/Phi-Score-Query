package xyz.plcliangpicup.phigrosscore.data

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.ceil
import kotlin.math.roundToInt

internal data class PushChartKey(val songId: String, val difficulty: String)

internal fun pushKey(songId: String, difficulty: String) = PushChartKey(songId, difficulty.uppercase())
internal fun ScoreSnapshotEntry.pushKey() = pushKey(songId, difficulty)

internal fun parsePushTarget(text: String): Int? {
    val input = text.trim()
    if (!input.matches(Regex("[0-9]{1,2}(\\.[0-9]{1,2})?"))) return null
    return input.toBigDecimal().movePointRight(2).toInt().takeIf { it in 1..9999 }
}

internal fun pushTargetLine(target: Int) = (target * 10 - 5) / 1000.0
internal fun pushDisplayRks(rks: Double): Int =
    BigDecimal.valueOf(rks).movePointRight(2).setScale(0, RoundingMode.HALF_UP).toInt()

// Save records and constants are f32 on the normal B30 backend.
internal fun normalChartRks(constant: Double, accuracy: Double) =
    calculateChartRankingScore(accuracy.toFloat().toDouble(), constant.toFloat().toDouble())

internal data class PushChange(val key: PushChartKey, val rks: Double, val ap: Boolean)

internal class PushSave(records: List<ScoreSnapshotEntry>) {
    val recordsByKey = records.asSequence()
        .filter { it.difficulty.uppercase() in difficulties && it.score in 1..1_000_000 && it.accuracy in 0.0..100.0 }
        .sortedWith(compareByDescending<ScoreSnapshotEntry> { it.accuracy }.thenByDescending { it.score })
        .distinctBy { it.pushKey() }
        .associateBy { it.pushKey() }

    private val best = recordsByKey.values.mapNotNull { record ->
        val constant = record.chartConstant?.takeIf { it.isFinite() && it > 0.0 } ?: return@mapNotNull null
        PushChange(record.pushKey(), normalChartRks(constant, record.accuracy), record.accuracy == 100.0)
    }.sortedByDescending { it.rks }
    private val perfect = best.filter { it.ap }
    val bestKeys = (best.take(27) + perfect.take(3)).map { it.key }.toSet()
    val exactRks = (sumRanking(best, 27, emptyList(), emptySet()) +
        sumRanking(perfect, 3, emptyList(), emptySet())) / 30.0

    fun project(changes: List<PushChange>): Double {
        val keys = changes.mapTo(hashSetOf()) { it.key }
        require(keys.size == changes.size) { "A chart can appear only once in a plan" }
        val sorted = changes.sortedByDescending { it.rks }
        return (sumRanking(best, 27, sorted, keys) + sumRanking(perfect, 3, sorted.filter { it.ap }, keys)) / 30.0
    }

    private fun sumRanking(base: List<PushChange>, slots: Int, changes: List<PushChange>, keys: Set<PushChartKey>): Double {
        var original = 0
        var replacement = 0
        var sum = 0.0
        repeat(slots) {
            while (original < base.size && base[original].key in keys) original++
            val old = base.getOrNull(original)
            val new = changes.getOrNull(replacement)
            when {
                new != null && (old == null || new.rks >= old.rks) -> { sum += new.rks; replacement++ }
                old != null -> { sum += old.rks; original++ }
                else -> return sum
            }
        }
        return sum
    }

    private companion object {
        val difficulties = setOf("EZ", "HD", "IN", "AT")
    }
}

internal data class PushAccuracy(
    val displayed: Int,
    val conservativeAccuracy: Double,
    val ap: Boolean = false,
    val estimated: Boolean = false,
) {
    val accuracy get() = displayed / 10_000.0
    fun change(key: PushChartKey, constant: Double) = PushChange(key, normalChartRks(constant, conservativeAccuracy), ap)
}

/**
 * Each unit is 0.05 of a Perfect: Good loses 7 units and Bad/Miss loses 20.
 * The normal save tracks best ACC separately from best score. A lower-score run can
 * still improve RKS. Use the lowest actual ACC that can display the recommended value.
 */
internal class PushAccuracyLadder(
    record: ScoreSnapshotEntry?,
    noteCount: Int?,
) {
    private val oldAccuracy = record?.accuracy ?: 0.0
    val ap = PushAccuracy(1_000_000, 100.0, ap = true).takeIf { oldAccuracy < 100.0 }
    val nonAp: List<PushAccuracy> = when {
        ap == null -> emptyList()
        noteCount != null && noteCount > 0 -> discrete(noteCount)
        else -> estimated()
    }

    private fun discrete(notes: Int): List<PushAccuracy> {
        val floors = mutableMapOf<Int, Double>()
        val maxLoss = ceil((100 - (oldAccuracy - 0.0001).coerceAtLeast(70.0)) * notes / 5.0).toInt()
        for (loss in 1..maxLoss) {
            // 20 == 6 (mod 7), so breaks == -loss (mod 7).
            val minBreaks = (7 - loss % 7) % 7
            if (minBreaks > loss / 20) continue
            val acc = (100.0 - 5.0 * loss / notes).toFloat().toDouble()
            val label = (acc * 10_000).roundToInt()
            if (label !in 700_000..999_999) continue
            floors[label] = minOf(floors[label] ?: 100.0, acc, label / 10_000.0)
        }
        return floors.entries.asSequence().filter { it.value > oldAccuracy }
            .sortedBy { it.key }.map { PushAccuracy(it.key, it.value) }.toList()
    }

    private fun estimated(): List<PushAccuracy> = (7001..9999).mapNotNull { label ->
        val floor = (label - 0.5) / 100.0
        if (floor <= oldAccuracy) return@mapNotNull null
        PushAccuracy(label * 100, floor, estimated = true)
    }
}
