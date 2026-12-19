package xyz.plcliangpicup.phigrosscore.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import xyz.plcliangpicup.phigrosscore.data.B30ImageStyle

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h850dp-port-mdpi")
class RankingImageNavigationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var drawersOpened = 0

    private fun showPage(modifier: Modifier = Modifier) {
        compose.setContent {
            PhigrosScoreTheme(false) {
                Box(modifier) {
                    ImagePage(
                        AppUiState(showImagePagerGuide = false), {}, {}, {},
                        onStyleChange = {},
                        onOpenDrawer = { drawersOpened++ }, onDismissGuide = {},
                    )
                }
            }
        }
    }

    private fun swipeBlank(toNext: Boolean, fromEdge: Boolean = false) {
        compose.onNodeWithTag("ranking-image-pager").performTouchInput {
            val startX = if (toNext) width * .85f else if (fromEdge) width * .04f else width * .15f
            val endX = if (toNext) width * .15f else width * .85f
            swipe(Offset(startX, height * .88f), Offset(endX, height * .88f), durationMillis = 400)
        }
        compose.waitForIdle()
    }

    @Test fun emptySpaceSwipesAcrossAllThreeTypesIncludingBackFromLeftEdge() {
        showPage()
        compose.onNodeWithTag("image-tab-0").assertIsSelected()
        swipeBlank(true)
        compose.onNodeWithTag("image-tab-1").assertIsSelected()
        swipeBlank(true)
        compose.onNodeWithTag("image-tab-2").assertIsSelected()
        compose.onNodeWithText("至多支持200张谱面").assertExists()
        swipeBlank(false, fromEdge = true)
        compose.onNodeWithTag("image-tab-1").assertIsSelected()
        swipeBlank(false, fromEdge = true)
        compose.onNodeWithTag("image-tab-0").assertIsSelected()
        assertEquals(0, drawersOpened)
    }

    @Test fun tabTapMovesIndicatorThroughIntermediatePositions() {
        showPage()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        val start = compose.onNodeWithTag("image-tab-indicator").fetchSemanticsNode().boundsInRoot.left
        val target = compose.onNodeWithTag("image-tab-2").fetchSemanticsNode().boundsInRoot.left
        compose.onNodeWithTag("image-tab-2").performClick()
        compose.mainClock.advanceTimeBy(110)
        val middle = compose.onNodeWithTag("image-tab-indicator").fetchSemanticsNode().boundsInRoot.left
        assertTrue("indicator should travel between tabs", middle > start && middle < target)
        compose.mainClock.advanceTimeBy(800)
        compose.onNodeWithTag("image-tab-2").assertIsSelected()
        val end = compose.onNodeWithTag("image-tab-indicator").fetchSemanticsNode().boundsInRoot.left
        assertEquals(target, end, 1f)
    }

    @Test fun verticalScrollHidesStyleSettingAndReturnsItsSpaceToThePager() {
        showPage(Modifier.height(430.dp))
        compose.onNodeWithTag("image-tab-2").performClick()
        compose.onNodeWithTag("image-tab-2").assertIsSelected()

        val setting = compose.onNodeWithText("生成样式")
        val pager = compose.onNodeWithTag("ranking-image-pager")
        setting.assertExists()
        val initialTop = pager.fetchSemanticsNode().boundsInRoot.top

        pager.performTouchInput {
            swipe(Offset(width * .5f, height * .8f), Offset(width * .5f, height * .2f), durationMillis = 400)
        }
        setting.assertDoesNotExist()
        assertTrue(pager.fetchSemanticsNode().boundsInRoot.top < initialTop)
        compose.onNodeWithTag("image-tab-2").assertIsSelected()

        pager.performTouchInput {
            swipe(Offset(width * .5f, height * .2f), Offset(width * .5f, height * .8f), durationMillis = 400)
        }
        setting.assertExists()
        assertEquals(initialTop, pager.fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test fun changingStyleAppliesToTheNextGenerationAcrossTabs() {
        var generatedStyle: B30ImageStyle? = null
        compose.setContent {
            var style by remember { mutableStateOf(B30ImageStyle.CLASSIC) }
            PhigrosScoreTheme(false) {
                ImagePage(
                    state = AppUiState(showImagePagerGuide = false, b30ImageStyle = style),
                    onGenerateB30Image = {},
                    onGenerateP30Image = { generatedStyle = style },
                    onGenerateBestNImage = {},
                    onStyleChange = { style = it },
                    onOpenDrawer = {},
                    onDismissGuide = {},
                )
            }
        }
        compose.onNodeWithText("经典").assertExists()
        compose.onNodeWithText("Phi-Plugin").assertDoesNotExist()
        compose.onNodeWithContentDescription("展开样式列表").performClick()
        compose.onNodeWithText("简约").assertExists()
        compose.onNodeWithText("Phi-Plugin").performClick()
        compose.onNodeWithContentDescription("展开样式列表").assertExists()
        compose.onNodeWithText("简约").assertDoesNotExist()
        assertNull(generatedStyle)
        compose.onNodeWithTag("image-tab-1").performClick()
        compose.onNodeWithText("Phi-Plugin").assertExists()
        compose.onNodeWithText("生成 P30 图片").performClick()
        compose.runOnIdle { assertEquals(B30ImageStyle.PHI_PLUGIN, generatedStyle) }
    }

    @Test fun noiseThemeIsSelectableOnB30AndHiddenOnP30() {
        var selected: B30ImageStyle? = null
        compose.setContent {
            var style by remember { mutableStateOf(B30ImageStyle.CLASSIC) }
            PhigrosScoreTheme(false) {
                ImagePage(
                    AppUiState(showImagePagerGuide = false, b30ImageStyle = style), {}, {}, {},
                    onStyleChange = { style = it; selected = it },
                    onOpenDrawer = {}, onDismissGuide = {},
                )
            }
        }
        compose.onNodeWithContentDescription("展开样式列表").performClick()
        compose.onNodeWithText("噪域").performClick()
        compose.runOnIdle { assertEquals(B30ImageStyle.NOISE_DOMAIN, selected) }
        compose.onNodeWithTag("image-tab-1").performClick()
        compose.onNodeWithContentDescription("展开样式列表").performClick()
        compose.onNodeWithText("噪域").assertDoesNotExist()
    }
}
