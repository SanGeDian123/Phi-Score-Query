package xyz.plcliangpicup.phigrosscore.data

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ApkRangeUpdateTest {
    @get:Rule val folder = TemporaryFolder()
    private var transferred = 0L
    private var full = 0
    private var parts = 0

    private fun zip(name: String, dex: Int): File {
        val file = File(folder.root, name)
        ZipOutputStream(file.outputStream()).use { out ->
            fun item(path: String, bytes: ByteArray) {
                out.putNextEntry(ZipEntry(path).apply {
                    method = ZipEntry.STORED
                    time = 1000000000000
                    size = bytes.size.toLong()
                    crc = CRC32().apply { update(bytes) }.value
                })
                out.write(bytes)
                out.closeEntry()
            }
            item("classes.dex", ByteArray(80001 + dex) { dex.toByte() })
            repeat(24) { item("assets/covers/$it.webp", ByteArray(64000) { b -> (b + it).toByte() }) }
            item("resources.arsc", ByteArray(3072))
        }
        return file
    }

    private suspend fun update(old: File, next: File, mode: String = "ok") {
        val payload = next.readBytes()
        val hash = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) }
        val manifest = AppUpdateManifest(131, "test", apkUrl = "https://example.test/app.apk",
            sha256 = hash, sizeBytes = next.length())
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val range = request.header("Range")
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("test")
            if (range == null || mode == "unsupported") {
                // The Range probe can receive a 200. Its body is closed without reading it.
                if (range == null) full++
                response.code(200).body(payload.toResponseBody()).build()
            } else {
                parts++
                val (start, end) = range.removePrefix("bytes=").split("-").map(String::toInt)
                val bytes = payload.copyOfRange(start, end + 1)
                if (mode == "corrupt" && start == 0) bytes[0] = 0
                transferred += bytes.size
                val position = if (mode == "wrong-position") start + 1 else start
                response.code(206).header("Content-Range", "bytes $position-$end/${payload.size}")
                    .body(bytes.toResponseBody()).build()
            }
        }.build()
        val file = AppUpdateDownloader("https://example.test/", client)
            .download(manifest, File(folder.root, "result.apk"), old) { n, total -> assertTrue(n in 0..total) }
        assertArrayEquals(payload, file.readBytes())
    }

    @Test fun copiesUnchangedResources() = runTest {
        update(zip("old", 1), zip("new", 2))
        assertEquals(0, full)
        assertTrue(parts in 2..4)
        assertTrue(transferred < 300000)
    }

    @Test fun retriesCompleteFileOnInvalidRangesOrDigest() = runTest {
        val old = zip("old", 1)
        val next = zip("new", 2)
        update(old, next, "corrupt")
        assertEquals(1, full)
        update(old, next, "wrong-position")
        assertEquals(2, full)
        update(old, next, "unsupported")
        assertEquals(3, full)
    }
}
