package com.slamvision.tv

import android.os.Looper
import android.view.KeyEvent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** The real activity: BACK on live TV opens the menu; its first choice is On Demand, the second Search Archive.org. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi")
class BackMenuActivityTest {
    private fun idle() { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10)) }

    private fun press(a: MainActivity, code: Int) {
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); idle()
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)); idle()
    }

    @Test fun backThenOkOpensOnDemand() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        press(a, KeyEvent.KEYCODE_BACK)
        assertTrue("BACK on live TV opens the menu", a.debugExitMenuVisible())
        assertFalse(a.isFinishing)
        press(a, KeyEvent.KEYCODE_DPAD_CENTER)
        assertFalse(a.debugExitMenuVisible())
        assertTrue("first choice is On Demand", a.debugOdVisible())
        assertFalse(a.isFinishing)
    }

    @Test fun backMenuSearchOpensArchiveSearchAndBackGoesToOnDemand() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        press(a, KeyEvent.KEYCODE_BACK)
        press(a, KeyEvent.KEYCODE_DPAD_RIGHT)
        press(a, KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue("second choice is Search Archive.org", a.debugArchiveVisible())
        press(a, KeyEvent.KEYCODE_BACK)
        assertFalse(a.debugArchiveVisible())
        assertTrue("BACK from search lands in On Demand", a.debugOdVisible())
    }

    @Test fun backTwiceKeepsWatching() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        press(a, KeyEvent.KEYCODE_BACK)
        press(a, KeyEvent.KEYCODE_BACK)
        assertFalse(a.debugExitMenuVisible())
        assertFalse(a.debugOdVisible())
        assertFalse(a.isFinishing)
        // LEAVE is the last choice and really leaves
        press(a, KeyEvent.KEYCODE_BACK)
        repeat(5) { press(a, KeyEvent.KEYCODE_DPAD_RIGHT) }  // LEAVE is last, with or without FIND ANOTHER COPY
        press(a, KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue(a.isFinishing)
    }

    @Test fun findAnotherCopyIsThirdWhileATapeIsOn() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        idle()
        a.debugOpenExitMenu("WWF Raw 1997")
        assertTrue(a.debugExitMenuVisible())
        press(a, KeyEvent.KEYCODE_DPAD_RIGHT)
        press(a, KeyEvent.KEYCODE_DPAD_RIGHT)
        press(a, KeyEvent.KEYCODE_DPAD_CENTER)
        assertFalse(a.debugExitMenuVisible())
        assertTrue("FIND ANOTHER COPY opens Search Archive.org", a.debugArchiveVisible())
        assertTrue("…showing other copies", a.debugArchiveAltMode())
        assertFalse(a.isFinishing)
    }
}
