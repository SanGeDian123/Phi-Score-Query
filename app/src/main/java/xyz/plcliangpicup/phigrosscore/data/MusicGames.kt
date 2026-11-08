package xyz.plcliangpicup.phigrosscore.data

import kotlinx.serialization.Serializable

@Serializable
data class MusicGamePlayer(
    val seat: Int = 0, val nickname: String = "", val score: Int = 0,
    val isMe: Boolean = false, val isHost: Boolean = false, val active: Boolean = true,
    val avatar: String? = null,
)

@Serializable
data class MusicGamePuzzle(
    val slot: Int = 1, val masked: String = "", val solved: Boolean = false,
    val answer: String? = null, val solvedBy: String? = null,
)

@Serializable
data class MusicGameArtworkSource(val round:Int,val cropX:Float,val cropY:Float)

@Serializable
data class MusicGameStatus(
    val gameId: String = "", val kind: String = "letter", val mode: String = "single",
    val phase: String = "playing", val isHost: Boolean = true,
    val players: List<MusicGamePlayer> = emptyList(), val puzzles: List<MusicGamePuzzle> = emptyList(),
    val opened: List<String> = emptyList(), val round: Int = 1, val totalRounds: Int = 1,
    val deadlineAtEpochMs: Long? = null, val serverNowEpochMs: Long = 0,
    val stage: Int = 0, val revision: Long = 0, val finishReason: String? = null, val feedback: String? = null,
    val roomCode: String? = null, val songCount: Int = 10, val maxPlayers: Int = 8,
    val myRoundReady: Boolean = false, val opponentRoundReady: Boolean = false,
    val artworkReady: Boolean = false,
    val artworkSource: MusicGameArtworkSource? = null,
)

@Serializable data class MusicGameRank(val rank:Int=0,val nickname:String="",val value:Long=0,val isMe:Boolean=false)
@Serializable data class MusicGameLeaderboard(val kind:String="letter",val board:String="wins",val songCount:Int=10,val items:List<MusicGameRank> = emptyList(),val myValue:Long?=null)
