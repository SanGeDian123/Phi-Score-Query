package xyz.plcliangpicup.phigrosscore.data

import android.content.Context
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RankingTransferTest {
    @Test fun bundledWebpDecodesAndExportsAsPng() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val ids = context.assets.open("song_info.csv").bufferedReader().useLines {
            it.drop(1).mapNotNull(::parseSongInfoCsvLine).map(SongInfo::id).toSet()
        }
        assertEquals(332, ids.size)
        for (id in ids) assertNotNull(id, BundledCovers.uri(context, id))
        assertNull(BundledCovers.uri(context, "future.artist"))
        val uri = requireNotNull(BundledCovers.uri(context, "NeverSayGoodbye.黒魔"))
        val bytes = context.assets.open(uri.removePrefix("file:///android_asset/")).use { it.readBytes() }
        val store = CacheStore(context, Json)
        for (kind in listOf(RankingImageKind.B30, RankingImageKind.P30)) {
            val file = store.saveImage(bytes, kind)
            assertEquals("PNG", file.inputStream().use { it.readBytes() }.decodeToString(1, 4))
            val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path))
            assertEquals(512, bitmap.width)
            bitmap.recycle()
        }
    }
}
