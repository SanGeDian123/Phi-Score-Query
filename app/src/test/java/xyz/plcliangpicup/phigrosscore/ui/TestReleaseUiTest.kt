package xyz.plcliangpicup.phigrosscore.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.core.view.drawToBitmap
import org.robolectric.shadows.ShadowDialog
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import coil.imageLoader
import coil.memory.MemoryCache
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.plcliangpicup.phigrosscore.data.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TestReleaseUiTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun capture(name: String, dialog: Boolean = false) {
        val dir = System.getProperty("psq.preview") ?: return
        rule.waitForIdle()
        val bitmap = rule.runOnIdle {
            val window = if (dialog) checkNotNull(ShadowDialog.getLatestDialog().window) else rule.activity.window
            window.decorView.drawToBitmap()
        }
        File(dir, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun changelog() {
        rule.setContent { PhigrosScoreTheme(false) { ChangelogSheet {} } }
        rule.onNodeWithText("更新日志").assertExists()
        if (TestRelease.enabled) {
            rule.onNodeWithText("Pre-0.9.8.2", substring = true).assertDoesNotExist()
        } else {
            rule.onNodeWithText("Pre-0.9.8.3-Fix").assertExists()
            rule.onNodeWithText("优化了Ban&Pick功能的使用体验，并新增了观众观战模式；").assertExists()
            rule.onNodeWithText("修复了部分已知问题；").assertExists()
            rule.onAllNodesWithText("欢迎加入QQ交流群：1138504500，获取最新版本安装包。").onFirst().assertExists()
        }
        capture("PSQ-Changelog", dialog = true)
    }

    @Test fun notice() {
        rule.setContent { PhigrosScoreTheme(false) { TestWelcomeDialog {} } }
        rule.onNodeWithText(TestRelease.notice.title).assertIsDisplayed()
        capture("PSQ-Welcome", dialog = true)
    }

    @Test fun styles() {
        rule.setContent {
            PhigrosScoreTheme(false) {
                Surface(color = AppBackground) {
                    Column {
                        Box(Modifier.weight(1f)) {
                            ImagePage(AppUiState(showImagePagerGuide = false, b30ImageStyle = B30ImageStyle.LEGACY),
                                {}, {}, {}, onStyleChange = {}, onOpenDrawer = {}, onDismissGuide = {})
                        }
                        BottomNavigationDock(AppPage.IMAGE, {}, {}, emptySet())
                        TestFootnote()
                    }
                }
            }
        }
        rule.onNodeWithContentDescription("展开样式列表").performClick()
        rule.onNodeWithText("噪域").assertExists()
        rule.onAllNodesWithText("Legacy").assertCountEquals(2)
        capture("PSQ-Styles")
    }

    private fun tapVisible(label: String) {
        val nodes = rule.onAllNodesWithText(label)
        nodes.fetchSemanticsNodes().indices.map { nodes[it] }.first { it.isDisplayed() }.performClick()
    }

    @Test fun releaseOverviewLight() = overview(false)
    @Test fun releaseOverviewNight() = overview(true)
    @Test @Config(qualifiers = "w320dp-h720dp-port-xhdpi")
    fun compactOverview() = overview(false, compact = true)

    private fun overview(dark: Boolean, compact: Boolean = false) {
        val song = "Archidoxen.Se_IRA"
        val art = System.getProperty("psq.art")
        if (art != null) {
            val cache = rule.activity.imageLoader.memoryCache!!
            fun cacheImage(key: String, file: File) {
                val bytes = file.readBytes()
                cache[MemoryCache.Key(key)] = MemoryCache.Value(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
            }
            cacheImage("illustration-low-v2-$song", File(art, "$song.png"))
            cacheImage("avatar-" + avatarAssetKey("PSQ"), File("../server/avatar/超现实.png"))
        }
        val update = ScoreSnapshotEntry(song, "Archidoxen", "AT", 998213, 99.7483, 16.7115,
            false, 16.9, accuracyChanged = true)
        val scores = listOf("EZ", "HD", "IN", "AT").flatMapIndexed { i, level ->
            List(listOf(52, 83, 190, 70)[i]) { n ->
                val ap = n < listOf(46, 51, 41, 9)[i]
                val fc = n < listOf(50, 67, 90, 20)[i]
                ScoreSnapshotEntry("$level-$n", "Preview", level, if (ap) 1000000 else 970000,
                    if (ap) 100.0 else 98.0, if (i == 3) 16.1 else if (i == 2) 15.7 else 10.0, fc)
            }
        }
        val initial = AppUiState(isLoggedIn = true, hasStoredSessionToken = true, isDarkTheme = dark,
            showNavigationGuide = false, rksDelta = if (compact) -.0069 else .0069, rksDeltaEvent = 1L,
            checkin = CheckinStatus("2026-12-13", "2026-12", 641, 24),
            snapshot = B30Snapshot(16.4764, emptyList(), emptyMap(), "2026-12-12T15:29:00Z", 0,
                scores, listOf(update), true, playerProfile = PlayerProfile(
                    if (compact) "Long Player Name · 超长玩家昵称测试" else "TripleDots", "PSQ", 513)))
        rule.setContent {
            val density = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides
                androidx.compose.ui.unit.Density(density.density, if (compact) 1.35f else 1f)) {
                PhigrosScoreTheme(dark) { RksPreviewShell(initial) }
            }
        }
        val mode = if (compact) "Compact" else if (dark) "Night" else "Day"
        rule.onNodeWithTag("overview-rks-entry").assertIsDisplayed()
        rule.onNodeWithText("Ranking Score").assertIsDisplayed()
        if (!compact) rule.onNodeWithText("更新了1份成绩").assertIsDisplayed()
        capture("PSQ-Overview-$mode")
        if (compact) return
        tapVisible("更多")
        rule.onNodeWithText("去签到").assertIsDisplayed()
        capture("PSQ-More-$mode")
        tapVisible("B30")
        rule.onNodeWithText("Best N").performClick()
        rule.onNodeWithText("P30").performClick()
        tapVisible("单曲")
        tapVisible("概览")
        rule.onNodeWithTag("overview-rks-entry").assertIsDisplayed()
    }

    @Test fun lightPlan() = plan(false)
    @Test fun darkPlan() = plan(true)

    private fun plan(dark: Boolean) {
        val records = fixture()
        val save = snapshot(records)
        val charts = catalog(records)
        val art = System.getProperty("psq.art")
        if (art != null) {
            val covers = File(art).listFiles().orEmpty()
            val cache = rule.activity.imageLoader.memoryCache!!
            for ((i, name) in listOf("Aleph0.", "AfterDawn.", "AnotherMe.").withIndex()) {
                val bytes = covers.first { it.name.startsWith(name) }.readBytes()
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                cache[MemoryCache.Key("illustration-low-v2-in-0${i + 1}")] = MemoryCache.Value(bitmap)
            }
        }
        rule.setContent {
            PhigrosScoreTheme(dark) {
                Surface(color = AppBackground) {
                    Column {
                        Box(Modifier.weight(1f)) {
                            FeatureScaffold("推分建议", {}) {
                                PushAdviceScreen(save, charts, false, true, {}, {})
                            }
                        }
                        BottomNavigationDock(AppPage.MORE, {}, {}, emptySet())
                        TestFootnote()
                    }
                }
            }
        }
        rule.onNodeWithText("目标 RKS").performTextReplacement("14.90")
        rule.onNodeWithText("计算建议").performClick()
        rule.waitUntil(10000) { rule.onAllNodesWithText("联合模拟 RKS 14.90").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("探新谱").assertDoesNotExist()
        rule.onAllNodesWithText("换一张").assertCountEquals(3)
        capture(if (dark) "PSQ-Push-Dark" else "PSQ-Push-Light")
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
            record("in-$id", listOf("Aleph-0", "After Dawn", "Another Me").getOrNull(index - 1) ?: "测试曲 $index", 16.0, if (improved && index <= 3) 41 else 56)
        }

    private fun record(id: String, name: String, constant: Double, good: Int): ScoreSnapshotEntry {
        val result = calculatePlayScoreAndAccuracy(1000, 1000 - good, good, 0, 0, 1000)
        return ScoreSnapshotEntry(
            id, name, "IN", result.score, result.accuracy, calculateChartRks(constant, result.accuracy), true, constant,
        )
    }
}
