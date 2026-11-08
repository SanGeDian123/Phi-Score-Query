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
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageSpeedTest {
    private val context:Context get()=ApplicationProvider.getApplicationContext()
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
