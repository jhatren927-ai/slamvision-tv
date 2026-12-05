package com.slamvision.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import org.junit.Assert.assertEquals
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

/**
 * Drives the real On Demand view with the remote's keys against saved site data and renders it to PNGs
 * (written to ../docs when SLAMVISION_SHOTS is set). Also checks nothing crashes along the way.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi")
class OnDemandScreenshotTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()

    private val ctx: Context = RuntimeEnvironment.getApplication()
    private val played = ArrayList<Tape>()
    private var archiveOpened = 0

    private fun pageFor(q: OdQuery, page: Int): TapePage {
        if (page > 1) return TapePage(emptyList(), -1, page, false)
        return when {
            q.kind == OdQuery.Kind.NEW -> TapePage(Api.parseTapes(res("od_new40.json")), -1, 1, false)
            q.channelId == "memphis" && q.yearFrom == null -> Api.parseTapePage(res("od_memphis.json"))
            q.channelId == "wcw-ppv" -> Api.parseTapePage(res("od_wcwppv.json"))
            q.kind == OdQuery.Kind.SEARCH && q.q == "starrcade" -> Api.parseTapePage(res("od_search_starrcade.json"))
            q.kind == OdQuery.Kind.WRESTLER && q.wrestler == "Sting" -> Api.parseTapePage(res("od_sting.json"))
            else -> TapePage(emptyList(), 0, 1, false)
        }
    }

    private fun idle(ms: Long = 0) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }

    private fun shot(v: View, name: String) {
        // two passes: the first draw asks for pages, the second shows them
        repeat(3) {
            val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            idle()
            if (it == 2) {
                val dir = System.getenv("SLAMVISION_SHOTS")?.let(::File) ?: return
                dir.mkdirs()
                File(dir, name).outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.PNG, 100, o) }
            }
        }
    }

    private fun keys(v: OnDemandView, vararg codes: Int) { codes.forEach { v.handleKey(it); idle() } }

    @Test fun browseSearchAndResume() {
        val channels = Api.parseChannels(res("channels.json"))
        val wrestlers = Api.parseWrestlers(res("od_wrestlers.json"))
        val memphis = Api.parseTapePage(res("od_memphis.json")).items
        val bm = Bookmarks(ctx.getSharedPreferences("t", Context.MODE_PRIVATE))
        bm.set(memphis[4], 1260)
        bm.set(Api.parseTapePage(res("od_wcwppv.json")).items[1], 3605)

        val v = OnDemandView(ctx)
        v.bookmarks = bm
        v.voiceAvailable = true
        v.listener = object : OnDemandView.Listener {
            override fun onPlayTape(tape: Tape, resume: Boolean) { played.add(tape) }
            override fun onCloseOnDemand() {}
            override fun onVoiceSearch() {}
            override fun onOpenArchiveSearch() { archiveOpened++ }
            override fun onOpenArchiveLater() {}
            override fun onLoadList(list: OdList) {
                val p = pageFor(list.query, list.nextPage)
                list.loading = false
                list.add(p.items)
                if (p.total >= 0) list.total = p.total
                list.nextPage++
                list.hasMore = p.hasMore && p.items.isNotEmpty()
                v.listUpdated()
            }
        }
        v.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1920, 1080)
        v.setChannels(channels)
        v.setWrestlers(wrestlers)
        v.open(bm.continueWatching())

        val secs = OdCatalog.buildSections(channels, wrestlers, true, 2026)
        // opens on Continue watching (index 2, after SEARCH ARCHIVE.ORG and SEARCH)
        shot(v, "ondemand-continue.png")

        // Shows & eras -> Memphis Wrestling
        val showsIdx = secs.indexOfFirst { it.title == "SHOWS & ERAS" }
        repeat(showsIdx - 2) { keys(v, KeyEvent.KEYCODE_DPAD_DOWN) }
        keys(v, KeyEvent.KEYCODE_DPAD_RIGHT)
        val memIdx = secs[showsIdx].subs.indexOfFirst { it.query.channelId == "memphis" }
        repeat(memIdx) { keys(v, KeyEvent.KEYCODE_DPAD_DOWN) }
        keys(v, KeyEvent.KEYCODE_DPAD_RIGHT)
        shot(v, "ondemand-browse.png")
        repeat(4) { keys(v, KeyEvent.KEYCODE_DPAD_DOWN) }
        shot(v, "ondemand-browse.png")
        keys(v, KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue("OK plays the highlighted tape", played.isNotEmpty())

        // Year filter: up to the top row, step to the 1980s
        repeat(30) { keys(v, KeyEvent.KEYCODE_DPAD_UP) }
        keys(v, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT)
        shot(v, "ondemand-year-filter.png")
        keys(v, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_LEFT)

        // Back out to the rail, up to Search, type STARRCADE on the keyboard
        keys(v, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BACK)
        repeat(10) { keys(v, KeyEvent.KEYCODE_DPAD_UP) }
        // the first tile is SEARCH ARCHIVE.ORG: OK opens its own screen
        shot(v, "ondemand-archive-tile.png")
        keys(v, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("OK on the first tile opens Search Archive.org", 1, archiveOpened)
        keys(v, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)
        "STARRCADE".forEach { c -> keys(v, KeyEvent.KEYCODE_A + (c - 'A')) }
        idle(400)
        keys(v, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)
        shot(v, "ondemand-search.png")

        // CLEAR, then type STING: Search offers the wrestler's own shelf first
        keys(v, KeyEvent.KEYCODE_DPAD_LEFT)
        repeat(5) { keys(v, KeyEvent.KEYCODE_DPAD_DOWN) }
        keys(v, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER) // CLEAR
        "STING".forEach { c -> keys(v, KeyEvent.KEYCODE_A + (c - 'A')) }
        idle(400)
        keys(v, KeyEvent.KEYCODE_DPAD_RIGHT) // from CLEAR (end of row) into the results
        shot(v, "ondemand-search-sting.png")
        keys(v, KeyEvent.KEYCODE_DPAD_CENTER) // open the STING shelf
        keys(v, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)
        shot(v, "ondemand-wrestler.png")
        played.clear()
        keys(v, KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue("wrestler shelf plays", played.single().wrestlers.isNotEmpty() || played.single().title.contains("Sting"))
    }


    @Test fun newSiteChannelsInOnDemand() {
        val channels = Api.parseChannels(res("channels_live.json"))
        val v = OnDemandView(ctx)
        v.listener = object : OnDemandView.Listener {
            override fun onPlayTape(tape: Tape, resume: Boolean) {}
            override fun onCloseOnDemand() {}
            override fun onVoiceSearch() {}
            override fun onOpenArchiveSearch() {}
            override fun onOpenArchiveLater() {}
            override fun onLoadList(list: OdList) { list.loading = false; v.listUpdated() }
        }
        v.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1920, 1080)
        v.setChannels(channels)
        v.open(emptyList())
        val secs = OdCatalog.buildSections(channels, emptyList(), hasContinue = false, thisYear = 2026)
        val start = secs.indexOfFirst { it.kind == OdSection.Kind.NEW }.coerceAtLeast(0)
        val promoIdx = secs.indexOfFirst { it.title == "PROMOTIONS" }
        assertTrue(promoIdx >= 0)
        // open() lands on Just Added when Continue watching is empty
        repeat((promoIdx - start).coerceAtLeast(0)) { keys(v, KeyEvent.KEYCODE_DPAD_DOWN) }
        keys(v, KeyEvent.KEYCODE_DPAD_RIGHT)
        val surprise = secs[promoIdx].subs.indexOfFirst { it.query.channelId == "rndm" }
        assertTrue("Surprise TV should be in promotions", surprise >= 0)
        repeat(surprise) { keys(v, KeyEvent.KEYCODE_DPAD_DOWN) }
        shot(v, "ondemand-channels.png")
        assertTrue(secs[promoIdx].subs.any { it.label == "Surprise TV" })
    }
}
