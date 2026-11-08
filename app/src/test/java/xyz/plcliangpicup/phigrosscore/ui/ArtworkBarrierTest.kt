package xyz.plcliangpicup.phigrosscore.ui

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.plcliangpicup.phigrosscore.data.MusicGameStatus

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArtworkBarrierTest {
    @get:Rule val compose=createAndroidComposeRule<ComponentActivity>()
    @Test fun decodedMultiplayerClueAcknowledgesReadyWithoutRevealingUntilPlaying() {
        val bitmap=Bitmap.createBitmap(960,540,Bitmap.Config.ARGB_8888)
        var status by mutableStateOf(MusicGameStatus(gameId="room",kind="guess",mode="public",phase="loading"))
        var acknowledgements=0
        compose.setContent {MaterialTheme {GameArtwork(MusicGameUiState(game=status,artworkBitmap=bitmap),300.dp,{acknowledgements++},{fail("Prepared clue must not fail")})}}
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithContentDescription("本轮曲绘局部线索").assertDoesNotExist()
        compose.runOnIdle {assertEquals(1,acknowledgements);status=status.copy(artworkReady=true)}
        compose.onNodeWithContentDescription("本轮曲绘局部线索").assertDoesNotExist()
        compose.runOnIdle {status=status.copy(phase="playing")}
        compose.onNodeWithContentDescription("本轮曲绘局部线索").assertExists()
        compose.runOnIdle {status=status.copy(round=2,phase="loading",artworkReady=false)}
        compose.onNodeWithContentDescription("本轮曲绘局部线索").assertDoesNotExist()
    }
    @Test fun singlePlayerKeepsItsReadyAfterDisplayBehavior() {
        val bitmap=Bitmap.createBitmap(960,540,Bitmap.Config.ARGB_8888)
        var acknowledgements=0
        val status=MusicGameStatus(gameId="single",kind="guess",mode="single",phase="loading")
        compose.setContent {MaterialTheme {GameArtwork(MusicGameUiState(game=status,artworkBitmap=bitmap),300.dp,{acknowledgements++},{})}}
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithContentDescription("本轮曲绘局部线索").assertExists()
        compose.runOnIdle {assertEquals(1,acknowledgements)}
    }
}
