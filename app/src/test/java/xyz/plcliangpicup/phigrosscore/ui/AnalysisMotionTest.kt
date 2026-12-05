package xyz.plcliangpicup.phigrosscore.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.plcliangpicup.phigrosscore.data.*
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35],qualifiers="w412dp-h915dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AnalysisMotionTest {
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
    private val axes=listOf("读谱","底力","协调","多指","定位").zip(listOf(16.50,16.30,16.60,16.10,16.20)).mapIndexed{i,(name,score)->AbilityAxis("d$i",name,score,3,4,false)}
    private fun crop(view: View): Bitmap {
        lateinit var result: Bitmap
        compose.runOnIdle {
            val full=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
            view.draw(Canvas(full))
            result=Bitmap.createBitmap(full,view.width/4,view.width/3,view.width/2,view.width/2)
            full.recycle()
        }
        return result
    }
    @Test fun radarRevealsAndMorphsThroughIntermediateFrames() {
        compose.mainClock.autoAdvance=false
        var view: View?=null
        compose.setContent { view=LocalView.current;MaterialTheme {Surface {AbilityRadar(axes,19.0)}} }
        compose.mainClock.advanceTimeBy(32)
        val beginning=crop(view!!)
        compose.mainClock.advanceTimeBy(1000)
        val settled=crop(view!!)
        assertFalse("Radar must animate its entry",beginning.sameAs(settled))
        compose.onNodeWithText("实力").performClick()
        compose.mainClock.advanceTimeBy(48)
        val intermediate=crop(view!!)
        compose.mainClock.advanceTimeBy(1600)
        val absolute=crop(view!!)
        assertFalse("Mode changes must morph rather than jump",intermediate.sameAs(absolute))
        listOf(beginning,settled,intermediate,absolute).forEach{it.recycle()}
    }
    @Test fun detailTermsAppearBelowRadarAndUseTheThemeInBothModes() {
        val terms=listOf("变速","交叉手","大跨度","三押","纵连","Hold 占手").mapIndexed{i,name->AbilityTagStat("t$i",name,16.8-i*.18,4,5,false, rankingScore=(2.5-i)*.2, difficultyMatched=true)}
        val data=ComprehensiveAnalysis("v3",1,1,sampleCount=24,coveredCount=18,axisMax=19.0,axes=axes,tagStats=terms,strongestTags=listOf("t0","t1","t2"),weakestTags=listOf("t5","t4","t3"))
        var root:View?=null
        var dark by mutableStateOf(false)
        compose.setContent {root=LocalView.current;PhigrosScoreTheme(dark){Surface(Modifier.fillMaxSize(),color=MaterialTheme.colorScheme.background){Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("综合分析",style=MaterialTheme.typography.headlineMedium)
            Text("已覆盖 18 / 24 张谱面",style=MaterialTheme.typography.labelMedium)
            androidx.compose.material3.Card {AbilityRadar(data.axes,data.axisMax)}
            AbilityTagRankings(data)
        }}}}
        compose.onNodeWithText("擅长词条").assertExists()
        compose.onNodeWithText("薄弱词条").assertExists()
        compose.onNodeWithText("交叉手").assertExists()
        compose.onNodeWithText("Hold 占手").assertExists()
        fun save(name:String) {compose.runOnIdle {
            val view=checkNotNull(root)
            val image=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
            view.draw(Canvas(image))
            val file=File("D:/CodexBuild/PSQ-AnalysisTerms-20261107/previews",name).apply{parentFile!!.mkdirs()}
            file.outputStream().use{image.compress(Bitmap.CompressFormat.PNG,100,it)};image.recycle()
        }}
        compose.mainClock.advanceTimeBy(1500);save("analysis-page-light.png")
        compose.runOnIdle{dark=true};compose.mainClock.advanceTimeBy(1500);save("analysis-page-dark.png")
    }
    @Test fun contributionExpansionChangesHeightOverTimeAndCanCollapse() {
        compose.mainClock.autoAdvance=false
        val charts=(1..7).map{AbilityContribution("s$it","谱面$it","IN",16.5-it*.1,1.0)}
        val axis=AbilityAxis("reading","读谱",16.0,7,4,false,contributors=charts)
        compose.setContent {MaterialTheme {Surface {Column {Box(Modifier.testTag("card")){AbilityAxisCard(axis){}}}}}}
        compose.mainClock.advanceTimeBy(1000)
        fun height()=compose.onNodeWithTag("card").getUnclippedBoundsInRoot().let {it.bottom-it.top}
        val collapsed=height()
        compose.onNodeWithText("展开全部（7）").performClick()
        // Measured-size animations need intervening layout passes, as Android produces on each frame.
        repeat(6) {compose.mainClock.advanceTimeBy(32);height()}
        val middle=height()
        compose.mainClock.advanceTimeBy(1800)
        val expanded=height()
        assertTrue("collapsed=$collapsed middle=$middle expanded=$expanded",middle>collapsed)
        assertTrue("collapsed=$collapsed middle=$middle expanded=$expanded",middle<expanded)
        compose.onNodeWithText("收起").performClick()
        repeat(24) {compose.mainClock.advanceTimeBy(32);height()}
        assertEquals(collapsed,height())
    }
    @Test fun previewScrollsBeyondTextureLimitsAndCanZoomWithoutDecodingWholeImage() = runBlocking {
        val context=ApplicationProvider.getApplicationContext<android.content.Context>()
        val file=File(context.filesDir,"analysis-images/tiles-test.png").apply{parentFile!!.mkdirs()}
        val stripe=Bitmap.createBitmap(1200,256,Bitmap.Config.ARGB_8888)
        file.outputStream().use {stream->val png=StripPngWriter(stream,1200,18000);for(top in 0 until 18000 step 256){stripe.eraseColor(Color.rgb(20,40+(top/256)%120,80));png.write(stripe,minOf(256,18000-top))};png.finish()}
        stripe.recycle()
        compose.setContent {MaterialTheme {AnalysisImagePreview(file,onDismiss={})}}
        compose.onNodeWithContentDescription("保存到相册").assertExists()
        compose.onNodeWithContentDescription("放大图片").assertDoesNotExist()
        compose.onNodeWithContentDescription("缩小图片").assertDoesNotExist()
        compose.onNodeWithContentDescription("综合分析长图").performTouchInput {
            pinch(start0=center.copy(x=center.x-40f),start1=center.copy(x=center.x+40f),end0=center.copy(x=center.x-90f),end1=center.copy(x=center.x+90f))
        }
        compose.onNode(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription,"缩放 100%")).assertDoesNotExist()
        compose.onNodeWithContentDescription("综合分析长图").performScrollToIndex(17)
        compose.onNodeWithContentDescription("关闭分析图片").assertExists()
        Unit
    }
}
