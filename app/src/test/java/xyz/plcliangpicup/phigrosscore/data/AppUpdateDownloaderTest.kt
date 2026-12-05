package xyz.plcliangpicup.phigrosscore.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class AppUpdateDownloaderTest {
    @get:Rule val folder = TemporaryFolder()
    private val payload = "test-apk-payload".toByteArray()
    private val manifest = AppUpdateManifest(
        119, "Pre-0.9.8.1", apkUrl = "https://updates.example/app.apk",
        sha256 = MessageDigest.getInstance("SHA-256").digest(payload).joinToString("") { "%02x".format(it) },
        sizeBytes = payload.size.toLong(),
    )
    private val destination get() = File(folder.root, "updates/app.apk")
    private var requests = 0
    private fun downloader(response: (Interceptor.Chain) -> Response): AppUpdateDownloader {
        val client = OkHttpClient.Builder().callTimeout(90, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .addInterceptor { chain -> requests++; response(chain) }.build()
        return AppUpdateDownloader("https://updates.example/", client)
    }
    private fun response(chain: Interceptor.Chain, body: ResponseBody = payload.toResponseBody(), code: Int = 200) =
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(code).message("test").body(body).build()

    @Test fun `active download has no total API deadline and requests uncompressed fresh bytes`() = runTest {
        val api = downloader { chain ->
            assertEquals(0, chain.call().timeout().timeoutNanos())
            assertEquals(60_000, chain.readTimeoutMillis())
            assertEquals("identity", chain.request().header("Accept-Encoding"))
            assertEquals("no-cache", chain.request().header("Cache-Control"))
            response(chain)
        }
        val progress = mutableListOf<Pair<Long, Long>>()
        val result = api.download(manifest, destination) { n, total -> progress += n to total }
        assertArrayEquals(payload, result.readBytes())
        assertEquals(payload.size.toLong() to payload.size.toLong(), progress.last())
        assertEquals(1, requests)
        assertFalse(File(result.parentFile, "app.apk.download").exists())
    }

    @Test fun `complete verified bytes do not wait for a stalled response terminator`() = runTest {
        val api = downloader { chain ->
            val source = object : ForwardingSource(Buffer().write(payload)) {
                var finished = false
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (finished) throw SocketTimeoutException("missing response terminator")
                    finished = true
                    return super.read(sink, byteCount)
                }
            }.buffer()
            response(chain, object : ResponseBody() {
                override fun contentType() = null
                override fun contentLength() = -1L
                override fun source() = source
            })
        }
        assertArrayEquals(payload, api.download(manifest, destination) { _, _ -> }.readBytes())
        assertEquals(1, requests)
    }

    @Test fun `interrupted body is retried and partial bytes are overwritten`() = runTest {
        val api = downloader { chain ->
            if (requests == 1) {
                val source = object : ForwardingSource(Buffer().write(payload)) {
                    var first = true
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (!first) throw SocketTimeoutException("read timed out")
                        first = false
                        return super.read(sink, 3)
                    }
                }.buffer()
                response(chain, object : ResponseBody() {
                    override fun contentType() = "application/octet-stream".toMediaType()
                    override fun contentLength() = payload.size.toLong()
                    override fun source() = source
                })
            } else response(chain)
        }
        assertArrayEquals(payload, api.download(manifest, destination) { _, _ -> }.readBytes())
        assertEquals(2, requests)
    }

    @Test fun `saving a complete download fails once without downloading again`() = runTest {
        val target = destination
        target.mkdirs()
        File(target, "keep.txt").writeText("existing")
        val api = downloader { response(it) }
        try {
            api.download(manifest, target) { _, _ -> }
            fail("Expected save failure")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("保存失败"))
        }
        assertEquals(1, requests)
        assertEquals("existing", File(target, "keep.txt").readText())
    }

    @Test fun `unwritable temporary file fails once as storage error`() = runTest {
        val target = destination
        File(target.parentFile, "app.apk.download").mkdirs()
        val api = downloader { response(it) }
        try {
            api.download(manifest, target) { _, _ -> }
            fail("Expected storage failure")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("保存失败"))
            assertFalse(error.message.orEmpty().contains("自动重试"))
        }
        assertEquals(1, requests)
    }

    @Test fun `stale manifest size fails once with precise cause`() = runTest {
        val api = downloader { response(it) }
        try {
            api.download(manifest.copy(sizeBytes = 100), destination) { _, _ -> }
            fail("Expected manifest mismatch")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("清单不一致"))
        }
        assertEquals(1, requests)
    }

    @Test fun `hash mismatch fails without retry and removes temporary payload`() = runTest {
        val api = downloader { response(it) }
        try {
            api.download(manifest.copy(sha256 = "0".repeat(64)), destination) { _, _ -> }
            fail("Expected integrity failure")
        } catch (_: SecurityException) { }
        assertEquals(1, requests)
        assertFalse(destination.exists())
        assertFalse(File(destination.parentFile, "app.apk.download").exists())
    }

    @Test fun `unknown response length uses manifest length for progress`() = runTest {
        val api = downloader { chain ->
            response(chain, object : ResponseBody() {
                override fun contentType() = null
                override fun contentLength() = -1L
                override fun source() = Buffer().write(payload)
            })
        }
        var total = 0L
        assertArrayEquals(payload, api.download(manifest, destination) { _, t -> total = t }.readBytes())
        assertEquals(payload.size.toLong(), total)
    }

    @Test fun `cancelled download is never retried`() = runTest {
        val api = downloader { response(it) }
        try {
            api.download(manifest, destination) { n, _ -> if (n > 0) throw CancellationException("cancelled") }
            fail("Expected cancellation")
        } catch (_: CancellationException) { }
        assertEquals(1, requests)
        assertFalse(destination.exists())
        assertFalse(File(destination.parentFile, "app.apk.download").exists())
    }

    @Test fun `nonofficial or insecure download URLs are rejected before connecting`() = runTest {
        val api = downloader { response(it) }
        for (url in listOf("http://updates.example/app.apk", "https://other.example/app.apk")) {
            try {
                api.download(manifest.copy(apkUrl = url), destination) { _, _ -> }
                fail("Expected URL rejection")
            } catch (_: SecurityException) { }
        }
        assertEquals(0, requests)
    }

    @Test fun `missing APK is not treated as a retryable network failure`() = runTest {
        val api = downloader { response(it, code = 404) }
        try {
            api.download(manifest, destination) { _, _ -> }
            fail("Expected HTTP error")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("HTTP 404"))
        }
        assertEquals(1, requests)
    }

    @Test fun `temporary server failure is retried`() = runTest {
        val api = downloader { response(it, code = if (requests == 1) 503 else 200) }
        assertArrayEquals(payload, api.download(manifest, destination) { _, _ -> }.readBytes())
        assertEquals(2, requests)
    }

    @Test fun `exhausted connection failures retain the specific reason`() = runTest {
        val api = downloader { throw IOException("connection reset") }
        try {
            api.download(manifest, destination) { _, _ -> }
            fail("Expected network failure")
        } catch (error: IOException) {
            assertTrue(error.message.orEmpty().contains("自动重试 2 次"))
            assertTrue(error.message.orEmpty().contains("connection reset"))
        }
        assertEquals(3, requests)
    }
}
