package com.slamvision.tv

import java.util.Calendar
import java.util.TimeZone

object TimeUtil {
    private val ISO = Regex(
        """^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})(?::(\d{2})(?:\.(\d+))?)?(Z|[+-]\d{2}:?\d{2})?$"""
    )

    /** Parses ISO-8601 timestamps like 2026-11-16T03:30:55.554134Z. No zone = UTC. Returns null if unparseable. */
    fun parseIso(s: String?): Long? {
        if (s.isNullOrBlank()) return null
        val m = ISO.matchEntire(s.trim()) ?: return null
        val g = m.groupValues
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.clear()
        cal.set(g[1].toInt(), g[2].toInt() - 1, g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].ifEmpty { "0" }.toInt())
        var ms = cal.timeInMillis
        if (g[7].isNotEmpty()) ms += (g[7] + "000").substring(0, 3).toLong()
        val zone = g[8]
        if (zone.isNotEmpty() && zone != "Z") {
            val sign = if (zone[0] == '-') -1 else 1
            val digits = zone.substring(1).replace(":", "")
            val offMin = digits.substring(0, 2).toInt() * 60 + digits.substring(2, 4).toInt()
            ms -= sign * offMin * 60_000L
        }
        return ms
    }

    /** "1H 12M LEFT" style remaining-time text. */
    fun remaining(ms: Long): String {
        if (ms <= 0) return "ENDING"
        val totalMin = (ms + 59_999) / 60_000
        val h = totalMin / 60
        val m = totalMin % 60
        return when {
            h > 0 && m > 0 -> "${h}H ${m}M LEFT"
            h > 0 -> "${h}H LEFT"
            else -> "${m}M LEFT"
        }
    }

    /** Floor to the previous half hour. */
    fun floorHalfHour(ms: Long): Long = ms - ms.mod(30 * 60_000L)
}

/** Keeps the TV in step with the server's clock even if the device clock is off. */
object ServerClock {
    @Volatile var skewMs: Long = 0
        private set
    @Volatile var synced = false
        private set
    @Volatile private var frozenMs: Long? = null

    fun now(): Long = frozenMs ?: (System.currentTimeMillis() + skewMs)

    fun update(serverMs: Long, localBeforeMs: Long, localAfterMs: Long) {
        skewMs = serverMs - (localBeforeMs + localAfterMs) / 2
        synced = true
    }

    /** Test-only. Pass null to return to the real clock. */
    fun freezeForTest(ms: Long?) {
        frozenMs = ms
    }
}
