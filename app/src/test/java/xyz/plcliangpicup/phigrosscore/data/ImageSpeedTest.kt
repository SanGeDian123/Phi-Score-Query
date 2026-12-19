package xyz.plcliangpicup.phigrosscore.data

import android.content.Context
import android.graphics.*
import androidx.core.content.res.ResourcesCompat
import androidx.test.core.app.ApplicationProvider
import coil.ImageLoader
import coil.intercept.Interceptor
import coil.request.*
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.plcliangpicup.phigrosscore.R
import xyz.plcliangpicup.phigrosscore.ui.avatarImageRequest
import xyz.plcliangpicup.phigrosscore.ui.lowArtworkRequest
import coil.decode.DataSource
import coil.disk.DiskCache
import okhttp3.ResponseBody.Companion.toResponseBody
import java.util.concurrent.atomic.AtomicInteger
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageSpeedTest {
    // Coil posts through Android handlers even when the coroutine test dispatcher is replaced.
    private fun runCoilTest(block: suspend CoroutineScope.() -> Unit) = runBlocking {
        val task = async(Dispatchers.Default, block = block)
        withTimeout(60_000) {
            while (!task.isCompleted) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                delay(5)
            }
        }
        task.await()
    }

    @Test fun packagedCoverLoadsWhileOffline() = runCoilTest {
        val loader = ImageLoader.Builder(context).components {
            add(SharedAssetRequests())
            add(ArtworkPreviewDeadline())
        }.build()
        try {
            val id = "PierrotFixer.ルゼ"
            val request = lowArtworkRequest(context, id, "https://example.test/unavailable")
                .newBuilder().allowHardware(false).networkCachePolicy(CachePolicy.DISABLED).build()
            val result = loader.execute(request)
            assertTrue(result.toString(), result is SuccessResult)
            assertEquals(DataSource.DISK, (result as SuccessResult).dataSource)
        } finally { loader.shutdown() }
    }

    @Test fun packagedAvatarsLoadWithoutNetwork() = runCoilTest {
        val assets = context.assets.list("avatars").orEmpty()
        assertTrue(assets.size >= 109)
        for (name in assets) {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.assets.open("avatars/$name").use { BitmapFactory.decodeStream(it, null, opts) }
            assertTrue(name, opts.outWidth > 0 && opts.outHeight > 0)
        }
        val loader = ImageLoader.Builder(context).components { add(ArtworkPreviewDeadline()) }.build()
        try {
            val request = avatarImageRequest(context, "Glaciaxion").newBuilder()
                .allowHardware(false).networkCachePolicy(CachePolicy.DISABLED).build()
            assertEquals(DataSource.DISK, (loader.execute(request) as SuccessResult).dataSource)
            assertEquals(DataSource.MEMORY_CACHE, (loader.execute(request) as SuccessResult).dataSource)
        } finally { loader.shutdown() }
    }

    private val context:Context get()=ApplicationProvider.getApplicationContext()
    @OptIn(ExperimentalCoroutinesApi::class, coil.annotation.ExperimentalCoilApi::class)
    @Test fun sharedAssetsFetchOnceThenReadDiskWithoutNetwork() = runCoilTest {
        val bitmap = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        val hits = AtomicInteger()
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            hits.incrementAndGet()
            if (chain.request().url.encodedPath.startsWith("/_ill/")) throw java.io.IOException("primary unavailable")
            val response = okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK").header("Content-Type", "image/png").build()
            response.newBuilder().networkResponse(response).body(bytes.toResponseBody()).build()
        }.build()
        Dispatchers.setMain(Dispatchers.Default)
        try {
            val cache = DiskCache.Builder().directory(File(context.cacheDir, UUID.randomUUID().toString())).build()
            val loader = ImageLoader.Builder(context).okHttpClient(http).diskCache(cache)
                .respectCacheHeaders(false).components { add(SharedAssetRequests()); add(ArtworkPreviewDeadline { cache }) }.build()
            try {
                val requests = listOf(avatarImageRequest(context, "future-avatar-unbundled"),
                    lowArtworkRequest(context, "song", "https://example.test/song.png"),
                    lowArtworkRequest(context, "retry", xyz.plcliangpicup.phigrosscore.ui.illustrationUrl("retry")))
                for ((index, model) in requests.withIndex()) {
                    val request = model.newBuilder().allowHardware(false).build()
                    val results = List(3) { async { loader.execute(request) } }.awaitAll()
                    results.forEach { assertTrue(it.toString(), it is SuccessResult) }
                    assertEquals(if (index == 2) 5 else index + 1, hits.get())
                    loader.memoryCache?.clear()
                    val local = loader.execute(request.newBuilder().networkCachePolicy(CachePolicy.DISABLED).build())
                    assertEquals(DataSource.DISK, (local as SuccessResult).dataSource)
                    assertEquals(if (index == 2) 5 else index + 1, hits.get())
                }
            } finally {
                loader.shutdown()
                cache.clear()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }
    @OptIn(ExperimentalCoroutinesApi::class, coil.annotation.ExperimentalCoilApi::class)
    @Test fun coldArtworkSurvivesRestartAndRepairsCorruptEntries() = runCoilTest {
        val bitmap = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        val hits = AtomicInteger()
        val http = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            hits.incrementAndGet()
            val response = okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200).message("OK").header("Content-Type", "image/png").build()
            val body = if (chain.request().url.encodedPath.endsWith("bad.png") && chain.request().url.query != null)
                "broken".toByteArray() else bytes
            response.newBuilder().networkResponse(response).body(body.toResponseBody()).build()
        }.build()
        val dir = File(context.cacheDir, UUID.randomUUID().toString())
        val reads = AtomicInteger()
        fun loader(cache: DiskCache): ImageLoader {
            val memory = coil.memory.MemoryCache.Builder(context).maxSizeBytes(8 * 1024 * 1024).build()
            return ImageLoader.Builder(context).okHttpClient(http).diskCache(cache).memoryCache(memory)
                .respectCacheHeaders(false).components {
                    add(SharedAssetRequests())
                    add(ArtworkPreviewDeadline(memory = { memory }) { reads.incrementAndGet(); cache })
                }.build()
        }
        fun model(id: String) = lowArtworkRequest(context, id, xyz.plcliangpicup.phigrosscore.ui.illustrationUrl(id))
            .newBuilder().allowHardware(false).build()
        Dispatchers.setMain(Dispatchers.Default)
        try {
            val first = loader(DiskCache.Builder().directory(dir).build())
            try {
                assertTrue(first.execute(model("cached")) is SuccessResult)
                val before = reads.get()
                assertEquals(DataSource.MEMORY_CACHE, (first.execute(model("cached")) as SuccessResult).dataSource)
                assertEquals(before, reads.get())
                assertEquals(1, hits.get())
            } finally { first.shutdown() }
            val disk = DiskCache.Builder().directory(dir).build()
            fun seed(key: String, data: ByteArray) {
                val editor = requireNotNull(disk.openEditor(key))
                editor.data.toFile().writeBytes(data)
                editor.metadata.toFile().writeBytes(byteArrayOf())
                editor.commit()
            }
            seed("illustration-low-v2-bad", "invalid".toByteArray())
            seed("illustration-preview-v2-large", bytes)
            seed("illustration-full-full", bytes)
            val second = loader(disk)
            try {
                suspend fun offline(id: String) {
                    val result = second.execute(model(id).newBuilder().networkCachePolicy(CachePolicy.DISABLED).build())
                    assertTrue("$id $result", result is SuccessResult && result.dataSource == DataSource.DISK)
                }
                for (id in listOf("cached", "large", "full")) offline(id)
                assertEquals(1, hits.get())
                val repaired = second.execute(model("bad"))
                assertTrue(repaired.toString(), repaired is SuccessResult)
                assertEquals(3, hits.get())
                second.memoryCache?.clear()
                offline("bad")
                assertEquals(3, hits.get())
            } finally { second.shutdown(); disk.clear() }
        } finally { Dispatchers.resetMain() }
    }

    @Test fun wrappedTitlesUseSmallerMeasuredGlyphsAndNeverOverflow() {
        val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{typeface=ResourcesCompat.getFont(context,R.font.source_han_sans_saira_hybrid)}
        assertEquals(15f,fitImageTitle("Test",paint,177f).size)
        for(title in listOf("Labyrinth in Kowloon: Walled World","这是一个需要换行显示的很长很长的中文曲名测试","Long title 🎵 日本語／中文 "+"W".repeat(180))) {
            val layout=fitImageTitle(title,paint,177f)
            assertTrue(layout.lines.size<=2);assertTrue(layout.size<15f)
            paint.textSize=layout.size
            layout.lines.forEach {assertTrue("$title: $it",paint.measureText(it)<=177.1f)}
        }
    }
    @Test fun fastReportEncodingKeepsPixelsAndRecordsHostTiming()=runBlocking {
        val directory=File("D:/CodexBuild/PSQ-ImageSpeed-20261107/previews",UUID.randomUUID().toString()).apply{mkdirs()}
        val bitmap=Bitmap.createBitmap(2560,1440,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(bitmap)
        val paint=Paint().apply {shader=LinearGradient(0f,0f,2560f,1440f,intArrayOf(Color.rgb(25,30,45),Color.rgb(65,95,125)),null,Shader.TileMode.CLAMP)}
        canvas.drawPaint(paint)
        paint.shader=null;paint.color=Color.WHITE;paint.textSize=55f
        repeat(18){canvas.drawText("Phigros score / 99.80% / 16.50",75f,80f+it*72f,paint)}
        val old=File(directory,"native.png")
        var start=System.nanoTime()
        old.outputStream().use{assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,it))}
        val nativeMs=(System.nanoTime()-start)/1_000_000
        start=System.nanoTime()
        val optimized=File(directory,"fast.png");writeReportPng(bitmap,optimized)
        val fastMs=(System.nanoTime()-start)/1_000_000
        val decoded=optimized.inputStream().use{BitmapFactory.decodeStream(it)}!!
        assertEquals(bitmap.width,decoded.width);assertEquals(bitmap.height,decoded.height)
        for(y in 0 until 1440 step 37)for(x in 0 until 2560 step 31)assertEquals(bitmap.getPixel(x,y),decoded.getPixel(x,y))
        val report="Native Robolectric host only: Bitmap PNG=$nativeMs ms / ${old.length()} bytes; fast lossless PNG=$fastMs ms / ${optimized.length()} bytes.\n"
        File(directory,"encoding-timing.txt").writeText(report)
        println(report)
        decoded.recycle();bitmap.recycle()
    }
    @Test fun separateRenderersShareOneArtworkDownload()=runBlocking {
        MockWebServer().use {server->
            val bitmap=Bitmap.createBitmap(960,540,Bitmap.Config.ARGB_8888).apply{eraseColor(Color.BLUE)}
            val bytes=ByteArrayOutputStream().also{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}.toByteArray();bitmap.recycle()
            server.start();server.enqueue(MockResponse().setBody(okio.Buffer().write(bytes)))
            val id=UUID.randomUUID().toString()
            val one=AnalysisArtworkLoader(context){listOf(server.url("/art.png").toString())}
            val two=AnalysisArtworkLoader(context){listOf(server.url("/art.png").toString())}
            val results=coroutineScope {listOf(async{one.requireAll(listOf(id),false)},async{two.requireAll(listOf(id),false)}).awaitAll()}
            assertEquals(results[0],results[1]);assertEquals(1,server.requestCount)
        }
    }
    @Test fun songAndCheckinReportsReuseCachedArtworkAtTheirOriginalOutputSize()=runBlocking {
        MockWebServer().use {server->
            val bitmap=Bitmap.createBitmap(1280,720,Bitmap.Config.ARGB_8888).apply{eraseColor(Color.rgb(35,65,90))}
            val bytes=ByteArrayOutputStream().also{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)}.toByteArray();bitmap.recycle()
            server.start();server.enqueue(MockResponse().setBody(okio.Buffer().write(bytes)))
            val id=UUID.randomUUID().toString()
            AnalysisArtworkLoader(context){listOf(server.url("/art.png").toString())}.requireAll(listOf(id),false)
            val song=SongScoreResult(id,"Labyrinth in Kowloon: Walled World","Artist","Illustrator",records=emptyList())
            val renderer=SongScoreImageRenderer(context)
            val previews=File("D:/CodexBuild/PSQ-ImageSpeed-20261107/previews").apply{mkdirs()}
            for((style,size) in listOf(SongScoreImageStyle.DEFAULT to (2560 to 1440),SongScoreImageStyle.LEGACY to (2025 to 963))) {
                val file=renderer.render(song,style)
                val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                file.inputStream().use{BitmapFactory.decodeStream(it,null,bounds)}
                assertEquals(size.first,bounds.outWidth);assertEquals(size.second,bounds.outHeight)
                file.copyTo(File(previews,"song-${style.name.lowercase()}.png"),overwrite=true)
            }
            assertEquals(1,server.requestCount)
            val checkin=CheckinImageRenderer(context).render(CheckinRecord("2026-11-07",30,85,0))
            checkin.file.copyTo(File(previews,"checkin.png"),overwrite=true)
            val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            checkin.file.inputStream().use{BitmapFactory.decodeStream(it,null,bounds)}
            assertEquals(1920,bounds.outWidth);assertEquals(1080,bounds.outHeight)
        }
    }
    @Test fun stalledPreviewReportsAnErrorQuicklyWhileOriginalsKeepTheirBudget()=runTest {
        fun chain(url:String):Interceptor.Chain = object:Interceptor.Chain {
            override val request=ImageRequest.Builder(context).data(url).build()
            override val size=coil.size.Size(640,380)
            override fun withRequest(request:ImageRequest):Interceptor.Chain=this
            override fun withSize(size:coil.size.Size):Interceptor.Chain=this
            override suspend fun proceed(request:ImageRequest):ImageResult {
                delay(250);return ErrorResult(null,request,IllegalStateException("ordinary completion"))
            }
        }
        val deadline=ArtworkPreviewDeadline(100)
        val preview=deadline.intercept(chain("https://example.test/_ill/ill/a.png?preview=1"))
        assertTrue(preview is ErrorResult && preview.throwable is java.net.SocketTimeoutException)
        val original=deadline.intercept(chain("https://example.test/_ill/ill/a.png"))
        assertEquals("ordinary completion",(original as ErrorResult).throwable.message)
    }
}
