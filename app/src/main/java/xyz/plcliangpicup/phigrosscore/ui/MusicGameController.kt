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
    val defaultLetterCount: Int? = null,
    val scopes: List<MusicGameScope>? = null,
    val scopesLoading: Boolean = false,
    val scopesError: String? = null,
)

internal interface MusicGameConnection {
    val defaultLetterCount: Int? get() = null
    fun setDefaultLetterCount(count: Int) {}
    suspend fun createMusicGame(kind: String, mode: String, count: Int, maxPlayers: Int, scopes: List<String>): MusicGameStatus
    suspend fun fetchMusicGameScopes(): List<MusicGameScope> = emptyList()
    suspend fun joinMusicGame(code: String): MusicGameStatus
    suspend fun musicGameLeaderboard(kind: String, board: String, count: Int): MusicGameLeaderboard
    suspend fun fetchMusicGame(id: String): MusicGameStatus
    suspend fun musicGameAction(
        id: String, action: String, text: String = "", slot: Int? = null,
        expectedRound: Int? = null, expectedMatch: Int? = null, songCount: Int? = null,
    ): MusicGameStatus
    suspend fun fetchMusicGameArtwork(id: String, expectedMatch: Int): ByteArray
    suspend fun fetchMusicGameArtworkSource(id: String, round: Int, expectedMatch: Int): ByteArray
}

/** A ViewModel-owned session; requests serialize so an older poll cannot overwrite an answer. */
internal class MusicGameController(
    private val repository: MusicGameConnection, private val scope: CoroutineScope,
    private val preparedArtwork: GuessArtworkSession = GuessArtworkSession(),
) {
    constructor(repository: AppRepository, scope: CoroutineScope) : this(object : MusicGameConnection {
        override val defaultLetterCount: Int? get() = repository.defaultLetterCount
        override fun setDefaultLetterCount(count: Int) = repository.setDefaultLetterCount(count)
        override suspend fun createMusicGame(kind: String, mode: String, count: Int, maxPlayers: Int, scopes: List<String>) =
            repository.createMusicGame(kind, mode, count, maxPlayers, scopes)
        override suspend fun fetchMusicGameScopes() = repository.fetchMusicGameScopes()
        override suspend fun joinMusicGame(code: String) = repository.joinMusicGame(code)
        override suspend fun musicGameLeaderboard(kind: String, board: String, count: Int) = repository.musicGameLeaderboard(kind, board, count)
        override suspend fun fetchMusicGame(id: String) = repository.fetchMusicGame(id)
        override suspend fun musicGameAction(id: String, action: String, text: String, slot: Int?, expectedRound: Int?, expectedMatch: Int?, songCount: Int?) =
            repository.musicGameAction(id, action, text, slot, expectedRound, expectedMatch, songCount)
        override suspend fun fetchMusicGameArtwork(id: String, expectedMatch: Int) = repository.fetchMusicGameArtwork(id, expectedMatch)
        override suspend fun fetchMusicGameArtworkSource(id: String, round: Int, expectedMatch: Int) =
            repository.fetchMusicGameArtworkSource(id, round, expectedMatch)
    }, scope, repository.guessArtworkSession())
    private val mutable = MutableStateFlow(MusicGameUiState(defaultLetterCount = repository.defaultLetterCount))
    val state = mutable.asStateFlow()
    private var operation: Job? = null
    private var polling = false
    private var artworkJob: Job? = null
    private var artworkReadyJob: Job? = null
    private var artworkKey: String? = null
    private var generation = 0L
    private var requestSequence = 0L
    private var answerFeedbackSequence = 0L

    private var boardJob:Job?=null
    private var scopesJob: Job? = null

    fun create(kind: String, mode: String, count: Int = 10, maxPlayers: Int = 8, scopes: List<String> = emptyList()) =
        request { repository.createMusicGame(kind, mode, count, maxPlayers, scopes) }

    fun setDefaultLetterCount(count: Int) {
        if (count !in 1..20) return
        repository.setDefaultLetterCount(count)
        mutable.update { it.copy(defaultLetterCount = count) }
    }

    fun loadScopes() {
        if (scopesJob?.isActive == true) return
        scopesJob = scope.launch {
            mutable.update { it.copy(scopesLoading = true, scopesError = null) }
            try {
                val options = withTimeout(10_000) { repository.fetchMusicGameScopes() }
                mutable.update { it.copy(scopes = options) }
            } catch (_: TimeoutCancellationException) {
                mutable.update { it.copy(scopesError = "加载超时，请重试") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = if (e is ApiException &&
                    (e.statusCode == 404 || e.message.contains("对局不存在或已过期"))) "限定范围需要配套测试服"
                    else "加载选曲范围失败，请重试"
                mutable.update { it.copy(scopesError = message) }
            } finally {
                mutable.update { it.copy(scopesLoading = false) }
            }
        }
    }

    fun replay() {
        val game = mutable.value.game?.takeIf { it.phase == "finished" } ?: return
        val count = mutable.value.defaultLetterCount.takeIf { game.kind == "letter" }
        when (game.mode) {
            "room" -> request { repository.musicGameAction(game.gameId, "rematch",
                expectedMatch = game.matchNumber, songCount = count) }
            "single" -> create(game.kind, game.mode, count ?: game.songCount, game.maxPlayers, game.scopes)
        }
    }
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
        val game = mutable.value.game ?: return
        request(submittedAnswer = text.takeIf { action == "answer" }, answerSlot = slot, background = action == "artwork_ready") {
            repository.musicGameAction(game.gameId, action, text, slot, game.round, game.matchNumber)
        }
    }
    fun refresh() {
        val id = mutable.value.game?.gameId ?: return
        request(poll = true) { repository.fetchMusicGame(id) }
    }
    private fun request(poll: Boolean = false, submittedAnswer: String? = null, answerSlot: Int? = null, background: Boolean = false, call: suspend () -> MusicGameStatus) {
        if (operation?.isActive == true) {
            if (poll || !polling) return
            operation?.cancel()
        }
        polling = poll
        val epoch = generation
        val sequence = ++requestSequence
        operation = scope.launch {
            mutable.update { it.copy(busy = !poll && !background, error = if (poll) it.error else null, feedback = if (poll) it.feedback else null) }
            try {
                val game = withTimeout(10_000) {
                    try { call() }
                    catch (error: ApiException) {
                        val id = mutable.value.game?.gameId
                        if (error.statusCode != 409 || id == null) throw error
                        repository.fetchMusicGame(id)
                    }
                }
                if (epoch != generation || sequence != requestSequence) return@launch
                val old = mutable.value.game
                if (old?.gameId == game.gameId && old.revision > game.revision) return@launch
                val newRound = old?.matchKey != game.matchKey || old.round != game.round
                if (newRound) { artworkJob?.cancel(); artworkReadyJob?.cancel(); artworkKey = null;preparedArtwork.clear() }
                if (game.phase != "loading") artworkReadyJob?.cancel()
                mutable.update { it.copy(game = game, busy = false, error = null,
                    artwork = if (newRound) null else it.artwork,
                    artworkBitmap = if(newRound)null else it.artworkBitmap,
                    feedback = if (poll) it.feedback else game.feedback,
                    artworkLoading = !newRound && it.artworkLoading,
                    answerFeedback = if (submittedAnswer != null && old?.matchKey == game.matchKey &&
                        (game.feedback?.startsWith("答对了") == true || game.feedback == "还没猜对，再试一次")) {
                        MusicGameAnswerFeedback(++answerFeedbackSequence, game.matchKey,
                            old?.round ?: game.round, answerSlot, submittedAnswer, game.feedback?.startsWith("答对了") == true)
                    } else if (newRound) null else it.answerFeedback,
                    serverOffsetMs = game.serverNowEpochMs - System.currentTimeMillis()) }
                loadArtwork(game)
            } catch (e: TimeoutCancellationException) {
                if (epoch == generation && sequence == requestSequence) mutable.update { it.copy(error = "连接超时，请重试") }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (recoverUnavailableGame(e, epoch)) return@launch
                if (epoch == generation) mutable.update { it.copy(busy = false,
                    error = (e as? ApiException)?.let { if (it.statusCode == 404) "此功能需要配套 Pre-0.9.8.1 服务端" else it.message }
                        ?: e.message ?: "连接失败，请重试") }
            } finally {
                if (epoch == generation && sequence == requestSequence) mutable.update { it.copy(busy = false) }
            }
        }
    }
    private fun recoverUnavailableGame(error: Exception, epoch: Long, checkMembership: Boolean = true): Boolean {
        if (epoch != generation || error !is ApiException) return false
        val expired = error.message.contains("对局不存在或已过期") || error.message.contains("对局已过期")
        val left = checkMembership && error.statusCode == 403 && error.message.contains("你不在这个房间中")
        if (!expired && !left) return false
        reset()
        if (expired) mutable.update { it.copy(error = "对局已结束或过期，请重新开始") }
        return true
    }
    private fun loadArtwork(game: MusicGameStatus) {
        if (game.kind != "guess" || game.phase == "lobby" || game.phase == "waiting" || game.puzzles.isEmpty()) return
        val key = artworkRevision(game)
        if (key == artworkKey || artworkJob?.isActive == true) return
        val epoch = generation
        artworkJob = scope.launch {
            mutable.update { it.copy(artworkLoading = true) }
            try {
                val local = game.artworkSource?.let {
                    preparedArtwork.render(game) { repository.fetchMusicGameArtworkSource(game.gameId, game.round, game.matchNumber) }
                }
                val bytes = if (local == null) repository.fetchMusicGameArtwork(game.gameId, game.matchNumber) else null
                val current = mutable.value.game
                if (epoch == generation && current?.matchKey == game.matchKey && current.round == game.round && artworkRevision(current) == key) {
                    artworkKey = key
                    mutable.update { it.copy(artwork = bytes,artworkBitmap=local, artworkLoading = false) }
                } else if (epoch == generation) mutable.update { it.copy(artworkLoading = false) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (!recoverUnavailableGame(e, epoch, checkMembership = false) && epoch == generation) mutable.update { it.copy(artworkLoading = false, error = "曲绘加载失败，请重试") } }
        }
    }
    private fun artworkRevision(game: MusicGameStatus) = "${game.matchKey}/${game.round}/${game.stage}/${if (game.phase in setOf("loading", "playing")) "clue" else "answer"}"

    fun artworkPrepared(matchKey: String, round: Int) {
        val game = mutable.value.game ?: return
        if (game.matchKey != matchKey || game.kind != "guess" || game.phase != "loading" || game.round != round || artworkReadyJob?.isActive == true) return
        val epoch = generation
        artworkReadyJob = scope.launch {
            while (generation == epoch && mutable.value.game?.let { it.matchKey == matchKey && it.round == round && it.phase == "loading" && !it.artworkReady } == true) {
                if (operation?.isActive != true || polling) action("artwork_ready", slot = round)
                delay(2_000)
            }
        }
    }
    fun artworkFailed(matchKey: String, round: Int) {
        if (mutable.value.game?.let { it.matchKey != matchKey || it.round != round } != false) return
        artworkKey = null
        preparedArtwork.clear()
        mutable.update { it.copy(artwork = null,artworkBitmap=null, artworkLoading = false, error = "曲绘加载失败，请重试") }
    }

    fun leave() {
        val game = mutable.value.game ?: return
        if (mutable.value.busy) return
        operation?.cancel()
        polling = false
        val epoch = generation
        val sequence = ++requestSequence
        operation = scope.launch {
            mutable.update { it.copy(busy = true, error = null) }
            try {
                val response = withTimeout(10_000) { repository.musicGameAction(game.gameId, "leave") }
                if (epoch != generation) return@launch
                val result = response.takeIf {
                    game.phase in setOf("loading", "playing", "round_result") && it.phase == "finished"
                }
                // Rematch support belongs to the room. A player who left can only view this result.
                clearGame(result?.copy(rematchEnabled = false))
            }
            catch (e: TimeoutCancellationException) { if (epoch == generation) mutable.update { it.copy(error = "连接超时，请重试") } }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (!recoverUnavailableGame(e, epoch) && epoch == generation) mutable.update { it.copy(busy = false, error = e.message ?: "退出失败，请重试") } }
            finally { if (epoch == generation && sequence == requestSequence) mutable.update { it.copy(busy = false) } }
        }
    }
    fun reset() = clearGame(null)

    private fun clearGame(result: MusicGameStatus?) {
        generation++; requestSequence++; operation?.cancel(); operation = null; polling = false
        artworkJob?.cancel(); artworkReadyJob?.cancel(); artworkKey = null
        preparedArtwork.clear()
        mutable.update { MusicGameUiState(game = result, defaultLetterCount = it.defaultLetterCount,
            scopes = it.scopes, scopesLoading = it.scopesLoading, scopesError = it.scopesError) }
    }
    fun closeSession() {
        operation?.cancel(); boardJob?.cancel(); scopesJob?.cancel(); reset()
    }
}
