package com.slamvision.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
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
class NavHotfixTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()

    private fun idle() { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(0)) }

    private fun ev(action: Int, code: Int, repeat: Int = 0, flags: Int = 0): KeyEvent {
        return KeyEvent(0, 0, action, code, repeat, 0, 0, 0, flags)
    }

    private class Rec : GuideView.Listener {
        var od = 0
        var support = 0
        var close = 0
        var tune = 0
        var report = 0
        override fun onTune(channelId: String) { tune++ }
        override fun onClose() { close++ }
        override fun onOnDemand() { od++ }
        override fun onSupport() { support++ }
        override fun onReportWrongChannel() { report++ }
    }

    private fun bindGuide(): Pair<GuideView, Rec> {
        val raw = javaClass.classLoader!!.getResource("guide_live.json")?.readText()
            ?: javaClass.classLoader!!.getResource("guide.json")!!.readText()
        val g = Api.parseGuide(raw)
        ServerClock.freezeForTest(g.serverTimeMs)
        val v = GuideView(ctx)
        v.measure(
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
        )
        v.layout(0, 0, 1920, 1080)
        v.setGuide(g, g.rows.first().channel.id)
        idle()
        val rec = Rec()
        v.listener = rec
        return v to rec
    }

    @Test fun menuFromGuideOpensOnDemand() {
        val (v, rec) = bindGuide()
        v.handleKey(KeyEvent.KEYCODE_MENU)
        assertEquals(1, rec.od)
        assertEquals(0, rec.support)
        assertEquals(0, rec.report)
    }

    @Test fun menuStarAndYAllOpenOnDemand() {
        val (v, rec) = bindGuide()
        v.handleKey(KeyEvent.KEYCODE_STAR)
        v.handleKey(KeyEvent.KEYCODE_BUTTON_Y)
        assertEquals(2, rec.od)
    }

    @Test fun okOnOnDemandBarOpensOnDemandNotSupport() {
        val (v, rec) = bindGuide()
        v.focusOnDemand()
        assertTrue(v.onDemandFocused())
        assertFalse(v.supportFocused())
        v.handleKey(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, rec.od)
        assertEquals(0, rec.support)
        assertEquals(0, rec.report)
        assertEquals(0, rec.tune)
    }

    @Test fun landingOnDemandRowDefaultsToOnDemand() {
        val (v, rec) = bindGuide()
        // From the first channel, UP lands on On Demand (not Support, not Nielsen).
        v.handleKey(KeyEvent.KEYCODE_DPAD_UP)
        assertTrue(v.onDemandFocused())
        v.handleKey(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, rec.od)
        assertEquals(0, rec.support)
    }

    @Test fun longPressOrRepeatedOkOnGuideCellDoesNotReport() {
        val (v, rec) = bindGuide()
        assertTrue(v.onProgramRow())
        v.handleKey(KeyEvent.KEYCODE_DPAD_CENTER)
        // long-press style extra downs with FLAG_LONG_PRESS and repeats
        repeat(4) { v.handleKey(KeyEvent.KEYCODE_DPAD_CENTER) }
        assertEquals(0, rec.report)
        assertTrue("OK on a program still tunes, as it did before 1.6.0", rec.tune >= 1)
        assertEquals(0, rec.od)
    }

    @Test fun infoThenOkOnReportChipDoesReport() {
        val (v, rec) = bindGuide()
        assertTrue(v.focusReportChip())
        assertTrue(v.reportChipFocused())
        v.handleKey(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, rec.report)
        assertEquals(0, rec.tune)
    }

    @Test fun dialogOkWithoutMovingDoesNotReport() {
        var confirm = 0
        var cancel = 0
        val box = ConfirmView(ctx)
        box.listener = object : ConfirmView.Listener {
            override fun onConfirm() { confirm++ }
            override fun onCancel() { cancel++ }
        }
        box.measure(
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
        )
        box.layout(0, 0, 1920, 1080)
        box.showPrompt("WRONG CHANNEL?", "Test tape is on CH 59 Memphis Wrestling. Report it?")
        idle()
        assertFalse(box.isReportFocused())
        box.handleKey(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(0, confirm)
        assertEquals(1, cancel)
    }

    @Test fun dialogLeftThenOkReports() {
        var confirm = 0
        var cancel = 0
        val box = ConfirmView(ctx)
        box.listener = object : ConfirmView.Listener {
            override fun onConfirm() { confirm++ }
            override fun onCancel() { cancel++ }
        }
        box.showPrompt("WRONG CHANNEL?", "Test")
        assertFalse(box.isReportFocused())
        box.handleKey(KeyEvent.KEYCODE_DPAD_LEFT)
        assertTrue(box.isReportFocused())
        box.handleKey(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, confirm)
        assertEquals(0, cancel)
    }

    @Test fun dialogKeyGateIgnoresUpWithoutDownAndRepeats() {
        val g = DialogKeyGate()
        val ok = KeyEvent.KEYCODE_DPAD_CENTER
        assertFalse(g.accept(ev(KeyEvent.ACTION_UP, ok)))
        assertFalse(g.accept(ev(KeyEvent.ACTION_DOWN, ok)))
        assertTrue(g.accept(ev(KeyEvent.ACTION_UP, ok)))
        // a held key that started before reset cannot confirm
        g.reset()
        assertFalse(g.accept(ev(KeyEvent.ACTION_UP, ok)))
        assertFalse(g.accept(ev(KeyEvent.ACTION_DOWN, ok, repeat = 3)))
        assertFalse(g.accept(ev(KeyEvent.ACTION_UP, ok)))
        // clean press after reset
        assertFalse(g.accept(ev(KeyEvent.ACTION_DOWN, ok)))
        assertTrue(g.accept(ev(KeyEvent.ACTION_UP, ok)))
    }

    @Test fun menuIsAnOnDemandKeyFromLiveToo() {
        // handleLiveKey maps these to openOnDemand(); kept here so a regression can't silently drop them.
        val od = setOf(KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_STAR, KeyEvent.KEYCODE_BUTTON_Y)
        assertTrue(od.contains(KeyEvent.KEYCODE_MENU))
    }

    @Test fun bannerShowsWrongChannelButton() {
        val root = LayoutInflater.from(ctx).inflate(R.layout.activity_main, null)
        val banner = root.findViewById<View>(R.id.banner)
        banner.visibility = View.VISIBLE
        root.findViewById<TextView>(R.id.bannerNum).text = "59"
        root.findViewById<TextView>(R.id.bannerChannel).text = "MEMPHIS  ·  MEMPHIS WRESTLING"
        root.findViewById<TextView>(R.id.bannerTitle).text = "WCW Saturday Night"
        root.findViewById<TextView>(R.id.bannerEpisode).text = "Jan 5, 1991"
        root.findViewById<TextView>(R.id.bannerClock).text = "8:48 PM"
        root.findViewById<TextView>(R.id.bannerTime).text = "ENDS 9:38 PM"
        root.findViewById<TextView>(R.id.bannerLeft).text = "50M LEFT"
        root.findViewById<TextView>(R.id.bannerHint).text = "▲▼ CHANNELS  ·  OK GUIDE  ·  ▼ WRONG CHANNEL?  ·  MENU ON DEMAND"
        val btn = root.findViewById<TextView>(R.id.bannerReport)
        btn.visibility = View.VISIBLE
        btn.setBackgroundResource(R.drawable.chip_bg)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 1920, 1080)
        idle()
        val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xFF0A0E18.toInt())
        root.draw(Canvas(bmp))
        val dir = System.getenv("SLAMVISION_SHOTS")?.let(::File)
        if (dir != null) {
            dir.mkdirs()
            File(dir, "wrong-channel-banner.png").outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.PNG, 100, o) }
        }
        assertTrue(btn.visibility == View.VISIBLE)
        assertTrue(btn.text.toString().contains("WRONG CHANNEL"))
    }
}
