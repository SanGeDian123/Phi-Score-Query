package xyz.plcliangpicup.phigrosscore.data

import kotlin.random.Random
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class BanPickTest {
    private val pool = (0..19).map { BpChart("song$it", "Song $it", if (it<4) "AT" else "IN", 14.5, "3.2.0") }

    @Test fun exactSongIdsIntersectFiltersAndIsolateDraw() {
        val songs = listOf(BpChart("a", "Same", "IN", 15.0), BpChart("a", "Same", "AT", 16.0),
            BpChart("b", "Same", "IN", 15.0), BpChart("c", "Same", "IN", 15.0))
        val rules = BpRules(bans = 0, picks = 1, songIds = setOf("a"), randomCount = 1,
            randomLevels = emptyList(), randomScope = DrawScope(listOf("IN"), 14.0, 16.0, songIds = setOf("b")))
        val room = rules.start(rules.candidates(songs))
        assertEquals(listOf("a", "a"), room.availableSlots().map { room.charts!![it].id })
        assertEquals("b", room.charts!!.single { it.drawOnly }.id)
        assertEquals(rules, Json.decodeFromString<BpRules>(Json.encodeToString(rules)))
        assertEquals(1, rules.copy(maxConstant = 15.0, randomScope = null).candidates(songs).size)
        assertTrue(rules.copy(songIds = emptySet(), randomScope = null).candidates(songs).isEmpty())
    }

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

    @Test fun independentDrawScopeSurvivesResumeAndCannotBePicked() {
        val rules = BpRules(bans = 0, picks = 1, levels = listOf("IN"), sample = 2, randomCount = 2,
            randomLevels = emptyList(), randomScope = DrawScope(listOf("AT"),14.5,14.5,"3.2.0","3.2.0"))
        val charts = rules.candidates(pool + BpChart("new","new","AT",14.5,"3.3.0"))
        assertEquals(4, charts.count { it.drawOnly })
        var room = rules.start(charts)
        assertEquals(2, room.availableSlots().size)
        for (seat in 1..2) {
            room = Json.decodeFromString(Json.encodeToString(room))
            val slot = room.availableSlots().first()
            assertEquals("IN", room.charts!![slot].level)
            room = room.localMove(seat, slot)
        }
        assertEquals(2,room.moves.count { it.kind == "random" && room.charts!![it.slot].level == "AT" })
        assertEquals(4,room.moves.distinctBy { it.slot }.size)
    }

    @Test fun tightOverlapReservesEnoughManualAndDrawSlots() {
        val rules = BpRules(bans = 0, picks = 1, sample = 2, randomCount = 4,
            randomLevels = emptyList(), randomScope = DrawScope(listOf("AT"),0.0,18.0))
        repeat(20) { seed ->
            var room = rules.start(rules.candidates(pool.take(6)), Random(seed))
            for (seat in 1..2) room = room.localMove(seat, room.availableSlots().first())
            assertEquals(6, room.moves.distinctBy { it.slot }.size)
        }
        assertNotNull(rules.problem(rules.candidates(pool.take(5))))
    }
}
