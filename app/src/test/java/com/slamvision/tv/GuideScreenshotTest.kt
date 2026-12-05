package com.slamvision.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.TimeZone
import java.time.Duration

/**
 * Renders the live Channel Guide at 1920x1080 (10-foot TV size) against saved site data.
 * Set SLAMVISION_SHOTS to a folder and GUIDE_SHOT to a file name (default guide-current.png).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w1920dp-h1080dp-land-xhdpi")
class GuideScreenshotTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()

    private val ctx: Context = RuntimeEnvironment.getApplication()

    private var savedTz: TimeZone? = null

    @org.junit.Before fun pacific() {
        savedTz = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
    }

    @After fun thaw() {
        ServerClock.freezeForTest(null)
        savedTz?.let { TimeZone.setDefault(it) }
    }


    private fun idle() { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(0)) }

    private fun shot(v: View, name: String) {
        val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        idle()
        val dir = System.getenv("SLAMVISION_SHOTS")?.let(::File) ?: return
        dir.mkdirs()
        File(dir, name).outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.PNG, 100, o) }
    }

    private fun bind(g: Guide, tunedId: String?): GuideView {
        ServerClock.freezeForTest(g.serverTimeMs)
        val v = GuideView(ctx)
        v.measure(
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
        )
        v.layout(0, 0, 1920, 1080)
        v.setGuide(g, tunedId)
        idle()
        return v
    }

    private fun ratings(): List<RatingRow> =
        runCatching { Api.parseRatings(res("ratings.json")) }.getOrDefault(emptyList())

    @Test fun rendersGuideFromLiveSiteSnapshot() {
        // Prefer the snapshot captured from the live site; fall back to the older bundled feed.
        val raw = runCatching { res("guide_live.json") }.getOrElse { res("guide.json") }
        val g = Api.parseGuide(raw)
        assertTrue("guide should have many rows, got ${g.rows.size}", g.rows.size >= 90)
        assertTrue(g.windowEndMs > g.windowStartMs)
        val tuned = g.rows.firstOrNull { it.slots.any { s -> s.contains(g.serverTimeMs) } }?.channel?.id
            ?: g.rows[0].channel.id

        val ratings = ratings()
        val v = bind(g, tuned)
        v.setRatings(ratings)
        idle()
        val base = System.getenv("GUIDE_SHOT") ?: "guide-current.png"
        shot(v, base)

        // Move right if possible, then down a page — nothing should crash.
        v.handleKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        idle()
        v.handleKey(KeyEvent.KEYCODE_PAGE_DOWN)
        idle()
        shot(v, base.replace(".png", "-paged.png"))

        // Jump to a 3-digit channel if the site has one (column width check).
        val high = g.rows.indexOfFirst { it.channel.number >= 100 }
        if (high >= 0) {
            val v2 = bind(g, g.rows[high].channel.id)
            shot(v2, base.replace(".png", "-ch100.png"))
        }

        val od = bind(g, tuned)
        od.handleKey(KeyEvent.KEYCODE_DPAD_UP) // row 0 -> ON DEMAND
        idle()
        shot(od, base.replace(".png", "-ondemand.png"))

        val nielsen = bind(g, tuned)
        nielsen.setRatings(ratings)
        nielsen.focusNielsen(0)
        idle()
        shot(nielsen, "guide-ratings.png")

        for ((id, name) in listOf("rndm" to "guide-surprise.png", "tsn" to "guide-tsn.png", "memphis" to "guide-memphis.png")) {
            val row = g.rows.firstOrNull { it.channel.id == id } ?: continue
            val cv = bind(g, row.channel.id)
            cv.setRatings(ratings)
            idle()
            shot(cv, name)
        }

        val support = SupportView(ctx)
        support.measure(
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
        )
        support.layout(0, 0, 1920, 1080)
        support.show()
        idle()
        shot(support, "support.png")
        assertTrue(Support.URL == "https://ko-fi.com/V7V817OHB")
        assertTrue(Support.SHORT == "ko-fi.com/V7V817OHB")

        val box = ConfirmView(ctx)
        box.measure(
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
        )
        box.layout(0, 0, 1920, 1080)
        box.showPrompt(
            "WRONG CHANNEL?",
            "\"WCW Saturday Night\" is on CH 59 Memphis Wrestling. Report this tape as being on the wrong channel?",
        )
        idle()
        shot(box, "wrong-channel.png")
        assertTrue(g.rows.any { it.channel.id == "rndm" && it.channel.displayName() == "Surprise TV" })
        assertTrue(g.rows.any { it.channel.id == "tsn" })
        assertTrue(g.rows.any { it.channel.id == "memphis" })
    }
}
