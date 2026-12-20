package xyz.plcliangpicup.phigrosscore.data

import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class PushAdviceTest {
    @Test
    fun displayedTargetUsesItsLowerBoundaryAndKeepsTheOriginalPrecision() {
        val target = requireNotNull(parsePushTarget("16.50"))
        val line = pushTargetLine(target)
        assertEquals(16.495, line, 0.0)
        assertEquals(0.0391, line - 16.4559, 1e-12)
        assertEquals(1646, pushDisplayRks(16.4559))
        assertEquals(1650, pushDisplayRks(line))
        assertEquals(1649, pushDisplayRks(Math.nextDown(line)))
        assertTrue(PushAdvice(line, target).reached)
        assertFalse(PushAdvice(Math.nextDown(line), target).reached)
        assertNull(parsePushTarget("16.495"))
    }

    @Test
    fun unfilledP3AndAnApInBothRankingsUseTheFixedDenominator() {
        val current = record("existing", 12.0, good = 0)
        val save = PushSave(listOf(current))
        assertEquals(24.0 / 30, save.exactRks, 1e-12)
        val candidate = PushChange(pushKey("second", "IN"), 15.0, ap = true)
        assertEquals((24.0 + 30.0) / 30, save.project(listOf(candidate)), 1e-12)
    }

    @Test
    fun jointProjectionDoesNotUseTheSameBest27TailTwiceOrRepeatAChart() {
        val best = (1..26).map { record("best-$it", 15.0, good = 0) }
        val save = PushSave(best + record("tail", 10.0, good = 0) + record("a", 11.0, good = 60))
        val a = PushChange(pushKey("a", "IN"), 11.0, ap = false)
        val b = PushChange(pushKey("a", "HD"), 10.75, ap = false)
        val combined = save.project(listOf(a, b))
        assertEquals(save.project(listOf(a)), combined, 1e-12)
        assertTrue(save.project(listOf(b)) > save.exactRks)
        assertThrows(IllegalArgumentException::class.java) { save.project(listOf(a, a)) }
        val old = record("duplicate", 15.0, good = 56)
        val fresh = record("duplicate", 15.0, good = 55).copy(score = old.score - 1)
        assertEquals(PushSave(listOf(fresh)).exactRks, PushSave(listOf(old, fresh)).exactRks, 0.0)
    }

    @Test
    fun onlyATrueApCanCrossTheLineWhenP3HasAnOpenSlot() = runTest {
        val almostAp = record("near-ap", 15.0, good = 1)
        val fixture = fixture(listOf(almostAp))
        val result = planPushAdvice(fixture.snapshot, fixture.catalog, 90)
        assertTrue(PushAccuracyLadder(almostAp, 1000).nonAp.isEmpty())
        val plan = requireNotNull(result.recommended)
        assertTrue(plan.steps.single().target.ap)
        assertEquals(1.0, plan.exactRks, 1e-12)
    }

    @Test
    fun noNoteCountRoundsConservativelyAndTheDisplayedAccuracyStillReachesTheTarget() = runTest {
        val fixture = fullFixture()
        val target = pushDisplayRks(fixture.snapshot.totalRks) + 1
        val noNotes = fixture.catalog.map { it.copy(noteCount = null) }
        val plan = requireNotNull(planPushAdvice(fixture.snapshot, noNotes, target).recommended)
        val step = plan.steps.single()
        assertTrue(step.target.estimated)
        val shown = step.target.copy(conservativeAccuracy = step.target.accuracy)
        val exactAtDisplay = PushSave(fixture.snapshot.scoreRecords).project(listOf(shown.change(step.chart.key, step.chart.constant)))
        assertTrue(exactAtDisplay >= pushTargetLine(target))
        assertTrue(plan.exactRks >= pushTargetLine(target))
    }

    @Test
    fun aLowerScoreCanStillRefreshAccuracyAtARealJudgementBucket() {
        val old = record("test", 16.0, good = 56)
        val ladder = PushAccuracyLadder(old, 1000)
        val point = ladder.nonAp.first { it.displayed == 982500 }
        assertEquals(98.25, point.conservativeAccuracy, 0.0001)
        val fullCombo = calculatePlayScoreAndAccuracy(1000, 950, 50, 0, 0, 1000)
        val brokenCombo = calculatePlayScoreAndAccuracy(1000, 963, 30, 0, 7, 125)
        assertEquals(fullCombo.accuracy, brokenCombo.accuracy, 0.0)
        assertTrue(fullCombo.score > old.score)
        assertTrue(brokenCombo.score < old.score)
        val current = old.copy(accuracy = brokenCombo.accuracy)
        val updated = detectUpdatedScores(listOf(old), listOf(current)).single()
        assertTrue(updated.accuracyChanged)
        assertFalse(updated.scoreChanged)
        assertTrue(PushSave(listOf(current)).exactRks > PushSave(listOf(old)).exactRks)
        val near = record("near", 16.0, good = 5)
        assertTrue(PushAccuracyLadder(near, 1000).nonAp.all { it.displayed < 1_000_000 && it.conservativeAccuracy < 100.0 })
    }

    @Test
    fun lowSkillPlayerDoesNotGetAnExtremeAtAndUnplayedChartsAreExcluded() = runTest {
        val records = (1..8).map { record("ez-$it", 5.0, good = 56, difficulty = "EZ") } +
            record("outlier", 17.5, good = 250, difficulty = "AT")
        val extras = listOf(
            PushChart(pushKey("unknown", "EZ"), "unknown", 5.0, 1000),
            PushChart(pushKey("locked", "EZ"), "locked", 5.0, 1000, unlocked = false),
            PushChart(pushKey("extreme", "AT"), "extreme", 17.6, 1000),
        )
        val fixture = fixture(records, extras)
        val target = pushDisplayRks(fixture.snapshot.totalRks) + 1
        val result = planPushAdvice(fixture.snapshot, fixture.catalog, target)
        val steps = listOfNotNull(result.recommended, result.milestone, result.apStretch, result.alternative).flatMap { it.steps }
        assertTrue(steps.isNotEmpty())
        assertTrue(steps.all { it.chart.key.difficulty == "EZ" && it.current != null })
        assertTrue(steps.none { it.chart.key.songId in setOf("locked", "unknown", "extreme") })
    }

    @Test
    fun strongPrimaryBreaksATieAndWeakEvidenceDoesNot() = runTest {
        val a = record("a", 15.0, good = 56)
        val z = record("z", 15.0, good = 56)
        val fixture = fixture(listOf(a, z))
        val target = pushDisplayRks(fixture.snapshot.totalRks) + 1
        fun evidence(votes: Int, preliminary: Boolean): PushEvidence {
            val catalog = ChartTagCatalog(2, 3, listOf(AbilityDimension("reading", "读谱"), AbilityDimension("stamina", "耐力")), listOf(
                ChartTag("weak", "耐力主考", weights = mapOf("stamina" to 1.0, "reading" to 0.5)),
                ChartTag("strong", "读谱主考", weights = mapOf("reading" to 1.0)),
            ))
            val summary = ChartTagSummary(2, 3, listOf(
                ChartTagTally("a", "IN", "weak", votes, 0),
                ChartTagTally("z", "IN", "strong", votes, 0),
            ))
            val analysis = ComprehensiveAnalysis("test", 2, 3, sampleCount = 10, coveredCount = 10, axisMax = 17.6, axes = listOf(
                AbilityAxis("reading", "读谱", 16.0, 5, 5, preliminary),
                AbilityAxis("stamina", "耐力", 14.0, 5, 5, preliminary),
            ))
            return PushEvidence(catalog, summary, analysis)
        }
        suspend fun first(input: PushEvidence) = requireNotNull(planPushAdvice(fixture.snapshot, fixture.catalog, target, input).recommended).steps.single()
        assertEquals("z", first(evidence(4, false)).chart.key.songId)
        assertTrue(first(evidence(4, false)).reason.contains("擅长的读谱"))
        assertEquals("a", first(evidence(1, false)).chart.key.songId)
        assertEquals("a", first(evidence(4, true)).chart.key.songId)
    }

    @Test
    fun missingVersionOrSmallPeerSamplesDoNotInfluenceThePlan() = runTest {
        val fixture = fixture(listOf(record("near", 15.0, good = 56)))
        val chart = fixture.catalog.single().copy(revision = "r2")
        val target = pushDisplayRks(fixture.snapshot.totalRks) + 1
        val low = target / 100.0 - 0.1
        val high = target / 100.0 + 0.1
        fun sample(revision: String, count: Int) = PushPeerBand(chart.key, revision, low, high, List(count) { 100.0 })
        suspend fun step(vararg bands: PushPeerBand) = requireNotNull(
            planPushAdvice(fixture.snapshot, listOf(chart), target, PushEvidence(peerBands = bands.toList())).recommended,
        ).steps.single()
        assertTrue(step(sample("r2", 1), sample("r1", 25)).limitedReference)
        assertEquals(step().burden, step(sample("r2", 1)).burden, 0.0)
        assertFalse(step(sample("r2", 25)).limitedReference)
    }

    @Test
    fun achievementRatesUseApShareAndDoNotExtendPersonalApFeasibility() = runTest {
        val fixture = fixture(listOf(record("a", 15.0, good = 1), record("z", 15.0, good = 1)))
        val a = fixture.catalog.first().key
        val z = fixture.catalog.last().key
        val references = mapOf(
            a to requireNotNull(PushApReference.from(a, achievement(a, 40, 400))),
            z to requireNotNull(PushApReference.from(z, achievement(z, 20, 20))),
        )
        val local = planPushAdvice(fixture.snapshot, fixture.catalog, 140)
        assertEquals("a", local.recommended?.steps?.single()?.chart?.key?.songId)
        assertEquals(listOf(a, z), local.apReferenceKeys)
        val result = planPushAdvice(fixture.snapshot, fixture.catalog, 140, apReferences = references)
        val step = requireNotNull(result.recommended).steps.single()
        assertEquals(z, step.chart.key)
        assertTrue(step.reason.contains("全站 AP 存档 100.0%（20 份样本）"))
        assertTrue(step.limitedReference)

        val far = fixture(listOf(record("z", 15.0, good = 56)))
        val stretch = planPushAdvice(far.snapshot, far.catalog, 90, apReferences = references)
        assertNull(stretch.recommended)
        assertTrue(requireNotNull(stretch.apStretch).steps.single().target.ap)
    }

    @Test
    fun achievementRateBatchIsBoundedAndSkipsTinyInvalidOrUnavailableSamples() = runTest {
        val keys = (1..8).map { pushKey("chart-$it", "IN") }
        val requested = mutableListOf<PushChartKey>()
        val references = loadPushApReferences(listOf(keys.first()) + keys) { key ->
            requested += key
            when (key) {
                keys[0] -> achievement(key, 1, 1)
                keys[1] -> achievement(keys[7], 4, 25)
                keys[2] -> throw IOException("unavailable")
                keys[3] -> { delay(3000); achievement(key, 5, 20) }
                keys[4] -> achievement(key, 31, 30)
                else -> achievement(key, 0, 30)
            }
        }
        assertEquals(keys.take(PUSH_AP_REFERENCE_LIMIT).toSet(), requested.toSet())
        assertEquals(PUSH_AP_REFERENCE_LIMIT, requested.size)
        assertEquals(setOf(keys[5]), references.keys)
        assertEquals(0.0, references.getValue(keys[5]).share, 0.0)
    }

    @Test
    fun apReferenceReadsTheExistingAchievementEndpoint() = runBlocking {
        val response = """{"songId":"example","songName":"Example","difficulty":"IN","total":100,"rates":[{"grade":"AP","count":15,"rate":0.15}]}"""
        val key = pushKey("example", "IN")
        val requests = java.util.concurrent.ConcurrentLinkedDeque<okhttp3.Request>()
        val client = PhiApiClient("https://example.test/", Json { ignoreUnknownKeys = true },
            mockApi(response) { requests.add(it) })
        val references = loadPushApReferences(listOf(key)) {
            client.fetchChartAchievementRates("test-token", it.songId, it.difficulty)
        }
        assertEquals(0.15, references.getValue(key).share, 0.0)
        assertEquals(100, references.getValue(key).sampleCount)
        val request = requests.single()
        assertEquals("GET", request.method)
        assertEquals("/api/v2/songs/achievement-rates?song_id=example&difficulty=IN", request.url.encodedPath + "?" + request.url.encodedQuery)
    }

    @Test
    fun multipleSmallRefreshesBeatAnUnrealisticApAndSyncDropsFinishedWork() = runTest {
        val fixture = fullFixture()
        val initial = pushDisplayRks(fixture.snapshot.totalRks)
        val target = initial + 3
        val result = planPushAdvice(fixture.snapshot, fixture.catalog, target)
        val plan = requireNotNull(result.recommended)
        assertTrue(plan.steps.size >= 2)
        assertEquals(0, plan.apCount)
        assertTrue(plan.exactRks >= pushTargetLine(target))
        assertEquals(plan.steps.size, plan.steps.map { it.chart.key }.toSet().size)
        val first = plan.steps.first()
        val newRecords = fixture.snapshot.scoreRecords.map { old ->
            if (old.pushKey() == first.chart.key) record(old.songId, 16.0, good = 41) else old
        }
        val newFixture = fixture(newRecords)
        val after = planPushAdvice(newFixture.snapshot, newFixture.catalog, target)
        assertTrue(after.reached || requireNotNull(after.recommended).steps.size < plan.steps.size)
        val completed = fixture(fixture.snapshot.scoreRecords.map { old ->
            if (plan.steps.any { it.chart.key == old.pushKey() }) record(old.songId, 16.0, good = 41) else old
        })
        val reached = planPushAdvice(completed.snapshot, completed.catalog, target)
        assertTrue(reached.reached)
        assertNull(reached.recommended)
        assertNull(reached.milestone)
    }

    @Test
    fun impossibleSearchTargetReturnsAPlayableMilestoneWithoutClaimingItReaches() = runTest {
        val fixture = fullFixture()
        val advice = planPushAdvice(fixture.snapshot, fixture.catalog, 1800)
        assertNull(advice.recommended)
        val milestone = requireNotNull(advice.milestone)
        assertTrue(milestone.exactRks > advice.currentRks)
        assertTrue(milestone.exactRks < pushTargetLine(advice.target))
    }

    @Test fun explorationRequiresReachableIndependentGainsAndLocalEvidence() = runTest {
        val records = (1..3).map { record("ap-$it", 15.575, 0) } +
            (1..24).map { record("in-$it", 16.2, 48) }
        val save = PushSave(records)
        val target = pushDisplayRks(save.exactRks) + 1
        val charts = listOf(
            PushChart(pushKey("near", "IN"), "Near", 16.3, 1000),
            PushChart(pushKey("locked", "IN"), "Locked", 16.3, 1000, unlocked = false),
            PushChart(pushKey("hard", "IN"), "Hard", 15.9, 1000),
            PushChart(pushKey("missing", "AT"), "Missing", 16.2, 1000),
        ) + (2..4).map { PushChart(pushKey("at-$it", "AT"), "AT", 17.0 + it / 10.0, 1000) }
        val f = fixture(records, charts)
        val result = planPushAdvice(f.snapshot, f.catalog, target)
        val step = result.explore.single()
        assertEquals("near", step.chart.key.songId)
        assertNull(step.current)
        assertFalse(step.target.ap)
        assertTrue(save.project(listOf(step.change)) >= pushTargetLine(target))
        assertTrue(planPushAdvice(f.snapshot, f.catalog, target, excluded = setOf(step.chart.key)).explore.isEmpty())
    }

    @Test fun unknownAtNeedsBothSameSongInAndEnoughSimilarAtRecords() = runTest {
        val records = (1..3).map { record("ap-$it", 15.575, 0) } +
            (1..24).map { record("at-$it", 16.2, 48, "AT") } + record("cleared", 14.5, 25)
        val save = PushSave(records)
        val charts = listOf("cleared", "unknown", "known").map {
            PushChart(pushKey(it, "AT"), it, 16.3, 1000, unlocked = if (it == "known") true else null)
        }
        val result = explorePushCharts(save, charts, save.exactRks + .004, emptySet(), PushEvidence(), emptySet())
        assertEquals(listOf("cleared", "known"), result.map { it.chart.name })
    }

    private data class Fixture(val snapshot: B30Snapshot, val catalog: List<PushChart>)

    private fun fixture(records: List<ScoreSnapshotEntry>, extras: List<PushChart> = emptyList()): Fixture =
        Fixture(
            B30Snapshot(PushSave(records).exactRks, emptyList(), emptyMap(), cachedAtEpochMs = 0, scoreRecords = records),
            records.map { PushChart(it.pushKey(), it.songName, requireNotNull(it.chartConstant), 1000) } + extras,
        )

    private fun fullFixture() = fixture(
        (1..3).map { record("ap-$it", 15.8, good = 0) } + (1..24).map { record("in-$it", 16.0, good = 56) },
    )

    private fun achievement(key: PushChartKey, ap: Int, total: Int) = ChartAchievementResponse(
        key.songId, key.songId, key.difficulty, total, listOf(ChartAchievementRate("AP", ap)),
    )

    private fun record(id: String, constant: Double, good: Int, difficulty: String = "IN"): ScoreSnapshotEntry {
        val result = calculatePlayScoreAndAccuracy(1000, 1000 - good, good, 0, 0, 1000)
        return ScoreSnapshotEntry(
            id, id, difficulty, result.score, result.accuracy, calculateChartRks(constant, result.accuracy), true, constant,
        )
    }
}
