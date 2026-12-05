package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xyz.plcliangpicup.phigrosscore.data.MusicGamePuzzle
import xyz.plcliangpicup.phigrosscore.data.MusicGameStatus

internal const val PUBLIC_MATCH_SECONDS = 300L

internal class GameNavigationState {
    var screen by mutableStateOf<String?>(null)
}
internal val LocalGameNavigation = staticCompositionLocalOf<GameNavigationState?> { null }

internal fun isGameSessionActive(phase: String?): Boolean = phase in setOf("waiting", "lobby", "loading", "playing", "round_result")

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LetterBoardHeader(game: MusicGameStatus, now: Long, serverOffset: Long) {
    GameHeaderCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (game.phase == "finished") "本局结算" else "已揭晓 ${game.puzzles.count { it.answer != null }} / ${game.puzzles.size}",
                modifier = Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.Black)
            if (game.phase == "playing") GameTimerLabel(gameSecondsRemaining(game, now, serverOffset))
        }
        // Keep the shared revealed characters directly below the revealed-song count.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (game.opened.isEmpty()) Text("—", color = AppTextMuted, fontSize = 12.sp)
            game.opened.forEach { char ->
                key(char) {
                    Text(char.uppercase(), color = AppAccent, style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.clip(RoundedCornerShape(7.dp)).background(MaterialTheme.colorScheme.primaryContainer).padding(horizontal = 9.dp, vertical = 4.dp))
                }
            }
        }
        if (game.phase == "playing") GameCountdownBar(gameSecondsRemaining(game, now, serverOffset) / 600f, gameSecondsRemaining(game, now, serverOffset))
    }
}

internal fun gameSecondsRemaining(game: MusicGameStatus, now: Long, serverOffset: Long): Long =
    (((game.deadlineAtEpochMs ?: now) - now - serverOffset).coerceAtLeast(0) + 999) / 1000

@Composable
internal fun GameRoundHeader(game: MusicGameStatus, now: Long, serverOffset: Long) {
    GameHeaderCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(if (game.phase == "finished") "本局结算" else "第 ${game.round.toString().padStart(2, '0')} / ${game.totalRounds.toString().padStart(2, '0')} 回合",
                fontSize = 16.sp, fontWeight = FontWeight.Black, modifier = Modifier.weight(1f))
            if (game.phase == "playing") GameTimerLabel(gameSecondsRemaining(game, now, serverOffset))
        }
        if (game.phase == "playing") GameCountdownBar(gameSecondsRemaining(game, now, serverOffset) / 270f, gameSecondsRemaining(game, now, serverOffset))
    }
}

@Composable
private fun GameHeaderCard(content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(15.dp),
        colors = CardDefaults.cardColors(containerColor = AppSurface.copy(alpha = .92f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp), border = BorderStroke(1.dp, AppAccent.copy(alpha = .58f))) {
        Column(Modifier.fillMaxWidth().padding(13.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
    }
}

@Composable
internal fun GameTimerLabel(seconds: Long, prefix: String = "剩余", chineseSeconds: Boolean = false) {
    AnimatedContent(if (chineseSeconds) "剩余${seconds}秒" else "$prefix ${seconds}s", transitionSpec = {
        (fadeIn(appTween(150)) + slideInVertically(appTween(180)) { -it / 2 }) togetherWith
            (fadeOut(appTween(120)) + slideOutVertically(appTween(160)) { it / 2 })
    }, label = "game-timer-label") { text ->
        Text(text, color = if (seconds in 1..10) AppDanger else AppAccent,
            fontSize = 18.sp, fontWeight = FontWeight.Black, fontFamily = AppNumericFont)
    }
}

@Composable
internal fun GameCountdownBar(progress: Float, remainingSeconds: Long, modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "game-countdown-urgency")
    val pulse by transition.animateFloat(.86f, 1f, infiniteRepeatable(appTween(460), RepeatMode.Reverse), label = "game-countdown-pulse")
    val smooth by animateFloatAsState(progress.coerceIn(0f, 1f), appTween(160), label = "game-countdown-progress")
    LinearProgressIndicator(progress = { smooth }, modifier = modifier.fillMaxWidth().graphicsLayer {
        if (remainingSeconds in 1..10) { alpha = pulse; scaleY = 1f + (1f - pulse) * .65f }
    }, color = if (remainingSeconds <= 10) AppDanger else AppAccent, trackColor = AppSurfaceRaised)
}

@Composable
internal fun rememberMatchIntroduction(gameId: String?, mode: String?, phase: String?, players: Int): Boolean {
    var consumed by rememberSaveable(gameId) { mutableStateOf(false) }
    var showing by remember(gameId) { mutableStateOf(false) }
    val matched = mode == "public" && phase in setOf("loading", "playing") && players >= 2
    LaunchedEffect(gameId, matched) {
        if (matched && !consumed) {
            consumed = true
            showing = true
            delay(2_400)
            showing = false
        } else if (!matched) showing = false
    }
    return showing
}

@Composable
internal fun GameAvatar(avatar: String?, nickname: String, modifier: Modifier = Modifier) {
    val valid = avatar.validAvatarName()
    Box(modifier.clip(CircleShape).background(AppAccent.copy(alpha = .12f)), contentAlignment = Alignment.Center) {
        Text(nickname.firstOrNull()?.toString() ?: "Φ", color = AppAccent, fontWeight = FontWeight.Bold)
        valid?.let {
            AsyncImage(avatarImageRequest(LocalContext.current, it), contentDescription = "$nickname 的存档头像",
                contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
internal fun GameMatchWaiting(seconds: Long, modifier: Modifier = Modifier, selfAvatar: String? = null,
    opponentAvatar: String? = null, selfName: String = "", opponentName: String = "", matched: Boolean = false,
    selfSponsorHighlight: Boolean = false, opponentSponsorHighlight: Boolean = false) {
    val transition = rememberInfiniteTransition(label = "public-match-search")
    val pulse by transition.animateFloat(.94f, 1.06f, infiniteRepeatable(appTween(900), RepeatMode.Reverse), label = "match-pulse")
    val glow by transition.animateFloat(.08f, .2f, infiniteRepeatable(appTween(1100), RepeatMode.Reverse), label = "match-glow")
    val flip = remember { Animatable(0f) }
    var revealOpponent by remember { mutableStateOf(false) }
    var success by remember { mutableStateOf(false) }
    LaunchedEffect(matched) {
        if (matched) {
            flip.animateTo(90f, appTween(170))
            revealOpponent = true
            flip.snapTo(-90f)
            flip.animateTo(0f, appTween(210))
            success = true
        } else { success = false; revealOpponent = false; flip.snapTo(0f) }
    }
    Box(modifier.fillMaxSize().padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
      Card(Modifier.widthIn(max = 420.dp).fillMaxWidth(), shape = RoundedCornerShape(28.dp),
          colors = CardDefaults.cardColors(containerColor = AppSurface), border = BorderStroke(1.dp, AppAccent.copy(alpha = .18f)),
          elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)) {
       Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(28.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                GameAvatar(selfAvatar, selfName, Modifier.size(80.dp))
                if (selfName.isNotBlank()) SponsorNickname(selfName, selfSponsorHighlight,
                    Modifier.widthIn(max = 100.dp), style = MaterialTheme.typography.bodySmall)
            }
            Box(Modifier.size(40.dp).graphicsLayer { scaleX = pulse; scaleY = pulse }, contentAlignment = Alignment.Center) {
                if (!matched) CircularProgressIndicator(Modifier.fillMaxSize(), strokeWidth = 2.dp, color = AppAccent)
                Text("VS", fontFamily = AppNumericFont, fontWeight = FontWeight.Bold, color = AppAccent, fontSize = 18.sp)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(80.dp).graphicsLayer { rotationY = flip.value; cameraDistance = 14 * density }) {
                    if (revealOpponent) GameAvatar(opponentAvatar, opponentName, Modifier.fillMaxSize())
                    else Surface(shape = CircleShape, color = AppAccent.copy(alpha = glow), border = BorderStroke(1.dp, AppAccent.copy(alpha = .3f)), modifier = Modifier.fillMaxSize()) {
                        Box(contentAlignment = Alignment.Center) { Text("?", fontFamily = AppNumericFont, fontSize = 28.sp, color = AppAccent) }
                    }
                }
                if (selfName.isNotBlank()) SponsorNickname(
                    if (revealOpponent) opponentName else " ", revealOpponent && opponentSponsorHighlight,
                    Modifier.widthIn(max = 100.dp), style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        if (!matched) {
            Text("正在匹配对手", style = MaterialTheme.typography.headlineSmall)
            GameTimerLabel(seconds, chineseSeconds = true)
            GameCountdownBar(seconds.toFloat() / PUBLIC_MATCH_SECONDS, seconds)
        } else Box(Modifier.fillMaxWidth().height(82.dp), contentAlignment = Alignment.Center) {
            androidx.compose.animation.AnimatedVisibility(visible = success, enter = fadeIn(appTween(240)) + scaleIn(appSpring(), initialScale = .9f)) {
                val muted = AppTextMuted
                Text(androidx.compose.ui.text.buildAnnotatedString {
                    append("匹配成功\n")
                    pushStyle(androidx.compose.ui.text.SpanStyle(fontSize = 14.sp, color = muted, fontWeight = FontWeight.Normal))
                    append("即将开始...")
                    pop()
                }, color = AppAccent, fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
        if (matched) {
            val progress by animateFloatAsState(if (success) 1f else 0f, appTween(800), label = "match-success-progress")
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().height(3.dp), color = AppAccent.copy(alpha = .6f), trackColor = AppAccent.copy(alpha = .08f))
        }
       }
      }
    }
}

@Composable
internal fun LetterPuzzleTag(puzzle: MusicGamePuzzle, selected: Boolean, errorSequence: Long = 0, modifier: Modifier = Modifier, onSelect: () -> Unit) {
    var displayed by remember { mutableStateOf(puzzle) }
    val flip = remember { Animatable(0f) }
    val hit = remember { Animatable(0f) }
    val error = remember { Animatable(0f) }
    val shake = remember { Animatable(0f) }
    var handledError by rememberSaveable { mutableLongStateOf(0) }
    LaunchedEffect(errorSequence, puzzle.solved, puzzle.answer) {
        error.snapTo(0f)
        shake.snapTo(0f)
        if (errorSequence <= handledError || puzzle.answer != null) return@LaunchedEffect
        handledError = errorSequence
        coroutineScope {
            launch {
                error.animateTo(1f, appTween(85))
                delay(350)
                error.animateTo(0f, appTween(200))
            }
            launch {
                listOf(-1f, .85f, -.55f, .25f, 0f).forEach { shake.animateTo(it, appTween(45)) }
            }
        }
    }
    LaunchedEffect(puzzle.masked, puzzle.answer, puzzle.solved) {
        when {
            puzzle.solved && !displayed.solved -> {
                flip.snapTo(0f)
                hit.animateTo(1f, appTween(140))
                displayed = puzzle
                hit.animateTo(0f, appSpring())
            }
            (displayed.answer ?: displayed.masked) != (puzzle.answer ?: puzzle.masked) && !displayed.solved -> {
                flip.animateTo(90f, appTween(130, delayMillis = ((puzzle.slot - 1) * 18).coerceAtMost(144)))
                displayed = puzzle
                flip.snapTo(-90f)
                flip.animateTo(0f, appTween(180))
            }
            else -> displayed = puzzle
        }
    }
    val success = if (MaterialTheme.colorScheme.background.luminanceForGame() < .5f) Color(0xFF7AE0AE) else Color(0xFF19845E)
    val solved = displayed.solved
    val background by animateColorAsState(when {
        solved -> success.copy(alpha = .15f)
        selected -> MaterialTheme.colorScheme.primaryContainer
        else -> AppSurface
    }, appTween(220), label = "letter-hit-color")
    val errorAmount = if (solved) 0f else error.value
    Surface(onClick = onSelect, shape = RoundedCornerShape(16.dp), color = lerp(background, AppDanger.copy(alpha = .18f), errorAmount),
        border = BorderStroke(1.dp, if (selected && !solved) lerp(AppAccent.copy(alpha = .6f), AppDanger.copy(alpha = .65f), errorAmount) else Color.Transparent),
        modifier = modifier.fillMaxWidth().graphicsLayer {
            rotationX = flip.value; cameraDistance = 14 * density
            val fold = kotlin.math.abs(flip.value) / 90f
            scaleX = 1f + hit.value * .025f - fold * .015f
            scaleY = 1f + hit.value * .025f
            translationX = shake.value * 5.dp.toPx()
            translationY = -hit.value * 2.dp.toPx()
        }.semantics {
            contentDescription = "第 ${puzzle.slot} 首${if (puzzle.solved) "，已猜出" else "，点击选择"}"
            if (errorAmount > 0f) stateDescription = "答案错误"
        }) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(puzzle.slot.toString().padStart(2, '0'), color = if (selected && !solved) AppAccent else AppTextMuted, fontFamily = AppNumericFont, fontSize = 16.sp)
            Text(displayed.answer ?: displayed.masked, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                color = lerp(MaterialTheme.colorScheme.onSurface, AppDanger, errorAmount))
        }
    }
}

private fun Color.luminanceForGame(): Float = .2126f * red + .7152f * green + .0722f * blue
