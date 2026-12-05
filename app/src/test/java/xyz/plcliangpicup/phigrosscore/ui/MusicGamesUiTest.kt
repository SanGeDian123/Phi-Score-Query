package xyz.plcliangpicup.phigrosscore.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.plcliangpicup.phigrosscore.data.*
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MusicGamesUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val avatarFixturesLoaded = java.util.concurrent.atomic.AtomicInteger(0)
    private val artworkFixturesLoaded = java.util.concurrent.atomic.AtomicInteger(0)
    @org.junit.Before fun localOfficialAvatarImages() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val avatarRoot = File("D:/PhigrosScoreBuild/avatar-branch-extract/Phigros_Resource-avatar")
        val loader = coil.ImageLoader.Builder(context).components {
            add(object : coil.intercept.Interceptor {
                override suspend fun intercept(chain: coil.intercept.Interceptor.Chain): coil.request.ImageResult {
                    val url = chain.request.data.toString()
                    val name = listOf("Glaciaxion", "Eradication Catastrophe").firstOrNull { url.contains("/avatar/${avatarAssetKey(it)}.png") }
                    val file = name?.let { File(avatarRoot, "$it.png") }?.takeIf { it.isFile }
                    val result = chain.proceed(if (file != null) chain.request.newBuilder().data(file).build() else chain.request)
                    if (file != null && result is coil.request.SuccessResult) avatarFixturesLoaded.incrementAndGet()
                    if (chain.request.data is ByteArray && result is coil.request.SuccessResult) artworkFixturesLoaded.incrementAndGet()
                    return result
                }
            })
        }.build()
        coil.Coil.setImageLoader(loader)
    }
    @org.junit.After fun restoreImageLoader() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        coil.Coil.setImageLoader(coil.ImageLoader.Builder(context).build())
    }

    private val output = File("C:/Users/Administrator/Documents/Phigros App/design-previews/minigames-Pre-0.9.8.1-v117")
    private val fixtures = File("D:/PhigrosAppBuild/minigames-Pre-0.9.8.1/fixtures")
    private val players = listOf(
        MusicGamePlayer(1, "凉皮", 3, isMe = true, isHost = true, avatar = "Glaciaxion"),
        MusicGamePlayer(2, "星拂", 2, avatar = "Eradication Catastrophe"),
    )
    private fun letter() = MusicGameStatus(gameId = "preview", kind = "letter", mode = "public", players = players.mapIndexed { i,p -> p.copy(score = if (i < 2) 1 else 0) },
        deadlineAtEpochMs = System.currentTimeMillis() + 437_000,
        puzzles = listOf(
            MusicGamePuzzle(1, "Re*me*"), MusicGamePuzzle(2, "***e**a*"),
            MusicGamePuzzle(3, "Spasmodic", true, "Spasmodic", "凉皮"),
            MusicGamePuzzle(4, "**e ****"), MusicGamePuzzle(5, "Stasis", true, "Stasis", "星拂"),
            MusicGamePuzzle(6, "*e*****"), MusicGamePuzzle(7, "** ***e"),
            MusicGamePuzzle(8, "******"), MusicGamePuzzle(9, "****a**"), MusicGamePuzzle(10, "**e**")), opened = listOf("a", "e", "m", "r"))
    private fun guess(phase: String = "playing", stage: Int = 0): MusicGameUiState {
        val game = MusicGameStatus(gameId = "preview-guess", kind = "guess", mode = "public", phase = phase,
            players = players.mapIndexed { i, p -> p.copy(score = (if (phase == "playing") listOf(93, 0, 0) else if (phase == "finished") listOf(223, 158) else listOf(93, 79, 0))[i]) },
            round = if (phase == "finished") 5 else 2, totalRounds = 5, stage = if (phase == "playing") stage else 3,
            deadlineAtEpochMs = System.currentTimeMillis() + 266_000 - stage * 20_000,
            finishReason = if (phase == "playing") null else "correct",
            puzzles = if (phase == "finished") listOf(MusicGamePuzzle(1, "", true, "Stasis", "凉皮"),
                MusicGamePuzzle(2, "", true, "Spasmodic", "星拂"), MusicGamePuzzle(3, "", true, "Palescreen", "凉皮"),
                MusicGamePuzzle(4, "", true, "Rrhar'il", "凉皮"), MusicGamePuzzle(5, "", true, "Reimei", "星拂"))
                else listOf(MusicGamePuzzle(1, "", true, "Stasis", "凉皮"), MusicGamePuzzle(2, "", phase != "playing", if (phase != "playing") "Reimei" else null, if (phase != "playing") "星拂" else null)))
        val file = fixtures.resolve(if (phase != "playing") "art-answer.png" else if (stage > 3) "art-late.png" else "art-early.png")
        require(file.isFile) { "Run music_games Rust tests with PSQ_GAME_PREVIEW_SOURCE and PSQ_GAME_PREVIEW_OUTPUT first" }
        return MusicGameUiState(game, artwork = file.readBytes())
    }
    private fun render(kind: String, ui: MusicGameUiState, dark: Boolean = false,
        onAction: (String,String,Int?) -> Unit = {_,_,_->}, onCreate: (String,String,Int,Int,List<String>) -> Unit = {_,_,_,_,_->}) {
        compose.setContent { PhigrosScoreTheme(dark) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            MusicGameContent(kind, ui, onAction = onAction, onCreate = onCreate)
        } } }
        compose.waitForIdle(); compose.mainClock.advanceTimeBy(5000); compose.waitForIdle()
        // Coil's byte decoder completes asynchronously, independent of Compose's frame clock.
        if (ui.artwork != null) { Thread.sleep(350); compose.waitForIdle() }
    }
    private fun save(name: String, width: Int = 412, height: Int = 915) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        compose.runOnIdle {
            val canvas = Canvas(bitmap)
            compose.activity.window.decorView.draw(canvas)
            org.robolectric.shadows.ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.let { dialog ->
                canvas.drawColor(android.graphics.Color.argb(90, 0, 0, 0))
                canvas.save(); canvas.translate((width - dialog.width) / 2f, (height - dialog.height) / 2f)
                dialog.draw(canvas); canvas.restore()
            }
        }
        output.mkdirs(); output.resolve(name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle()
    }

    @Test fun guessRangeCombinesChaptersAndCollections() {
        var selected: List<String>? = null
        render("guess", MusicGameUiState(scopes = listOf(
            MusicGameScope("Chapter 5", true, 7), MusicGameScope("HyuN", false, 3),
        )), onCreate = { _, _, _, _, scopes -> selected = scopes })
        compose.onNodeWithText("限定范围").performScrollTo().performClick()
        compose.onNodeWithText("HyuN").performClick()
        compose.onNodeWithText("至少 5 首").assertIsNotEnabled()
        compose.onNodeWithText("第 5 章").performClick()
        compose.onNodeWithText("应用").performClick()
        compose.onNodeWithText("已选 2 项").assertIsDisplayed()
        compose.onNodeWithText("开始单人游戏").performScrollTo().performClick()
        assertEquals(setOf("Chapter 5", "HyuN"), selected?.toSet())
    }

    @Test fun savedLetterCountIsRestoredAfterReentering() {
        var defaultCount by mutableIntStateOf(10)
        var visible by mutableStateOf(true)
        compose.setContent {
            PhigrosScoreTheme(false) {
                if (visible) MusicGameContent("letter", MusicGameUiState(defaultLetterCount = defaultCount),
                    onSetDefaultLetterCount = { defaultCount = it })
            }
        }
        compose.onNodeWithContentDescription("默认曲目数量").performClick()
        compose.onNodeWithText("13").performScrollTo().performClick()
        compose.onNodeWithText("保存").performClick()
        compose.onNode(hasSetTextAction() and hasText("选曲数量（1–20）")).assertTextContains("13")
            .performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetText) {
                assertTrue(it(androidx.compose.ui.text.AnnotatedString("3")))
            }
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
        compose.runOnIdle { visible = true }
        compose.onNode(hasSetTextAction() and hasText("选曲数量（1–20）")).assertTextContains("13")
    }

    @Test fun finishedRoomOffersOneTapRematchToHost() {
        var replayed = false
        compose.setContent {
            PhigrosScoreTheme(false) {
                MusicGameContent("letter", MusicGameUiState(letter().copy(
                    mode = "room", phase = "finished", isHost = true, rematchEnabled = true,
                )), onReplay = { replayed = true })
            }
        }
        compose.onNodeWithText("开始下一局").assertIsEnabled().performClick()
        compose.onNodeWithText("退出房间").assertIsDisplayed()
        assertTrue(replayed)
    }
    @Test fun entryOffersDirectTwoPlayerMatchingWithoutRoomFields() {
        var created = ""
        render("letter", MusicGameUiState(), onCreate = { k,m,_,_,_ -> created = "$k/$m" })
        compose.onNodeWithText("开字母 – 玩法说明[单人模式]").assertIsDisplayed()
        save("01-letter-entry.png")
        compose.onNodeWithText("开始单人游戏").performClick(); assertEquals("letter/single", created)
        compose.onNodeWithText("公开匹配").performClick()
        compose.onNodeWithText("6 位房间号").assertDoesNotExist()
        compose.onNodeWithText("加入房间").assertDoesNotExist()
        compose.onNodeWithText("开始公开匹配").performClick(); assertEquals("letter/public", created)
        save("02-direct-match-entry.png")
    }
    @Test fun letterSelectionAnswerAndHintUseSameSharedBoard() {
        val actions = mutableListOf<Triple<String,String,Int?>>()
        render("letter", MusicGameUiState(letter()), onAction = { a,t,s -> actions += Triple(a,t,s) })
        compose.onNodeWithContentDescription("第 2 首，点击选择").performClick()
        compose.onNodeWithContentDescription("点击输入第 2 首曲目名称").performTextInput("Doppelganger")
        compose.onNodeWithText("猜曲").performClick()
        assertEquals(Triple("answer", "Doppelganger", 2), actions.last())
        compose.onNodeWithText("提示", useUnmergedTree = true).performClick(); assertEquals("hint", actions.last().first)
        save("03-letter-playing.png")
    }
    @Test fun matchingWaitCanBeCancelledWithoutStartingManually() {
        var cancelled = false
        val game = letter().copy(phase = "waiting", puzzles = emptyList(), isHost = false,
            players = players.take(1).map { it.copy(score = 0) }, deadlineAtEpochMs = System.currentTimeMillis() + 300_000)
        compose.setContent { PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            MusicGameContent("letter", MusicGameUiState(game), onLeave = { cancelled = true })
        } } }
        compose.onNodeWithText("正在匹配对手").assertIsDisplayed()
        compose.onNodeWithText("开始游戏").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(350)
        save("04-match-waiting.png")
        compose.onNodeWithText("取消匹配").performClick()
        assertFalse(cancelled)
        compose.onNodeWithText("结束匹配").performClick(); assertTrue(cancelled)
    }
    @Test fun returningFromEitherGameConfirmsBeforeLeaving() {
        var kind by mutableStateOf("letter")
        var leaveCount = 0
        var backCount = 0
        compose.setContent {
            PhigrosScoreTheme(false) {
                key(kind) {
                    MusicGameContent(kind, MusicGameUiState(letter().copy(kind = kind, mode = "single", puzzles = emptyList())),
                        onLeave = { leaveCount++ }, onBack = { backCount++ })
                }
            }
        }
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("退出对局？").assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        assertEquals(0, leaveCount)
        compose.onNodeWithContentDescription("返回").performClick()
        compose.onNodeWithText("退出对局").performClick()
        assertEquals(1, leaveCount)

        compose.runOnIdle { kind = "guess" }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithText("退出对局").performClick()
        assertEquals(2, leaveCount)
        assertEquals(0, backCount)
    }
    @Test fun answerRemainsEditableWhileSubmissionIsPending() {
        render("guess", guess().copy(busy = true))
        compose.onNodeWithContentDescription("曲名或别名").assertIsEnabled().performTextInput("Reimei")
        compose.onNodeWithText("猜曲").assertIsNotEnabled()
    }
    @Test fun guessEarlyStage() { render("guess", guess()); compose.onNodeWithText("线索 1").assertDoesNotExist(); save("05-guess-early.png") }
    @Test fun guessLateStageDark() { render("guess", guess(stage = 7), dark = true); save("06-guess-late-dark.png") }
    @Test fun roundResultRevealsAnswerAndNextAction() {
        var next = false
        render("guess", guess("round_result"), onAction = { a,_,_ -> next = a == "next" })
        compose.onNodeWithText("Reimei").assertIsDisplayed(); compose.onNodeWithText("确认进入下一轮").performClick(); assertTrue(next)
        save("07-guess-round-result.png")
    }
    @Test fun finalResultAndClearEndConfirmation() {
        render("guess", guess("finished")); compose.onNodeWithText("本局结算").assertIsDisplayed()
        compose.onNodeWithText("返回大厅").assertIsEnabled(); save("08-game-result.png")
    }
    @Test fun endingRequiresInAppConfirmation() {
        var ended = false
        val ui = guess()
        render("guess", ui.copy(game = ui.game?.copy(mode = "single")), onAction = { a,_,_ -> ended = a == "end" })
        compose.onNodeWithText("结束本局").performClick(); assertFalse(ended)
        compose.onNodeWithText("将向所有玩家公布答案并结束本局。").assertIsDisplayed()
        save("09-end-confirmation.png")
        compose.onNodeWithText("结束并公布").performClick(); assertTrue(ended)
    }
    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi") fun tabletUsesTwoColumns() {
        render("letter", MusicGameUiState(letter())); compose.onNodeWithText("凉皮").assertIsDisplayed(); save("10-letter-tablet.png",800,1280)
    }
    @Test @Config(qualifiers = "w915dp-h412dp-land-mdpi") fun landscapeKeepsAnswerAndPlayerListAccessible() {
        render("guess", guess()); compose.onNodeWithText("猜曲").assertIsDisplayed(); compose.onNodeWithText("凉皮").assertIsDisplayed(); save("11-guess-landscape.png",915,412)
    }
    @Test @Config(qualifiers = "w320dp-h740dp-port-mdpi") fun compactScreenKeepsControlsVisible() {
        render("letter", MusicGameUiState(letter())); compose.onNodeWithText("猜曲").assertIsDisplayed(); compose.onNodeWithText("翻开").assertIsDisplayed(); save("12-letter-compact.png",320,740)
    }
    @Test fun roundAdvanceWaitsForBothPlayersAndErrorsRemainVisible() {
        val ui = guess("round_result")
        render("guess", ui.copy(game = ui.game?.copy(myRoundReady = true), error = "连接失败，请重试"))
        compose.onNodeWithText("等待对方确认").assertIsNotEnabled()
        compose.onNodeWithText("连接失败，请重试").assertIsDisplayed()
        compose.onNodeWithText("结束本局").assertDoesNotExist()
    }
    @Test fun guessEntryAndRulesAreAvailable() {
        render("guess", MusicGameUiState()); save("13-guess-entry.png")
        compose.onNodeWithContentDescription("玩法说明").performClick()
        compose.onNodeWithText("猜曲绘 · 玩法").assertIsDisplayed(); save("14-guess-rules.png")
    }
    @Test fun moreDashboardExposesBothGames() {
        compose.setContent { PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            MoreFeaturesPage(state = AppUiState(isLoggedIn = true), onRefreshB30 = {}, onLoadRandomSuggestion = {},
                onLoadOwnSuggestionPosts = {}, onOpenSuggestionPost = {}, onRksCalculatorDraftChange = {},
                onSubmitSuggestionPost = {_,_,_,_->}, onSubmitSuggestionComment = {_,_,_,_->},
                onDeleteSuggestionPost = {_,_->}, onDeleteSuggestionComment = {_,_->}, onSuggestionNotificationsChange = {},
                onDismissSuggestionSwipeGuide = {}, onSearchAchievementSongs = {}, onLoadAchievementRates = {_,_->},
                onGenerateCustomRankingImage = {}, onImportCustomRanking = {}, onClearCustomRanking = {}, onCheckin = {_,_->}, onCheckinRanks = {},
                onStartRksGuess = {}, onRefreshRksGuess = {}, onSubmitRksGuessAnswer = {}, onContinueRksGuessRound = {}, onLeaveRksGuessGame = {})
        } } }
        compose.onNodeWithText("开字母").performScrollTo().assertIsDisplayed(); save("15-more-dashboard.png")
        compose.mainClock.advanceTimeBy(1500)
        val originalTop = compose.onNodeWithText("开字母").fetchSemanticsNode().positionInRoot.y
        compose.onNodeWithText("RKS 猜猜乐").performClick()
        save("16-rks-entry-reference.png")
        compose.onNodeWithContentDescription("返回").performClick()
        compose.mainClock.advanceTimeBy(1000)
        assertEquals(originalTop, compose.onNodeWithText("开字母").fetchSemanticsNode().positionInRoot.y, .5f)
        compose.onNodeWithText("开字母").performClick()
        compose.onNodeWithText("开始单人游戏").assertIsDisplayed()
    }
    @Test fun soloCountAndCustomRoomControlsAreUsable() {
        var selected=0
        render("letter",MusicGameUiState(),onCreate={_,_,count,_,_->selected=count})
        compose.onNodeWithText("选曲数量（1–20）").performTextReplacement("5")
        compose.onNodeWithText("开始单人游戏").performClick();assertEquals(5,selected)
        compose.onNodeWithText("自定义房间").performClick()
        compose.onNodeWithText("人数上限（2–8）").assertIsDisplayed()
        compose.onNodeWithText("创建房间").assertIsEnabled()
        save("19-custom-room-entry.png")
        compose.onNodeWithText("胜场榜").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("用时榜").assertIsDisplayed();save("20-letter-leaderboard-tabs.png")
    }
    @Test fun darkGuessEntryUsesSharedRulesCard() {
        render("guess", MusicGameUiState(), dark = true)
        compose.onNodeWithText("猜曲绘 – 玩法说明[单人模式]").assertIsDisplayed()
        save("17-guess-entry-dark.png")
    }
    @Test fun letterLeaderboardsSwitchBetweenWinsAndCountScopedTimes() {
        compose.setContent {
            var ui by remember { mutableStateOf(MusicGameUiState()) }
            PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
                MusicGameContent("letter", ui, onBoard = { kind, board, count ->
                    ui = ui.copy(leaderboard = MusicGameLeaderboard(kind, board, count,
                        items = listOf(MusicGameRank(1, "凉皮", if (board == "wins") 18 else 12500, true)),
                        myValue = if (board == "wins") 18 else 12500))
                })
            } }
        }
        compose.onNodeWithText("胜场榜").performScrollTo()
        compose.onAllNodesWithText("18 胜", useUnmergedTree = true).assertCountEquals(2)
        save("21-letter-wins.png")
        compose.onNodeWithText("用时榜").performClick()
        compose.onNodeWithText("单人 · 10 首").assertIsDisplayed()
        compose.onAllNodesWithText("12.500 秒", useUnmergedTree = true).assertCountEquals(2)
        save("22-letter-time.png")
    }
    @Test fun guessHasOnlyWinsAndCanJoinACustomRoom() {
        var joined = ""
        compose.setContent { PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            MusicGameContent("guess", MusicGameUiState(leaderboard = MusicGameLeaderboard("guess", "wins", myValue = 7,
                items = listOf(MusicGameRank(1, "星拂", 12), MusicGameRank(2, "凉皮", 7, true)))),
                onJoin = { joined = it })
        } } }
        compose.onNodeWithText("线索与得分").assertDoesNotExist()
        compose.onNodeWithText("胜场榜").assertIsDisplayed()
        compose.onNodeWithText("用时榜").assertDoesNotExist()
        save("23-guess-wins.png")
        compose.onNodeWithText("自定义房间").performClick()
        compose.onNodeWithText("6 位房间号").performScrollTo().performTextInput("628419")
        compose.onNode(hasText("加入房间") and hasClickAction()).performScrollTo().performClick()
        assertEquals("628419", joined)
    }
    @Test @Config(qualifiers = "w320dp-h740dp-port-mdpi") fun compactEntryKeepsMainActionVisible() {
        render("letter", MusicGameUiState())
        compose.onNodeWithText("开始单人游戏").assertIsDisplayed()
        save("18-letter-entry-compact.png",320,740)
    }
    @Test fun revealFlipsOnlyChangedCluesAndSolvedTagsStayFixed() {
        var snapshot by mutableStateOf(letter().copy(puzzles = listOf(MusicGamePuzzle(1, "******"), MusicGamePuzzle(2, "******"))))
        compose.setContent { PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            MusicGameContent("letter", MusicGameUiState(snapshot))
        } } }
        compose.mainClock.advanceTimeBy(4000)
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { snapshot = snapshot.copy(puzzles = listOf(MusicGamePuzzle(1, "*e**e*"), MusicGamePuzzle(2, "******")), opened = listOf("e")) }
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("*e**e*").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(600)
        compose.onNodeWithText("*e**e*").assertIsDisplayed()
        compose.onNodeWithText("E").assertIsDisplayed()
        compose.runOnIdle { snapshot = snapshot.copy(puzzles = listOf(MusicGamePuzzle(1, "Reimei", true, "Reimei", "凉皮"), MusicGamePuzzle(2, "******"))) }
        compose.mainClock.advanceTimeBy(900)
        compose.onNodeWithText("Reimei").assertIsDisplayed()
        compose.onNodeWithContentDescription("第 1 首，已猜出").assertIsDisplayed()
        compose.onNodeWithContentDescription("凉皮 猜出").assertDoesNotExist()
        compose.runOnIdle { snapshot = snapshot.copy(opened = listOf("e", "a")) }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Reimei").assertIsDisplayed()
        compose.mainClock.autoAdvance = true
        save("24-letter-reveal-hit.png")
    }
    @Test fun revealedCharactersRemainInPinnedHeaderWhileBoardScrolls() {
        render("letter", MusicGameUiState(letter()))
        val before = compose.onNodeWithText("E").fetchSemanticsNode().positionInRoot.y
        compose.onNodeWithContentDescription("第 10 首，点击选择").performScrollTo()
        assertEquals(before, compose.onNodeWithText("E").fetchSemanticsNode().positionInRoot.y, .5f)
        save("25-letter-pinned-header.png")
    }
    @Test fun illustrationExpansionShowsARealCountdown() {
        render("guess", guess().let { it.copy(game = it.game!!.copy(stage = 2, deadlineAtEpochMs = System.currentTimeMillis() + 225_000)) })
        compose.onNodeWithText("每 20 秒展开").assertDoesNotExist()
        compose.onNodeWithText("下次展开倒计时", substring = true).assertIsDisplayed()
    }

    @Test fun rksWaitingUsesTheSharedMatchPageAndFiveMinuteTimer() {
        val waiting = RksGuessStatus(gameId = "rks-wait", mode = "public", status = "waiting", role = "A",
            myNickname = "凉皮", opponentReady = false, round = 0, totalRounds = 5,
            deadlineAtEpochMs = System.currentTimeMillis() + 300_000)
        var cancelled = false
        compose.setContent { PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            RksGuessGameScreen(AppUiState(rksGuessGame = waiting), {}, {}, {}, {}, { cancelled = true })
        } } }
        compose.onNodeWithText("正在匹配对手").assertIsDisplayed()
        compose.onNodeWithText("剩余300秒").assertIsDisplayed()
        compose.onNodeWithText("暂未开始").assertDoesNotExist()
        save("26-rks-match-waiting.png")
        compose.onNodeWithText("取消匹配").performClick()
        assertTrue(cancelled)
    }

    @Test fun songDetailBackRestoresTheExactSearchResultPosition() {
        val results = (1..30).map { SongScoreResult("fixture-$it", "测试曲目 $it", "曲师", "画师", records = emptyList()) }
        compose.setContent { PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            SingleSongPage(AppUiState(hasSearchedSongs = true, songResults = results), {}, {}, {})
        } } }
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(19)
        compose.mainClock.advanceTimeBy(1500)
        val original = compose.onNodeWithText("测试曲目 20").fetchSemanticsNode().positionInRoot.y
        compose.onNodeWithText("测试曲目 20").performClick()
        compose.runOnIdle {compose.activity.onBackPressedDispatcher.onBackPressed()}
        compose.mainClock.advanceTimeBy(1500)
        assertEquals(original, compose.onNodeWithText("测试曲目 20").fetchSemanticsNode().positionInRoot.y, .5f)
    }

    @Test fun keyboardHidesTheInformationCardAndRestoresItAfterDismissal() {
        var keyboard by mutableStateOf(false)
        compose.setContent { PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            MusicGameContent("letter", MusicGameUiState(letter().copy(mode = "single")), keyboardVisible = keyboard)
        } } }
        compose.onNodeWithText("已揭晓 2 / 10").assertIsDisplayed()
        compose.runOnIdle { keyboard = true }
        compose.mainClock.advanceTimeBy(800)
        compose.onNodeWithText("已揭晓 2 / 10").assertDoesNotExist()
        compose.onNodeWithText("猜曲").assertIsDisplayed()
        compose.runOnIdle { keyboard = false }
        compose.mainClock.advanceTimeBy(800)
        compose.onNodeWithText("已揭晓 2 / 10").assertIsDisplayed()
        save("27-keyboard-header-restored.png")
    }
    @Test fun matchedOpponentFlipsFromQuestionMarkToSaveAvatarThenShowsSuccess() {
        var matched by mutableStateOf(false)
        compose.setContent { PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            GameMatchWaiting(300, selfAvatar = "Glaciaxion", opponentAvatar = "Eradication Catastrophe",
                selfName = "凉皮", opponentName = "星拂", matched = matched)
        } } }
        compose.onNodeWithText("剩余300秒").assertIsDisplayed()
        compose.onNodeWithText("?").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { matched = true }
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("?").assertIsDisplayed()
        compose.onNodeWithText("匹配成功\n即将开始...").assertDoesNotExist()
        compose.mainClock.advanceTimeBy(1500)
        compose.onNodeWithText("?").assertDoesNotExist()
        compose.onNodeWithContentDescription("星拂 的存档头像").assertIsDisplayed()
        compose.onNodeWithText("匹配成功\n即将开始...").assertIsDisplayed()
        compose.mainClock.autoAdvance = true
        compose.waitUntil(5000) { avatarFixturesLoaded.get() >= 2 }
        compose.waitForIdle()
        save("28-match-success.png")
    }
    @Test fun guessLoadingDoesNotShowARoundClockBeforeTheImageIsDisplayed() {
        // The current game path displays a locally prepared bitmap, then acknowledges a frame.
        val ui = guess().let {
            val bytes=checkNotNull(it.artwork)
            it.copy(game = it.game!!.copy(mode = "single", phase = "loading", deadlineAtEpochMs = null),
                artwork=null,artworkBitmap=checkNotNull(android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size)))
        }
        var ready = 0
        compose.setContent { PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            MusicGameContent("guess", ui, onArtworkReady = { _, round -> ready = round })
        } } }
        compose.onNodeWithText("剩余", substring = true).assertDoesNotExist()
        compose.onNodeWithText("正在加载曲绘").assertIsDisplayed()
        compose.waitUntil(5000) { ready == 2 }
        compose.onNodeWithText("凉皮").assertIsDisplayed()
        compose.onNodeWithText("星拂").assertIsDisplayed()
        save("29-guess-loading.png")
    }

    @Test fun failedArtworkDecodeNeverAcknowledgesTheRound() {
        val game = guess().game!!.copy(mode = "single", phase = "loading", deadlineAtEpochMs = null)
        var ready = 0
        var failed = false
        compose.setContent { PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            MusicGameContent("guess", MusicGameUiState(game, artwork = "invalid-image".toByteArray()),
                onArtworkReady = { _, _ -> ready++ }, onArtworkError = { _, _ -> failed = true })
        } } }
        compose.waitUntil(5000) { failed }
        assertEquals(0, ready)
        compose.onNodeWithText("剩余", substring = true).assertDoesNotExist()
    }

    @Test fun letterWrongAnswerMarksTheSubmittedTagThenClearsAndRestores() {
        var ui by mutableStateOf(MusicGameUiState(letter().copy(mode = "single")))
        var submitted: Triple<String, String, Int?>? = null
        compose.setContent { PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            MusicGameContent("letter", ui, onAction = { a, t, s -> submitted = Triple(a, t, s) })
        } } }
        compose.onNodeWithContentDescription("第 2 首，点击选择").performClick()
        compose.onNodeWithContentDescription("点击输入第 2 首曲目名称").performTextInput("错误答案")
        compose.onNodeWithText("猜曲").performClick()
        assertEquals(Triple("answer", "错误答案", 2), submitted)
        // A selection change before the response must not move the red animation.
        compose.onNodeWithContentDescription("第 1 首，点击选择").performClick()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { ui = ui.copy(feedback = "还没猜对，再试一次",
            answerFeedback = MusicGameAnswerFeedback(1, "preview", 1, 2, "错误答案", false)) }
        compose.mainClock.advanceTimeBy(250)
        compose.onNodeWithContentDescription("第 2 首，点击选择").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "答案错误"))
        compose.onNodeWithContentDescription("第 1 首，点击选择").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        compose.onNodeWithText("还没猜对，再试一次").assertDoesNotExist()
        save("30-letter-wrong-answer.png")
        compose.mainClock.advanceTimeBy(1200)
        compose.onNodeWithContentDescription("点击输入第 1 首曲目名称").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
        compose.onNodeWithContentDescription("第 2 首，点击选择").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        compose.mainClock.autoAdvance = true
    }

    @Test fun guessWrongAnswerTextClearsAndIdenticalErrorsReplay() {
        var ui by mutableStateOf(guess().let { it.copy(game = it.game!!.copy(mode = "single")) })
        var sequence = 0L
        compose.setContent { PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            MusicGameContent("guess", ui, onAction = { _, text, _ ->
                ui = ui.copy(feedback = "还没猜对，再试一次", answerFeedback =
                    MusicGameAnswerFeedback(++sequence, "preview-guess", 2, null, text, false))
            })
        } } }
        compose.mainClock.advanceTimeBy(1500)
        repeat(2) { attempt ->
            compose.onNodeWithContentDescription("曲名或别名").performTextInput("错误答案")
            compose.mainClock.autoAdvance = false
            compose.onNodeWithText("猜曲").performClick()
            compose.mainClock.advanceTimeBy(250)
            compose.onNodeWithContentDescription("曲名或别名").assertTextEquals("曲名或别名", "错误答案")
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "答案错误"))
            compose.onNodeWithText("还没猜对，再试一次").assertDoesNotExist()
            if (attempt == 0) save("31-guess-wrong-answer.png")
            compose.mainClock.advanceTimeBy(1200)
            compose.onNodeWithContentDescription("曲名或别名").assertTextEquals("曲名或别名", "")
                .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
            compose.mainClock.autoAdvance = true
        }
        assertEquals(2L, sequence)
    }

    @Test fun editingDuringWrongAnswerFeedbackPreservesTheNewAnswer() {
        var ui by mutableStateOf(MusicGameUiState(letter().copy(mode = "single")))
        compose.setContent { PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            MusicGameContent("letter", ui, onAction = { _, text, slot ->
                ui = ui.copy(answerFeedback = MusicGameAnswerFeedback(1, "preview", 1, slot, text, false))
            })
        } } }
        compose.onNodeWithContentDescription("点击输入第 1 首曲目名称").performTextInput("错误答案")
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("猜曲").performClick()
        compose.mainClock.advanceTimeBy(250)
        compose.onNodeWithContentDescription("点击输入第 1 首曲目名称").performTextReplacement("Reimei")
        compose.mainClock.advanceTimeBy(1500)
        compose.onNodeWithContentDescription("点击输入第 1 首曲目名称").assertTextEquals("Reimei")
        compose.mainClock.autoAdvance = true
    }

    @Test fun correctAnswersClearWithoutDisplayingBlueFeedback() {
        var ui by mutableStateOf(MusicGameUiState(letter().copy(mode = "single")))
        compose.setContent { PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            MusicGameContent("letter", ui, onAction = { _, text, slot ->
                ui = ui.copy(feedback = "答对了 · Reimei", answerFeedback =
                    MusicGameAnswerFeedback(1, "preview", 1, slot, text, true))
            })
        } } }
        compose.onNodeWithContentDescription("点击输入第 1 首曲目名称").performTextInput("Reimei")
        compose.onNodeWithText("猜曲").performClick()
        compose.onNodeWithContentDescription("点击输入第 1 首曲目名称").assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, androidx.compose.ui.text.AnnotatedString("")))
        compose.onNodeWithText("答对了 · Reimei").assertDoesNotExist()
    }

    @Test fun revealingACharacterClearsInputForBothButtonAndKeyboard() {
        val actions = mutableListOf<Triple<String, String, Int?>>()
        render("letter", MusicGameUiState(letter().copy(mode = "single")), onAction = { a, t, s -> actions += Triple(a, t, s) })
        compose.onNodeWithText("翻开字符").performTextInput("e")
        compose.onNodeWithText("翻开", useUnmergedTree = true).performClick()
        assertEquals(Triple("reveal", "e", null), actions.last())
        compose.onNodeWithText("翻开字符").assertTextEquals("翻开字符", "")
        compose.onNodeWithText("翻开字符").performTextInput("a")
        compose.onNodeWithText("翻开字符").performImeAction()
        assertEquals(Triple("reveal", "a", null), actions.last())
        compose.onNodeWithText("翻开字符").assertTextEquals("翻开字符", "")
        compose.onNode(hasText("翻开") and hasClickAction()).assertIsNotEnabled()
    }

    private fun checkKeyboardInsets(kind: String, keyboardHeight: Int) {
        lateinit var view: android.view.View
        val ui = if (kind == "letter") MusicGameUiState(letter().copy(mode = "single"))
            else guess().let { it.copy(game = it.game!!.copy(mode = "single")) }
        compose.setContent { PhigrosScoreTheme(false) {
            view = LocalView.current
            Scaffold(contentWindowInsets = WindowInsets.safeDrawing) { padding ->
                Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                    MusicGameContent(kind, ui)
                }
            }
        } }
        compose.mainClock.advanceTimeBy(1000)
        if (kind == "letter") compose.onNodeWithContentDescription("第 8 首，点击选择").performScrollTo().performClick()
        val fullHeight = compose.onRoot().fetchSemanticsNode().boundsInRoot.bottom
        fun setKeyboard(bottom: Int) {
            compose.runOnIdle {
                val insets = androidx.core.view.WindowInsetsCompat.Builder()
                    .setInsets(androidx.core.view.WindowInsetsCompat.Type.ime(), androidx.core.graphics.Insets.of(0, 0, 0, bottom))
                    .setVisible(androidx.core.view.WindowInsetsCompat.Type.ime(), bottom > 0)
                    .build()
                androidx.core.view.ViewCompat.dispatchApplyWindowInsets(view, insets)
            }
            compose.mainClock.advanceTimeBy(1200)
        }
        setKeyboard(keyboardHeight)
        val field = compose.onNodeWithContentDescription(if (kind == "letter") "点击输入第 8 首曲目名称" else "曲名或别名")
        field.assertIsDisplayed()
        compose.onNodeWithText("结束本局").assertDoesNotExist()
        val gap = fullHeight - keyboardHeight - field.fetchSemanticsNode().boundsInRoot.bottom
        assertTrue("Input should sit just above the IME; gap=$gap", gap in 0f..20f)
        if (kind == "letter") {
            compose.onNodeWithText("已揭晓 2 / 10").assertDoesNotExist()
            compose.onNodeWithContentDescription("第 8 首，点击选择").assertIsDisplayed()
            save("32-letter-ime-layout.png", height = (fullHeight - keyboardHeight).toInt())
        }
        setKeyboard(0)
        compose.onNodeWithText("结束本局").assertIsDisplayed()
        if (kind == "letter") compose.onNodeWithText("已揭晓 2 / 10").assertIsDisplayed()
    }

    @Test fun letterInputStaysAboveTheKeyboardWithoutExtraBlankSpace() = checkKeyboardInsets("letter", 340)

    @Test @Config(qualifiers = "w915dp-h412dp-land-mdpi")
    fun landscapeGuessInputStaysAboveTheKeyboard() = checkKeyboardInsets("guess", 210)

    @Test fun soloLetterUsesSaveIdentityEvenWithAnOldGameResponse() {
        val game = letter().copy(mode = "single", songCount = 3, puzzles = letter().puzzles.take(3),
            players = listOf(MusicGamePlayer(1, "玩家1", 1, isMe = true)))
        compose.setContent { PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            MusicGameContent("letter", MusicGameUiState(game), selfProfile = PlayerProfile("凉皮", "Glaciaxion"))
        } } }
        compose.onNodeWithText("凉皮").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("玩家1").assertDoesNotExist()
        compose.onNodeWithContentDescription("凉皮 的存档头像").assertIsDisplayed()
        compose.waitUntil(5000) { avatarFixturesLoaded.get() >= 1 }
        save("33-solo-letter-save-profile.png")
    }

    @Test fun soloGuessUpdatesWhenTheSaveProfileArrivesAndFixesTheSolverName() {
        val fixture = guess("round_result")
        val game = fixture.game!!.copy(mode = "single", players = listOf(MusicGamePlayer(1, "玩家 1", 93)),
            puzzles = listOf(MusicGamePuzzle(1, "Reimei", true, "Reimei", "玩家 1")))
        var profile by mutableStateOf<PlayerProfile?>(null)
        compose.setContent { PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            MusicGameContent("guess", fixture.copy(game = game), selfProfile = profile)
        } } }
        compose.onNodeWithText("玩家 1").assertIsDisplayed()
        compose.runOnIdle { profile = PlayerProfile("凉皮", "Glaciaxion") }
        compose.onNodeWithText("凉皮").assertIsDisplayed()
        compose.onNodeWithText("凉皮 抢答成功").assertIsDisplayed()
        compose.onNodeWithText("玩家 1").assertDoesNotExist()
        compose.onNodeWithContentDescription("凉皮 的存档头像").assertIsDisplayed()
        compose.waitUntil(5000) { avatarFixturesLoaded.get() >= 1 && artworkFixturesLoaded.get() >= 1 }
        compose.waitForIdle()
        save("34-solo-guess-save-profile.png")
    }

    @Test fun matchWaitingUsesTheCurrentSaveProfileWithoutChangingTheOpponent() {
        val game = letter().copy(phase = "waiting", players = listOf(MusicGamePlayer(1, "玩家1", isMe = true)), puzzles = emptyList())
        compose.setContent { PhigrosScoreTheme(false) { Surface(Modifier.fillMaxSize(), color = AppBackground) {
            MusicGameContent("letter", MusicGameUiState(game), selfProfile = PlayerProfile("凉皮", "Glaciaxion"))
        } } }
        compose.onNodeWithText("凉皮").assertIsDisplayed()
        compose.onNodeWithText("玩家1").assertDoesNotExist()
        compose.onNodeWithContentDescription("凉皮 的存档头像").assertIsDisplayed()
        val paired = letter().copy(players = listOf(MusicGamePlayer(1, "对手", avatar = "Eradication Catastrophe"), MusicGamePlayer(2, "玩家2", isMe = true)))
        val display = paired.withSelfProfile(PlayerProfile("凉皮", "Glaciaxion"))
        assertEquals(paired.players.first(), display.players.first())
        assertEquals("凉皮", display.players[1].nickname)
        assertEquals("Glaciaxion", display.players[1].avatar)
        assertEquals("玩家2", paired.players[1].nickname)
        assertEquals(paired, paired.withSelfProfile(null))
        val valid = paired.copy(players = listOf(MusicGamePlayer(1, "已有昵称", isMe = true, avatar = "Glaciaxion")))
        assertEquals(valid, valid.withSelfProfile(PlayerProfile()))
    }

}
