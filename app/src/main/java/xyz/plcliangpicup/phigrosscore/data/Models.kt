package xyz.plcliangpicup.phigrosscore.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class AppUpdateManifest(
    val versionCode: Int,
    val versionName: String,
    val publishedAt: String? = null,
    val apkUrl: String,
    val sha256: String,
    val sizeBytes: Long? = null,
    val mandatory: Boolean = false,
    val changelog: List<String> = emptyList(),
)

internal fun AppUpdateManifest.isNewerThan(currentVersionCode: Int): Boolean =
    versionCode > currentVersionCode

@Serializable
data class AppAnnouncement(
    val id: String,
    val title: String,
    val body: String,
    val publishedAt: String? = null,
)

@Serializable
data class AppAnnouncementFeed(
    val items: List<AppAnnouncement> = emptyList(),
)

@Serializable
data class AppSponsors(val names: List<String>)

internal fun AppAnnouncement.isDisplayable(): Boolean =
    id.isNotBlank() &&
        title.isNotBlank() &&
        body.isNotBlank() &&
        id.length <= 128 &&
        title.length <= 120 &&
        body.length <= 8_000

internal fun AppAnnouncement.isDisplayableAfter(lastSeenId: String?): Boolean =
    id != lastSeenId && isDisplayable()

internal fun AppAnnouncementFeed.displayableItems(): List<AppAnnouncement> =
    items.filter(AppAnnouncement::isDisplayable).distinctBy(AppAnnouncement::id)

enum class B30ImageStyle(val preferenceValue: String, internal val serverTemplate: String?) {
    CLASSIC("classic", null),
    MINIMAL("minimal", "minimal"),
    PHI_PLUGIN("phi-plugin", "phi-plugin"),
    NOISE_DOMAIN("noise-domain", "phi-plugin"),
    LEGACY("legacy", "phi-plugin");

    val b30Only get() = this == NOISE_DOMAIN || this == LEGACY
    internal fun b30Template(rewind: Boolean): String? = when {
        rewind -> serverTemplate
        this == NOISE_DOMAIN -> "noise-domain"
        this == LEGACY -> "legacy-b30"
        else -> serverTemplate
    }

    companion object {
        fun fromPreference(value: String?): B30ImageStyle =
            entries.firstOrNull { it.preferenceValue == value } ?: CLASSIC
    }
}

const val MAX_BEST_N_IMAGE_COUNT = 200

internal fun requireBestNImageCount(n: Int) {
    require(n in 1..MAX_BEST_N_IMAGE_COUNT) { "N 必须在 1–$MAX_BEST_N_IMAGE_COUNT 之间" }
}

enum class RankingImageKind {
    B30,
    P30,
}

data class CustomRankingImageScore(
    val songId: String,
    val difficulty: String,
    val score: Int?,
    val accuracy: Double,
    val isFullCombo: Boolean? = null,
)

enum class SongScoreImageStyle(val preferenceValue: String) {
    DEFAULT("default"),
    LEGACY("legacy");

    companion object {
        fun fromPreference(value: String?): SongScoreImageStyle =
            entries.firstOrNull { it.preferenceValue == value } ?: DEFAULT
    }
}

@Serializable
data class SessionExchangeResponse(
    val accessToken: String,
    val expiresIn: Long,
    val tokenType: String,
)

@Serializable
data class QrCodeCreateResponse(
    val qrId: String,
    val verificationUrl: String,
    val qrcodeBase64: String,
)

@Serializable
data class QrCodeStatusResponse(
    val status: String,
    val sessionToken: String? = null,
    val errorCode: String? = null,
    val message: String? = null,
    val retryAfter: Long? = null,
)

@Serializable
data class SaveAndRksResponse(
    val save: ParsedSave,
    val rks: PlayerRks,
    val unknownSongIds: List<String> = emptyList(),
    val gradeCounts: Map<String, GradeCounts> = emptyMap(),
    val playerNickname: String? = null,
)

@Serializable
data class SongSearchPage(
    val items: List<RemoteSongInfo> = emptyList(),
    val total: Int = 0,
    val hasMore: Boolean = false,
)

@Serializable
data class RemoteSongInfo(
    val id: String,
    val name: String,
    val composer: String = "",
    val illustrator: String = "",
    val chartConstants: RemoteChartConstants = RemoteChartConstants(),
)

@Serializable
data class RemoteChartConstants(
    val ez: Double? = null,
    val hd: Double? = null,
    @SerialName("in") val inLevel: Double? = null,
    val at: Double? = null,
)

@Serializable
data class RemoteSongCatalog(
    val version: String,
    val items: List<RemoteSongInfo> = emptyList(),
)

@Serializable
data class ChartAchievementRate(
    val grade: String,
    val count: Int = 0,
    val rate: Double = 0.0,
)

@Serializable
data class ChartAchievementResponse(
    val songId: String,
    val songName: String,
    val difficulty: String,
    val total: Int = 0,
    val rates: List<ChartAchievementRate> = emptyList(),
    val mine: MyChartAchievement? = null,
)

@Serializable
data class MyChartAchievement(
    val score: Int,
    val grade: String,
    val exceededCount: Int = 0,
    val exceededRate: Double = 0.0,
    val topRate: Double = 0.0,
)

@Serializable
data class ParsedSave(
    @SerialName("game_record") val gameRecord: Map<String, List<DifficultyRecord>>,
    val user: PlayerSaveUser? = null,
    val summaryParsed: PlayerSummary? = null,
    @SerialName("updatedAt") val updatedAt: String? = null,
    @SerialName("game_progress") val gameProgress: PlayerGameProgress? = null,
)

@Serializable
data class PlayerGameProgress(
    @SerialName("challenge_mode_rank") val challengeModeRank: Int? = null,
    val money: List<Int>? = null,
)

@Serializable
data class PlayerSaveUser(
    val avatar: String = "",
    val background: String = "",
    @SerialName("self_intro") val selfIntro: String = "",
)

@Serializable
data class PlayerSummary(
    @SerialName("challenge_mode_rank") val challengeModeRank: Int = 0,
    @SerialName("ranking_score") val rankingScore: Double = 0.0,
    val avatar: String = "",
)

@Serializable
data class DifficultyRecord(
    val difficulty: String,
    val score: Int,
    val accuracy: Double,
    @SerialName("is_full_combo") val isFullCombo: Boolean,
    @SerialName("chart_constant") val chartConstant: Double? = null,
    @SerialName("push_acc") val pushAcc: Double? = null,
    @SerialName("push_acc_hint") val pushAccHint: JsonElement? = null,
)

@Serializable
data class PlayerRks(
    val totalRks: Double,
    val b30Charts: List<RankedChart>,
)

@Serializable
data class RankedChart(
    val songId: String,
    val difficulty: String,
    val rks: Double,
)

@Serializable
data class GradeCounts(
    @SerialName("C") val clear: Int = 0,
    @SerialName("FC") val fullCombo: Int = 0,
    @SerialName("P") val phi: Int = 0,
)

@Serializable
data class B30Snapshot(
    val totalRks: Double,
    val items: List<B30Item>,
    val gradeCounts: Map<String, GradeCounts>,
    val saveUpdatedAt: String? = null,
    val cachedAtEpochMs: Long,
    val scoreRecords: List<ScoreSnapshotEntry> = emptyList(),
    val updatedScores: List<ScoreSnapshotEntry> = emptyList(),
    val hasUpdateComparison: Boolean = false,
    val unknownSongIds: List<String> = emptyList(),
    val playerProfile: PlayerProfile? = null,
    val playerData: String? = null,
)

internal fun formatPlayerData(money: List<Int>?): String? = money?.take(4)
    ?.mapIndexedNotNull { index, amount -> if (amount > 0) "$amount ${listOf("KB", "MB", "GB", "TB")[index]}" else null }
    ?.reversed()?.takeIf { it.isNotEmpty() }?.joinToString(" ")

@Serializable
data class PlayerProfile(
    val nickname: String = "Phigros Player",
    val avatar: String = "",
    val challengeModeRank: Int = 0,
)

@Serializable
data class ScoreSnapshotEntry(
    val songId: String,
    val songName: String,
    val difficulty: String,
    val score: Int,
    val accuracy: Double,
    val rks: Double,
    val isFullCombo: Boolean,
    val chartConstant: Double? = null,
    val pushAcc: Double? = null,
    val pushAccHint: String? = null,
    val previousScore: Int? = null,
    val previousAccuracy: Double? = null,
    val scoreChanged: Boolean = false,
    val accuracyChanged: Boolean = false,
    val fullComboChanged: Boolean = false,
)

@Serializable
data class B30Item(
    val position: Int,
    val section: String,
    val songId: String,
    val songName: String,
    val composer: String = "",
    val difficulty: String,
    val chartConstant: Double? = null,
    val score: Int = 0,
    val accuracy: Double = 0.0,
    val rks: Double,
    val isFullCombo: Boolean = false,
    val pushAcc: Double? = null,
    val pushAccHint: String? = null,
)

@Serializable
data class RksGuessClue(
    val slot: String,
    val songId: String,
    val songName: String,
    val difficulty: String,
    val score: Int,
    val accuracy: Double,
    val chartConstant: Double? = null,
    val rks: Double,
)

@Serializable
data class RksGuessClueGroup(
    val round: Int,
    val clues: List<RksGuessClue> = emptyList(),
)

@Serializable
data class RksGuessRoundResult(
    val round: Int,
    val myAnswer: Double? = null,
    val opponentAnswer: Double? = null,
    val myElapsedMs: Long? = null,
    val opponentElapsedMs: Long? = null,
    val outcome: String,
    val resolution: String,
)

@Serializable
data class RksGuessStatus(
    val gameId: String,
    val mode: String,
    val status: String,
    val role: String,
    val myNickname: String,
    val opponentReady: Boolean,
    val myRoundReady: Boolean = false,
    val opponentRoundReady: Boolean = false,
    val round: Int,
    val totalRounds: Int,
    val deadlineAtEpochMs: Long? = null,
    val clues: List<RksGuessClue> = emptyList(),
    val clueHistory: List<RksGuessClueGroup> = emptyList(),
    val myAnswer: Double? = null,
    val opponentAnswer: Double? = null,
    val opponentSubmitted: Boolean = false,
    val myScore: Int = 0,
    val opponentScore: Int = 0,
    val lastRound: RksGuessRoundResult? = null,
    val winner: String? = null,
    val finishReason: String? = null,
    val myRks: Double? = null,
    val opponentRks: Double? = null,
    val targetRks: Double? = null,
    val myAvatar: String? = null,
    val opponentAvatar: String? = null,
)

data class SongInfo(
    val id: String,
    val name: String,
    val composer: String,
    val illustrator: String,
    val chartConstants: Map<String, Double> = emptyMap(),
    val chapter: String = "",
    val charts: List<SongChartInfo> = emptyList(),
    val release: SongReleaseInfo? = null,
)

data class SongReleaseInfo(
    val version: String,
    val addedCharts: Map<String, String> = emptyMap(),
)

data class SongChartInfo(
    val difficulty: String,
    val chartConstant: Double? = null,
    val noteCount: Int? = null,
    val charter: String = "",
)

data class ConstantTableEntry(
    val song: SongInfo,
    val chart: SongChartInfo,
)

data class SongScoreResult(
    val songId: String,
    val songName: String,
    val composer: String,
    val illustrator: String,
    val chapter: String = "",
    val charts: List<SongChartInfo> = emptyList(),
    val records: List<SongDifficultyScore>,
    val release: SongReleaseInfo? = null,
)

internal const val PLAYER_LEADERBOARD_LIMIT = 5_000
internal const val PLAYER_LEADERBOARD_FIRST_PAGE_SIZE = 100

@Serializable
data class LeaderboardResponse(
    val items: List<LeaderboardEntry> = emptyList(),
    val total: Int = 0,
    val nextCursor: String? = null,
)

@Serializable
data class LeaderboardEntry(
    val rank: Int,
    val alias: String? = null,
    val nickname: String? = null,
    val user: String = "",
    val avatar: String? = null,
    val challengeModeRank: Int? = null,
    val score: Double,
    val updatedAt: String = "",
    val sponsorHighlight: Boolean = false,
)

@Serializable
data class LeaderboardMe(
    val rank: Int = 0,
    val score: Double = 0.0,
    val total: Int = 0,
    val percentile: Double = 0.0,
    val sponsorHighlight: Boolean = false,
)

@Serializable
data class SponsorSettings(val isSponsor: Boolean = false, val showGoldNickname: Boolean = false)

data class LeaderboardSnapshot(
    val entries: List<LeaderboardEntry>,
    val me: LeaderboardMe,
    val playerProfile: PlayerProfile?,
    val scoreSnapshot: B30Snapshot,
    val nextCursor: String? = null,
    val hasMore: Boolean = false,
)

data class SongDifficultyScore(
    val difficulty: String,
    val score: Int,
    val accuracy: Double,
    val isFullCombo: Boolean,
    val chartConstant: Double?,
    val rankingScore: Double,
    val pushAcc: Double?,
    val pushAccHint: String?,
)

@Serializable
data class ProblemDetails(
    val title: String? = null,
    val detail: String? = null,
    val message: String? = null,
    val code: String? = null,
    val status: Int? = null,
)

class ApiException(
    val statusCode: Int,
    override val message: String,
) : Exception(message)

sealed interface LoginProgress {
    data object Idle : LoginProgress
    data object Exchanging : LoginProgress
    data object CreatingQr : LoginProgress
    data class WaitingForScan(
        val qrId: String,
        val qrSvg: ByteArray,
        val verificationUrl: String,
        val status: String,
    ) : LoginProgress
    data class Failed(val message: String) : LoginProgress
}
