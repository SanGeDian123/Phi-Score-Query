package xyz.plcliangpicup.phigrosscore.ui

import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.drawToBitmap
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
@Config(sdk = [35], qualifiers = "w412dp-h940dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BpWatchTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private fun capture(name: String) {
        val out = System.getProperty("psq.fixPreview") ?: return
        compose.waitForIdle()
        val image = compose.runOnIdle { compose.activity.window.decorView.drawToBitmap() }
        File(out, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun clipboardConsumesOnlyNewInvitesAndSkipsTheHost() {
        val activity = compose.activity
        val clipboard = activity.getSystemService(ClipboardManager::class.java)!!
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("普通内容", "012345"))
        check(BpClipboard.consume(activity) == null)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(10))
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("消息", bpWatchPhrase("001234")))
        check(BpClipboard.consume(activity) == "001234")
        check(BpClipboard.consume(activity) == null)
        check(BpClipboard.share(activity, "654321"))
        check(BpClipboard.consume(activity) == null)
    }

    @Test fun inviteRequiresExactPhraseAndKeepsLeadingZeros() {
        check(bpWatchCode("  " + bpWatchPhrase("001234") + "\n") == "001234")
        for (raw in listOf("001234", "验证码 123456", "【PSQ·BP观战】房间号 1234567", bpWatchPhrase("12345x"))) {
            check(bpWatchCode(raw) == null)
        }
        var number = ""
        compose.setContent {
            PhigrosScoreTheme(false) { BpScene { FeatureScaffold("Ban & Pick", {}) { BpWatch { number = it } } } }
        }
        compose.onNodeWithText("房间号").performTextInput("001234")
        capture("watch-code")
        compose.onNodeWithText("进入观战").performClick()
        check(number == "001234")
    }

    @Test fun lobbyAndSetupDefaultToAllowButCanBeDisabled() {
        var step by mutableStateOf(0)
        val catalog = SongCatalog(compose.activity).bpCatalog()
        var allowed: Boolean? = null
        compose.setContent {
            PhigrosScoreTheme(false) { BpScene { FeatureScaffold("Ban & Pick", {}) {
                if (step == 0) BpLobby(true, null, "", {}, {}, {}, { step = 1 }, {}, {}, {}, {})
                else BpSetup(catalog, true, false, false) { _, _, _, _, _, _, _, flag -> allowed = flag }
            } } }
        }
        compose.onNodeWithText("观战房间").assertExists()
        capture("online")
        compose.onNodeWithText("创建房间").performClick()
        val control = compose.onNodeWithContentDescription("允许观战")
        control.assertIsOn()
        capture("create")
        control.performClick().assertIsOff()
        compose.onNode(hasText("创建房间") and hasClickAction()).performClick()
        check(allowed == false)
    }

    @Test fun spectatorAndShare() {
        val catalog = SongCatalog(compose.activity)
        val info = catalog.constantTableEntries().associate { it.song.id to it.song }
        val ids = listOf("Igallta.SeURa","Rrharil.TeamGrimoire","Credits.Frums","Glaciaxion.SunsetRay")
        val pool = catalog.bpCatalog().filter { it.id in ids && it.level == "IN" }
        val base = BpRules(bans = 1, picks = 1).start(pool)
        val slots = ids.map { id -> base.charts!!.indexOfFirst { it.id == id } }
        System.getProperty("psq.fixArt")?.let { path ->
            for (id in ids) {
                val file = File(path, "$id.png")
                if (file.exists()) compose.activity.imageLoader.memoryCache!![MemoryCache.Key("illustration-low-v2-$id")] =
                    MemoryCache.Value(BitmapFactory.decodeFile(file.absolutePath))
            }
        }
        val playing = base.localMove(1, slots[0]).localMove(2, slots[1]).localMove(1, slots[2])
        val host = playing.copy(code = "529610", seat = 0, hostRole = BpStaffRole.REFEREE,
            allowSpectators = true, playerNames = listOf("TripleDots", "RainCloud"))
        val viewer = host.copy(spectator = true, seat = -1, hostRole = null)
        check(!viewer.isHost && !viewer.isReferee && !viewer.canAct(2))
        var room by mutableStateOf(host)
        compose.setContent {
            PhigrosScoreTheme(false) { BpScene { FeatureScaffold("Ban & Pick", {}, actions = { BpWatchStatus(room) }) {
                BpBoard(room, false, info) { _, _ -> error("Read-only board") }
            } } }
        }
        capture("host")
        compose.onNodeWithText("复制观战口令").performClick()
        compose.runOnIdle {
            val clip = compose.activity.getSystemService(ClipboardManager::class.java)!!.primaryClip!!
            check(bpWatchCode(clip.getItemAt(0).text.toString()) == "529610")
            room = viewer
        }
        compose.onNodeWithText("观战中").assertExists()
        compose.onNodeWithText("复制观战口令").assertDoesNotExist()
        compose.onNodeWithText("打开曲库").assertDoesNotExist()
        compose.onNodeWithText("禁用谱面").assertExists()
        compose.onNodeWithText("选择谱面").assertExists()
        compose.onNodeWithText("禁选记录").assertDoesNotExist()
        capture("spectator")
        compose.runOnIdle { room = viewer.copy(phase = "confirm", confirmed = listOf(1)) }
        compose.onNodeWithText("确认选曲总结").assertDoesNotExist()
        compose.onNodeWithText("选手已确认 1/2").assertExists()
    }
}
