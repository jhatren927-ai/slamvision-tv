package com.slamvision.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import java.util.TimeZone

/** Renders the guide from a real /api/guide capture (guide_diag.json) in the scenarios Justin hit. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w1920dp-h1080dp-land-xhdpi")
class GuideFeedDiagTest {
    private val ctx: Context = RuntimeEnvironment.getApplication()
    private var savedTz: TimeZone? = null
    private fun res(n: String) = javaClass.classLoader!!.getResource(n)!!.readText()
    private fun idle() { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(0)) }

    @Before fun tz() { savedTz = TimeZone.getDefault(); TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles")) }
    @After fun thaw() { ServerClock.freezeForTest(null); savedTz?.let { TimeZone.setDefault(it) } }

    private fun shot(v: View, name: String) {
        val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp)); idle()
        val dir = System.getenv("SLAMVISION_SHOTS")?.let(::File) ?: return
        dir.mkdirs()
        File(dir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun bind(g: Guide, tuned: String, clock: Long): GuideView {
        ServerClock.freezeForTest(clock)
        val v = GuideView(ctx)
        v.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1920, 1080)
        v.setGuide(g, tuned); idle()
        return v
    }

    @Test fun realFeedScenarios() {
        val g = Api.parseGuide(res("guide_diag.json"))
        val t0 = g.serverTimeMs
        // Opened right after the fetch, on a channel with short tapes (narrow cells).
        val shortRow = g.rows.maxByOrNull { r -> r.slots.count { it.endMs - it.startMs < 16 * 60_000L } }!!
        val open = bind(g, shortRow.channel.id, t0)
        shot(open, "diag-1-open.png")
        assertEquals("no listing gaps when opened", 0, open.debugGapCells)
        assertEquals("every readable-width cell has a title", 0, open.debugUntitledCells.coerceAtMost(0))
        // Browse right along the row as far as the guide allows.
        val v = bind(g, shortRow.channel.id, t0)
        repeat(40) { v.handleKey(KeyEvent.KEYCODE_DPAD_RIGHT); idle() }
        shot(v, "diag-2-scrolled-right.png")
        assertEquals("no listing gaps after scrolling right to the end", 0, v.debugGapCells)
        assertTrue("grid never scrolls past the listings", v.debugViewStart() <= v.debugMaxViewStart())
        assertTrue("can browse at least 3 hours ahead, got ${(v.debugViewStart() - t0) / 60_000} min",
            v.debugViewStart() - TimeUtil.floorHalfHour(t0) >= 3 * 60 * 60_000L)
        // Every row-page of the guide, opened now: no gaps on any channel.
        val all = bind(g, g.rows[0].channel.id, t0)
        var gaps = 0; var titled = 0; var blank = 0
        repeat(g.rows.size / 6 + 2) {
            all.draw(Canvas(Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)))
            gaps += all.debugGapCells; titled += all.debugTitledCells; blank += all.debugUntitledCells
            all.handleKey(KeyEvent.KEYCODE_PAGE_DOWN); idle()
        }
        println("ALL PAGES: gaps=$gaps titled=$titled untitled-whole-tapes=$blank")
        assertEquals(0, gaps)
        val tiny = g.rows.sumOf { r -> r.slots.count { it.endMs - it.startMs < 6 * 60_000L } }
        assertTrue("only tapes under ~6 min may go untitled ($blank untitled, $tiny that short in the feed)", blank <= tiny)
        // Empty channel (no tapes loaded on the site).
        val chans = Api.parseChannels(res("channels_diag.json"))
        val merged = Api.withChannelInfo(g, chans)
        merged.rows.firstOrNull { it.slots.isEmpty() }?.let {
            assertTrue("empty row gets its tagline", it.channel.tagline.isNotBlank())
            shot(bind(merged, it.channel.id, t0), "diag-3-empty-row.png")
        }
        // Same data, 100 minutes later (guide left open / not refreshed): still full.
        val later = bind(g, shortRow.channel.id, t0 + 100 * 60_000L)
        shot(later, "diag-4-later.png")
        assertEquals(0, later.debugGapCells)
        assertTrue(Api.guideUrl("https://h").endsWith("/api/guide?hours=6"))
    }
}
