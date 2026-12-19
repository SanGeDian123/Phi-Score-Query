package xyz.plcliangpicup.phigrosscore.data

import android.content.Context
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class TimeRewindImageSharingTest {
    @Test
    fun cachedB19ImageCanBeReadThroughItsShareUri() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cache = CacheStore(context, Json)
        val imageBytes = byteArrayOf(1, 2, 3)
        val image = cache.saveImage(
            imageBytes,
            RankingImageKind.B30,
            timeRewind = true,
            legacyRevision = UUID.randomUUID().toString(),
        )

        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", image)
            assertEquals("content", uri.scheme)
            assertEquals(image.name, uri.lastPathSegment)
            val sharedBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            assertArrayEquals(imageBytes, sharedBytes)
        } finally {
            image.delete()
        }
    }
}
