package xyz.plcliangpicup.phigrosscore.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.plcliangpicup.phigrosscore.data.*

internal fun musicGameTitle(kind: String) = if (kind == "letter") "开字母" else "猜曲绘"

internal fun MusicGameStatus.canLeaveMusicGame(): Boolean = isGameSessionActive(phase) || (phase == "finished" && rematchEnabled)

/** The current account's save profile is also available when an older game API omits it. */
internal fun MusicGameStatus.withSelfProfile(profile: PlayerProfile?): MusicGameStatus {
    if (profile == null) return this
    val ownIndex = players.indexOfFirst { it.isMe }.takeIf { it >= 0 }
        ?: 0.takeIf { mode == "single" && players.size == 1 }
        ?: return this
    val ownPlayer = players[ownIndex]
    val name = profile.nickname.trim().takeIf { it.isNotEmpty() && it != "Phigros Player" }
        ?: ownPlayer.nickname
    val avatar = profile.avatar.validAvatarName() ?: ownPlayer.avatar
    val updated = ownPlayer.copy(nickname = name, avatar = avatar, isMe = true)
    if (updated == ownPlayer) return this
    val replaceSolver = name != ownPlayer.nickname && ownPlayer.nickname.isNotBlank() &&
        players.count { it.nickname == ownPlayer.nickname } == 1
    return copy(
        players = players.mapIndexed { index, player -> if (index == ownIndex) updated else player },
        puzzles = if (replaceSolver) puzzles.map { puzzle ->
            if (puzzle.solvedBy == ownPlayer.nickname) puzzle.copy(solvedBy = name) else puzzle
        } else puzzles,
    )
}

@Composable
internal fun MusicGamePage(requestedKind: String, canPlay: Boolean, onBack: () -> Unit, selfProfile: PlayerProfile? = null) {
    val controller = LocalMusicGames.current
    val ui = controller?.state?.collectAsState()?.value ?: MusicGameUiState()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(ui.game?.matchKey, ui.game?.phase, canPlay) {
        while (canPlay && ui.game != null && (ui.game.phase != "finished" || ui.game.rematchEnabled)) {
            delay(if (ui.game.phase == "waiting" || ui.game.phase == "finished") 2_000 else 1_500)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) controller?.refresh()
        }
    }
    MusicGameContent(requestedKind, ui, canPlay,
        onCreate = { kind, mode, count, players, scopes -> controller?.create(kind, mode, count, players, scopes) },
        onJoin = { controller?.join(it) }, onBoard = { k,b,c -> controller?.loadBoard(k,b,c) },
        onAction = { action, text, slot -> controller?.action(action, text, slot) },
        onLeave = { controller?.leave() }, onRetry = { controller?.refresh() },
        onCloseResult = { controller?.reset() }, onBack = {
            if (ui.game?.phase == "finished" && !ui.game.rematchEnabled) controller?.reset()
            onBack()
        },
        onArtworkReady = { id, round -> controller?.artworkPrepared(id, round) }, onArtworkError = { id, round -> controller?.artworkFailed(id, round) },
        selfProfile = selfProfile.takeIf { canPlay },
        onLoadScopes = { controller?.loadScopes() },
        onSetDefaultLetterCount = { controller?.setDefaultLetterCount(it) },
        onReplay = { controller?.replay() })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MusicGameContent(
    requestedKind: String, ui: MusicGameUiState, canPlay: Boolean = true,
    onCreate: (String, String, Int, Int, List<String>) -> Unit = { _, _, _, _, _ -> },
    onJoin:(String)->Unit = {}, onBoard:(String,String,Int)->Unit = {_,_,_->},
    onAction: (String, String, Int?) -> Unit = { _, _, _ -> }, onLeave: () -> Unit = {},
    onRetry: () -> Unit = {}, onCloseResult: () -> Unit = {}, onBack: () -> Unit = {},
    onArtworkReady: (String, Int) -> Unit = { _, _ -> }, onArtworkError: (String, Int) -> Unit = { _, _ -> },
    keyboardVisible: Boolean = WindowInsets.isImeVisible,
    selfProfile: PlayerProfile? = null,
    onLoadScopes: () -> Unit = {},
    onSetDefaultLetterCount: (Int) -> Unit = {},
    onReplay: () -> Unit = {},
) {
    val phaseStates = rememberSaveableStateHolder()
    val game = remember(ui.game, selfProfile) { ui.game?.withSelfProfile(selfProfile) }
    val kind = game?.kind ?: requestedKind
    val matchIntroduction = rememberMatchIntroduction(game?.gameId, game?.mode, game?.phase, game?.players?.size ?: 0)
    val self = game?.players?.firstOrNull { it.isMe }
    val opponent = game?.players?.firstOrNull { !it.isMe }
    var showRules by remember { mutableStateOf(false) }
    var confirm by remember(game?.matchKey) { mutableStateOf<String?>(null) }
    var showLetterSettings by rememberSaveable { mutableStateOf(false) }
    var selectedSlot by rememberSaveable(game?.matchKey) { mutableIntStateOf(1) }
    var answer by rememberSaveable(game?.matchKey, game?.round) { mutableStateOf("") }
    var answerEditVersion by remember(game?.matchKey, game?.round) { mutableIntStateOf(0) }
    var handledAnswerFeedback by rememberSaveable(game?.matchKey, game?.round) { mutableLongStateOf(0) }
    val answerError = remember(game?.matchKey, game?.round) { Animatable(0f) }
    val answerOpacity = remember(game?.matchKey, game?.round) { Animatable(1f) }
    var character by rememberSaveable(game?.matchKey) { mutableStateOf("") }
    val activePlayers = game?.players?.count { it.active } ?: 0
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(game?.deadlineAtEpochMs) { while (game?.deadlineAtEpochMs != null) { now = System.currentTimeMillis(); delay(250) } }
    LaunchedEffect(game?.puzzles) {
        if (game?.kind == "letter" && game.puzzles.any { it.slot == selectedSlot && it.answer != null }) {
            game.puzzles.firstOrNull { it.answer == null }?.let { selectedSlot = it.slot }
        }
    }
    LaunchedEffect(ui.answerFeedback, game?.matchKey, game?.round, answerEditVersion) {
        answerError.snapTo(0f)
        answerOpacity.snapTo(1f)
        val feedback = ui.answerFeedback ?: return@LaunchedEffect
        val currentGame = game ?: return@LaunchedEffect
        if (feedback.gameId != currentGame.matchKey || feedback.round != currentGame.round || feedback.sequence <= handledAnswerFeedback) return@LaunchedEffect
        handledAnswerFeedback = feedback.sequence
        if (answer.trim() != feedback.answer.trim()) return@LaunchedEffect
        if (feedback.correct) {
            answer = ""
        } else {
            if (kind == "guess") answerError.animateTo(1f, appTween(90))
            delay(if (kind == "guess") 420 else 560)
            answerOpacity.animateTo(0f, appTween(120))
            answer = ""
            answerError.snapTo(0f)
            answerOpacity.snapTo(1f)
        }
    }
    val requestBack = {
        if (!ui.busy) {
            if (game?.canLeaveMusicGame() == true) confirm = "leave" else onBack()
        }
    }
    BackHandler(onBack = requestBack)
    FeatureScaffold(musicGameTitle(kind), onBack = requestBack, actions = {
        if (kind == "letter") IconButton(onClick = { showLetterSettings = true }) {
            Icon(Icons.Default.Settings, "默认曲目数量", tint = AppTextMuted)
        }
        IconButton(onClick = { showRules = true }) { Icon(Icons.Default.Info, "玩法说明", tint = AppTextMuted) }
    }) {
        // The app Scaffold already applies and consumes safeDrawing, including IME.
        // Keep keyboard avoidance in that host so this page cannot reserve it twice.
        Column(Modifier.fillMaxSize()) {
            ui.error?.let { error ->
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(error, Modifier.weight(1f), color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall)
                    if (game != null) TextButton(onClick = onRetry, enabled = !ui.busy) { Text("重试") }
                }
            }
            AnimatedVisibility(game?.phase == "playing" && !keyboardVisible && !matchIntroduction,
                enter = fadeIn(appTween(160)) + expandVertically(appTween(200)), exit = fadeOut(appTween(100)) + shrinkVertically(appTween(160))) {
              if (game != null) Box(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                if (kind == "letter") LetterBoardHeader(game, now, ui.serverOffsetMs)
                else GameRoundHeader(game, now, ui.serverOffsetMs)
            }
            }
            AnimatedContent(targetState = if (matchIntroduction) "matching_success" else game?.phase ?: "entry", transitionSpec = {
                (fadeIn(appTween(200)) + slideInVertically(appTween(240)) { it / 30 }) togetherWith fadeOut(appTween(130))
            }, label = "music-game-phase", modifier = Modifier.weight(1f)) { phase ->
                phaseStates.SaveableStateProvider(if (phase == "entry") "entry-$requestedKind" else "${game?.gameId}-$phase") {
                if (phase == "entry" || game == null) {
                    MusicGameEntry(kind, ui, canPlay, onCreate, onJoin, onBoard, onLoadScopes)
                } else {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val wide = maxWidth >= 720.dp
                        val artworkHeightLimit = (maxHeight - 100.dp).coerceAtLeast(80.dp)
                        val board: @Composable () -> Unit = {
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                if (phase == "lobby" || (phase == "finished" && game.rematchEnabled && activePlayers < 2)) {
                                    GamePanel {
                                        Text("房间号", color = AppTextMuted)
                                        androidx.compose.foundation.text.selection.SelectionContainer {
                                            Text(game.roomCode.orEmpty(), fontSize = 32.sp, color = AppAccent)
                                        }
                                        Text("$activePlayers / ${game.maxPlayers} 人")
                                        if (game.scopes.isNotEmpty()) Text(game.scopes.joinToString("、", transform = ::musicGameScopeName),
                                            color = AppTextMuted, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                                if (phase == "waiting" || phase == "matching_success") {
                                    GamePanel {
                                        val seconds = (((game.deadlineAtEpochMs ?: now) - now - ui.serverOffsetMs).coerceAtLeast(0) + 999) / 1000
                                        GameMatchWaiting(seconds, selfAvatar = self?.avatar, opponentAvatar = opponent?.avatar,
                                            selfName = self?.nickname.orEmpty(), opponentName = opponent?.nickname.orEmpty(), matched = phase == "matching_success",
                                            selfSponsorHighlight = self?.sponsorHighlight == true, opponentSponsorHighlight = opponent?.sponsorHighlight == true)
                                    }
                                } else if (phase != "lobby") {
                                    if (kind == "letter" && game.puzzles.isNotEmpty()) {
                                        if (phase != "playing" && !keyboardVisible) LetterBoardHeader(game, now, ui.serverOffsetMs)
                                        game.puzzles.forEach { puzzle ->
                                            val selected = selectedSlot == puzzle.slot && phase == "playing" && puzzle.answer == null
                                            key(game.matchKey, puzzle.slot) {
                                                val bringIntoView = remember { BringIntoViewRequester() }
                                                LaunchedEffect(selected, keyboardVisible) {
                                                    if (selected) { delay(350); bringIntoView.bringIntoView() }
                                                }
                                                val errorSequence = ui.answerFeedback?.takeIf {
                                                    !it.correct && it.gameId == game.matchKey && it.round == game.round && it.slot == puzzle.slot
                                                }?.sequence ?: 0
                                                LetterPuzzleTag(puzzle, selected, errorSequence, Modifier.bringIntoViewRequester(bringIntoView)) {
                                                    if (puzzle.answer == null && phase == "playing") selectedSlot = puzzle.slot
                                                }
                                            }
                                        }
                                    } else if (kind == "guess" && game.puzzles.isNotEmpty()) {
                                        if (phase != "playing" && !keyboardVisible) GameRoundHeader(game, now, ui.serverOffsetMs)
                                        if (self?.active != false) {
                                            GameArtwork(ui, artworkHeightLimit, onReady = { onArtworkReady(game.matchKey, game.round) }, onError = { onArtworkError(game.matchKey, game.round) })
                                        }
                                        if (phase == "loading") Text(if (game.artworkReady) "等待其他玩家加载曲绘" else "正在加载曲绘", color = AppTextMuted, style = MaterialTheme.typography.bodySmall)
                                        if (phase == "playing") {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Spacer(Modifier.weight(1f))
                                                val remaining = ((game.deadlineAtEpochMs ?: now) - now - ui.serverOffsetMs).coerceAtLeast(0)
                                                val untilExpand = ((remaining - (270_000L - (game.stage + 1) * 20_000L) + 999) / 1000).coerceAtLeast(0)
                                                Text(if (game.stage < 12) "下次展开倒计时 ${untilExpand}s" else "已全部展开", color = AppTextMuted, style = MaterialTheme.typography.labelMedium)
                                            }
                                            LinearProgressIndicator(progress = { (game.stage + 1) / 13f }, modifier = Modifier.fillMaxWidth(), color = AppAccent, trackColor = AppSurfaceRaised)
                                        }
                                        if (phase != "playing" && phase != "loading") GamePanel {
                                            Text(if (game.finishReason == "correct") "猜中了" else if (game.finishReason == "timeout") "时间到" else "本轮答案", color = AppTextMuted, style = MaterialTheme.typography.labelMedium)
                                            Text(game.puzzles.lastOrNull()?.answer ?: "—", style = MaterialTheme.typography.headlineSmall, color = AppAccent)
                                            game.puzzles.lastOrNull()?.let { puzzle ->
                                                puzzle.solvedBy?.let { solver ->
                                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                        SponsorNickname(solver, puzzle.solverSponsorHighlight,
                                                            Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall.copy(color = AppTextMuted))
                                                        Text("抢答成功", style = MaterialTheme.typography.bodySmall, color = AppTextMuted)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    if (phase == "finished") Text(when (game.finishReason) { "player_left" -> "玩家已退出，对局结束"; "match_timeout" -> "暂未匹配到对手，请重新匹配"; "cancelled" -> "已取消匹配"; "ended" -> "已结束并公布答案"; "inactive" -> "等待超时，对局结束"; "artwork_timeout" -> "曲绘加载超时，请重新开始"; else -> "对局已完成" }, color = AppTextMuted, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        val scores: @Composable () -> Unit = {
                            GamePanel {
                                Text(if (phase == "finished") "得分榜" else "玩家", style = MaterialTheme.typography.titleMedium)
                                game.players.sortedByDescending { it.score }.forEach { player ->
                                    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        GameAvatar(player.avatar, player.nickname, Modifier.size(30.dp))
                                        Column(Modifier.weight(1f)) {
                                            SponsorNickname(player.nickname, player.sponsorHighlight, style = MaterialTheme.typography.bodyMedium)
                                            if (!player.active || (game.mode=="room" && player.isHost)) Text(if (!player.active) "已离开" else "房主", style = MaterialTheme.typography.labelSmall, color = AppTextMuted)
                                        }
                                        Text("${player.score}", color = AppAccent, fontFamily = AppNumericFont, fontSize = 22.sp)
                                    }
                                }
                            }
                        }
                        if (phase == "waiting" || phase == "matching_success") {
                            val seconds = gameSecondsRemaining(game, now, ui.serverOffsetMs)
                            GameMatchWaiting(seconds, selfAvatar = self?.avatar, opponentAvatar = opponent?.avatar,
                                selfName = self?.nickname.orEmpty(), opponentName = opponent?.nickname.orEmpty(), matched = phase == "matching_success",
                                selfSponsorHighlight = self?.sponsorHighlight == true, opponentSponsorHighlight = opponent?.sponsorHighlight == true)
                        } else if (wide) Row(Modifier.fillMaxSize().padding(20.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) { board() }
                            Column(Modifier.width(240.dp).verticalScroll(rememberScrollState())) { scores() }
                        } else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) { board(); scores() }
                    }
                }
            }
            }
            if (game != null) Surface(color = AppBackground, tonalElevation = 1.dp) {
                Column(Modifier.fillMaxWidth().widthIn(max = AppContentMaxWidth).padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (game.phase == "playing" && !matchIntroduction) {
                        if (kind == "letter") Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            val revealCharacter = {
                                if (!ui.busy && character.codePointCount(0, character.length) == 1) {
                                    onAction("reveal", character, null)
                                    character = ""
                                }
                            }
                            OutlinedTextField(character, { character = it.take(2) }, label = { Text("翻开字符") }, singleLine = true,
                                modifier = Modifier.weight(1f),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { revealCharacter() }))
                            OutlinedButton(onClick = revealCharacter, enabled = !ui.busy && character.codePointCount(0, character.length) == 1) { Text("翻开") }
                            TextButton(onClick = { onAction("hint", "", null) }, enabled = !ui.busy) { Text("提示") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            val submit = { onAction("answer", answer.trim(), if (kind == "letter") selectedSlot else null) }
                            val answerTextColor = lerp(MaterialTheme.colorScheme.onSurface, AppDanger, answerError.value)
                            OutlinedTextField(answer, { answer = it.take(200); answerEditVersion++ }, singleLine = true, placeholder = { Text(if (kind == "letter") "点击输入第 $selectedSlot 首曲目名称" else "曲名或别名") },
                                textStyle = LocalTextStyle.current.copy(color = answerTextColor.copy(alpha = answerOpacity.value)),
                                label = if (kind == "letter") null else { { Text("曲名或别名") } },
                                modifier = Modifier.semantics {
                                    contentDescription = if (kind == "letter") "点击输入第 $selectedSlot 首曲目名称" else "曲名或别名"
                                    if (kind == "guess" && answerError.value > 0f) stateDescription = "答案错误"
                                }.weight(1f),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                                keyboardActions = KeyboardActions(onSend = { if (answer.isNotBlank() && !ui.busy) submit() }))
                            Button(onClick = submit, enabled = !ui.busy && answer.isNotBlank()) { Text("猜曲") }
                        }
                    }
                    if (!keyboardVisible || game.phase != "playing") Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (game.phase == "finished") {
                            when {
                                game.rematchEnabled -> {
                                    Button(onClick = onReplay, enabled = game.isHost && activePlayers >= 2 && !ui.busy,
                                        modifier = Modifier.weight(1f)) {
                                        Text(when {
                                            activePlayers < 2 -> "等待玩家加入"
                                            game.isHost -> "开始下一局"
                                            else -> "等待房主开始下一局"
                                        })
                                    }
                                    TextButton(onClick = requestBack, enabled = !ui.busy) { Text("退出房间") }
                                }
                                game.mode == "single" -> {
                                    Button(onClick = onReplay, enabled = !ui.busy && canPlay, modifier = Modifier.weight(1f)) { Text("再来一局") }
                                    TextButton(onClick = onCloseResult, enabled = !ui.busy) { Text("返回大厅") }
                                }
                                else -> Button(onClick = onCloseResult, modifier = Modifier.weight(1f)) { Text("返回大厅") }
                            }
                        }
                        else {
                            if (game.phase=="lobby") Button(onClick={onAction("start","",null)},enabled=game.isHost && activePlayers>=2 && !ui.busy,modifier=Modifier.weight(1f)){Text(if(game.isHost) "开始游戏" else "等待房主")}
                            else if (game.phase == "round_result") Button(onClick = { onAction("next", "", null) },
                                enabled = !ui.busy && !game.myRoundReady && (game.mode!="room" || game.isHost), modifier = Modifier.weight(1f)) {
                                Text(if (game.myRoundReady) "等待对方确认" else if (game.mode == "public") "确认进入下一轮" else if(game.mode=="room" && !game.isHost) "等待房主" else "下一轮")
                            } else Spacer(Modifier.weight(1f))
                            if (game.isHost && game.mode != "public" && game.phase != "waiting" && game.phase!="lobby") TextButton(onClick = { confirm = "end" }, enabled = !ui.busy) { Text("结束本局") }
                            TextButton(onClick = requestBack, enabled = !ui.busy) { Text(if (game.phase == "waiting") "取消匹配" else "退出") }
                        }
                    }
                }
            }
        }
    }
    if (showLetterSettings && kind == "letter") DefaultLetterCountDialog(ui.defaultLetterCount ?: 10,
        onDismiss = { showLetterSettings = false }, onSave = { count ->
            onSetDefaultLetterCount(count)
            showLetterSettings = false
        })
    if (showRules) AlertDialog(onDismissRequest = { showRules = false }, title = { Text("${musicGameTitle(kind)} · 玩法") },
        text = { Text(if (kind == "letter") "${game?.let { "本局共 ${it.songCount} 首曲名。" } ?: "单人和自定义房间可选择 1–20 首，公开匹配固定 10 首。"}曲名同时遮挡，空格保留。点击题目选择题号，输入曲名或别名抢答，每首 1 分。翻开英文字母时，也会揭开同首字母的汉字拼音和日文罗马音。《彩》和《光》须直接翻开原字。提示会随机翻开一个字符。曲名全部翻开则自动揭晓，限时 10 分钟。" else "共 5 轮，从局部、模糊曲绘猜曲名或别名。每 20 秒自动扩大视野并减轻模糊，单轮最长 4 分 30 秒。最先答对者得分，初始 100 分，每次展开减少 7 分，最低 10 分。双人模式双方确认，自定义房间由房主推进下一轮。") },
        confirmButton = { TextButton(onClick = { showRules = false }) { Text("知道了") } })
    if (game != null && game.canLeaveMusicGame()) confirm?.takeUnless { it == "end" && game.phase == "finished" }?.let { action ->
        val label = when {
            action == "end" -> "结束本局"
            game.phase == "waiting" -> "取消匹配"
            game.phase == "lobby" || game.phase == "finished" -> "退出房间"
            else -> "退出对局"
        }
        val consequence = when {
            action == "end" -> "将向所有玩家公布答案并结束本局。"
            game.phase == "waiting" -> "确认后将结束本次匹配。"
            game.phase == "lobby" || game.phase == "finished" -> "确认后将离开房间。"
            game.mode == "room" -> "退出后停止参与计分。剩余不足 2 人时，本局结束。"
            else -> "退出后将结束并结算本局。"
        }
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("$label？") }, text = { Text(consequence) },
            confirmButton = {
                TextButton(enabled = !ui.busy, onClick = {
                    confirm = null
                    if (action == "end") onAction("end", "", null) else onLeave()
                }) {
                    Text(when {
                        action == "end" -> "结束并公布"
                        game.phase == "waiting" -> "结束匹配"
                        else -> label
                    }, color = AppDanger)
                }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } })
    }
}

@Composable
private fun MusicGameEntry(
    kind: String, ui: MusicGameUiState, canPlay: Boolean,
    onCreate: (String, String, Int, Int, List<String>) -> Unit, onJoin: (String) -> Unit,
    onBoard: (String, String, Int) -> Unit, onLoadScopes: () -> Unit,
) {
    val busy=ui.busy
    var countText by remember(ui.defaultLetterCount) { mutableStateOf((ui.defaultLetterCount ?: 10).toString()) }
    var scopes by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var showScopes by rememberSaveable { mutableStateOf(false) }
    var playerText by rememberSaveable {mutableStateOf("8")}
    var code by rememberSaveable {mutableStateOf("")}
    var board by rememberSaveable(kind) {mutableStateOf("wins")}
    var mode by rememberSaveable { mutableStateOf("single") }
    val count=if(mode=="public" || kind!="letter") 10 else countText.toIntOrNull()?:0
    LaunchedEffect(kind,board,count) {if(canPlay && count in 1..20) onBoard(kind,board,count)}
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = AppReadableMaxWidth).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (kind == "letter") "翻开字符，根据遮挡的曲名猜出歌曲。" else "从局部曲绘出发，抢在更多线索出现前猜出歌曲。", color = AppTextMuted, fontSize = 13.sp)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("single" to "单人模式", "public" to "公开匹配", "room" to "自定义房间").forEach { (value, label) ->
                    FilterChip(selected = mode == value, onClick = { mode = value },
                        label = { Text(label, fontSize = 12.sp, maxLines = 1) }, modifier = Modifier.weight(if (value == "room") 1.2f else 1f))
                }
            }
            AnimatedContent(targetState = mode, transitionSpec = {
                (fadeIn(appTween(240)) + slideInHorizontally(appTween(320)) { it / 10 }) togetherWith
                    (fadeOut(appTween(150)) + slideOutHorizontally(appTween(240)) { -it / 12 })
            }, label = "musicGameModeRules") { selected ->
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = AppAccent.copy(alpha = .10f)), shape = RoundedCornerShape(15.dp)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("${musicGameTitle(kind)} – 玩法说明[${when(selected) { "single" -> "单人模式"; "room" -> "自定义房间"; else -> "公开匹配" }}]", color = AppAccent, fontWeight = FontWeight.Black)
                        Text(if(selected=="room") "创建 2–8 人自定义房间，分享房间号邀请玩家加入。房主开始游戏并推进轮次，按本局得分结算。" else musicGameEntryRules(kind, selected).replace("10首",if(selected=="single" && kind=="letter") "${count}首" else "10首"), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if(kind=="letter" && mode!="public") OutlinedTextField(countText,{countText=it.filter(Char::isDigit).take(2)},label={Text("选曲数量（1–20）")},singleLine=true,modifier=Modifier.fillMaxWidth(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
            if (kind == "guess") OutlinedButton(onClick = { showScopes = true; onLoadScopes() },
                enabled = canPlay && !busy, modifier = Modifier.fillMaxWidth()) {
                Text("限定范围", Modifier.weight(1f))
                Text(when (scopes.size) {
                    0 -> "不限"
                    1 -> musicGameScopeName(scopes.first())
                    else -> "已选 ${scopes.size} 项"
                }, color = AppTextMuted)
                Icon(Icons.Default.ChevronRight, null, Modifier.size(18.dp), tint = AppTextMuted)
            }
            if(mode=="room") OutlinedTextField(playerText,{playerText=it.filter(Char::isDigit).take(1)},label={Text("人数上限（2–8）")},singleLine=true,modifier=Modifier.fillMaxWidth(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
            Button(onClick = { onCreate(kind, mode, count, if (mode == "room") playerText.toIntOrNull() ?: 8 else 8, scopes) }, enabled = canPlay && !busy && count in 1..20 && (mode!="room" || playerText.toIntOrNull() in 2..8), modifier = Modifier.fillMaxWidth()) {
                if (busy) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)) }
                Text(if (mode == "single") "开始单人游戏" else if(mode=="room") "创建房间" else "开始公开匹配")
            }
            if(mode=="room") GamePanel {
                Text("加入房间",style=MaterialTheme.typography.titleMedium)
                OutlinedTextField(code,{code=it.filter { c->c in '0'..'9' }.take(6)},label={Text("6 位房间号")},singleLine=true,modifier=Modifier.fillMaxWidth())
                OutlinedButton(onClick={onJoin(code)},enabled=code.length==6 && !busy && canPlay,modifier=Modifier.fillMaxWidth()){Text("加入房间")}
            }
            if (kind == "letter") MusicGameEntryExample()
            MusicGameLeaderboardCard(kind, board, count, ui, canPlay && count in 1..20,
                onBoardChange = { board = it }, onRefresh = { onBoard(kind, board, count) })
            if (!canPlay) Text("请先登录后开始游戏", color = AppTextMuted, style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (showScopes && kind == "guess") MusicGameScopeDialog(ui, scopes, onLoadScopes,
        onDismiss = { showScopes = false }, onApply = { scopes = ArrayList(it); showScopes = false })
}

private fun musicGameEntryRules(kind: String, mode: String): String = when {
    kind == "letter" && mode == "single" ->
        "游戏开始时随机给出10首遮挡曲名，空格保留。点击题目选择题号，输入曲名或别名猜歌。每答对1首获得1分，单局限时10分钟。\n\n" +
            "翻开一个字符会揭示所有曲名中的对应位置，英文字母不区分大小写。“提示”会随机翻开一个尚未揭示的字符。曲名全部翻开后自动揭晓，不计分。"
    kind == "letter" ->
        "点击开始后自动匹配另一位玩家，匹配成功即开始，共同挑战10首遮挡曲名。最先答对某首曲目的玩家获得1分，单局限时10分钟，结束时按得分排名。\n\n" +
            "所有玩家共享已翻开的字符与提示。曲名全部翻开后自动揭晓，不计分。全部曲名揭晓或时间结束时结算，同分并列。"
    mode == "single" ->
        "一局共5回合，每回合随机给出一张局部、模糊的曲绘，根据图片输入曲名或别名。每隔20秒扩大可见范围并逐步减轻模糊，单回合最长4分30秒。\n\n" +
            "初始答对获得100分，每次追加线索后减少7分。答对或超时后公布完整曲绘与答案，点击“下一轮”继续，5回合结束后结算总分。"
    else ->
        "点击开始后自动匹配另一位玩家，匹配成功即开始，共同挑战5轮曲绘。每轮最先答对者获得本轮分数，其他玩家不计分；单轮最长4分30秒。\n\n" +
            "所有玩家共享曲绘与倒计时，每隔20秒展开更多线索。初始100分，每次追加线索后减少7分。双方确认后进入下一轮，最终按总分排名，同分并列。"
}

@Composable
private fun MusicGameEntryExample() {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = AppSurface), shape = RoundedCornerShape(18.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("字母揭示示例", fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            run {
                listOf("初始谜面" to "******", "翻开 E" to "*e**e*").forEach { (label, value) ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(AppSurfaceRaised.copy(alpha = .65f)).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, color = AppTextMuted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        Text(value, color = AppAccent, fontSize = 18.sp, fontFamily = AppNumericFont, letterSpacing = 2.sp)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Reimei", fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    Text("+1 分", color = AppAccent, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun GamePanel(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(AppSurface).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
internal fun GameArtwork(ui: MusicGameUiState, heightLimit: androidx.compose.ui.unit.Dp, onReady: () -> Unit, onError: () -> Unit) {
    val game=ui.game
    val hidden=game?.phase=="loading"&&game.mode!="single"
    // Readiness means the clue has been decoded; it does not require revealing it.
    LaunchedEffect(ui.artworkBitmap,game?.matchKey,game?.round,game?.phase) {
        if(ui.artworkBitmap!=null&&game?.phase=="loading") {withFrameNanos{};onReady()}
    }
    LaunchedEffect(ui.artwork,game?.matchKey,game?.round,hidden) {
        if(hidden&&ui.artwork!=null) {
            val decoded=withContext(Dispatchers.Default) {
                android.graphics.BitmapFactory.decodeByteArray(ui.artwork,0,ui.artwork.size)
            }
            if(decoded==null)onError() else {decoded.recycle();onReady()}
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(minOf(maxWidth * 9 / 16, heightLimit)).clip(RoundedCornerShape(20.dp)).background(AppSurfaceRaised), contentAlignment = Alignment.Center) {
            if(hidden) {
                CircularProgressIndicator(Modifier.size(22.dp),strokeWidth=2.dp)
            } else if(ui.artworkBitmap!=null) {
                Crossfade(ui.artworkBitmap,animationSpec=appTween(240),label="prepared-artwork-unveil") {bitmap->
                    Image(bitmap.asImageBitmap(),if(ui.game?.phase in setOf("loading","playing"))"本轮曲绘局部线索" else "本轮完整曲绘",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                }
            } else if (ui.artwork != null) Crossfade(targetState = ui.artwork, animationSpec = appTween(240), label = "artwork-unveil") { bytes ->
                AsyncImage(model = bytes, contentDescription = if (ui.game?.phase in setOf("loading", "playing")) "本轮曲绘局部线索" else "本轮完整曲绘", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(),
                    onSuccess = { if (ui.game?.phase == "loading") onReady() }, onError = { onError() })
            } else Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Default.Image, null, tint = AppTextMuted, modifier = Modifier.size(40.dp))
                if (ui.artworkLoading) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else Text("等待曲绘", color = AppTextMuted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
