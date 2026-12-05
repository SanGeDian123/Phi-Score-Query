package xyz.plcliangpicup.phigrosscore.data

import kotlin.random.Random
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class BanPickTest {
    private val pool = (0..19).map { BpChart("song$it", "Song $it", if (it<4) "AT" else "IN", 14.5, "3.2.0") }

    @Test fun releaseRangeUsesTheAdditionalChartVersion() {
        val song = SongInfo(id = "Credits.Frums", name = "Credits", composer = "Frums", illustrator = "", chartConstants = emptyMap(),
            release = SongReleaseInfo("1.0.0", mapOf("AT" to "3.10.0")))
        fun chart(level: String) = ConstantTableEntry(song, SongChartInfo(level, 15.0, null, "")).bpChart()!!
        val scope = BpRules(minVersion = "3.9.0", maxVersion = "3.10.0")
        assertTrue(scope.accepts(chart("AT")))
        assertFalse(scope.accepts(chart("IN")))
        assertFalse(scope.accepts(chart("AT").copy(version = null)))
    }

    @Test fun sampledPoolAndRandomPicksRespectRestrictedScopeAndSurviveResume() {
        val r = BpRules(players=3, bans=0, picks=2, randomCount=3, randomLevels=listOf("AT"), sample=9)
        var room = r.start(pool, Random(42))
        assertEquals(9, room.charts!!.distinct().size)
        for (seat in listOf(1,1,2,2,3,3)) {
            assertEquals("pick",room.phase)
            room = room.localMove(seat, room.availableSlots().first())
            if (room.moves.size == 2) assertFalse(room.canAct(1))
            room = Json.decodeFromString(Json.encodeToString(room))
        }
        assertEquals("confirm", room.phase)
        assertEquals(9, room.moves.distinctBy { it.slot }.size)
        assertEquals(3,room.moves.count { it.kind=="random" && room.charts!![it.slot].level=="AT" })
        for (seat in 1..3) room = room.localMove(seat,null)
        assertEquals("done",room.phase)
    }

    @Test fun reverseOrderAndBanOnlyGamesHonorCustomQuotas() {
        var room = BpRules(bans=3, picks=1, pickFirst=true, confirm=false).start(pool)
        for (i in 0..7) {
            assertEquals(if (i < 2) "pick" else "ban",room.phase)
            room = room.localMove(1+i%2,i)
        }
        assertEquals("done",room.phase)
        assertEquals(6,room.moves.count { it.kind=="ban" })
        val banOnly = BpRules(bans=1,picks=0,pickFirst=true,confirm=false).start(pool)
        assertEquals("done",banOnly.localMove(1,0).localMove(2,1).phase)
        assertNotNull(BpRules(bans=0,picks=0).problem(pool))
        assertNotNull(BpRules(randomCount=5,randomLevels=listOf("AT")).problem(pool))
    }
}
