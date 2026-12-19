package xyz.plcliangpicup.phigrosscore.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import xyz.plcliangpicup.phigrosscore.data.B30Snapshot
import xyz.plcliangpicup.phigrosscore.data.ChartAchievementRate
import xyz.plcliangpicup.phigrosscore.data.ChartAchievementResponse
import xyz.plcliangpicup.phigrosscore.data.ConstantTableEntry
import xyz.plcliangpicup.phigrosscore.data.PushApReference
import xyz.plcliangpicup.phigrosscore.data.PushChartKey
import xyz.plcliangpicup.phigrosscore.data.PushSave
import xyz.plcliangpicup.phigrosscore.data.ScoreSnapshotEntry
import xyz.plcliangpicup.phigrosscore.data.SongChartInfo
import xyz.plcliangpicup.phigrosscore.data.SongInfo
import xyz.plcliangpicup.phigrosscore.data.calculateChartRks
import xyz.plcliangpicup.phigrosscore.data.calculatePlayScoreAndAccuracy

@RunWith(AndroidJUnit4::class)
class PushAdviceScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun moreEntryOpensThePlannerAndShowsThreeChartsThenClearsThemOnSync() {
        val records = fixture()
        val catalog = catalog(records)
        val save = mutableStateOf(snapshot(records))
        rule.setContent {
            PhigrosScoreTheme(darkTheme = false) {
                MoreFeaturesPage(
                    state = AppUiState(snapshot = save.value, constantTableEntries = catalog, hasStoredSessionToken = true),
                    onRefreshB30 = { save.value = snapshot(fixture(improved = true)) },
                    onLoadRandomSuggestion = {}, onLoadOwnSuggestionPosts = {}, onOpenSuggestionPost = {},
                    onRksCalculatorDraftChange = {}, onSubmitSuggestionPost = { _, _, _, _ -> },
                    onSubmitSuggestionComment = { _, _, _, _ -> }, onDeleteSuggestionPost = { _, _ -> },
                    onDeleteSuggestionComment = { _, _ -> }, onSuggestionNotificationsChange = {},
                    onDismissSuggestionSwipeGuide = {}, onSearchAchievementSongs = {}, onLoadAchievementRates = { _, _ -> },
                    onGenerateCustomRankingImage = {}, onImportCustomRanking = {}, onClearCustomRanking = {},
                    onCheckin = { _, _ -> }, onCheckinRanks = {}, onStartRksGuess = {}, onRefreshRksGuess = {},
                    onSubmitRksGuessAnswer = {}, onContinueRksGuessRound = {}, onLeaveRksGuessGame = {},
                )
            }
        }
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("推分建议"))
        rule.onNodeWithText("推分建议").performClick()
        calculate("14.90")
        waitFor("联合模拟 RKS 14.90")
        rule.onAllNodesWithText("→", substring = true).assertCountEquals(3)
        rule.onNodeWithText("同步成绩").performScrollTo().performClick()
        waitFor("已达到目标 RKS")
        rule.onAllNodesWithText("→", substring = true).assertCountEquals(0)
    }

    @Test
    fun singleChartPlanInDarkThemeOpensItsSongAndCanFindAReplacement() {
        val records = fixture()
        var opened: PushChartKey? = null
        rule.setContent {
            PhigrosScoreTheme(darkTheme = true) {
                PushAdviceScreen(snapshot(records), catalog(records), syncing = false, canSync = false, onSync = {}, onOpenChart = { opened = it })
            }
        }
        calculate("14.88")
        waitFor("联合模拟 RKS 14.88")
        rule.onAllNodesWithText("→", substring = true).assertCountEquals(1)
        rule.onNodeWithText("测试曲 1").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(PushChartKey("in-01", "IN"), opened) }
        rule.onNodeWithText("换一张").performScrollTo().performClick()
        waitFor("测试曲 2")
        rule.onAllNodesWithText("测试曲 1").assertCountEquals(0)
        rule.onNodeWithText("测试曲 2").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun recommendedApShowsTheAllSiteShareAndItsSampleSize() {
        val records = listOf(record("near-ap", "接近满判", 15.0, 1))
        rule.setContent {
            PhigrosScoreTheme(darkTheme = false) {
                PushAdviceScreen(
                    snapshot(records), catalog(records), syncing = false, canSync = false, onSync = {},
                    loadApReferences = { keys ->
                        val key = keys.single()
                        val response = ChartAchievementResponse(
                            key.songId, "接近满判", key.difficulty, total = 40,
                            rates = listOf(ChartAchievementRate("AP", count = 10)),
                        )
                        mapOf(key to requireNotNull(PushApReference.from(key, response)))
                    },
                )
            }
        }
        calculate("0.90")
        waitFor("本人已接近满判，全站 AP 存档 25.0%（40 份样本）")
        rule.onNodeWithText("100.0000%（需 AP）", substring = true).performScrollTo().assertIsDisplayed()
    }

    private fun calculate(target: String) {
        waitFor("目标 RKS")
        rule.onNodeWithText("目标 RKS").performTextReplacement(target)
        rule.onNodeWithText("计算建议").performClick()
    }

    private fun waitFor(text: String) {
        rule.waitUntil(20_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun snapshot(records: List<ScoreSnapshotEntry>) =
        B30Snapshot(PushSave(records).exactRks, emptyList(), emptyMap(), cachedAtEpochMs = 0, scoreRecords = records)

    private fun catalog(records: List<ScoreSnapshotEntry>) = records.map { record ->
        val chart = SongChartInfo(record.difficulty, record.chartConstant, 1000)
        ConstantTableEntry(SongInfo(record.songId, record.songName, "", "", charts = listOf(chart)), chart)
    }

    private fun fixture(improved: Boolean = false) = (1..3).map { record("ap-$it", "AP 测试曲 $it", 15.8, 0) } +
        (1..24).map { index ->
            val id = index.toString().padStart(2, '0')
            record("in-$id", "测试曲 $index", 16.0, if (improved && index <= 3) 41 else 56)
        }

    private fun record(id: String, name: String, constant: Double, good: Int): ScoreSnapshotEntry {
        val result = calculatePlayScoreAndAccuracy(1000, 1000 - good, good, 0, 0, 1000)
        return ScoreSnapshotEntry(
            id, name, "IN", result.score, result.accuracy, calculateChartRks(constant, result.accuracy), true, constant,
        )
    }
}
