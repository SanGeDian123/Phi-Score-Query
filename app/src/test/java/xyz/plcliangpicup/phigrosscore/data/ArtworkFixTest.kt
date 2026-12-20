package xyz.plcliangpicup.phigrosscore.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import coil.imageLoader
import coil.memory.MemoryCache

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArtworkFixTest {
    private val context:Context get()=ApplicationProvider.getApplicationContext()
    @Test fun checkinRendersBundledCoverOfflineAndCachesTheCompleteCard() = runBlocking {
        val original = context.imageLoader
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val offline = original.newBuilder().okHttpClient(okhttp3.OkHttpClient.Builder().addInterceptor {
            requests.incrementAndGet()
            throw java.io.IOException("offline")
        }.build()).build()
        coil.Coil.setImageLoader(offline)
        try {
            val record = CheckinRecord("2026-12-19", 25, 90, 0,
                CheckinChart("NeverSayGoodbye.黒魔", "Never Say Goodbye", "AT", 970000, 97.0))
            val renderer = CheckinImageRenderer(context)
            val job = async(kotlinx.coroutines.Dispatchers.IO) { renderer.render(record) }
            val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            while (!job.isCompleted) { main.idle(); delay(10) }
            val card = job.await()
            assertEquals(0, requests.get())
            assertFalse(card.artworkMissing)
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(card.file.path, bounds)
            assertEquals(1920, bounds.outWidth)
            assertEquals(1080, bounds.outHeight)
            assertEquals(card, renderer.render(record))
        } finally {
            coil.Coil.setImageLoader(original)
            offline.shutdown()
        }
    }

    private fun image():ByteArray {
        val bitmap=Bitmap.createBitmap(960,540,Bitmap.Config.ARGB_8888)
        for(y in 0 until bitmap.height)for(x in 0 until bitmap.width)bitmap.setPixel(x,y,Color.rgb(x%255,y%255,80))
        return ByteArrayOutputStream().also {bitmap.compress(Bitmap.CompressFormat.PNG,100,it);bitmap.recycle()}.toByteArray()
    }
    @Test fun transientArtworkFailureRetriesAndTheVerifiedOriginalWorksOffline()=runBlocking {
        val server=MockWebServer()
        try {
            server.enqueue(MockResponse().setResponseCode(503))
            server.enqueue(MockResponse().setHeader("Content-Type","image/png").setBody(okio.Buffer().write(image())))
            server.start()
            val id=UUID.randomUUID().toString()
            val loader=AnalysisArtworkLoader(context){listOf(server.url("/art.png").toString())}
            val result=loader.requireAll(listOf(id),false)
            assertEquals(2,server.requestCount)
            assertEquals(960,decodeArtwork(result.getValue(id),1800)!!.let {it.width.also{_->it.recycle()}})
            assertEquals(result,loader.requireAll(listOf(id),true))
            assertEquals(2,server.requestCount)
        } finally {server.shutdown()}
    }
    @Test fun missingArtworkDoesNotBecomeSuccessfulPartialExport()=runBlocking {
        val server=MockWebServer()
        try {
            server.enqueue(MockResponse().setResponseCode(404));server.enqueue(MockResponse().setResponseCode(404));server.start()
            val loader=AnalysisArtworkLoader(context){listOf(server.url("/missing.png").toString())}
            try {loader.requireAll(listOf(UUID.randomUUID().toString()),false);fail("Missing artwork must be reported")}
            catch(error:IllegalStateException){assertTrue(error.message!!.contains("1 张曲绘加载失败"))}
        } finally {server.shutdown()}
    }
    @Test fun coldBatchAndConcurrentPrefetchDoNotSpendThePerChartBudgetOnQueueing()=runBlocking {
        MockWebServer().use {server->
            val bytes=image()
            repeat(9) {server.enqueue(MockResponse().setHeadersDelay(200,TimeUnit.MILLISECONDS).setBody(okio.Buffer().write(bytes)))}
            server.start()
            val prefix=UUID.randomUUID().toString()
            val ids=(0..8).map {"$prefix-$it"}
            val loader=AnalysisArtworkLoader(context){listOf(server.url("/$it.png").toString())}
            val prefetch=async {loader.requireAll(ids,false,deadlineMillis=1000)}
            delay(30)
            val progress=java.util.Collections.synchronizedList(mutableListOf<Int>())
            val generated=loader.requireAll(ids,false,deadlineMillis=500,onProgress={done,total->assertEquals(9,total);progress.add(done)})
            assertEquals(prefetch.await(),generated)
            assertEquals(9,server.requestCount)
            assertEquals((1..9).toList(),progress.sorted())
            assertEquals(generated,loader.requireAll(ids,true))
        }
    }
    @Test fun slowPrimaryUsesFallbackWithoutWaitingForItsTimeout()=runBlocking {
        MockWebServer().use {server->
            val bytes=image()
            server.dispatcher=object:okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request:okhttp3.mockwebserver.RecordedRequest):MockResponse =
                    MockResponse().setBody(okio.Buffer().write(bytes)).apply {
                        if(request.path=="/slow.png")setHeadersDelay(2,TimeUnit.SECONDS)
                    }
            }
            server.start()
            val id=UUID.randomUUID().toString()
            val loader=AnalysisArtworkLoader(context){listOf(server.url("/slow.png").toString(),server.url("/fallback.png").toString())}
            val files=loader.requireAll(listOf(id),false,deadlineMillis=1500)
            assertEquals(1,files.size)
            assertEquals(2,server.requestCount)
            assertEquals(files,loader.requireAll(listOf(id),true))
        }
    }
    @Test fun bundledGuessUsesTheRoundKeyAndFallsBackForUnknownCovers() = runBlocking {
        val session = GuessArtworkSession(context)
        val descriptor = MusicGameArtworkSource(1, .4f, .6f, "f54196765860cf2b58735c8088ab2aa0")
        val game = MusicGameStatus(gameId = "game", kind = "guess", phase = "loading", artworkSource = descriptor)
        val clue = session.render(game) { error("packaged clue requested a download") }
        val next = session.render(game.copy(phase = "playing", stage = 5)) { error("stage requested a download") }
        val reveal = session.render(game.copy(phase = "round_result")) { error("reveal requested a download") }
        assertEquals(720, clue.width)
        assertFalse(clue.sameAs(next))
        val name = BundledCovers.index(context).getValue("PierrotFixer.ルゼ")
        val expected = context.assets.open("covers/$name").use { android.graphics.BitmapFactory.decodeStream(it)!! }
        assertTrue(expected.sameAs(reveal))
        var downloads = 0
        val replay = game.copy(matchNumber = 2)
        val fallback = session.render(replay) { downloads++; image() }
        val second = session.render(replay.copy(stage = 6)) { error("repeated fallback") }
        assertEquals(1, downloads)
        listOf(clue, next, reveal, expected, fallback, second).forEach { it.recycle() }
        session.clear()
    }
    @Test fun everyStageAndFinalRevealReuseTheSamePreparedSource()=runBlocking {
        val session=GuessArtworkSession();val bytes=image();var downloads=0
        val game=MusicGameStatus(gameId="game",kind="guess",phase="loading",round=1,artworkSource=MusicGameArtworkSource(1,.4f,.6f))
        val early=session.render(game){downloads++;bytes}
        val later=session.render(game.copy(phase="playing",stage=8)){downloads++;bytes}
        val full=session.render(game.copy(phase="round_end",stage=8)){downloads++;bytes}
        assertEquals(1,downloads);assertEquals(720,early.width);assertEquals(405,early.height)
        assertEquals(960,full.width);assertFalse(early.sameAs(later))
        val next=session.render(game.copy(round=2,artworkSource=MusicGameArtworkSource(2,.1f,.2f))){downloads++;bytes}
        assertEquals(2,downloads)
        listOf(early,later,full,next).forEach{it.recycle()};session.clear()
    }
    @Test fun transientBackupFailureRetriesBackupWhenPrimaryIsUnavailable()=runBlocking {
        MockWebServer().use {server->
            val bytes=image();val backups=java.util.concurrent.atomic.AtomicInteger()
            server.dispatcher=object:okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request:okhttp3.mockwebserver.RecordedRequest):MockResponse =
                    if(request.path=="/backup.png"&&backups.incrementAndGet()>1)MockResponse().setBody(okio.Buffer().write(bytes))
                    else MockResponse().setResponseCode(if(request.path=="/backup.png")503 else 404)
            }
            server.start()
            val id=UUID.randomUUID().toString()
            val loader=AnalysisArtworkLoader(context){listOf(server.url("/primary.png").toString(),server.url("/backup.png").toString())}
            val result=loader.requireAll(listOf(id),false,deadlineMillis=6000)
            assertEquals(1,result.size);assertEquals(2,backups.get())
            assertEquals(result,loader.requireAll(listOf(id),true))
        }
    }
    @Test fun coldConnectionTakingLongerThanFourSecondsCanComplete()=runBlocking {
        MockWebServer().use {server->
            server.enqueue(MockResponse().setBodyDelay(4200,TimeUnit.MILLISECONDS).setBody(okio.Buffer().write(image())))
            server.start()
            val loader=AnalysisArtworkLoader(context){listOf(server.url("/slow-body.png").toString())}
            val result=loader.requireAll(listOf(UUID.randomUUID().toString()),false,deadlineMillis=8000)
            assertEquals(1,result.size);assertEquals(1,server.requestCount)
        }
    }
    @Test fun fullSizedMemoryArtworkIsReusableBeforeDiskCacheIsReady()=runBlocking {
        val id=UUID.randomUUID().toString()
        val bitmap=Bitmap.createBitmap(1280,720,Bitmap.Config.ARGB_8888).apply{eraseColor(Color.BLUE)}
        val cache=checkNotNull(context.imageLoader.memoryCache)
        val key=MemoryCache.Key("illustration-preview-v2-$id")
        cache[key]=MemoryCache.Value(bitmap)
        try {
            val loader=AnalysisArtworkLoader(context){error("Offline cached artwork must not request the network")}
            val result=loader.requireAll(listOf(id),true)
            assertEquals(1,result.size);assertFalse(bitmap.isRecycled)
            assertEquals(1280,decodeArtwork(result.getValue(id),1280)!!.let{it.width.also{_->it.recycle()}})
        } finally {cache.remove(key);bitmap.recycle()}
    }
    @Test fun leaveAllBehindAtDetailsSurviveRemoteCatalogMerging() {
        val catalog=SongCatalog(context)
        val id="LeaveAllBehind.rider"
        fun check(song:SongInfo) {
            val chart=song.charts.single{it.difficulty=="AT"}
            assertEquals(15.0,chart.chartConstant!!,0.0)
            assertEquals(808,chart.noteCount)
            assertEquals("WinterPT & Rikko",chart.charter)
        }
        check(checkNotNull(catalog[id]))
        check(catalog.resolveRemote(RemoteSongInfo(id,"Leave All Behind","rider","笔记RE",RemoteChartConstants(at=15.0))))
    }
}
