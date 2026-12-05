package xyz.plcliangpicup.phigrosscore.data

import kotlinx.coroutines.delay
import java.io.IOException
import kotlin.math.abs

internal suspend fun fetchConsistentLeaderboard(
    snapshot: B30Snapshot,
    fetchTop: suspend () -> LeaderboardResponse,
    fetchMe: suspend () -> LeaderboardMe,
): LeaderboardSnapshot {
    repeat(3) { attempt ->
        val response = fetchTop()
        val me = fetchMe()
        val ownEntry = response.items.firstOrNull { it.rank == me.rank }
        val ownEntryExpected = me.rank in 1..response.items.size
        if (abs(me.score - snapshot.totalRks) < 0.0000001 &&
            response.total == me.total &&
            (!ownEntryExpected || ownEntry != null) &&
            (ownEntry == null || abs(ownEntry.score - me.score) < 0.0000001)
        ) {
            return LeaderboardSnapshot(
                response.items, me, snapshot.playerProfile, snapshot,
                nextCursor = response.nextCursor,
                hasMore = response.items.isNotEmpty() && response.items.size < minOf(response.total, PLAYER_LEADERBOARD_LIMIT),
            )
        }
        // 兼容旧后端的异步落盘，也重读 top/me 两次请求之间发生变化的榜单。
        if (attempt < 2) delay(200L * (attempt + 1))
    }
    throw IllegalStateException("排行榜与当前成绩尚未同步，请稍后刷新")
}

internal fun LeaderboardSnapshot.appendPage(page: LeaderboardResponse): LeaderboardSnapshot {
    val additional = page.items.take(PLAYER_LEADERBOARD_LIMIT - entries.size)
    if (additional.withIndex().any { (index, entry) -> entry.rank != entries.size + index + 1 }) {
        throw IOException("排行榜已更新，请刷新后重试")
    }
    val combined = entries + additional
    return copy(
        entries = combined,
        nextCursor = page.nextCursor,
        hasMore = additional.isNotEmpty() && combined.size < minOf(page.total, PLAYER_LEADERBOARD_LIMIT),
    )
}
