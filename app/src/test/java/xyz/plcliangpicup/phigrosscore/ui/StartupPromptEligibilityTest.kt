package xyz.plcliangpicup.phigrosscore.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.plcliangpicup.phigrosscore.data.AppAnnouncement
import xyz.plcliangpicup.phigrosscore.data.LoginProgress

class StartupPromptEligibilityTest {
    private val readyHome = AppUiState(
        isLoggedIn = true,
        startupAnnouncementChecked = true,
        showNavigationGuide = false,
    )

    @Test fun `startup prompts wait until login and the initial checks finish`() {
        assertFalse(readyHome.copy(isLoggedIn = false).canScheduleStartupPrompt())
        assertFalse(readyHome.copy(loginProgress = LoginProgress.Exchanging).canScheduleStartupPrompt())
        assertFalse(readyHome.copy(startupAnnouncementChecked = false).canScheduleStartupPrompt())
        assertFalse(readyHome.copy(isCheckingAppUpdate = true).canScheduleStartupPrompt())
        assertFalse(readyHome.copy(isLoading = true).canScheduleStartupPrompt())
        assertTrue(readyHome.canScheduleStartupPrompt())
    }

    @Test fun `startup prompts wait while the user is using another feature or onboarding`() {
        assertFalse(readyHome.copy(page = AppPage.SONG).canScheduleStartupPrompt())
        assertFalse(readyHome.copy(showNavigationGuide = true).canScheduleStartupPrompt())
        assertFalse(readyHome.copy(timeRewindMode = true).canScheduleStartupPrompt())
        assertFalse(readyHome.copy(isOffline = true).canScheduleStartupPrompt())
    }

    @Test fun `the inline navigation guide does not indefinitely block announcements`() {
        val announcement = AppAnnouncement(id = "test", title = "公告", body = "内容")
        val newUser = readyHome.copy(showNavigationGuide = true, announcement = announcement)
        assertFalse(newUser.copy(isLoggedIn = false).canScheduleStartupPrompt())
        assertTrue(newUser.canScheduleStartupPrompt())
    }

    @Test fun `sponsor waits for the silent startup save refresh`() {
        val refreshing = readyHome.copy(startupSaveRefreshPending = true, isLoading = false)
        assertFalse(refreshing.canScheduleStartupPrompt())
        assertTrue(refreshing.copy(startupSaveRefreshPending = false).canScheduleStartupPrompt())
        assertTrue(readyHome.copy(autoRefreshOnLaunch = false).canScheduleStartupPrompt())
    }

    @Test fun `the silent save refresh only delays the sponsor prompt`() {
        val refreshing = readyHome.copy(startupSaveRefreshPending = true)
        assertTrue(refreshing.copy(showExperienceSurveyPrompt = true).canScheduleStartupPrompt())
        val announcement = AppAnnouncement(id = "test", title = "公告", body = "内容")
        assertTrue(refreshing.copy(announcement = announcement).canScheduleStartupPrompt())
    }
}
