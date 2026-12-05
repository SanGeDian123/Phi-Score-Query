package xyz.plcliangpicup.phigrosscore.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AnalysisImageRendererTest {
    private val context: Context get()=ApplicationProvider.getApplicationContext()
    private val previewDirectory=File("D:/CodexBuild/PSQ-AnalysisTerms-20261107/previews",java.util.UUID.randomUUID().toString()).apply {mkdirs()}
    private fun fixture(dimensions: Int=5, charts: Int=3): Pair<AnalysisImageInput,AnalysisImageAssets> {
        val names=listOf("读谱","底力","协调","多指","定位","节奏","长名称能力维度测试","新增能力")
        val values=listOf(16.50,16.30,16.60,16.10,16.20,16.35,16.25,16.45)
        val records=(0 until charts).map { i-> ScoreSnapshotEntry("s$i",listOf("Exoplanetary Mirage","Labyrinth in Kowloon: Walled World","长曲名测试：这是需要换行显示的谱面曲名")[i%3]+if(i<3)"" else " $i",if(i%4==3)"AT" else "IN",998765,99.78,16.65-i*.02,false,16.9) }
        val axes=(0 until dimensions).map { i->AbilityAxis("d$i",names[i],values[i],charts,4,false,representatives=records.take(3).map { r -> AbilityRepresentative(r.songId,r.songName,r.difficulty,r.rks) },contributors=records.map {r->AbilityContribution(r.songId,r.songName,r.difficulty,r.rks,1.0)}) }
        val terms=listOf("变速","交叉手","大跨度","三押","纵连","Hold 占手").mapIndexed {i,name->AbilityTagStat("t$i",name,16.8-i*.18,4,5,false, rankingScore=(2.5-i)*.2, difficultyMatched=true)}
        val analysis=ComprehensiveAnalysis("best30-tags-v3-shares",7,12,"2026-11-07T06:30:00Z",charts,charts,19.0,axes,tagStats=terms,strongestTags=listOf("t0","t1","t2"),weakestTags=listOf("t5","t4","t3"))
        val snapshot=B30Snapshot(16.5724,emptyList(),listOf("EZ","HD","IN","AT").associateWith {GradeCounts(315,182,46)},analysis.saveUpdatedAt,0,scoreRecords=records,playerProfile=PlayerProfile("PSQ Demo","",448),playerData="2 GB 248 MB")
        val covers=records.associate { r->
            val i=records.indexOf(r)
            val file=System.getenv("PSQ_ANALYSIS_ARTWORK_DIR")?.let{File(it,"art${i%7}.png")}
            val source=file?.takeIf {it.isFile}?.let {BitmapFactory.decodeFile(it.absolutePath)}
            val bitmap=source?.let {Bitmap.createScaledBitmap(it,540,285,true)} ?: Bitmap.createBitmap(540,285,Bitmap.Config.ARGB_8888).also {Canvas(it).drawColor(Color.rgb(35+i*5%100,80+i*3%120,130+i*7%100))}
            if(source!=null&&source!==bitmap)source.recycle()
            r.songId to bitmap
        }
        return analysisImageInput(analysis,snapshot) to AnalysisImageAssets(covers,covers.values.firstOrNull())
    }
    @Test fun localHdPosterRendersAtNativeTripleResolutionAndUsesActualPngTiles() = runBlocking {
        val (input,assets)=fixture()
        val output=File(previewDirectory,"analysis-local-hd.png")
        val start=System.nanoTime()
        AnalysisImageRenderer(context).renderPrepared(input,assets,output)
        val elapsed=(System.nanoTime()-start)/1_000_000
        AnalysisImageTiles(output).use { tiles ->
            assertEquals(3600,tiles.width);assertEquals(5733,tiles.height)
            val last=tiles.decode(tiles.count-1,3600)!!
            assertEquals(3600,last.width);assertEquals(tiles.rows(tiles.count-1),last.height)
            last.recycle()
        }
        File(output.parentFile,"five-dimension-timing.txt").writeText("Native Robolectric host rendering (cached artwork; not a phone benchmark): ${elapsed} ms\nPNG width: 3600; height: 5733; bytes: ${output.length()}\n")
        assets.covers.values.forEach {it.recycle()}
    }
    @Test fun eightDimensionsOnlyRenderThreeChartsPerAxis() = runBlocking {
        val (input,assets)=fixture(8,30)
        val output=File(previewDirectory,"analysis-eight-full.png")
        val start=System.nanoTime()
        var lastProgress=0f
        AnalysisImageRenderer(context).renderPrepared(input,assets,output,progress={ assertTrue(it>=lastProgress);lastProgress=it })
        assertEquals(1f,lastProgress,0f)
        AnalysisImageTiles(output).use { tiles ->
            assertEquals(3600,tiles.width);assertEquals(7353,tiles.height)
            val bottom=tiles.decode(tiles.count-1,1200)!!
            assertTrue(bottom.width<=1800);assertTrue(bottom.height>0);bottom.recycle()
        }
        File(output.parentFile,"eight-dimension-timing.txt").writeText("Native Robolectric host rendering (24 cards from 240 contributors; not a phone benchmark): ${(System.nanoTime()-start)/1_000_000} ms\nPNG bytes: ${output.length()}\n")
        assets.covers.values.forEach{it.recycle()}
    }
    @Test fun pngStripsAreLosslessAcrossSeamsAndLastPartialStrip() = runBlocking {
        val file=File(context.cacheDir,"strip-roundtrip.png")
        val bitmap=Bitmap.createBitmap(17,3,Bitmap.Config.ARGB_8888)
        file.outputStream().use { stream ->
            val png=StripPngWriter(stream,17,7)
            var top=0
            while(top<7) {
                val rows=minOf(3,7-top)
                for(y in 0 until rows)for(x in 0 until 17)bitmap.setPixel(x,y,Color.rgb(x*13,(top+y)*31,(x+top+y)*7))
                png.write(bitmap,rows);top+=rows
            }
            png.finish()
        }
        val decoded=BitmapFactory.decodeFile(file.absolutePath)!!
        assertEquals(17,decoded.width);assertEquals(7,decoded.height)
        for(y in 0 until 7)for(x in 0 until 17)assertEquals(Color.rgb(x*13,y*31,(x+y)*7),decoded.getPixel(x,y))
        decoded.recycle();bitmap.recycle()
    }
    @Test fun hiddenContributorsAreNeverFetchedByTheImageRenderer() {
        val (input,assets)=fixture(5,7)
        val axes = input.analysis.axes.mapIndexed { i, axis ->
            axis.copy(representatives = if (i == 0) listOf(axis.contributors.last().asRepresentative()) else emptyList())
        }
        assertEquals(listOf("s6"), input.analysis.copy(axes = axes).imageCharts.map { it.songId })
        assertEquals(3,input.analysis.rankedTags(true).size)
        assertEquals("变速",input.analysis.rankedTags(true).first().name)
        assets.covers.values.forEach{it.recycle()}
    }
    @Test fun staleOrIncompleteSnapshotsAreRejectedInsteadOfInventingChartData() {
        val (input,assets)=fixture()
        assertThrows(IllegalStateException::class.java) {analysisImageInput(input.analysis,input.snapshot.copy(saveUpdatedAt="2026-11-06T06:30:00Z"))}
        assertThrows(IllegalStateException::class.java) {analysisImageInput(input.analysis,input.snapshot.copy(scoreRecords=emptyList()))}
        assertThrows(IllegalStateException::class.java) {analysisImageInput(input.analysis.copy(axes=input.analysis.axes.map{it.copy(contributors=it.contributors.take(1))}),input.snapshot)}
        // Equivalent ISO timestamps are the same save.
        analysisImageInput(input.analysis,input.snapshot.copy(saveUpdatedAt="2026-11-07T14:30:00+08:00"))
        assets.covers.values.forEach{it.recycle()}
    }
    @Test fun oneArtworkDeadlineKeepsCompletedAssetsAndCancelsStalledOnes() = runTest {
        var cancelled=false
        val values=collectAnalysisAssets(listOf("cached","stalled"),2500) { key ->
            if(key=="cached") "image" else try {delay(60_000);"late"} finally {cancelled=true}
        }
        assertEquals(mapOf("cached" to "image"),values)
        assertTrue(cancelled)
        assertEquals(2500,testScheduler.currentTime)
    }
}
