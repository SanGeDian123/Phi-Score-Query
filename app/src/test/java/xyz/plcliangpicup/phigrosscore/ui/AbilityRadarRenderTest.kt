package xyz.plcliangpicup.phigrosscore.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.plcliangpicup.phigrosscore.data.AbilityAxis
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AbilityRadarRenderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var view: View? = null
    private val sample = listOf("读谱", "底力", "协调", "多指", "定位").zip(listOf(16.50,16.30,16.60,16.10,16.20))
        .mapIndexed { i, (name, score) -> AbilityAxis("d$i", name, score, 6, 4, false) }
    private fun render(dark: Boolean = false, axes: List<AbilityAxis> = sample, fontScale: Float = 1f) {
        compose.setContent {
            view = LocalView.current
            PhigrosScoreTheme(dark) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("综合分析", style = MaterialTheme.typography.headlineMedium)
                            Text("已覆盖 30 / 30 张谱面", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Card { AbilityRadar(axes, 19.0) }
                            Text("各维度等效 RKS", style = MaterialTheme.typography.titleSmall)
                            axes.take(5).forEach { axis ->
                                Row(Modifier.fillMaxWidth()) { Text(axis.name, Modifier.weight(1f)); Text(axis.score?.let { "%.2f".format(it) } ?: "—", color = MaterialTheme.colorScheme.primary) }
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1000)
    }
    private fun save(name: String) {
        compose.runOnIdle {
            val root = checkNotNull(view)
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap))
            val output = File("D:/CodexBuild/PSQ-AbilityRadar-20261107/previews", name)
            output.parentFile?.mkdirs()
            output.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
    @Test fun exampleTendencyAndAbsoluteViewsUseTheSameScores() {
        render()
        compose.onNode(hasContentDescription("能力倾向图，均值 16.34", substring = true)).assertExists()
        save("phone-tendency-light.png")
        compose.onNodeWithText("实力").performClick()
        compose.onNode(hasContentDescription("绝对实力图，从零起算", substring = true)).assertExists()
        compose.onNode(hasContentDescription("协调 16.6000", substring = true)).assertExists()
        save("phone-absolute-light.png")
    }
    @Test fun darkTendencyPreview() { render(dark = true); save("phone-tendency-dark.png") }
    @Test @Config(qualifiers = "w900dp-h660dp-land-mdpi") fun sideBySideExamplePreview() {
        compose.setContent {
            view = LocalView.current
            PhigrosScoreTheme(false) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("综合分析", style = MaterialTheme.typography.headlineMedium)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Card(Modifier.weight(1f)) { AbilityRadar(sample, 19.0) }
                            Card(Modifier.weight(1f)) { AbilityRadar(sample, 19.0, initialRelative = false) }
                        }
                    }
                }
            }
        }
        compose.waitForIdle(); compose.mainClock.advanceTimeBy(1000)
        save("radar-comparison-clean.png")
    }
    @Test @Config(qualifiers = "w320dp-h900dp-port-mdpi") fun eightDimensionsMissingAndLargeText() {
        val axes = sample + listOf(AbilityAxis("six", "长名称能力维度", 16.0, 1, 1, true), AbilityAxis("seven", "新增能力维度", 16.3, 5, 4, false), AbilityAxis("eight", "节奏", null, 0, 0, true))
        render(axes = axes, fontScale = 1.3f)
        compose.onNode(hasContentDescription("节奏 暂无数据", substring = true)).assertExists()
        compose.onNode(hasContentDescription("初步结果", substring = true)).assertExists()
        save("phone-eight-large-text.png")
    }
}
