package xyz.plcliangpicup.phigrosscore.data

import android.content.SharedPreferences
import java.time.Duration

private const val VISIT_COUNT_KEY = "sponsor_prompt_visit_count"
private const val PROMPT_SHOWN_KEY = "sponsor_prompt_shown"
private const val LAST_PROMPT_KEY = "sponsor_prompt_last_at"
private const val FIRST_PROMPT_VISIT = 5
private const val REPEAT_VISITS = 10
private val repeatInterval = Duration.ofHours(48).toMillis()

// Keep the opt-out separate from the nickname preference and from other logins.
internal fun suppressSponsorPrompt(preferences: SharedPreferences, owner: String) {
    preferences.edit().putBoolean("sponsor_prompt_disabled_$owner", true).apply()
}

internal fun sponsorPromptSuppressed(preferences: SharedPreferences, owner: String?): Boolean =
    owner == null || preferences.getBoolean("sponsor_prompt_disabled_$owner", false)

internal fun claimSponsorPromptForVisit(
    preferences: SharedPreferences,
    now: Long = System.currentTimeMillis(),
): Boolean {
    val visits = preferences.getInt(VISIT_COUNT_KEY, 0)
    val lastPrompt = preferences.getLong(LAST_PROMPT_KEY, 0L)
    val legacyPrompt = lastPrompt == 0L && preferences.getBoolean(PROMPT_SHOWN_KEY, false)
    val show = when {
        legacyPrompt -> false
        lastPrompt == 0L -> visits >= FIRST_PROMPT_VISIT - 1
        else -> visits >= REPEAT_VISITS && now - lastPrompt > repeatInterval
    }
    val update = preferences.edit()
    if (show || legacyPrompt) {
        update.putLong(LAST_PROMPT_KEY, now).putInt(VISIT_COUNT_KEY, 0)
            .putBoolean(PROMPT_SHOWN_KEY, true)
    } else if (lastPrompt == 0L) {
        update.putInt(VISIT_COUNT_KEY, visits + 1)
    }
    update.apply()
    return show
}

internal fun completeSponsorVisit(preferences: SharedPreferences) {
    if (preferences.getLong(LAST_PROMPT_KEY, 0L) == 0L) return
    val visits = preferences.getInt(VISIT_COUNT_KEY, 0)
    if (visits < REPEAT_VISITS) {
        preferences.edit().putInt(VISIT_COUNT_KEY, visits + 1).apply()
    }
}
