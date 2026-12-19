package xyz.plcliangpicup.phigrosscore.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h850dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AppMotionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    // The paused Compose clock does not drive Android's view traversal in Robolectric.
    private fun renderFrame(milliseconds: Long, update: () -> Unit) {
        compose.runOnUiThread {
            update()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeBy(milliseconds)
        compose.runOnIdle {
            val root = compose.activity.window.decorView
            root.measure(android.view.View.MeasureSpec.makeMeasureSpec(root.width, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(root.height, android.view.View.MeasureSpec.EXACTLY))
            root.layout(0, 0, root.width, root.height)
        }
    }

    @Test fun classicScoreStaysUntilArtworkSucceeds() {
        val context = compose.activity
        val ready = kotlinx.coroutines.CompletableDeferred<Unit>()
        val image = android.graphics.Bitmap.createBitmap(720, 380, android.graphics.Bitmap.Config.ARGB_8888)
        val loader = coil.ImageLoader.Builder(context).components {
            add(coil.intercept.Interceptor { chain ->
                ready.await()
                chain.proceed(chain.request.newBuilder().data(image).build())
            })
        }.build()
        val previous = coil.Coil.imageLoader(context)
        coil.Coil.setImageLoader(loader)
        try {
            val item = xyz.plcliangpicup.phigrosscore.data.B30Item(
                1, "BEST", "preview", "Preview", difficulty = "IN", rks = 15.0,
            )
            compose.setContent {
                CompositionLocalProvider(LocalNewUi provides true) {
                    PhigrosScoreTheme(false) { B30Row(item) }
                }
            }
            compose.onNodeWithText("1").assertIsDisplayed()
            compose.onNodeWithText("#1").assertDoesNotExist()
            ready.complete(Unit)
            compose.waitUntil(5000) { compose.onAllNodesWithText("#1").fetchSemanticsNodes().isNotEmpty() }
            compose.waitForIdle()
            compose.onNodeWithText("#1").assertIsDisplayed()
            compose.onNodeWithText("1").assertDoesNotExist()
        } finally {
            coil.Coil.setImageLoader(previous)
            loader.shutdown()
        }
    }

    @Test fun reversingNavigationKeepsOnlyTheSelectedPage() {
        val page = mutableStateOf(0)
        val modern = mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalNewUi provides modern.value) {
                PageTransition(page.value, direction = { from, to -> to.compareTo(from) }) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("page-$it") }
                }
            }
        }
        val start = compose.onNodeWithText("page-0").assertIsDisplayed().fetchSemanticsNode().boundsInRoot.left
        compose.mainClock.autoAdvance = false
        for (appearance in listOf(true, false)) {
            modern.value = appearance
            for (target in listOf(1, 2, 0, 2, 1, 0)) {
                renderFrame(48) { page.value = target }
                compose.onAllNodes(hasText("page-", substring = true)).assertCountEquals(1)
                val active = compose.onNodeWithText("page-$target")
                val bounds = active.fetchSemanticsNode().boundsInRoot
                org.junit.Assert.assertTrue("Selected page bounds: $bounds", bounds.width > 0 && bounds.height > 0)
                active.assertIsDisplayed()
            }
        }
        compose.mainClock.advanceTimeBy(300)
        assertEquals(start, compose.onNodeWithText("page-0").fetchSemanticsNode().boundsInRoot.left, .1f)
    }

    @Test fun drawerClosesAfterItsExitMotionAndDismissesOnlyOnce() {
        var dismissed = 0
        compose.setContent {
            PhigrosScoreTheme(false) {
                SwipeNavigationDrawer(
                    listOf(NavItem(AppPage.HOME, "Home", Icons.Default.Home)), AppPage.HOME,
                    onDismiss = { dismissed++ }, onPage = {},
                )
            }
        }
        compose.onNodeWithText("Home").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        compose.onNode(hasClickAction() and hasText("Home")).performClick()
        compose.mainClock.advanceTimeBy(50)
        assertEquals(0, dismissed)
        compose.mainClock.autoAdvance = true
        compose.runOnIdle { assertEquals(1, dismissed) }
    }

    @Test fun drawerDragFollowsTheFingerAndSettlesOnRelease() {
        var dismissed = 0
        compose.setContent {
            PhigrosScoreTheme(false) {
                SwipeNavigationDrawer(listOf(NavItem(AppPage.HOME, "Home", Icons.Default.Home)),
                    AppPage.HOME, onDismiss = { dismissed++ }, onPage = {})
            }
        }
        val title = compose.onNodeWithText("全部功能")
        val top = title.fetchSemanticsNode().boundsInRoot.top
        // The grab handle is directly above the title.
        title.performTouchInput {
            down(androidx.compose.ui.geometry.Offset(centerX, -16f))
            moveBy(androidx.compose.ui.geometry.Offset(0f, 30f))
        }
        compose.waitForIdle()
        org.junit.Assert.assertTrue(title.fetchSemanticsNode().boundsInRoot.top > top)
        title.performTouchInput { advanceEventTime(250); up() }
        compose.waitForIdle()
        assertEquals(0, dismissed)
        assertEquals(top, title.fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test fun rollingNumberSettlesAfterRoundingCarryAndImmediateDecrease() {
        val value = mutableStateOf(9.9999)
        compose.setContent {
            PhigrosScoreTheme(false) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    AnimatedRksNumber(value.value, 46.sp, animateDecrease = true)
                }
            }
        }
        compose.onNodeWithText("9.9999").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        renderFrame(80) { value.value = 10.0000 }
        val live = compose.onNodeWithText("10.0000")
        val bounds = live.fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue("Rolling RKS bounds: $bounds", bounds.width > 0 && bounds.height > 0)
        live.assertIsDisplayed()
        renderFrame(500) { value.value = 9.9981 }
        compose.onNodeWithText("9.9981").assertIsDisplayed()
        compose.onNodeWithText("10.0000").assertDoesNotExist()
    }
}
