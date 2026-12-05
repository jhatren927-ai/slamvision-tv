package com.slamvision.tv

import android.view.KeyEvent

/**
 * Delivers a dialog command only on ACTION_UP whose ACTION_DOWN arrived
 * while the dialog was already showing. Repeats are ignored, so a key that
 * was held before the dialog opened cannot confirm it.
 */
class DialogKeyGate {
    private val down = HashSet<Int>()

    fun reset() { down.clear() }

    /** @return true if this event should be applied as a dialog command. */
    fun accept(event: KeyEvent): Boolean {
        if (event.repeatCount > 0) return false
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> { down.add(event.keyCode); false }
            KeyEvent.ACTION_UP -> down.remove(event.keyCode)
            else -> false
        }
    }
}
