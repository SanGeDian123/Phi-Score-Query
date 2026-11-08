package xyz.plcliangpicup.phigrosscore.ui

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import xyz.plcliangpicup.phigrosscore.data.*

internal val LocalMusicGames = staticCompositionLocalOf<MusicGameController?> { null }

internal data class MusicGameAnswerFeedback(
    val sequence: Long, val gameId: String, val round: Int,
    val slot: Int?, val answer: String, val correct: Boolean,
)

internal data class MusicGameUiState(
    val game: MusicGameStatus? = null, val busy: Boolean = false,
    val error: String? = null, val feedback: String? = null,
    val artwork: ByteArray? = null, val artworkLoading: Boolean = false,
    val artworkBitmap: android.graphics.Bitmap? = null,
    val leaderboard: MusicGameLeaderboard? = null, val boardLoading: Boolean = false, val boardError: String? = null,
    val serverOffsetMs: Long = 0,
    val answerFeedback: MusicGameAnswerFeedback? = null,
)

/** A ViewModel-owned session; requests serialize so an older poll cannot overwrite an answer. */
internal class MusicGameController(private val repository: AppRepository, private val scope: CoroutineScope) {
    private val mutable = MutableStateFlow(MusicGameUiState())
    val state = mutable.asStateFlow()
    private var operation: Job? = null
    private var polling = false
    private var artworkJob: Job? = null
    private var artworkReadyJob: Job? = null
    private var artworkKey: String? = null
    private val preparedArtwork=GuessArtworkSession()
    private var generation = 0L
    private var answerFeedbackSequence = 0L

    private var boardJob:Job?=null
    fun create(kind: String, mode: String, count:Int=10, maxPlayers:Int=8) = request { repository.createMusicGame(kind, mode, count, maxPlayers) }
    fun join(code:String)=request {repository.joinMusicGame(code)}
    fun loadBoard(kind:String,board:String,count:Int) {
        boardJob?.cancel()
        boardJob=scope.launch {
            mutable.update { it.copy(boardLoading=true,boardError=null,leaderboard=it.leaderboard?.takeIf { b -> b.kind==kind && b.board==board && (board!="time" || b.songCount==count) }) }
            try { val value=repository.musicGameLeaderboard(kind,board,count);mutable.update {it.copy(leaderboard=value,boardLoading=false)} }
            catch(e:CancellationException){throw e}
            catch(e:Exception){mutable.update {it.copy(boardLoading=false,boardError=e.message?:"排行榜加载失败")}}
        }
    }
    fun action(action: String, text: String = "", slot: Int? = null) {
        val id = mutable.value.game?.gameId ?: return
        request(submittedAnswer = text.takeIf { action == "answer" }, answerSlot = slot) {
            repository.musicGameAction(id, action, text, slot)
        }
    }
    fun refresh() {
        val id = mutable.value.game?.gameId ?: return
        request(poll = true) { repository.fetchMusicGame(id) }
    }
    private fun request(poll: Boolean = false, submittedAnswer: String? = null, answerSlot: Int? = null, call: suspend () -> MusicGameStatus) {
        if (operation?.isActive == true) {
            if (poll || !polling) return
            operation?.cancel()
        }
        polling = poll
        val epoch = generation
        operation = scope.launch {
            mutable.update { it.copy(busy = !poll, error = if (poll) it.error else null, feedback = if (poll) it.feedback else null) }
            try {
                val game = call()
                if (epoch != generation) return@launch
                val old = mutable.value.game
                val newRound = old?.gameId != game.gameId || old.round != game.round
                if (newRound) { artworkJob?.cancel(); artworkReadyJob?.cancel(); artworkKey = null;preparedArtwork.clear() }
                mutable.update { it.copy(game = game, busy = false, error = null,
                    artwork = if (newRound) null else it.artwork,
                    artworkBitmap = if(newRound)null else it.artworkBitmap,
                    feedback = if (poll) it.feedback else game.feedback,
                    answerFeedback = if (submittedAnswer != null && old?.gameId == game.gameId &&
                        (game.feedback?.startsWith("答对了") == true || game.feedback == "还没猜对，再试一次")) {
                        MusicGameAnswerFeedback(++answerFeedbackSequence, game.gameId,
                            old?.round ?: game.round, answerSlot, submittedAnswer, game.feedback?.startsWith("答对了") == true)
                    } else if (newRound) null else it.answerFeedback,
                    serverOffsetMs = game.serverNowEpochMs - System.currentTimeMillis()) }
                loadArtwork(game)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (epoch == generation && poll && e is ApiException && e.message.contains("对局不存在或已过期")) {
                    reset()
                    mutable.update { it.copy(error = "对局已过期，请重新开始") }
                    return@launch
                }
                if (epoch == generation) mutable.update { it.copy(busy = false,
                    error = (e as? ApiException)?.let { if (it.statusCode == 404) "此功能需要配套 Pre-0.9.8.1 服务端" else it.message }
                        ?: e.message ?: "连接失败，请重试") }
            }
        }
    }
    private fun loadArtwork(game: MusicGameStatus) {
        if (game.kind != "guess" || game.phase == "lobby" || game.phase == "waiting" || game.puzzles.isEmpty()) return
        val key = artworkRevision(game)
        if (key == artworkKey || artworkJob?.isActive == true) return
        val epoch = generation
        artworkJob = scope.launch {
            mutable.update { it.copy(artworkLoading = true) }
            try {
                val local=game.artworkSource?.let {preparedArtwork.render(game){repository.fetchMusicGameArtworkSource(game.gameId,game.round)}}
                val bytes=if(local==null)repository.fetchMusicGameArtwork(game.gameId) else null
                val current = mutable.value.game
                if (epoch == generation && current?.gameId == game.gameId && current.round == game.round && artworkRevision(current) == key) {
                    artworkKey = key
                    mutable.update { it.copy(artwork = bytes,artworkBitmap=local, artworkLoading = false) }
                } else if (epoch == generation) mutable.update { it.copy(artworkLoading = false) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (epoch == generation) mutable.update { it.copy(artworkLoading = false, error = "曲绘加载失败，请重试") } }
        }
    }
    private fun artworkRevision(game: MusicGameStatus) = "${game.gameId}/${game.round}/${game.stage}/${if (game.phase in setOf("loading", "playing")) "clue" else "answer"}"

    fun artworkPrepared(gameId: String, round: Int) {
        val game = mutable.value.game ?: return
        if (game.gameId != gameId || game.kind != "guess" || game.phase != "loading" || game.round != round || artworkReadyJob?.isActive == true) return
        val id = game.gameId
        val epoch = generation
        artworkReadyJob = scope.launch {
            while (generation == epoch && mutable.value.game?.let { it.gameId == id && it.round == round && it.phase == "loading" && !it.artworkReady } == true) {
                if (operation?.isActive != true || polling) action("artwork_ready", slot = round)
                delay(2_000)
            }
        }
    }
    fun artworkFailed(gameId: String, round: Int) {
        if (mutable.value.game?.let { it.gameId != gameId || it.round != round } != false) return
        artworkKey = null
        preparedArtwork.clear()
        mutable.update { it.copy(artwork = null,artworkBitmap=null, artworkLoading = false, error = "曲绘加载失败，请重试") }
    }

    // Returning to More keeps the room available; explicit leave waits for server acknowledgement.
    fun leave() {
        val id = mutable.value.game?.gameId ?: return
        if (operation?.isActive == true) {
            if (!polling) return
            operation?.cancel()
        }
        polling = false
        operation = scope.launch {
            mutable.update { it.copy(busy = true, error = null) }
            try { repository.musicGameAction(id, "leave"); reset() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { mutable.update { it.copy(busy = false, error = e.message ?: "退出失败，请重试") } }
        }
    }
    fun reset() {
        generation++; artworkJob?.cancel(); artworkReadyJob?.cancel(); artworkKey = null
        preparedArtwork.clear()
        mutable.value = MusicGameUiState()
    }
    fun closeSession() {
        operation?.cancel(); boardJob?.cancel(); reset()
    }
}
