package xyz.plcliangpicup.phigrosscore.data

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context

internal object BpClipboard {
    private fun prefs(context: Context) = context.getSharedPreferences("ban-pick", Context.MODE_PRIVATE)

    private fun mark(context: Context, stamp: Long, code: String?) {
        prefs(context).edit().putLong("handled-clip", stamp)
            .putString("unstamped-watch", if (stamp == 0L) code else null).apply()
    }

    fun share(context: Context, code: String): Boolean {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
        return try {
            clipboard.setPrimaryClip(ClipData.newPlainText("BP 观战口令", bpWatchPhrase(code)))
            // A host bringing PSQ back to the foreground should stay in their room.
            mark(context, clipboard.primaryClipDescription?.timestamp ?: 0L, code)
            true
        } catch (_: SecurityException) { false }
    }

    fun consume(context: Context): String? {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return null
        return try {
            val description = clipboard.primaryClipDescription ?: return null
            if (!description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN)) return null
            val stamp = description.timestamp
            val settings = prefs(context)
            if (stamp > 0 && settings.getLong("handled-clip", -1L) == stamp) return null
            val clip = clipboard.primaryClip ?: return null
            if (clip.itemCount != 1) return null
            val text = clip.getItemAt(0).text ?: return null
            val code = if (text.length <= 80) bpWatchCode(text.toString()) else null
            if (stamp == 0L && settings.getString("unstamped-watch", null) == code) return null
            mark(context, stamp, code)
            code
        } catch (_: SecurityException) { null }
    }
}
