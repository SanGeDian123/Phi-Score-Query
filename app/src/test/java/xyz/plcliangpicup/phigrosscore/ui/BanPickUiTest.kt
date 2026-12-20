package xyz.plcliangpicup.phigrosscore.ui

import androidx.activity.ComponentActivity
import androidx.core.view.drawToBitmap
import coil.imageLoader
import coil.memory.MemoryCache
import java.io.File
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

    @Test fun recentMatchLongPressRequiresConfirmation() {
        val room = BpRules(bans = 0, picks = 1).start(List(2) { BpChart("id$it", "Song $it", "IN", 15.0) })
        var online by mutableStateOf(false)
        var deletes = 0
        var resumes = 0
        compose.setContent {
            PhigrosScoreTheme(false) {
                BpLobby(online, room, "529610", {}, {}, { resumes++ }, {}, {}, { resumes++ }, {}) { deletes++ }
            }
        }
        for (entry in listOf("继续面对面 BP", "返回房间")) {
            compose.onNodeWithText(entry).performTouchInput { longClick() }
            compose.onNodeWithText("取消").performClick()
            compose.runOnIdle { check(deletes == if (online) 1 else 0) }
            compose.onNodeWithText(entry).performTouchInput { longClick() }
            compose.onNodeWithText("删除").performClick()
            compose.runOnIdle { check(resumes == 0); online = true }
        }
        compose.runOnIdle { check(deletes == 2) }
    }

    @Test fun newDrawRollsOnceBeforeConfirmation() {
        val pool = List(7) { BpChart("id$it", "Track $it", "IN", 15.0) }
        val initial = BpRules(bans = 0, picks = 1, randomCount = 2).start(pool).localMove(1, 0)
        val result = initial.localMove(2, 1).copy(code = "123456")
        var room by mutableStateOf(initial.copy(code = "123456"))
        compose.setContent {
            PhigrosScoreTheme(false) { BpScene { BpBoard(room, false) { _, _ -> error("Unexpected submit") } } }
        }
        compose.onNodeWithText("选择谱面").assertExists()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            room = result
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("随机抽取中").assertExists()
        compose.onNodeWithText("确认选曲总结").assertDoesNotExist()
        compose.onNodeWithText("Track 0").assertDoesNotExist()
        compose.onNodeWithText("Track 1").assertDoesNotExist()
        compose.runOnIdle { room = result.copy(revision = result.revision + 1, confirmed = listOf(2)) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(3000)
        compose.onNodeWithText("抽取结果").assertExists()
        result.moves.filter { it.kind == "random" }.forEach {
            compose.onNodeWithText(pool[it.slot].name).assertExists()
        }
        compose.mainClock.advanceTimeBy(1400)
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("确认选曲总结").assertExists()
        compose.onNodeWithText("随机抽取中").assertDoesNotExist()
    }

    @Test fun aliasSearchStaysInPoolAndClearsWithQuery() {
        val pool = listOf(BpChart("one", "Alpha", "IN", 15.0), BpChart("two", "Beta", "IN", 15.0))
        compose.setContent {
            PhigrosScoreTheme(false) {
                BpScene(songSearch = { query ->
                    check(query == "小名")
                    listOf(SongInfo("two", "Beta", "", ""), SongInfo("outside", "Gamma", "", ""))
                }) {
                    BpSongRange(pool, null, draw = true) {}
                }
            }
        }
        compose.onNodeWithText("指定抽曲曲目").performClick()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("小名")
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Beta").assertExists()
        compose.onNodeWithText("Alpha").assertDoesNotExist()
        compose.onNodeWithText("Gamma").assertDoesNotExist()
        compose.onNodeWithContentDescription("清除搜索").performClick()
        compose.onNodeWithText("Alpha").assertExists()
    }

    @Test fun chooseOneSongByIdAndStartLocalMatch() {
        val pool = listOf(BpChart("one", "Same", "IN", 15.0), BpChart("one", "Same", "AT", 16.0),
            BpChart("two", "Same", "IN", 15.0))
        var result: List<BpChart>? = null
        compose.setContent {
            PhigrosScoreTheme(false) {
                BpScene { BpSetup(pool, false, false, false) { _, charts, _, _, _, _, _, _ -> result = charts } }
            }
        }
        compose.onNodeWithContentDescription("每人禁用数").performTextReplacement("0")
        compose.onNodeWithText("指定曲目").performClick()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("one")
        compose.onNodeWithText("Same").performClick()
        compose.onNodeWithText("确认选择 · 1 首").performClick()
        compose.onNodeWithText("开始面对面 BP").performClick()
        compose.runOnIdle { check(result == pool.take(2)) }
    }

    @Test fun hostCanChooseToCompete() {
        val pool = List(10) { BpChart("id$it", "song$it", "IN", 15.0) }
        var result: List<String>? = null
        compose.setContent {
            PhigrosScoreTheme(false) {
                BpScene {
                    BpSetup(pool, true, false, false) { _, _, _, _, _, _, names, _ -> result = names }
                }
            }
        }
        compose.onNodeWithText("选手").performClick()
        compose.onNodeWithText("参赛昵称").performTextInput("主队")
        compose.onNodeWithText("选手人数（含你）").assertExists()
        compose.onNodeWithText("起始版本").assertDoesNotExist()
        compose.onNode(hasText("创建房间") and hasClickAction()).performClick()
        compose.runOnIdle { check(result == listOf("主队")) }
    }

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
                BpScene(songSearch = { query ->
                    if (query == "学分") listOf(SongInfo("Credits.Frums", "Credits", "", "")) else emptyList()
                }) {
                    BpBoard(room, false) { player, slot -> room = room.localMove(player, slot) }
                }
            }
        }
        compose.onNodeWithText("打开曲库").performClick()
        val search = compose.onNodeWithText("搜索曲名、别名、曲包或曲师")
        search.performTextInput("Cred")
        compose.onNodeWithText("Credits").assertExists()
        compose.onNodeWithText("Glaciaxion").assertDoesNotExist()
        search.performTextReplacement("学分")
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Glaciaxion").assertDoesNotExist()
        compose.onNodeWithText("Credits").performClick()
        compose.onNodeWithText("提交选择").assertIsNotEnabled()
        compose.onNodeWithText("AT 15.5").performClick()
        compose.onNodeWithText("提交选择").performClick()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("AT 15.5").assertIsSelected()
        compose.onNodeWithText("提交选择").performClick()
        compose.onNode(hasText("确认提交") and hasClickAction()).performClick()
        compose.onNodeWithText("蓝队").assertExists()
        compose.onNodeWithText("打开曲库").performClick()
        compose.onNodeWithText("Glaciaxion").performClick()
        compose.onNodeWithText("提交选择").performClick()
        compose.onNode(hasText("确认提交") and hasClickAction()).performClick()
        compose.onNodeWithText("禁选完成").assertExists()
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
        compose.onNodeWithText("选择谱面").assertExists()
        compose.onNodeWithText("星轨").assertExists()
        compose.onNodeWithText("霁月").assertExists()
        compose.onNodeWithText("打开曲库").assertDoesNotExist()
        compose.onNodeWithText("提交选择").assertDoesNotExist()
    }

    @Test fun previewLight() = preview(false)
    @Test fun previewDark() = preview(true)

    private fun preview(dark: Boolean) {
        val out = System.getProperty("psq.preview") ?: return
        val art = File(System.getProperty("psq.art") ?: return)
        val catalog = SongCatalog(compose.activity)
        val pool = catalog.bpCatalog().filter { File(art, it.id + ".png").isFile }
        val info = catalog.constantTableEntries().associate { it.song.id to it.song }
        val room = BpRules(bans = 1, picks = 1, confirm = false).start(pool)
            .copy(playerNames = listOf("TripleDots", "RainCloud"))
        val slots = room.charts!!.indices.filter { room.charts!![it].level == "IN" }.take(4)
        val playing = room.localMove(1, slots[0]).localMove(2, slots[1])
        val done = playing.localMove(1, slots[2]).localMove(2, slots[3])
        val cache = compose.activity.imageLoader.memoryCache!!
        room.charts!!.map { it.id }.distinct().take(9).forEach { id ->
            val bytes = File(art, "$id.png").readBytes()
            cache[MemoryCache.Key("illustration-low-v2-$id")] = MemoryCache.Value(
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }))
        }
        var step by mutableStateOf("Lobby")
        compose.setContent {
            PhigrosScoreTheme(dark) {
                BpScene {
                    FeatureScaffold("Ban & Pick", onBack = {}) {
                        when (step) {
                            "Lobby", "Online" -> BpLobby(step == "Online", playing, "529610", {}, {}, {}, {}, {}, {}, {}, {})
                            "Setup" -> BpSetup(catalog.bpCatalog(), false, false, false) { _, _, _, _, _, _, _, _ -> }
                            "Ban" -> BpBoard(room.localMove(1, slots[0]), false, info) { _, _ -> }
                            "Board" -> BpBoard(playing, false, info) { _, _ -> }
                            "Summary" -> BpBoard(done, false, info) { _, _ -> }
                        }
                    }
                }
            }
        }
        fun capture(name: String, dialog: Boolean = false) {
            compose.waitForIdle()
            val image = compose.runOnIdle {
                val window = if (dialog) org.robolectric.shadows.ShadowDialog.getLatestDialog().window!! else compose.activity.window
                window.decorView.drawToBitmap()
            }
            val mode = if (dark) "Night" else "Day"
            File(out,"BP-$name-$mode.png").outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
        listOf("Lobby", "Online", "Setup", "Summary", "Ban", "Board").forEach { stage ->
            compose.runOnIdle { step = stage }
            capture(stage)
            if (stage == "Ban") {
                val first = room.charts!![slots[1]]
                compose.onNodeWithText("打开曲库").performClick()
                compose.onNodeWithText(first.name).performClick()
                compose.onNodeWithText("IN " + java.lang.String.format(java.util.Locale.ROOT, "%.1f", first.constant)).performClick()
                capture("BanChoice")
            }
        }
        compose.onNodeWithText("打开曲库").performClick()
        compose.onNodeWithText("选择曲目").assertIsDisplayed()
        capture("Library", true)
        val next = room.charts!![slots[2]]
        compose.onNodeWithText(next.name).performClick()
        compose.onNodeWithText("IN " + java.lang.String.format(java.util.Locale.ROOT, "%.1f", next.constant)).performClick()
        capture("Choice")
        compose.onNodeWithText("提交选择").performClick()
        capture("Confirm", true)
    }

    @Test fun onlineDay() = onlinePreview(false)
    @Test fun onlineNight() = onlinePreview(true)

    private fun onlinePreview(dark: Boolean) {
        val out = System.getProperty("psq.preview") ?: return
        val art = File(System.getProperty("psq.art") ?: return)
        val catalog = SongCatalog(compose.activity)
        val all = catalog.bpCatalog()
        val info = catalog.constantTableEntries().associate { it.song.id to it.song }
        val rules = BpRules(bans = 1, picks = 1, randomCount = 1, randomLevels = emptyList(),
            randomScope = DrawScope(listOf("IN", "AT"), 14.0, 16.5))
        val initial = rules.start(rules.candidates(all.filter { File(art, it.id + ".png").isFile }))
            .copy(playerNames = listOf("TripleDots","RainCloud"))
        var local = initial
        val boards = mutableListOf(initial)
        for (seat in listOf(1,2,1,2)) {
            local = local.localMove(seat, local.availableSlots().first { initial.charts!![it].level == "IN" }, kotlin.random.Random(12))
            boards.add(local)
        }
        val cache = compose.activity.imageLoader.memoryCache!!
        local.moves.forEach {
            val id = initial.charts!![it.slot].id
            val bytes = File(art, "$id.png").readBytes()
            cache[MemoryCache.Key("illustration-low-v2-$id")] = MemoryCache.Value(
                android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size,android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }))
        }
        val sorted = all.distinctBy { it.id }.sortedBy { it.name.lowercase() }
        sorted.take(16).forEach { song ->
            val file = File(art, song.id + ".png")
            if (file.exists()) {
                val bytes = file.readBytes()
                cache[MemoryCache.Key("illustration-low-v2-${song.id}")] = MemoryCache.Value(
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }))
            }
        }
        val time = System.currentTimeMillis()
        fun online(room: BpRoom, host: Boolean = false) = room.copy(code = "529610", starts = time - 60000, ends = time + 3600000,
            seat = if (host) 0 else 1, hostRole = if (host) BpStaffRole.REFEREE else null)
        var stage by mutableStateOf("Create")
        compose.setContent {
            PhigrosScoreTheme(dark) {
                BpScene {
                    FeatureScaffold("Ban & Pick", onBack = {}) {
                        key(stage) {
                            when (stage) {
                                "Create" -> BpSetup(all, true, false, false) { _, _, _, _, _, _, _, _ -> }
                                "Join" -> BpJoin(false) { _, _, _ -> }
                                "Waiting" -> BpBoard(online(initial,true).copy(phase="waiting",members=1),false,info) { _, _ -> }
                                "Referee" -> BpBoard(online(boards[3],true),false,info) { _, _ -> }
                                "Player" -> BpBoard(online(boards[2]),false,info) { _, _ -> }
                                "Confirm" -> BpBoard(online(local).copy(confirmed=listOf(2)),false,info) { _, _ -> }
                                "Result" -> BpBoard(online(local).copy(confirmed=listOf(1,2),phase="done"),false,info) { _, _ -> }
                            }
                        }
                    }
                }
            }
        }
        fun capture(name: String) {
            compose.waitForIdle()
            val img = compose.runOnIdle { compose.activity.window.decorView.drawToBitmap() }
            val mode = if (dark) "Night" else "Day"
            File(out,"Online-$name-$mode.png").outputStream().use { img.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) }
        }
        capture("Overview")
        compose.onNodeWithText("指定曲目").performScrollTo().performClick()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(3)
        for (i in listOf(3, 4, 6, 8)) compose.onNodeWithText(sorted[i].name).performClick()
        compose.waitForIdle()
        val sheet = compose.runOnIdle { org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView.drawToBitmap() }
        File(out, "Songs-" + (if (dark) "Night" else "Day") + ".png").outputStream().use { sheet.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        compose.onNodeWithText("确认选择 · 4 首").performClick()
        compose.onNodeWithText("已选 4 首").assertExists()
        compose.onNodeWithText("谱面筛选").performClick()
        compose.onNodeWithText("随机抽取候选池").performScrollTo()
        capture("Filter")
        compose.onNodeWithText("谱面筛选").performScrollTo().performClick()
        compose.onNodeWithContentDescription("随机抽曲").performScrollTo().performClick()
        compose.onNodeWithText("沿用 BP 范围").assertIsSelected()
        compose.onNodeWithText("自定义范围").performScrollTo().performClick()
        compose.onNodeWithText("指定抽曲曲目").performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput("996")
        compose.onNode(hasText("996") and isToggleable()).performClick()
        compose.onNodeWithText("确认选择 · 1 首").performClick()
        compose.onNodeWithText("已选 1 首").assertExists()
        compose.onNodeWithText("抽曲最高定数").performScrollTo()
        compose.onNodeWithText("抽曲最低定数").performTextReplacement("14")
        compose.onNodeWithText("抽曲最高定数").performTextReplacement("16.5")
        compose.onAllNodesWithText("EZ")[0].performClick()
        compose.onAllNodesWithText("HD")[0].performClick()
        compose.onNodeWithText("房间设置").performScrollTo()
        capture("Range")
        compose.onNodeWithText("房间设置").performScrollTo().performClick()
        compose.onNodeWithText("房间密码（可选）").performScrollTo()
        capture("Create")
        for (page in listOf("Join","Waiting","Player","Referee","Confirm","Result")) {
            compose.runOnIdle { stage = page }
            if (page == "Join") {
                compose.onNodeWithText("加入码").performTextInput("529610")
                compose.onNodeWithText("选手昵称").performTextInput("TripleDots")
            }
            capture(page)
        }
    }
}
