package xyz.plcliangpicup.phigrosscore.data

import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

internal data class PushChart(
    val key: PushChartKey,
    val name: String,
    val constant: Double,
    val noteCount: Int?,
    val unlocked: Boolean? = null,
    val revision: String? = null,
)

internal fun ConstantTableEntry.pushChart() = PushChart(
    pushKey(song.id, chart.difficulty), song.name, requireNotNull(chart.chartConstant), chart.noteCount,
)

/** Saved best ACC samples grouped by chart revision and player RKS, never play-attempt odds. */
internal data class PushPeerBand(
    val key: PushChartKey,
    val revision: String,
    val rksLow: Double,
    val rksHigh: Double,
    val bestAccuracies: List<Double>,
)

internal const val PUSH_AP_REFERENCE_LIMIT = 6

/** All-site saved best grades. The API does not segment these samples by RKS or chart revision. */
internal class PushApReference private constructor(private val apCount: Int, val sampleCount: Int) {
    val share get() = apCount.toDouble() / sampleCount

    fun burden(): Double {
        val confidence = sampleCount / (sampleCount + 36.0)
        val smoothedShare = (apCount + 2.0) / (sampleCount + 4.0)
        return 0.16 * (0.5 - smoothedShare) * confidence
    }

    companion object {
        fun from(key: PushChartKey, response: ChartAchievementResponse): PushApReference? {
            if (pushKey(response.songId, response.difficulty) != key || response.total < 12) return null
            val count = response.rates.singleOrNull { it.grade == "AP" }?.count ?: return null
            if (count !in 0..response.total) return null
            return PushApReference(count, response.total)
        }
    }
}

internal suspend fun loadPushApReferences(
    keys: List<PushChartKey>,
    fetch: suspend (PushChartKey) -> ChartAchievementResponse,
): Map<PushChartKey, PushApReference> = buildMap {
    for (batch in keys.distinct().take(PUSH_AP_REFERENCE_LIMIT).chunked(3)) {
        val references = coroutineScope {
            batch.map { key ->
                async {
                    try {
                        val response = withTimeoutOrNull(2500) { fetch(key) } ?: return@async null
                        PushApReference.from(key, response)?.let { key to it }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
            }.awaitAll()
        }
        references.filterNotNull().forEach { (key, reference) -> put(key, reference) }
    }
}

internal class PushEvidence(
    catalog: ChartTagCatalog? = null,
    summary: ChartTagSummary? = null,
    analysis: ComprehensiveAnalysis? = null,
    peerBands: List<PushPeerBand> = emptyList(),
) {
    private val tags = catalog?.tags.orEmpty().filter { it.active }.associateBy { it.id }
    private val dimensions = catalog?.dimensions.orEmpty().associateBy { it.id }
    private val chartTags = summary?.takeIf { it.version == catalog?.version && it.dataVersion == catalog.dataVersion }
        ?.items.orEmpty().filter { it.agree >= 3 && it.agree > it.disagree * 2 }
        .groupBy { pushKey(it.songId, it.difficulty) }
    private val axes = analysis
        ?.takeIf { it.version == catalog?.version && it.dataVersion == catalog.dataVersion }
        ?.axes.orEmpty().filter { !it.preliminary && it.sampleCount >= 3 && it.supporterCount >= 3 && it.score?.isFinite() == true }
        .associateBy { it.id }
    private val peers = peerBands.groupBy { it.key }

    fun chartWeights(key: PushChartKey): Map<String, Double> = buildMap {
        for (vote in chartTags[key].orEmpty()) {
            val confidence = (vote.agree - vote.disagree).toDouble() / (vote.agree + vote.disagree)
            for ((axis, weight) in tags[vote.tagId]?.weights.orEmpty()) {
                if (axis in dimensions && weight.isFinite() && weight > 0) {
                    put(axis, getOrDefault(axis, 0.0) + weight * confidence)
                }
            }
        }
    }

    fun fit(weights: Map<String, Double>): PushAbilityFit? {
        if (axes.size < 2 || weights.isEmpty()) return null
        val strongestWeight = weights.values.max()
        val primary = weights.filterValues { it >= strongestWeight * 0.7 }.keys
        if (primary.any { it !in axes }) return null
        val average = axes.values.map { requireNotNull(it.score) }.average()
        val limitingAxis = primary.map { axes.getValue(it) }.minBy { requireNotNull(it.score) }
        val primaryDelta = requireNotNull(limitingAxis.score) - average
        val secondaryDelta = weights.keys.minus(primary).mapNotNull { axes[it]?.score }
            .map { it - average }.takeIf { it.isNotEmpty() }?.average() ?: 0.0
        if (abs(primaryDelta) < 0.1) return null
        val primaryFit = primaryDelta.coerceIn(-0.6, 0.6)
        val secondaryFit = (secondaryDelta * 0.15).coerceIn(-abs(primaryFit) * 0.25, abs(primaryFit) * 0.25)
        return PushAbilityFit(limitingAxis.name, primaryFit + secondaryFit)
    }

    fun peers(chart: PushChart, center: Double): PushPeerReference? {
        val revision = chart.revision ?: return null
        val band = peers[chart.key].orEmpty().asSequence()
            .filter {
                it.revision == revision && center in it.rksLow..it.rksHigh &&
                    it.rksHigh - it.rksLow <= 0.35 && it.bestAccuracies.size >= 12 &&
                    it.bestAccuracies.all { acc -> acc in 0.0..100.0 }
            }
            .minByOrNull { abs((it.rksLow + it.rksHigh) / 2.0 - center) } ?: return null
        return PushPeerReference(band.bestAccuracies)
    }
}

internal data class PushAbilityFit(val axis: String, val delta: Double)

internal class PushPeerReference(private val samples: List<Double>) {
    private val confidence = samples.size / (samples.size + 24.0)
    private val average = samples.average()

    fun apShare() = samples.count { it == 100.0 }.toDouble() / samples.size

    fun burden(accuracy: Double, ap: Boolean): Double {
        val passes = if (ap) samples.count { it == 100.0 } else samples.count { it >= accuracy }
        val passShare = (passes + 2.0) / (samples.size + 4.0)
        val aboveMean = if (ap) 0.0 else (accuracy - average).coerceIn(0.0, 2.0) * 0.10
        return ((0.55 - passShare) * (if (ap) 0.65 else 0.5) + aboveMean) * confidence
    }
}
