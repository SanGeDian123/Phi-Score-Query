package xyz.plcliangpicup.phigrosscore.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import xyz.plcliangpicup.phigrosscore.data.*

@OptIn(ExperimentalCoroutinesApi::class)
class MusicGameControllerTest {
    private class Connection : MusicGameConnection {
        var game = MusicGameStatus(gameId = "game", kind = "guess", mode = "room", revision = 1)
        var action: suspend () -> MusicGameStatus = { game }
        var fetch: suspend () -> MusicGameStatus = { game }
        var expectedRound: Int? = null
        var expectedMatch: Int? = null
        var actionName: String? = null
        var actionSongCount: Int? = null
        var createdSongCount: Int? = null
        override var defaultLetterCount: Int? = null
        override fun setDefaultLetterCount(count: Int) { defaultLetterCount = count }
        override suspend fun createMusicGame(kind: String, mode: String, count: Int, maxPlayers: Int, scopes: List<String>): MusicGameStatus {
            createdSongCount = count
            return game
        }
        override suspend fun joinMusicGame(code: String) = game
        override suspend fun fetchMusicGame(id: String) = fetch()
        override suspend fun musicGameAction(id: String, action: String, text: String, slot: Int?, expectedRound: Int?, expectedMatch: Int?, songCount: Int?): MusicGameStatus {
            actionName = action
            this.expectedRound = expectedRound
            this.expectedMatch = expectedMatch
            actionSongCount = songCount
            return this.action()
        }
        override suspend fun musicGameLeaderboard(kind: String, board: String, count: Int) = MusicGameLeaderboard()
        override suspend fun fetchMusicGameArtwork(id: String, expectedMatch: Int): ByteArray = error("No artwork in fixture")
        override suspend fun fetchMusicGameArtworkSource(id: String, round: Int, expectedMatch: Int): ByteArray = error("No artwork in fixture")
    }

    @Test fun savedLetterCountIsUsedWhenReplayingAndReloadedAfterReset() = runTest {
        val connection = Connection().apply { game = game.copy(kind = "letter", mode = "single", phase = "finished") }
        val controller = MusicGameController(connection, this)
        controller.setDefaultLetterCount(14)
        controller.create("letter", "single", 5); runCurrent()
        assertEquals(5, connection.createdSongCount)
        controller.replay(); runCurrent()
        assertEquals(14, connection.createdSongCount)
        controller.reset()
        assertEquals(14, controller.state.value.defaultLetterCount)
        assertEquals(14, MusicGameController(connection, this).state.value.defaultLetterCount)
    }

    @Test fun sameRoomRematchUsesSavedCountAndRejectsLateSnapshots() = runTest {
        val connection = Connection().apply {
            defaultLetterCount = 7
            game = game.copy(kind = "letter", phase = "finished", rematchEnabled = true, revision = 4)
        }
        val controller = MusicGameController(connection, this)
        controller.join("123456"); runCurrent()
        val next = connection.game.copy(matchNumber = 2, phase = "playing", revision = 5)
        connection.action = { next }
        controller.replay(); runCurrent()
        assertEquals(1, connection.expectedMatch)
        assertEquals(7, connection.actionSongCount)
        assertEquals(next, controller.state.value.game)
        controller.refresh(); runCurrent()
        assertEquals(next, controller.state.value.game)
    }

    @Test fun stalledAnswerUnlocksAndAnotherAnswerCanBeSubmitted() = runTest {
        val connection = Connection()
        val controller = MusicGameController(connection, this)
        controller.create("guess", "room"); runCurrent()
        connection.action = { awaitCancellation() }
        controller.action("answer", "Reimei"); runCurrent()
        assertTrue(controller.state.value.busy)
        advanceTimeBy(10_001); runCurrent()
        assertFalse(controller.state.value.busy)
        assertEquals("连接超时，请重试", controller.state.value.error)
        connection.action = { connection.game.copy(phase = "round_result", revision = 2) }
        controller.action("answer", "Reimei"); runCurrent()
        assertEquals("round_result", controller.state.value.game?.phase)
        assertNull(controller.state.value.error)
        assertEquals(1, connection.expectedRound)
    }

    @Test fun simultaneousAnswerConflictImmediatelyLoadsAuthoritativeResult() = runTest {
        val connection = Connection()
        val controller = MusicGameController(connection, this)
        controller.create("guess", "room"); runCurrent()
        connection.action = { throw ApiException(409, "当前状态无法执行此操作") }
        connection.fetch = { connection.game.copy(phase = "round_result", revision = 3) }
        controller.action("answer", "Reimei"); runCurrent()
        assertEquals("round_result", controller.state.value.game?.phase)
        assertFalse(controller.state.value.busy)
        assertNull(controller.state.value.error)
        assertNull(controller.state.value.answerFeedback)
        // A late/older snapshot must not put the UI back into the answer phase.
        connection.fetch = { connection.game }
        controller.refresh(); runCurrent()
        assertEquals(3L, controller.state.value.game?.revision)
    }

    @Test fun cancellingPollDoesNotUnlockTheAnswerThatReplacedIt() = runTest {
        val connection = Connection()
        val controller = MusicGameController(connection, this)
        controller.create("guess", "room"); runCurrent()
        connection.fetch = { awaitCancellation() }
        controller.refresh(); runCurrent()
        val response = CompletableDeferred<MusicGameStatus>()
        connection.action = { response.await() }
        controller.action("answer", "Reimei"); runCurrent()
        assertTrue(controller.state.value.busy)
        response.complete(connection.game.copy(revision = 2)); runCurrent()
        assertFalse(controller.state.value.busy)
        assertEquals(2L, controller.state.value.game?.revision)
    }

    @Test fun resetCancelsPendingOperationAndAllowsImmediateNewGame() = runTest {
        val connection = Connection()
        val controller = MusicGameController(connection, this)
        controller.create("guess", "room"); runCurrent()
        connection.action = { awaitCancellation() }
        controller.action("answer", "Reimei"); runCurrent()
        controller.reset()
        connection.game = connection.game.copy(gameId = "new-game")
        controller.create("guess", "room"); runCurrent()
        assertEquals("new-game", controller.state.value.game?.gameId)
        assertFalse(controller.state.value.busy)
        assertNull(controller.state.value.error)
    }

    @Test fun leaveShowsTheServerResultAndClosingItClearsThePreviousGame() = runTest {
        val connection = Connection().apply { game = game.copy(mode = "single", phase = "round_result") }
        val controller = MusicGameController(connection, this)
        controller.create("guess", "single"); runCurrent()
        connection.fetch = { awaitCancellation() }
        controller.refresh(); runCurrent()
        val result = connection.game.copy(phase = "finished", finishReason = "player_left", revision = 2)
        connection.action = { result }

        controller.leave(); runCurrent()

        assertEquals("leave", connection.actionName)
        assertEquals(result, controller.state.value.game)
        assertFalse(controller.state.value.busy)
        assertNull(controller.state.value.error)
        controller.reset()
        assertNull(controller.state.value.game)
    }

    @Test fun leaveClearsLocalGameWhenOtherRoomPlayersKeepPlaying() = runTest {
        val connection = Connection()
        val controller = MusicGameController(connection, this)
        controller.create("guess", "room"); runCurrent()
        connection.action = { connection.game.copy(revision = 2) }

        controller.leave(); runCurrent()

        assertEquals("leave", connection.actionName)
        assertNull(controller.state.value.game)
        assertFalse(controller.state.value.busy)
    }

    @Test fun artworkAcknowledgementDoesNotDisableControlsAndHasABoundedWait() = runTest {
        val connection = Connection().apply { game = game.copy(phase = "loading") }
        val controller = MusicGameController(connection, this)
        controller.create("guess", "room"); runCurrent()
        connection.action = { awaitCancellation() }
        controller.action("artwork_ready", slot = 1); runCurrent()
        assertFalse(controller.state.value.busy)
        advanceTimeBy(10_001); runCurrent()
        assertFalse(controller.state.value.busy)
        assertEquals("连接超时，请重试", controller.state.value.error)
    }
}
