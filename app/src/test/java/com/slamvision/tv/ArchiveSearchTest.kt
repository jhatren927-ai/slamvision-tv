package com.slamvision.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import java.util.concurrent.Executor

/**
 * Search Archive.org & Watch + the BACK menu, driven with the remote's keys against saved site answers
 * and rendered to PNGs (written to ../docs when SLAMVISION_SHOTS is set).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi")
class ArchiveSearchTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()
    private val ctx: Context = RuntimeEnvironment.getApplication()
    private fun idle(ms: Long = 0) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }

    /** Runs "background" work right away (posters really download, so the PNGs look like the TV). */
    private val direct = Executor { r -> r.run() }

    private fun down(code: Int, repeat: Int = 0) = KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, repeat)

    private fun shot(v: View, name: String) {
        repeat(2) {
            val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            idle()
            if (it == 1) {
                val dir = System.getenv("SLAMVISION_SHOTS")?.let(::File) ?: return
                dir.mkdirs()
                File(dir, name).outputStream().use { o -> bmp.compress(Bitmap.CompressFormat.PNG, 100, o) }
            }
        }
    }

    private fun layout(v: View) {
        v.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1920, 1080)
    }

    private class Rec : ArchiveSearchView.Listener {
        val played = ArrayList<Pair<ArchiveItem, ArchiveEpisode?>>()
        var closed = 0
        var voice = 0
        override fun onArchivePlay(item: ArchiveItem, episode: ArchiveEpisode?) { played.add(item to episode) }
        override fun onArchiveClose() { closed++ }
        override fun onArchiveVoice() { voice++ }
    }

    private fun bind(): Pair<ArchiveSearchView, Rec> {
        val v = ArchiveSearchView(ctx, direct)
        val rec = Rec()
        v.listener = rec
        v.voiceAvailable = true
        val page = ArchiveApi.parsePage(res("archive_search_hogan.json"))
        val unplayable = page.results[2].copy(id = "test-unplayable", playable = false, title = "A dark item nobody can play")
        val seasons = page.results[3].copy(id = "test-seasons", title = "Two seasons test", episodeCount = 6)
        val hits = listOf(page.results[0], page.results[10], unplayable, seasons) + page.results.drop(4)
        v.searchFn = { _, p -> if (p == 1) ArchivePage(hits, 1, true) else ArchivePage(page.results.take(3).map { it.copy(id = it.id + "-p$p") }, p, false) }
        v.itemFn = { id ->
            when (id) {
                "test-unplayable" -> ArchiveApi.parseItem(res("archive_item_unplayable.json"))
                "test-seasons" -> ArchiveApi.parseItem(res("archive_item_seasons.json"))
                "highlights-of-wrestlemania-1985-dn-02" -> ArchiveApi.parseItem(res("archive_item_single.json"))
                else -> ArchiveApi.parseItem(res("archive_item_series.json"))
            }
        }
        layout(v)
        v.show()
        idle()
        return v to rec
    }

    private fun key(v: ArchiveSearchView, vararg codes: Int) { codes.forEach { v.handleKey(it, down(it)); idle() } }

    @Test fun searchOpenPlayAndBack() {
        val (v, rec) = bind()
        assertEquals("opens on the on-screen keyboard", "KEYS", v.debugFocus())
        shot(v, "archive-start.png")
        v.search("hulk hogan")
        idle()
        val firstPage = v.debugHits()
        assertTrue("one page of results (duplicates dropped)", firstPage >= 20)
        assertEquals("GRID", v.debugFocus())
        shot(v, "archive-results.png")

        // a series: OK opens details on ▶ PLAY; ▼ goes to the episodes; OK plays one
        key(v, KeyEvent.KEYCODE_DPAD_CENTER)
        assertTrue(v.debugDetailsOpen())
        assertEquals("ACTIONS", v.debugFocus())
        shot(v, "archive-details-series.png")
        key(v, KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("EPISODES", v.debugFocus())
        key(v, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
        val (item, ep) = rec.played.single()
        assertNotNull("a series plays an episode", ep)
        assertEquals(item.episodes[1].videoUrl, ep!!.videoUrl)
        val tape = ArchiveApi.asTape(item, ep)
        assertTrue(tape.playable)
        assertEquals("", tape.channelId)
        assertEquals("", tape.identifier) // never offered as a wrong-channel report
        // ▲ from the first episode is back on ▶ PLAY, which plays episode 1
        key(v, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("ACTIONS", v.debugFocus())
        key(v, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(item.episodes[0].videoUrl, rec.played.last().second!!.videoUrl)

        // BACK steps back one screen at a time: details -> results -> On Demand
        key(v, KeyEvent.KEYCODE_BACK)
        assertFalse(v.debugDetailsOpen())
        assertEquals("GRID", v.debugFocus())
        // a single video: ▶ PLAY plays it as itself
        key(v, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
        shot(v, "archive-details-single.png")
        key(v, KeyEvent.KEYCODE_DPAD_DOWN) // nothing below a single video
        assertEquals("ACTIONS", v.debugFocus())
        key(v, KeyEvent.KEYCODE_DPAD_CENTER)
        assertNull("a single video plays as itself", rec.played.last().second)
        assertTrue(rec.played.last().first.videoUrl.endsWith(".mp4"))
        key(v, KeyEvent.KEYCODE_BACK)

        // can't play here: no PLAY, OK does nothing
        key(v, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
        shot(v, "archive-cant-play.png")
        val before = rec.played.size
        key(v, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(before, rec.played.size)
        key(v, KeyEvent.KEYCODE_BACK)

        // seasons: season 1 first, then 2, then the unnumbered ones; LEFT/RIGHT between the lists
        key(v, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(listOf("SEASON 1", "SEASON 2", "EPISODES"), v.debugSeasons().map { it.label })
        assertEquals(listOf(1, 2, 3), v.debugSeasons()[0].episodes.map { it.episode })
        key(v, KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("SEASONS", v.debugFocus())
        key(v, KeyEvent.KEYCODE_DPAD_DOWN)
        shot(v, "archive-details-seasons.png")
        key(v, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(2, rec.played.last().second!!.season)
        assertEquals(1, rec.played.last().second!!.episode)
        key(v, KeyEvent.KEYCODE_BACK)

        // more results load near the end of the grid
        repeat(6) { key(v, KeyEvent.KEYCODE_DPAD_DOWN); shot(v, "archive-more.png") }
        assertTrue("page 2 appended", v.debugHits() > firstPage)

        // UP from the top row reaches the starter searches, LEFT the keyboard; BACK leaves to On Demand
        repeat(10) { key(v, KeyEvent.KEYCODE_DPAD_UP) }
        assertEquals("CHIPS", v.debugFocus())
        repeat(6) { key(v, KeyEvent.KEYCODE_DPAD_LEFT) }
        assertEquals("KEYS", v.debugFocus())
        key(v, KeyEvent.KEYCODE_BACK)
        assertEquals(1, rec.closed)
    }

    @Test fun starterSearchesRunWithOnePress() {
        val (v, _) = bind()
        val asked = ArrayList<String>()
        val inner = v.searchFn
        v.searchFn = { q, p -> asked.add(q); inner(q, p) }
        v.shortcuts = listOf("WCW Nitro", "1985 wrestling", "Hulk Hogan", "Memphis wrestling", "ECW")
        repeat(6) { key(v, KeyEvent.KEYCODE_DPAD_RIGHT) } // off the right edge of the keyboard
        assertEquals("CHIPS", v.debugFocus())
        shot(v, "archive-shortcuts.png")
        key(v, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("WCW Nitro", asked.last())
        assertEquals("WCW Nitro", v.debugQuery())
        // still there above the results: ▲ from the grid, ▶ to the next one, OK
        key(v, KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("CHIPS", v.debugFocus())
        key(v, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("1985 wrestling", asked.last())
        shot(v, "archive-shortcut-results.png")
    }

    @Test fun findAnotherCopyBroadensThenPagesTheSearchThatWorked() {
        val (v, _) = bind()
        val found = v.searchFn("x", 1).results
        val calls = ArrayList<String>()
        v.findFn = { q, p -> calls.add("find:$q:$p"); ArchivePage(found.take(6), 1, true, qUsed = "Cactus Jack") }
        v.searchFn = { q, p -> calls.add("search:$q:$p"); ArchivePage(found.drop(6).take(3), p, false) }
        v.findCopy("Cactus Jack Dean Malenko")
        idle()
        assertTrue(v.debugAltMode())
        assertEquals("Cactus Jack", v.debugQuery())  // shows and keeps the search that found copies
        assertEquals("GRID", v.debugFocus())
        assertEquals(6, v.debugHits())
        shot(v, "archive-find-copy.png")
        repeat(8) { key(v, KeyEvent.KEYCODE_DPAD_DOWN) }  // near the end: next page with the plain search
        assertEquals(listOf("find:Cactus Jack Dean Malenko:1", "search:Cactus Jack:2"), calls)
        // a new typed / starter search is a normal search again
        v.search("WCW Nitro")
        idle()
        assertFalse(v.debugAltMode())
    }

    @Test fun findAnotherCopyWithNothingFound() {
        val (v, _) = bind()
        v.findFn = { _, p -> ArchivePage(emptyList(), p, false, qUsed = "Goto Naito") }
        v.findCopy("Goto Naito")
        idle()
        assertTrue(v.debugAltMode())
        assertEquals(0, v.debugHits())
        assertEquals("KEYS", v.debugFocus())  // straight to the keyboard to try fewer words
        shot(v, "archive-find-copy-none.png")
    }

    @Test fun watchLaterSaveOpenRemove() {
        val prefs = ctx.getSharedPreferences("wl-test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val store = ArchiveWatchLater(prefs)
        val (v, rec) = bind()
        v.watchLater = store
        v.search("hulk hogan"); idle()
        // + WATCH LATER on the details screen
        key(v, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, store.count())
        shot(v, "archive-details-saved.png")
        key(v, KeyEvent.KEYCODE_BACK)
        shot(v, "archive-results-saved-tag.png")
        // it survives a restart (stored on the TV)
        val again = ArchiveWatchLater(prefs)
        assertTrue(again.has(store.all()[0].id))
        // On Demand › WATCH LATER opens the saved grid; OK opens it, ▶ PLAY plays
        v.show(savedList = true); idle()
        assertTrue(v.debugSavedMode())
        assertEquals(1, v.debugHits())
        assertEquals("GRID", v.debugFocus())
        shot(v, "archive-watch-later.png")
        key(v, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(store.all()[0].id, rec.played.last().first.hit.id)
        // remove it from the details screen: the list empties when you go back
        key(v, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BACK)
        assertEquals(0, store.count())
        assertEquals(0, v.debugHits())
        shot(v, "archive-watch-later-empty.png")
        // a starter search from the saved screen goes back to searching
        assertEquals("KEYS", v.debugFocus())
        repeat(6) { key(v, KeyEvent.KEYCODE_DPAD_RIGHT) }
        key(v, KeyEvent.KEYCODE_DPAD_CENTER)
        assertFalse(v.debugSavedMode())
        assertTrue(v.debugHits() > 0)
        // keeps at most 50
        repeat(60) { i -> store.toggle(ArchiveHit("id$i", "T$i", null, "", 0.0, "", true, 0, "")) }
        assertEquals(ArchiveWatchLater.MAX, store.count())
        assertEquals("id59", store.all()[0].id)
    }

    @Test fun archiveNotAnsweringIsFriendly() {
        val (v, _) = bind()
        v.searchFn = { _, _ -> throw ArchiveError(ArchiveApi.NOT_ANSWERING) }
        v.search("wcw")
        idle()
        assertEquals(ArchiveApi.NOT_ANSWERING, v.debugError())
        assertEquals("KEYS", v.debugFocus())
        shot(v, "archive-error.png")
    }

    /** Fire TV Cube report: "it won't even let him type". Typing must never need the TV's own keyboard. */
    @Test fun typeWithTheOnScreenKeyboard() {
        val (v, rec) = bind()
        val asked = ArrayList<String>()
        val inner = v.searchFn
        v.searchFn = { q, p -> asked.add(q); inner(q, p) }
        assertEquals("KEYS", v.debugFocus())
        // E (row 0, col 4), C (row 0, col 2), W (row 3, col 4)
        key(v, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
        key(v, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_CENTER)
        key(v, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("ecw", v.debugTyped())
        shot(v, "archive-typing.png")
        // DEL (row 6, middle) then W again
        key(v, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("ec", v.debugTyped())
        key(v, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("ecw", v.debugTyped())
        assertTrue("nothing searched while typing quickly", asked.isEmpty())
        // SEARCH (row 7) runs it and moves to the results
        repeat(4) { key(v, KeyEvent.KEYCODE_DPAD_DOWN) }
        key(v, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(listOf("ecw"), asked)
        assertEquals("GRID", v.debugFocus())
        assertTrue(v.debugHits() > 0)
        shot(v, "archive-typed-results.png")
        // VOICE SEARCH is the last row when the TV has it
        key(v, KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("KEYS", v.debugFocus())
        key(v, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(1, rec.voice)
        // a pause in typing searches by itself and stays on the keyboard
        repeat(10) { key(v, KeyEvent.KEYCODE_DPAD_UP) }
        key(v, KeyEvent.KEYCODE_DPAD_CENTER) // "ecwa"
        idle(1_300)
        assertEquals("ecwa", asked.last())
        assertEquals("KEYS", v.debugFocus())
        // play/pause on the keyboard is a shortcut for SEARCH
        key(v, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        assertEquals("GRID", v.debugFocus())
    }

    private class MenuRec : ExitMenuView.Listener {
        val picks = ArrayList<ExitMenuView.Choice>()
        override fun onExitMenuChoice(choice: ExitMenuView.Choice) { picks.add(choice) }
    }

    @Test fun backMenuOffersOnDemandFirst() {
        val m = ExitMenuView(ctx)
        val rec = MenuRec()
        m.listener = rec
        layout(m)
        m.show()
        assertEquals(ExitMenuView.Choice.ON_DEMAND, m.selected())
        shot(m, "back-menu.png")
        m.handleKey(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(ExitMenuView.Choice.ON_DEMAND, rec.picks.last())
        m.show()
        m.handleKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(ExitMenuView.Choice.SEARCH, m.selected())
        m.handleKey(KeyEvent.KEYCODE_DPAD_RIGHT); m.handleKey(KeyEvent.KEYCODE_DPAD_RIGHT); m.handleKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(ExitMenuView.Choice.LEAVE, m.selected())
        m.handleKey(KeyEvent.KEYCODE_BACK)
        assertEquals(ExitMenuView.Choice.KEEP_WATCHING, rec.picks.last())
        // while a tape is on: FIND ANOTHER COPY sits third, after Search, with a one-line tip
        m.show("WWF Raw 1997")
        assertEquals(5, m.debugChoices().size)
        assertEquals("WWF Raw 1997", m.findQuery)
        shot(m, "back-menu-find.png")
        m.handleKey(KeyEvent.KEYCODE_DPAD_RIGHT); m.handleKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(ExitMenuView.Choice.FIND_COPY, m.selected())
        m.handleKey(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(ExitMenuView.Choice.FIND_COPY, rec.picks.last())
        m.show(null)
        assertEquals(4, m.debugChoices().size)
        assertNull(m.findQuery)
        // the BACK press that opened the menu can't pick anything: only presses that start while it shows count
        val gate = DialogKeyGate()
        gate.reset()
        assertFalse(gate.accept(KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK, 0)))
    }

    @Test fun parsing() {
        val page = ArchiveApi.parsePage(res("archive_search_hogan.json"))
        assertEquals(24, page.results.size)
        assertTrue(page.more)
        assertTrue(page.results.all { it.poster.startsWith("https://archive.org/services/img/") })
        assertTrue(page.results.any { it.airsOn.startsWith("CH ") })
        assertEquals("CH 126", ArchiveApi.airsTag("CH 126 New Japan Pro-Wrestling"))
        assertEquals(listOf("WCW Nitro", "ECW"), ArchiveApi.parseShortcuts("""{"shortcuts":["WCW Nitro"," ","ECW"]}"""))
        assertEquals(16, Api.parseUpdate(javaClass.classLoader!!.getResource("slamvision-version.json")!!.readText()).versionCode)
        assertEquals("", ArchiveApi.airsTag(""))
        assertEquals("WWF Raw 1997", Api.parseNow("""{"server_time":"2027-01-01T00:00:00Z","current":null,"up_next":[],"find_query":"WWF Raw 1997"}""").findQuery)
        assertNull(Api.parseNow("""{"server_time":"2027-01-01T00:00:00Z","current":null,"up_next":[],"find_query":null}""").findQuery)
        assertEquals("Cactus Jack", ArchiveApi.parsePage("""{"results":[],"page":1,"more":false,"q_used":"Cactus Jack"}""").qUsed)
        assertNull(ArchiveApi.parsePage("""{"results":[],"page":1,"more":false,"q_used":null}""").qUsed)
        val series = ArchiveApi.parseItem(res("archive_item_series.json"))
        assertEquals(18, series.episodes.size)
        assertEquals(1, ArchiveApi.seasons(series.episodes).size)
        val single = ArchiveApi.parseItem(res("archive_item_single.json"))
        assertTrue(ArchiveApi.seasons(single.episodes).isEmpty())
        assertTrue(ArchiveApi.asTape(single, null).parts.single().url.endsWith(".mp4"))
        val dark = ArchiveApi.parseItem(res("archive_item_unplayable.json"))
        assertFalse(dark.hit.playable)
        assertFalse(ArchiveApi.asTape(dark, null).playable)
        assertEquals("Too many searches, wait a minute and try again", ArchiveApi.errorMessage(429, ""))
        assertEquals(ArchiveApi.NOT_ANSWERING, ArchiveApi.errorMessage(502, "<html>"))
        assertEquals("Archive.org isn't answering, try again", ArchiveApi.errorMessage(502, """{"detail":"Archive.org isn't answering, try again"}"""))
        assertTrue(ArchiveApi.searchUrl("https://x", "hulk hogan", 2).endsWith("/api/archive/search?wrestling=1&page=2&q=hulk%20hogan"))
    }
}
