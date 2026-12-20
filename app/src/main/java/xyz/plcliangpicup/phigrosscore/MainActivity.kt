package xyz.plcliangpicup.phigrosscore

import android.content.Intent
import xyz.plcliangpicup.phigrosscore.data.BpClipboard
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import xyz.plcliangpicup.phigrosscore.ui.TestWelcomeDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.lifecycle.ViewModelProvider
import xyz.plcliangpicup.phigrosscore.data.AppRepository
import xyz.plcliangpicup.phigrosscore.data.SuggestionNotificationManager
import xyz.plcliangpicup.phigrosscore.ui.AppViewModel
import xyz.plcliangpicup.phigrosscore.ui.AppViewModelFactory
import xyz.plcliangpicup.phigrosscore.ui.PhigrosScoreApp
import xyz.plcliangpicup.phigrosscore.ui.PhigrosScoreTheme
import xyz.plcliangpicup.phigrosscore.ui.LocalMusicGames

class MainActivity : ComponentActivity() {
    private val testWelcome = mutableStateOf(false)
    private lateinit var appViewModel: AppViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        testWelcome.value = BuildConfig.TEST_CHANNEL && (savedInstanceState?.getBoolean("testWelcome", true) ?: true)
        val repository = AppRepository(applicationContext, BuildConfig.API_BASE_URL)
        appViewModel = ViewModelProvider(this, AppViewModelFactory(repository))[AppViewModel::class.java]
        openSuggestionFromIntent(intent)
        setContent {
            val state by appViewModel.state.collectAsState()
            SideEffect {
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !state.isDarkTheme
                    isAppearanceLightNavigationBars = !state.isDarkTheme
                }
            }
            PhigrosScoreTheme(darkTheme = state.isDarkTheme) {
                CompositionLocalProvider(LocalMusicGames provides appViewModel.musicGames) {
                    if (testWelcome.value) TestWelcomeDialog { testWelcome.value = false }
                    else PhigrosScoreApp(appViewModel)
                }
            }
        }
    }

    private var checkInvitation = false

    override fun onResume() {
        super.onResume()
        checkInvitation = true
        if (hasWindowFocus()) readBpInvitation()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && checkInvitation) readBpInvitation()
    }

    // Android only grants clipboard access to the focused app. Look at plain text
    // once per foreground visit; never resolve content URIs or store arbitrary text.
    private fun readBpInvitation() {
        checkInvitation = false
        BpClipboard.consume(this)?.let { appViewModel.pendingBpWatch.value = it }
    }

    override fun onStart() {
        super.onStart()
        appViewModel.startSongCatalogSync()
        xyz.plcliangpicup.phigrosscore.data.FeedbackNotificationManager.schedule(applicationContext)
    }

    override fun onStop() {
        appViewModel.stopSongCatalogSync()
        if (!isChangingConfigurations) appViewModel.finishSponsorVisit()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("testWelcome", testWelcome.value)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        if (BuildConfig.TEST_CHANNEL && intent.action == Intent.ACTION_MAIN) testWelcome.value = true
        super.onNewIntent(intent)
        setIntent(intent)
        openSuggestionFromIntent(intent)
    }

    private fun openSuggestionFromIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(xyz.plcliangpicup.phigrosscore.data.FeedbackNotificationManager.EXTRA_FEEDBACK, false) == true) {
            xyz.plcliangpicup.phigrosscore.ui.FeedbackNavigation.destination.value = "mine"
            intent.removeExtra(xyz.plcliangpicup.phigrosscore.data.FeedbackNotificationManager.EXTRA_FEEDBACK)
        }
        intent?.getStringExtra(SuggestionNotificationManager.EXTRA_POST_ID)
            ?.takeIf(String::isNotBlank)
            ?.let(appViewModel::openSuggestionPost)
        intent?.removeExtra(SuggestionNotificationManager.EXTRA_POST_ID)
    }
}
