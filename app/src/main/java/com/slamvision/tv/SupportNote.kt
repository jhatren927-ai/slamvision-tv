package com.slamvision.tv

import android.content.SharedPreferences

/**
 * Launch "Note from Justin" card. Shown at most once every 7 days, never on the
 * very first launch, and only at app start — never mid-session on a channel change.
 */
object SupportNote {
    const val PREF_LAUNCHED = "sv_has_launched"
    const val PREF_SHOWN_AT = "sv_support_note_at"
    const val INTERVAL_MS = 7L * 24 * 60 * 60 * 1000

    const val TITLE = "A NOTE FROM JUSTIN"
    const val HINT = "OK  WATCH NOW"

    val PARAGRAPHS: List<String> = listOf(
        "SlamVision is a one-person project that I build and pay for myself.",
        "If you enjoy it and want to help keep it running, you can chip in anytime at the link.",
        "Thank you for watching.",
    )

    /**
     * Call once per process in onCreate.
     * @return true if the note should be shown this launch (after live TV is up).
     */
    fun onAppStart(prefs: SharedPreferences, now: Long = System.currentTimeMillis()): Boolean {
        if (!prefs.getBoolean(PREF_LAUNCHED, false)) {
            prefs.edit().putBoolean(PREF_LAUNCHED, true).apply()
            return false
        }
        if (!prefs.contains(PREF_SHOWN_AT)) return true
        val last = prefs.getLong(PREF_SHOWN_AT, 0L)
        return now - last >= INTERVAL_MS
    }

    fun markShown(prefs: SharedPreferences, now: Long = System.currentTimeMillis()) {
        prefs.edit().putLong(PREF_SHOWN_AT, now).apply()
    }
}
