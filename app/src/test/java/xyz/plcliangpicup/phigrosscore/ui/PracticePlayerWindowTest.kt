package xyz.plcliangpicup.phigrosscore.ui

import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager.LayoutParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import xyz.plcliangpicup.phigrosscore.data.PracticeChartSource
import xyz.plcliangpicup.phigrosscore.data.PracticeCharts
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29, 35], qualifiers = "w780dp-h360dp-land-mdpi")
class PracticePlayerWindowTest {
    @Test fun restoresFullscreenOnFirstEntryAndReentry() {
        val context = RuntimeEnvironment.getApplication()
        val file = File.createTempFile("practice", ".pez", context.cacheDir)
        val source = PracticeChartSource("test", "Test", "IN", 12.0, file.name)
        val intent = Intent(context, PracticePlayerActivity::class.java)
            .putExtra(PracticePlayerActivity.EXTRA_CHART_PATH, file.absolutePath)
            .putExtra(PracticePlayerActivity.EXTRA_CHART_SOURCE, PracticeCharts.encodeSource(source))
        checkPlayerWindow(intent)
        checkPlayerWindow(Intent(intent).putExtra(PracticePlayerActivity.EXTRA_SEGMENT_MODE, true))
    }

    @Suppress("DEPRECATION")
    private fun checkPlayerWindow(intent: Intent) {
        Robolectric.buildActivity(PracticePlayerActivity::class.java, intent).use { controller ->
            val player = controller.create().get()
            assertFalse(player.isFinishing)
            // Test the window without starting chart decoding and audio playback.
            player.setContentView(View(player))
            controller.start().resume().visible()
            val window = player.window
            val decor = window.decorView

            fun checkRecovery(recover: () -> Unit) {
                window.attributes = window.attributes.apply {
                    layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                }
                if (Build.VERSION.SDK_INT >= 30) {
                    val types = WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
                    requireNotNull(window.insetsController).show(types)
                    assertTrue(decor.rootWindowInsets.isVisible(types))
                    recover()
                    assertFalse(decor.rootWindowInsets.isVisible(WindowInsets.Type.statusBars()))
                    assertFalse(decor.rootWindowInsets.isVisible(WindowInsets.Type.navigationBars()))
                    assertEquals(LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS,
                        window.attributes.layoutInDisplayCutoutMode)
                } else {
                    decor.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
                    recover()
                    val required = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_FULLSCREEN or
                        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    assertEquals(required, decor.systemUiVisibility and required)
                    assertEquals(LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES,
                        window.attributes.layoutInDisplayCutoutMode)
                }
            }

            player.onWindowFocusChanged(false)
            checkRecovery { player.onWindowFocusChanged(true) }
            controller.pause()
            checkRecovery { controller.resume() }
            checkRecovery { player.onConfigurationChanged(Configuration(player.resources.configuration)) }
        }
    }
}
