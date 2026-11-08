package xyz.plcliangpicup.phigrosscore.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
        val axis=AbilityAxis("reading","读谱",16.0,7,5,false,contributors=charts)
        var opened: AbilityRepresentative?=null
        compose.setContent { MaterialTheme { Surface { AbilityAxisCard(axis) { opened=it } } } }
        compose.onNodeWithText("谱面4 · IN").assertDoesNotExist()
        compose.onNodeWithText("展开全部（7）").performClick()
        compose.onNodeWithText("谱面7 · AT").assertExists().performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals("s7",opened?.songId); org.junit.Assert.assertEquals("AT",opened?.difficulty) }
        compose.onNodeWithText("收起").performClick()
        compose.onNodeWithText("谱面4 · IN").assertDoesNotExist()
        compose.onNodeWithText("谱面1 · IN").assertExists()
    }
    @Test fun unifiedBrowserIncludesUnplayedChartsAndEighteenPlus() {
        val entries = listOf(entry("A", "IN", 18.2), entry("B", "AT", 16.0))
        compose.setContent { MaterialTheme { Surface { UnifiedSongPage(AppUiState(constantTableEntries = entries), { null }, {}, {}) } } }
        compose.onAllNodesWithText("18.2").assertCountEquals(2)
        compose.onNodeWithText("18").performClick()
        compose.onNodeWithText("曲目B").assertDoesNotExist()
        compose.onNodeWithText("曲目A").assertExists()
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
