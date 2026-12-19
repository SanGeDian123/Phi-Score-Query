package xyz.plcliangpicup.phigrosscore.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SongReleaseVersionsTest {
    @Test fun releaseVersionsCoverTheBundledCatalogAndSurviveCatalogRefresh() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val catalog = SongCatalog(context)
        val ids = context.assets.open("song_info.csv").bufferedReader().useLines { lines ->
            lines.drop(1).mapNotNull(::parseSongInfoCsvLine).map(SongInfo::id).toList()
        }
        ids.forEach { id -> assertNotNull(id, catalog[id]?.release) }

        val invertedWorld = RemoteSongInfo(id = "InvertedWorld.ARForest", name = "Inverted World")
        val futureSong = RemoteSongInfo(id = "NewSong.Artist", name = "New Song")
        val release = SongReleaseInfo("3.3.0", mapOf("AT" to "4.1.0"))
        assertEquals(release, catalog[invertedWorld.id]?.release)
        assertEquals(SongReleaseInfo("1.0.0"), catalog["Glaciaxion.SunsetRay"]?.release)
        assertEquals(SongReleaseInfo("1.2.5", mapOf("Legacy" to "2.5.0")), catalog["Aleph0.LeaF"]?.release)

        catalog.applyRemoteCatalog(RemoteSongCatalog("test", listOf(invertedWorld, futureSong)))
        assertEquals(release, catalog[invertedWorld.id]?.release)
        assertEquals(release, catalog.resolveRemote(invertedWorld).release)
        assertNull(catalog[futureSong.id]?.release)
        assertEquals("New Song", catalog[futureSong.id]?.name)
        assertEquals(SongReleaseInfo("4.2.0"), catalog["WrittenLines.Iris"]?.release)
        assertEquals(1842, catalog["NeverSayGoodbye.黒魔"]?.charts?.first { it.difficulty == "AT" }?.noteCount)
    }
}
