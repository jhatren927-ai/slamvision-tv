package com.slamvision.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w1920dp-h1080dp-land-xhdpi")
class SupportNoteTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()
    private fun prefs() = ctx.getSharedPreferences("sv_note_test_${System.nanoTime()}", Context.MODE_PRIVATE)
    private fun idle() { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(0)) }

    @Test fun skipsVeryFirstLaunch() {
        val p = prefs()
        assertFalse(SupportNote.onAppStart(p, now = 1_000L))
        assertTrue(p.getBoolean(SupportNote.PREF_LAUNCHED, false))
        assertEquals(0L, p.getLong(SupportNote.PREF_SHOWN_AT, 0L))
    }

    @Test fun showsOnSecondLaunchIfNeverShown() {
        val p = prefs()
        assertFalse(SupportNote.onAppStart(p, now = 1_000L))
        assertTrue(SupportNote.onAppStart(p, now = 2_000L))
    }

    @Test fun hidesForSevenDaysAfterShown() {
        val p = prefs()
        SupportNote.onAppStart(p, now = 1_000L)
        assertTrue(SupportNote.onAppStart(p, now = 2_000L))
        val shownAt = 10_000L
        SupportNote.markShown(p, shownAt)
        assertFalse(SupportNote.onAppStart(p, now = shownAt + SupportNote.INTERVAL_MS - 1))
        assertTrue(SupportNote.onAppStart(p, now = shownAt + SupportNote.INTERVAL_MS))
    }

    @Test fun copyIsExact() {
        assertEquals("A NOTE FROM JUSTIN", SupportNote.TITLE)
        assertEquals("OK  WATCH NOW", SupportNote.HINT)
        assertEquals(3, SupportNote.PARAGRAPHS.size)
        assertEquals(
            "SlamVision is a one-person project that I build and pay for myself.",
            SupportNote.PARAGRAPHS[0],
        )
        assertEquals(
            "If you enjoy it and want to help keep it running, you can chip in anytime at the link.",
            SupportNote.PARAGRAPHS[1],
        )
        assertEquals("Thank you for watching.", SupportNote.PARAGRAPHS[2])
    }

    @Test fun rendersNoteCard() {
        val v = SupportNoteView(ctx)
        v.measure(
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
        )
        v.layout(0, 0, 1920, 1080)
        v.show()
        idle()
        val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        // Stand in for dimmed live TV behind the overlay.
        bmp.eraseColor(Color.rgb(18, 32, 80))
        v.draw(Canvas(bmp))
        val dir = System.getenv("SLAMVISION_SHOTS")?.let(::File) ?: File("/workspace/slamvision-android/docs")
        dir.mkdirs()
        File(dir, "support-note.png").outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.PNG, 100, o) }
        assertTrue(File(dir, "support-note.png").length() > 1_000)
    }

    @Test fun showsAgainAtOrAfterSevenDays() {
        val p = prefs()
        assertFalse(SupportNote.onAppStart(p, now = 0L))
        SupportNote.markShown(p, now = 0L)
        assertFalse(SupportNote.onAppStart(p, now = SupportNote.INTERVAL_MS - 1))
        assertTrue(SupportNote.onAppStart(p, now = SupportNote.INTERVAL_MS))
    }

    @Test fun notShownWithinSevenDays() {
        val p = prefs()
        assertFalse(SupportNote.onAppStart(p, now = 0L))
        SupportNote.markShown(p, now = 1_000L)
        assertFalse(SupportNote.onAppStart(p, now = 1_000L + 6L * 24 * 60 * 60 * 1000))
    }

    private fun press(activity: MainActivity, code: Int) {
        assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)))
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        idle()
    }

    private fun activityCreated(): MainActivity =
        Robolectric.buildActivity(MainActivity::class.java).create().get()

    @Test fun okAndBackDismissNoteToLiveTv() {
        val a = activityCreated()
        a.debugShowSupportNote()
        assertTrue(a.debugNoteVisible())
        press(a, KeyEvent.KEYCODE_DPAD_CENTER)
        assertFalse("OK should close the note", a.debugNoteVisible())
        assertFalse("OK must not open the guide", a.debugGuideVisible())
        assertFalse("OK must not open On Demand", a.debugOdVisible())
        assertFalse("OK must not open a report dialog", a.debugConfirmVisible())

        a.debugShowSupportNote()
        assertTrue(a.debugNoteVisible())
        press(a, KeyEvent.KEYCODE_BACK)
        assertFalse("BACK should close the note", a.debugNoteVisible())
        assertFalse(a.debugGuideVisible())
        assertFalse(a.debugOdVisible())
        assertFalse(a.debugConfirmVisible())
    }

    @Test fun okOnNoteDoesNotAlsoOpenGuideOrReport() {
        val a = activityCreated()
        a.debugShowSupportNote()
        // Same key event sequence a Fire TV remote sends for a single OK press.
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
        val up = KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER)
        a.dispatchKeyEvent(down)
        a.dispatchKeyEvent(up)
        idle()
        assertFalse(a.debugNoteVisible())
        assertFalse(a.debugGuideVisible())
        assertFalse(a.debugOdVisible())
        assertFalse(a.debugConfirmVisible())
    }

    @Test fun menuAndOkOpenOnDemandAfterNoteDismissed() {
        val a = activityCreated()
        a.debugShowSupportNote()
        press(a, KeyEvent.KEYCODE_BACK)
        assertFalse(a.debugNoteVisible())

        press(a, KeyEvent.KEYCODE_MENU)
        assertTrue("MENU should open On Demand after the note is gone", a.debugOdVisible())
        assertFalse(a.debugNoteVisible())

        // Back out of On Demand if the key is handled, then open the guide's path:
        // a second activity: dismiss note, focus isn't in OD... use a fresh activity
        val b = activityCreated()
        b.debugShowSupportNote()
        press(b, KeyEvent.KEYCODE_DPAD_CENTER)
        assertFalse(b.debugNoteVisible())
        assertFalse(b.debugGuideVisible())
        // MENU still works on this instance too
        press(b, KeyEvent.KEYCODE_MENU)
        assertTrue(b.debugOdVisible())
    }
}
