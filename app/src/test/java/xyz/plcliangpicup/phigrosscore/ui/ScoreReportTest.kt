package xyz.plcliangpicup.phigrosscore.ui

import org.junit.Assert.*
import org.junit.Test
import xyz.plcliangpicup.phigrosscore.data.LeaderboardEntry

class ScoreReportTest {
    private val entry = LeaderboardEntry(17, nickname = "N\nX", user = "abc***", score = 16.45591, updatedAt = "12:00")

    @Test fun snapshotAndRetry() {
        val draft = entry.reportDraft("a", ScoreReason.RKS, "  昨天  ")
        assertEquals(draft, entry.reportDraft("a", ScoreReason.RKS, "昨天"))
        listOf("abc***", "N X", "#17", "16.4559", "12:00", "昨天").forEach { assertTrue(draft.body.contains(it)) }
        assertTrue(draft.title.startsWith("【排行榜举报】"))
    }

    @Test fun challengeUsesDisplayedGrade() {
        val player = entry.copy(challengeModeRank = 545)
        val draft = player.reportDraft("c", ScoreReason.CHALLENGE, "")
        assertTrue(draft.title.endsWith("课题模式成绩异常"))
        assertTrue(draft.body.contains("课题模式：彩45"))
        assertFalse(player.reportDraft("d", ScoreReason.RKS, "").body.contains("课题模式"))
        assertTrue(entry.reportDraft("e", ScoreReason.CHALLENGE, "").body.contains("榜单未显示"))
    }

    @Test fun invalidReports() {
        assertTrue(runCatching { entry.reportDraft("b", ScoreReason.OTHER, " ") }.isFailure)
        assertTrue(runCatching { entry.reportDraft("b", ScoreReason.CHALLENGE, "a".repeat(501)) }.isFailure)
        assertTrue(runCatching { entry.copy(user = "").reportDraft("b", ScoreReason.RKS, "") }.isFailure)
    }
}
