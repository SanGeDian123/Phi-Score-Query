package xyz.plcliangpicup.phigrosscore.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.plcliangpicup.phigrosscore.data.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChartTagsUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private fun entry(id: String, difficulty: String, constant: Double) = ConstantTableEntry(SongInfo(id, "曲目$id", "曲师", "画师"), SongChartInfo(difficulty, constant))
    @Test fun representativesExpandAllCollapseAndOpenTheChosenDifficulty() {
        val charts=(1..7).map { AbilityContribution("s$it","谱面$it",if(it==7) "AT" else "IN",16.5-it*0.1,1.0) }
        val axis=AbilityAxis("reading","读谱",16.0,7,5,false,representatives=listOf(charts[4].asRepresentative()),contributors=charts)
        var opened: AbilityRepresentative?=null
        compose.setContent { MaterialTheme { Surface { AbilityAxisCard(axis) { opened=it } } } }
        compose.onNodeWithText("谱面1 · IN").assertDoesNotExist()
        compose.onNodeWithText("谱面5 · IN").assertExists()
        compose.onNodeWithText("谱面4 · IN").assertDoesNotExist()
        compose.onNodeWithText("展开全部（7）").performClick()
        compose.onNodeWithText("谱面7 · AT").assertExists().performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals("s7",opened?.songId); org.junit.Assert.assertEquals("AT",opened?.difficulty) }
        compose.onNodeWithText("收起").performClick()
        compose.onNodeWithText("谱面4 · IN").assertDoesNotExist()
        compose.onNodeWithText("谱面5 · IN").assertExists()
    }
    @Test fun unifiedBrowserIncludesUnplayedChartsAndEighteenPlus() {
        val entries = listOf(entry("A", "IN", 18.2), entry("B", "AT", 18.1))
        compose.setContent { MaterialTheme { Surface { UnifiedSongPage(AppUiState(constantTableEntries = entries), { null }, {}, {}) } } }
        compose.onAllNodesWithText("18.2").assertCountEquals(2)
        compose.onNodeWithText("筛选").performClick()
        compose.onNodeWithText("定数").performClick()
        compose.onNode(hasText("18.2") and isSelectable()).performClick()
        compose.onNodeWithText("应用").performClick()
        compose.onNodeWithText("曲目B").assertDoesNotExist()
        compose.onNodeWithText("曲目A").assertExists()
    }

    @Test fun songViewFiltersByLevelAndDifficultyFromTheFirstGroup() {
        val entries = listOf(
            entry("A", "IN", 16.8),
            entry("B", "IN", 16.0),
            entry("C", "AT", 16.8),
            entry("D", "IN", 15.9),
        )
        val songs = entries.associate { (song, _) ->
            song.id to SongScoreResult(song.id, song.name, song.composer, song.illustrator, records = emptyList())
        }
        compose.setContent {
            MaterialTheme {
                Surface {
                    UnifiedSongPage(AppUiState(constantTableEntries = entries), { songs[it] }, {}, {})
                }
            }
        }
        compose.onNodeWithText("曲目").performClick()
        compose.onNodeWithText("筛选").performClick()
        val difficulty = compose.onNodeWithText("难度").fetchSemanticsNode().boundsInRoot.top
        val constant = compose.onNodeWithText("定数").fetchSemanticsNode().boundsInRoot.top
        val order = compose.onNodeWithText("排序").fetchSemanticsNode().boundsInRoot.top
        assertTrue(difficulty < constant && constant < order)
        compose.onNodeWithText("有追加谱面").assertDoesNotExist()
        compose.onNode(hasText("IN") and isSelectable()).performClick()
        compose.onNodeWithText("定数").performClick()
        compose.onNode(hasText("16级") and isSelectable()).performClick()
        compose.onNodeWithText("应用").performClick()

        compose.onNodeWithText("曲目A").assertIsDisplayed()
        compose.onNodeWithText("曲目B").assertIsDisplayed()
        compose.onNodeWithText("曲目C").assertDoesNotExist()
        compose.onNodeWithText("曲目D").assertDoesNotExist()
    }

    @Test fun releaseOrderAppliesToBothViewsAndCombinesWithChapterFilter() {
        val early = entry("A", "IN", 16.0).let {
            it.copy(song = it.song.copy(chapter = "Rotaeno", release = SongReleaseInfo("3.9.0")))
        }
        val late = entry("B", "AT", 15.0).let {
            it.copy(song = it.song.copy(chapter = "Single", release = SongReleaseInfo("3.10.0")))
        }
        val entries = listOf(early, late)
        val state = AppUiState(constantTableEntries = entries)
        compose.setContent {
            MaterialTheme {
                Surface {
                    UnifiedSongPage(state, { id ->
                        val song = entries.first { it.song.id == id }.song
                        SongScoreResult(song.id, song.name, song.composer, song.illustrator, records = emptyList())
                    }, {}, {})
                }
            }
        }
        compose.onNodeWithText("筛选").performClick()
        compose.onNodeWithText("上线版本倒序").performClick()
        compose.onNodeWithText("应用").performClick()
        fun assertReleaseOrder() {
            val latest = compose.onNodeWithText("v3.10.0").fetchSemanticsNode().positionInRoot.y
            val oldest = compose.onNodeWithText("v3.9.0").fetchSemanticsNode().positionInRoot.y
            assertTrue(latest < oldest)
        }
        assertReleaseOrder()
        compose.onNodeWithText("曲目", substring = false).performClick()
        assertReleaseOrder()
        compose.onNodeWithText("筛选 · 1").performClick()
        compose.onNodeWithText("章节").performClick()
        compose.onNodeWithText("Rotaeno").performClick()
        compose.onNodeWithText("应用").performClick()
        compose.onNodeWithText("曲目A").assertExists()
        compose.onNodeWithText("曲目B").assertDoesNotExist()
    }
    @Test @Config(qualifiers = "w800dp-h1100dp-port-mdpi") fun eightAxesAndMissingValuesRemainAccessible() {
        val names = listOf("读谱", "底力", "协调", "多指", "定位", "额外能力", "长标签能力维度", "节奏")
        var view: android.view.View? = null
        compose.setContent { view = LocalView.current; MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme()) { Surface { AbilityRadar(names.mapIndexed { i, name -> AbilityAxis("d$i", name, if (i == 7) null else 16.0, 3, 3, false) }, 19.0) } } }
        compose.onNode(hasContentDescription("节奏 暂无数据", substring = true)).assertExists()
        compose.runOnIdle {
            val root = view!!
            val bitmap = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
            root.draw(android.graphics.Canvas(bitmap))
            val file = java.io.File("D:/CodexBuild/PSQ-ChartTags-20261103/previews/android-eight-dimensions-dark.png")
            file.parentFile?.mkdirs(); file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
        }
    }
    private fun capture(view: android.view.View?, name: String) {
        compose.runOnIdle {
            val root = view!!
            val bitmap = android.graphics.Bitmap.createBitmap(root.width, root.height, android.graphics.Bitmap.Config.ARGB_8888)
            root.draw(android.graphics.Canvas(bitmap))
            val file = java.io.File("D:/CodexBuild/PSQ-ChartTags-20261103/previews/$name.png")
            file.parentFile?.mkdirs(); file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
        }
    }
    @Test fun phoneEightAxesWithLongNames() {
        var view: android.view.View? = null
        val names = listOf("读谱", "底力", "协调", "多指", "定位", "新增能力", "长标签能力维度", "节奏")
        compose.setContent { view = LocalView.current; MaterialTheme { Surface { AbilityRadar(names.mapIndexed { i, name -> AbilityAxis("d$i", name, if (i == 7) null else 16.0, 2, 2, true) }, 19.0) } } }
        compose.onNode(hasContentDescription("长标签能力维度", substring = true)).assertExists()
        capture(view, "android-eight-dimensions-phone-light")
    }
    @Test @Config(qualifiers = "w915dp-h412dp-land-mdpi") fun landscapeBrowserKeepsFiltersAndUsesGrid() {
        var view: android.view.View? = null
        val entries = listOf(entry("A", "IN", 18.2), entry("B", "AT", 18.2), entry("C", "IN", 17.0))
        compose.setContent { view = LocalView.current; MaterialTheme { Surface { UnifiedSongPage(AppUiState(constantTableEntries = entries), { null }, {}, {}) } } }
        compose.onNodeWithText("曲目B").assertExists()
        capture(view, "android-unified-landscape")
    }

}
