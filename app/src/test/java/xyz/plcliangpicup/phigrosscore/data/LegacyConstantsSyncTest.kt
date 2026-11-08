package xyz.plcliangpicup.phigrosscore.data

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LegacyConstantsSyncTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun bundled() = context.assets.open("difficulty_20250214.csv").bufferedReader().use { it.readText() }
    private fun clearLegacyCache() {
        File(context.filesDir, "cache/time-rewind-constants.csv").delete()
        File(context.filesDir, "cache/time-rewind-constants.csv.bak").delete()
    }

    @Test fun liveUpdateRecalculatesTableAndRksAndSurvivesOfflineRestart() = runBlocking {
        clearLegacyCache()
        try {
            val catalog = SongCatalog(context)
            val id = "Glaciaxion.SunsetRay"
            val normal = catalog[id]!!.chartConstants["IN"]!!
            // Select by row so the test remains independent of EZ/HD values.
            val changed = bundled().lineSequence().joinToString("\n") { line ->
                if (line.startsWith("$id,")) line.split(',').toMutableList().also { it[3] = "12.4" }.joinToString(",") else line
            }
            val data = parseLegacyConstants(changed)
            assertTrue(catalog.rewindConstants.install(data))
            assertFalse(catalog.rewindConstants.install(data))
            catalog.timeRewindMode = true
            assertEquals(12.4, catalog[id]!!.chartConstants["IN"]!!, 0.0)
            assertEquals(12.4, catalog.constantTableEntries().first { it.song.id == id && it.chart.difficulty == "IN" }.chart.chartConstant!!, 0.0)
            val score = ScoreSnapshotEntry(id, "Glaciaxion", "IN", 1_000_000, 100.0, normal, true, normal)
            val source = B30Snapshot(normal, emptyList(), emptyMap(), cachedAtEpochMs = 0, scoreRecords = listOf(score))
            val next = catalog.rewindConstants.snapshot(source) { catalog[it] }
            assertEquals(1.24, next.totalRks, 1e-8)
            assertEquals(data.revision, SongCatalog(context).rewindConstants.revision)
            catalog.timeRewindMode = false
            assertEquals(normal, catalog[id]!!.chartConstants["IN"]!!, 0.0)
            assertThrows(IllegalArgumentException::class.java) { parseLegacyConstants("id,EZ,HD,IN,AT\na,NaN,,,\n") }
            try {
                catalog.rewindConstants.install(parseLegacyConstants("id,EZ,HD,IN,AT\na,1,,,\n"))
                fail("partial CSV must not replace a complete dataset")
            } catch (_: IllegalArgumentException) { }
            assertEquals(data.revision, catalog.rewindConstants.revision)
        } finally { clearLegacyCache() }
    }

    @Test fun downloadUsesLegacyScopeAndConditionalVersionAndRejectsWrongDataset() = runBlocking {
        val server = MockWebServer()
        try {
            server.start()
            val data = parseLegacyConstants(bundled())
            server.enqueue(MockResponse().setBody(data.csv).setHeader("X-PSQ-Time-Rewind", "20250214")
                .setHeader("X-PSQ-Time-Rewind-Revision", data.revision))
            val api = PhiApiClient(server.url("/").toString(), Json { ignoreUnknownKeys = true })
            assertEquals(data.revision, api.fetchLegacyConstants(null)!!.revision)
            assertEquals("/api/v2/songs/catalog?scope=time-rewind", server.takeRequest().path)
            server.enqueue(MockResponse().setResponseCode(304))
            assertNull(api.fetchLegacyConstants(data.revision))
            assertEquals("\"${data.revision}\"", server.takeRequest().getHeader("If-None-Match"))
            server.enqueue(MockResponse().setBody("{\"version\":\"normal\",\"items\":[]}"))
            var rejected = false
            try { api.fetchLegacyConstants(null) } catch (_: IllegalArgumentException) { rejected = true }
            assertTrue(rejected)
        } finally { server.shutdown() }
    }

    @Test fun oldInFlightImageCannotReplaceNewRevisionOrNormalImage() = runBlocking {
        val cache = CacheStore(context, Json { ignoreUnknownKeys = true })
        val normal = cache.saveImage(byteArrayOf(1), RankingImageKind.B30)
        cache.rewindRevision = "new".repeat(22)
        val old = cache.saveImage(byteArrayOf(2), RankingImageKind.B30, true, "old".repeat(22))
        assertNotEquals(old, cache.rewindImageFile)
        assertNotEquals(normal, cache.rewindImageFile)
        val fresh = cache.saveImage(byteArrayOf(3), RankingImageKind.B30, true)
        assertEquals(cache.rewindImageFile, fresh)
        assertArrayEquals(byteArrayOf(1), normal.readBytes())
        assertArrayEquals(byteArrayOf(2), old.readBytes())
        assertArrayEquals(byteArrayOf(3), fresh.readBytes())
    }
}
