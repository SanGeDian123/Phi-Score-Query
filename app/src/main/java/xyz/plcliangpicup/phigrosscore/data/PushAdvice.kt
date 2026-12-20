package xyz.plcliangpicup.phigrosscore.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class PushStep(
    val chart: PushChart,
    val current: ScoreSnapshotEntry?,
    val target: PushAccuracy,
    val reason: String,
    val burden: Double,
    val abilityFit: Double,
    val limitedReference: Boolean,
) {
    val change get() = target.change(chart.key, chart.constant)
}

internal data class PushPlan(val steps: List<PushStep>, val exactRks: Double) {
    val peakBurden get() = steps.maxOf { it.burden }
    val apCount get() = steps.count { it.target.ap }
    val practiceBurden get() = steps.sumOf { it.burden } + peakBurden * 0.8 + apCount * 0.27
    val abilityFit get() = steps.map { it.abilityFit }.average()
}

internal data class PushAdvice(
    val currentRks: Double,
    val target: Int,
    val insufficientSave: Boolean = false,
    val recommended: PushPlan? = null,
    val alternative: PushPlan? = null,
    val milestone: PushPlan? = null,
    val apStretch: PushPlan? = null,
    val explore: List<PushStep> = emptyList(),
    val apReferenceKeys: List<PushChartKey> = emptyList(),
) {
    val reached get() = !insufficientSave && currentRks >= pushTargetLine(target)
}

private const val MAX_CHARTS = 42
private const val MAX_PLAN_SIZE = 4
private const val MIN_GAIN = 0.000_000_1

internal suspend fun planPushAdvice(
    snapshot: B30Snapshot,
    catalog: List<PushChart>,
    target: Int,
    evidence: PushEvidence = PushEvidence(),
    excluded: Set<PushChartKey> = emptySet(),
    apReferences: Map<PushChartKey, PushApReference> = emptyMap(),
): PushAdvice {
    val coroutine = currentCoroutineContext()
    val catalogByKey = catalog.asSequence().filter { it.constant.isFinite() && it.constant > 0.0 }
        .distinctBy { it.key }.associateBy { it.key }
    val save = PushSave(snapshot.scoreRecords.map { record ->
        val constant = record.chartConstant ?: catalogByKey[record.pushKey()]?.constant
        record.copy(chartConstant = constant)
    })
    val current = save.exactRks
    if (abs(snapshot.totalRks - current) > 0.0001 || !snapshot.totalRks.isFinite() ||
        (save.recordsByKey.isEmpty() && snapshot.items.isNotEmpty())
    ) {
        return PushAdvice(snapshot.totalRks, target, insufficientSave = true)
    }
    val advice = PushAdvice(current, target)
    if (advice.reached) return advice
    if (save.recordsByKey.isEmpty()) return advice.copy(insufficientSave = true)

    val targetLine = pushTargetLine(target)
    val recent = snapshot.updatedScores.map { it.pushKey() }.toSet()
    val player = PushPlayer(save, recent, evidence)
    val charts = save.recordsByKey.values.mapNotNull { record ->
        val key = record.pushKey()
        if (key in excluded) return@mapNotNull null
        val constant = record.chartConstant ?: catalogByKey[key]?.constant ?: return@mapNotNull null
        val chart = catalogByKey[key]?.copy(constant = constant) ?: PushChart(key, record.songName, constant, null)
        if (chart.unlocked == false || record.accuracy >= 100.0) return@mapNotNull null
        player.candidate(chart, record, target / 100.0, apReferences[key])
    }.sortedWith(compareBy<PushCandidate> { it.similarity }.thenByDescending { it.record.accuracy })
        .take(MAX_CHARTS)

    val candidates = mutableListOf<PushCandidate>()
    val options = mutableListOf<List<PushStep>>()
    val apStretches = mutableListOf<PushPlan>()
    for (candidate in charts) {
        coroutine.ensureActive()
        val solo = candidate.minimumNonAp(save, emptyList(), targetLine)
        val tiers = candidate.tiers(save, solo)
        if (tiers.isNotEmpty()) {
            candidates += candidate
            options += tiers
        }
        val ap = candidate.ladder.ap
        if (ap != null && !candidate.plausibleAp && solo == null) {
            val apChange = ap.change(candidate.chart.key, candidate.chart.constant)
            if (candidate.chart.noteCount == null && save.project(listOf(apChange.copy(ap = false))) > targetLine) continue
            val step = candidate.step(ap)
            val rks = save.project(listOf(apChange))
            if (rks >= targetLine) apStretches += PushPlan(listOf(step), rks)
        }
    }

    val found = searchPushPlans(save, options, targetLine)
    val byKey = candidates.associateBy { it.chart.key }
    val ranked = found.winners.sortedWith(pushPlanOrder(targetLine))
    val diverse = ranked.groupBy { it.steps.size to it.apCount }.values.flatMap { it.take(4) }
    val winners = (ranked.take(24) + diverse).distinct()
        .map { plan ->
            coroutine.ensureActive()
            refinePushPlan(save, plan, byKey, targetLine)
        }
        .distinctBy { plan -> plan.steps.map { it.chart.key to it.target.displayed }.toSet() }
        .sortedWith(pushPlanOrder(targetLine))
    val best = winners.firstOrNull()
    val alternative = best?.let { plan -> winners.drop(1).firstOrNull { meaningfulAlternative(plan, it) } }
    val milestone = found.milestone.takeIf { best == null && it != null && pushDisplayRks(it.exactRks) > pushDisplayRks(current) }
    val apStretch = apStretches.minWithOrNull(pushPlanOrder(targetLine)).takeIf { best == null }
    val displayedApSteps = listOfNotNull(best, alternative, milestone, apStretch)
        .flatMap { it.steps }.filter { it.target.ap }
    val apReferenceKeys = if (displayedApSteps.isEmpty()) emptyList() else (
        displayedApSteps + (options.flatten() + apStretches.flatMap { it.steps })
            .filter { it.target.ap }.sortedBy { it.burden }
    ).map { it.chart.key }.distinct().take(PUSH_AP_REFERENCE_LIMIT)
    return advice.copy(
        recommended = best,
        alternative = alternative,
        milestone = milestone,
        apStretch = apStretch,
        explore = explorePushCharts(save, catalogByKey.values, targetLine,
            snapshot.updatedScores.filter { it.accuracyChanged }.map { it.pushKey() }.toSet(), evidence, excluded),
        apReferenceKeys = apReferenceKeys,
    )
}

private class PushPlayer(private val save: PushSave, private val recent: Set<PushChartKey>, private val evidence: PushEvidence) {
    private val records = save.recordsByKey.values.filter { it.chartConstant != null && it.chartConstant > 0 }
    private val strong = records.filter { it.accuracy >= 88.0 }.ifEmpty { records.filter { it.accuracy >= 75.0 } }
    private val anchors = strong.sortedWith(
        compareByDescending<ScoreSnapshotEntry> { it.pushKey() in save.bestKeys || it.pushKey() in recent }
            .thenByDescending { it.rks },
    ).take(42)
    private val anchorCeiling = anchors.mapNotNull { it.chartConstant }.sorted().let { levels ->
        levels.getOrNull((levels.lastIndex * 0.80).roundToInt())?.plus(0.9) ?: 0.0
    }
    private val weights = HashMap<PushChartKey, Map<String, Double>>()
    private fun weights(key: PushChartKey) = weights.getOrPut(key) { evidence.chartWeights(key) }

    fun candidate(chart: PushChart, record: ScoreSnapshotEntry, target: Double, apReference: PushApReference?): PushCandidate? {
        val nearby = comparable(chart)
        if (nearby.isEmpty()) return null
        val peers = nearby.filterNot { it.pushKey() == chart.key }
        val distance = peers.minOfOrNull { abs(requireNotNull(it.chartConstant) - chart.constant) } ?: 0.7
        val personalBest = peers.map { it.accuracy }.sortedDescending().take(4).let {
            if (it.isEmpty()) record.accuracy else it.average()
        }
        val recentNear = peers.filter { it.pushKey() in recent }.maxOfOrNull { it.accuracy }
        val style = weights(chart.key)
        val primary = style.maxByOrNull { it.value }?.key
        val similarStyle = primary != null && peers.any { weights(it.pushKey()).maxByOrNull { axis -> axis.value }?.key == primary }
        val updated = chart.key in recent
        val preference = distance + (100 - record.accuracy) * 0.12 -
            (if (updated) 0.24 else 0.0) - (if (similarStyle) 0.15 else 0.0) -
            (if (chart.key in save.bestKeys) 0.13 else 0.0) - (if (chart.unlocked == true) 0.08 else 0.0)
        return PushCandidate(
            chart, record, preference, updated, recentNear, personalBest,
            evidence.fit(style), evidence.peers(chart, target), evidence.peers(chart, save.exactRks), apReference,
        )
    }

    private fun comparable(chart: PushChart): List<ScoreSnapshotEntry> {
        if (chart.constant > anchorCeiling) return emptyList()
        val nearby = strong.filter { record ->
            record.difficulty.equals(chart.key.difficulty, ignoreCase = true) &&
                abs(requireNotNull(record.chartConstant) - chart.constant) <= 1.0
        }
        if (chart.key.difficulty == "AT" && nearby.size < 2) return emptyList()
        return nearby
    }
}

private class PushCandidate(
    val chart: PushChart,
    val record: ScoreSnapshotEntry,
    val similarity: Double,
    private val updated: Boolean,
    private val recentNear: Double?,
    private val typical: Double,
    private val ability: PushAbilityFit?,
    private val normalPeers: PushPeerReference?,
    private val currentPeers: PushPeerReference?,
    private val apReference: PushApReference?,
) {
    val ladder = PushAccuracyLadder(record, chart.noteCount)
    private val accuracy = record.accuracy
    private val cap = (maxOf(0.55, typical - accuracy + 0.28) + if (updated) 0.12 else 0.0).coerceAtMost(1.45)
    val plausibleAp = accuracy >= 99.70 || (accuracy >= 99.35 && (currentPeers?.apShare() ?: 0.0) >= 0.25)

    fun step(target: PushAccuracy): PushStep {
        val delta = target.accuracy - accuracy
        val gap = delta.coerceAtLeast(0.0)
        val aboveTypical = (target.accuracy - maxOf(typical, accuracy)).coerceAtLeast(0.0)
        val reference = if (target.ap) currentPeers else normalPeers
        val allSiteAp = apReference.takeIf { target.ap && currentPeers == null }
        val burden = (0.22 + gap * 0.63 + gap * gap * 0.23 + aboveTypical * 0.24 +
            (if (target.ap) (100.0 - accuracy) * 1.8 + 0.24 else 0.0) +
            (if (target.estimated) 0.05 else 0.0) -
            (if (updated) 0.06 else 0.0) -
            (if (recentNear != null && recentNear >= target.accuracy) 0.06 else 0.0) +
            (reference?.burden(target.accuracy, target.ap) ?: allSiteAp?.burden() ?: 0.0)).coerceAtLeast(0.10)
        val reason = when {
            target.ap && !plausibleAp -> "需 AP 才能过线，个人纪录距 AP 仍有差距" +
                (allSiteAp?.let { "，${formatApReference(it)}" } ?: "")
            target.ap && currentPeers != null -> "本人已接近 AP，结合相近 RKS 的同谱存档评估"
            target.ap && allSiteAp != null -> "本人已接近 AP，${formatApReference(allSiteAp)}"
            target.ap -> "本人最高 ACC 已接近 AP"
            updated -> "近期刷新过，ACC需提升${formatPushDelta(delta)}"
            recentNear != null && recentNear >= target.accuracy -> "近期相近谱面已达到这个 ACC"
            else -> "ACC需提升${formatPushDelta(delta)}"
        }
        return PushStep(chart, record, target, reason, burden, ability?.delta ?: 0.0, reference == null)
    }

    fun strengthLabel(): String? = ability?.axis?.takeIf { ability.delta > 0.0 }

    fun tiers(save: PushSave, solo: PushAccuracy?): List<PushStep> {
        val maxLabel = ((accuracy + cap) * 10_000).toInt()
        val result = linkedSetOf<PushAccuracy>()
        val ap = ladder.ap
        val floor = minimumNonAp(save, emptyList(), save.exactRks + MIN_GAIN)
        if (floor != null && floor.displayed <= maxLabel) {
            result += floor
            for (offset in listOf(0.15, 0.40, cap)) {
                val level = ((accuracy + offset) * 10_000).toInt()
                ladder.nonAp.lastOrNull { it.displayed in floor.displayed..minOf(level, maxLabel) }?.let(result::add)
            }
            solo?.takeIf { it.displayed <= maxLabel }?.let(result::add)
        }
        if (ap != null && plausibleAp && save.project(listOf(ap.change(chart.key, chart.constant))) > save.exactRks + MIN_GAIN) {
            result += ap
        }
        return result.map(::step)
    }

    fun minimumNonAp(save: PushSave, others: List<PushChange>, line: Double): PushAccuracy? {
        val values = ladder.nonAp
        var low = 0
        var high = values.size
        while (low < high) {
            val mid = (low + high) / 2
            val change = values[mid].change(chart.key, chart.constant)
            if (save.project(others + change) >= line) high = mid else low = mid + 1
        }
        return values.getOrNull(low)
    }
}

private data class PushSearchResult(val winners: List<PushPlan>, val milestone: PushPlan?)
private data class PushCombination(val choices: List<Pair<Int, Int>>, val plan: PushPlan)

private suspend fun searchPushPlans(save: PushSave, options: List<List<PushStep>>, targetLine: Double): PushSearchResult {
    val coroutine = currentCoroutineContext()
    val winners = mutableListOf<PushPlan>()
    var milestone: PushPlan? = null
    var beam = listOf(PushCombination(emptyList(), PushPlan(emptyList(), save.exactRks)))
    val order = pushPlanOrder(targetLine)
    val progressOrder = compareByDescending<PushPlan> { it.exactRks }.then(order)
    repeat(MAX_PLAN_SIZE) {
        val next = mutableListOf<PushCombination>()
        val seen = hashSetOf<List<Pair<Int, Int>>>()
        for (node in beam) {
            coroutine.ensureActive()
            for ((index, tiers) in options.withIndex()) {
                if (node.choices.any { it.first == index }) continue
                tiers.forEachIndexed { tier, step ->
                    val choices = (node.choices + (index to tier)).sortedBy { it.first }
                    if (!seen.add(choices)) return@forEachIndexed
                    val steps = node.plan.steps + step
                    val plan = PushPlan(steps, save.project(steps.map { it.change }))
                    if (plan.exactRks < node.plan.exactRks + MIN_GAIN) return@forEachIndexed
                    if (plan.exactRks >= targetLine) {
                        winners += plan
                    } else {
                        if (milestone?.let { progressOrder.compare(plan, it) < 0 } != false) milestone = plan
                        next += PushCombination(choices, plan)
                    }
                }
            }
        }
        // Keep both strong partial gains and efficient partial gains at each depth.
        beam = (next.sortedWith(compareBy<PushCombination> {
            it.plan.practiceBurden / (it.plan.exactRks - save.exactRks)
        }.thenBy { it.plan.peakBurden }).take(32) + next.sortedWith(compareBy(progressOrder) { it.plan }).take(20))
            .distinctBy { it.choices }
    }
    return PushSearchResult(winners, milestone)
}

private fun refinePushPlan(save: PushSave, plan: PushPlan, candidates: Map<PushChartKey, PushCandidate>, line: Double): PushPlan {
    val steps = plan.steps.sortedByDescending { it.burden }.toMutableList()
    for (original in steps.toList()) {
        val index = steps.indexOf(original)
        val others = steps.filterNot { it.chart.key == original.chart.key }.map { it.change }
        if (others.isNotEmpty() && save.project(others) >= line) {
            steps.removeAt(index)
        } else {
            val candidate = candidates.getValue(original.chart.key)
            val lowered = candidate.minimumNonAp(save, others, line)
            if (lowered != null && (lowered.displayed < original.target.displayed) &&
                (!original.target.ap || candidate.step(lowered).burden < original.burden)
            ) {
                steps[index] = candidate.step(lowered)
            }
        }
    }
    val strongest = steps.maxByOrNull { it.abilityFit }?.takeIf { it.abilityFit > 0.0 }
    val annotated = steps.map { step ->
        val axis = candidates.getValue(step.chart.key).strengthLabel()
        if (step == strongest && axis != null) step.copy(reason = "${step.reason}，主考项与擅长的${axis}相近") else step
    }
    return PushPlan(annotated.sortedBy { it.burden }, save.project(annotated.map { it.change }))
}

private fun pushPlanOrder(line: Double) =
    compareBy<PushPlan> { (it.practiceBurden / 0.10).roundToInt() }
        .thenBy { (it.peakBurden / 0.10).roundToInt() }
        .thenBy { it.apCount }
        .thenBy { it.steps.size }
        .thenBy { ((it.exactRks - line).coerceAtLeast(0.0) / 0.003).roundToInt() }
        .thenByDescending { it.abilityFit }
        .thenBy { it.exactRks }
        .thenBy { it.steps.map { step -> "${step.chart.key.songId}/${step.chart.key.difficulty}" }.sorted().joinToString() }

private fun meaningfulAlternative(best: PushPlan, other: PushPlan): Boolean =
    (other.steps.size < best.steps.size && (other.apCount > best.apCount || other.peakBurden > best.peakBurden + 0.25)) ||
        (other.apCount < best.apCount && other.steps.size <= best.steps.size + 1)

private fun formatPushDelta(value: Double) = "%.2f%%".format(Locale.ROOT, value)

private fun formatApReference(reference: PushApReference) =
    "全站 AP 存档 %.1f%%（%d 份样本）".format(Locale.ROOT, reference.share * 100, reference.sampleCount)
