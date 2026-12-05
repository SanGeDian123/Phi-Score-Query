package xyz.plcliangpicup.phigrosscore.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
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
@Config(sdk = [35], qualifiers = "w393dp-h852dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BanPickUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun filteredLibraryDifficultyAndConfirmationAdvanceToTheNextPlayer() {
        val rules = BpRules(bans = 0, picks = 1, confirm = false)
        val pool = listOf(
            BpChart("Credits.Frums", "Credits", "IN", 13.5, "1.0.0"),
            BpChart("Credits.Frums", "Credits", "AT", 15.5, "3.2.0"),
            BpChart("Glaciaxion.SunsetRay", "Glaciaxion", "IN", 12.6, "1.0.0"),
        )
        compose.setContent {
            var room by remember { mutableStateOf(rules.start(pool).copy(playerNames = listOf("红队", "蓝队"))) }
            PhigrosScoreTheme(false) {
                BpScene { BpBoard(room, false) { player, slot -> room = room.localMove(player, slot) } }
            }
        }
        compose.onNodeWithText("打开曲库").performClick()
        compose.onNodeWithText("搜索曲名、曲包或曲师").performTextInput("Cred")
        compose.onNodeWithText("Glaciaxion").assertDoesNotExist()
        compose.onNodeWithText("Credits").performClick()
        compose.onNodeWithText("提交选择").assertIsNotEnabled()
        compose.onNodeWithText("AT 15.5").performClick()
        compose.onNodeWithText("提交选择").performClick()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("AT 15.5").assertIsSelected()
        compose.onNodeWithText("提交选择").performClick()
        compose.onNode(hasText("确认提交") and hasClickAction()).performClick()
        compose.onNodeWithText("蓝队 · 0/1").assertExists()
        compose.onNodeWithText("打开曲库").performClick()
        compose.onNodeWithText("Glaciaxion").performClick()
        compose.onNodeWithText("提交选择").performClick()
        compose.onNode(hasText("确认提交") and hasClickAction()).performClick()
        compose.onAllNodesWithText("禁选完成").assertCountEquals(2)
        compose.onNodeWithText("选曲总结").assertExists()
    }

    @Test fun onlineUpdateDoesNotSwitchTheDraftToAnUnselectedDifficulty() {
        val pool = listOf(
            BpChart("Credits.Frums", "Credits", "IN", 13.5),
            BpChart("Credits.Frums", "Credits", "AT", 15.5),
        )
        val initial = BpRules(bans = 0, picks = 1).start(pool).copy(code = "123456")
        var room by mutableStateOf(initial)
        compose.setContent {
            PhigrosScoreTheme(true) { BpScene { BpBoard(room, false) { _, _ -> error("Draft was submitted") } } }
        }
        compose.onNodeWithText("打开曲库").performClick()
        compose.onNodeWithText("Credits").performClick()
        compose.onNodeWithText("IN 13.5").performClick()
        compose.onNodeWithText("提交选择").performClick()
        compose.onNode(hasText("确认提交") and hasClickAction()).assertIsEnabled()
        compose.runOnIdle {
            val slot = initial.charts!!.indexOfFirst { it.level == "IN" }
            room = initial.copy(revision = 1, moves = listOf(BpMove(2, "pick", slot)))
        }
        compose.onNode(hasText("确认提交") and hasClickAction()).assertDoesNotExist()
        compose.onNodeWithText("提交选择").assertIsNotEnabled()
        compose.onNodeWithText("所选谱面已不可用，请重新选择").assertExists()
    }

    @Test fun staffViewerSeesPlayerNamesAndCannotSubmit() {
        val pool = listOf(
            BpChart("Credits.Frums", "Credits", "IN", 13.5),
            BpChart("Credits.Frums", "Credits", "AT", 15.5),
        )
        val room = BpRules(bans = 0, picks = 1).start(pool).copy(
            code = "123456", seat = 0, hostRole = BpStaffRole.REFEREE, playerNames = listOf("星轨", "霁月"),
        )
        compose.setContent {
            PhigrosScoreTheme(true) { BpScene { BpBoard(room, false) { _, _ -> error("Staff cannot submit") } } }
        }
        compose.onNodeWithText("对局进度").assertExists()
        compose.onNodeWithText("星轨").assertExists()
        compose.onNodeWithText("霁月").assertExists()
        compose.onNodeWithText("打开曲库").assertDoesNotExist()
        compose.onNodeWithText("提交选择").assertDoesNotExist()
    }
}
