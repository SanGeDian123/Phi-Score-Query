package xyz.plcliangpicup.phigrosscore.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SponsorPromptHistoryTest {
    @Test fun sponsorOptOutSurvivesAccountSwitchAndDoesNotAffectOtherAccounts() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("sponsor-opt-out", Context.MODE_PRIVATE)
        assertTrue(sponsorPromptSuppressed(prefs, null))
        assertFalse(sponsorPromptSuppressed(prefs, "first"))
        suppressSponsorPrompt(prefs, "first")
        assertFalse(sponsorPromptSuppressed(prefs, "second"))
        assertTrue(sponsorPromptSuppressed(context.getSharedPreferences("sponsor-opt-out", Context.MODE_PRIVATE), "first"))
    }

    @Test fun firstFourVisitsStayQuietAndOnlyTheFifthClaimsThePrompt() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        fun visit() = claimSponsorPromptForVisit(context.getSharedPreferences("sponsor-history-test", Context.MODE_PRIVATE))

        repeat(4) { assertFalse(visit()) }
        assertTrue(visit())
        repeat(3) { assertFalse(visit()) }
    }

    @Test fun repeatNeedsBothTenCompletedVisitsAndMoreThanFortyEightHours() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val preferences = context.getSharedPreferences("sponsor-history-repeat", Context.MODE_PRIVATE)
        val first = 1_000L
        val boundary = first + 48L * 60 * 60 * 1000
        fun visit(now: Long) = claimSponsorPromptForVisit(preferences, now)

        repeat(4) { assertFalse(visit(first)) }
        assertTrue(visit(first))
        repeat(9) {
            completeSponsorVisit(preferences)
            assertFalse(visit(boundary + 1))
        }
        completeSponsorVisit(preferences)
        assertFalse(visit(boundary))
        assertTrue(visit(boundary + 1))
        assertFalse(visit(boundary + 1))
    }
}
