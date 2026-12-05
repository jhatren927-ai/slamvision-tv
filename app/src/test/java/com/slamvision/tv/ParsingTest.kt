package com.slamvision.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParsingTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()

    @Test fun parsesIsoTimestamps() {
        assertEquals(1794799855554L, TimeUtil.parseIso("2026-11-16T03:30:55.554134Z"))
        assertEquals(1794799800000L, TimeUtil.parseIso("2026-11-16T03:30:00Z"))
        assertEquals(1794799800000L, TimeUtil.parseIso("2026-11-15T19:30:00-08:00"))
        assertEquals(1794799800000L, TimeUtil.parseIso("2026-11-16T03:30:00")) // no zone = UTC
        assertNull(TimeUtil.parseIso("not a date"))
        assertNull(TimeUtil.parseIso(null))
    }

    @Test fun remainingText() {
        assertEquals("1H 12M LEFT", TimeUtil.remaining((72 * 60_000).toLong()))
        assertEquals("2H LEFT", TimeUtil.remaining(2 * 3_600_000L))
        assertEquals("1M LEFT", TimeUtil.remaining(5_000))
        assertEquals("ENDING", TimeUtil.remaining(0))
    }

    @Test fun floorsHalfHour() {
        val t = TimeUtil.parseIso("2026-11-16T03:47:12Z")!!
        assertEquals(TimeUtil.parseIso("2026-11-16T03:30:00Z"), TimeUtil.floorHalfHour(t))
    }

    @Test fun parsesLiveChannels() {
        val list = Api.parseChannels(res("channels.json"))
        assertTrue("expected lots of channels, got ${list.size}", list.size >= 90)
        assertEquals(list.map { it.number }.sorted(), list.map { it.number })
        assertTrue(list.all { it.id.isNotBlank() && it.callsign.isNotBlank() })
    }

    @Test fun parsesLiveNow() {
        val np = Api.parseNow(res("now.json"))
        val cur = assertNotNullAndGet(np.current)
        assertTrue(cur.program.streamUrl!!.startsWith("https://archive.org/download/"))
        assertTrue(cur.endMs > cur.startMs)
        assertTrue(np.serverTimeMs in cur.startMs..cur.endMs)
        // offset reported by the server matches server_time - start
        assertEquals(np.offsetSec * 1000, (np.serverTimeMs - cur.startMs).toDouble(), 1500.0)
        assertTrue(np.upNext.isNotEmpty())
    }

    @Test fun parsesLiveGuide() {
        val g = Api.parseGuide(res("guide.json"))
        assertTrue(g.rows.size >= 90)
        assertTrue(g.windowEndMs > g.windowStartMs)
        val withSlots = g.rows.count { it.slots.isNotEmpty() }
        assertTrue("most rows should have programmes", withSlots > g.rows.size / 2)
        g.rows.forEach { row -> row.slots.zipWithNext().forEach { (a, b) -> assertTrue(a.startMs <= b.startMs) } }
    }

    @Test fun toleratesJunk() {
        val np = Api.parseNow("""{"server_time":"2026-11-16T03:30:00Z","current":null,"up_next":[{"program":{"title":"x"}}]}""")
        assertNull(np.current)
        assertTrue(np.upNext.isEmpty()) // slot without start/end is dropped
        assertTrue(Api.parseChannels("""[{"number":1},{"id":"ok","number":2}]""").size == 1)
    }

    @Test fun parsesUpdateJson() {
        val u = Api.parseUpdate("""{"versionCode":2,"versionName":"1.1.0","message":"Fixes","downloaderCode":"123456"}""")
        assertEquals(2, u.versionCode); assertEquals("123456", u.downloaderCode); assertEquals("", u.url)
    }

    private fun <T> assertNotNullAndGet(v: T?): T { assertNotNull(v); return v!! }

    @Test fun parsesOnDemandPage() {
        val page = Api.parseTapePage(res("ondemand_page.json"))
        assertEquals(24, page.items.size)
        assertTrue(page.total >= page.items.size)
        assertTrue(page.hasMore)
        assertEquals(1, page.page)
        page.items.forEach {
            assertTrue(it.key.isNotBlank())
            assertTrue(it.playable)
            assertTrue(it.parts.all { p -> p.url.startsWith("https://") })
            assertTrue(it.durationSec > 0)
        }
    }

    @Test fun parsesJustAddedAndMultiPartTapes() {
        val tapes = Api.parseTapes(res("ondemand_new.json"))
        assertEquals(24, tapes.size)
        val multi = tapes.first { it.parts.size > 1 }
        assertEquals(multi.durationSec, multi.parts.sumOf { it.durationSec }, 1.0)
        // whole-tape position <-> (part, offset)
        val first = multi.parts[0].durationSec
        assertEquals(0 to 100.0, multi.locate(100.0))
        val (part, off) = multi.locate(first + 50.0)
        assertEquals(1, part)
        assertEquals(50.0, off, 0.001)
        assertEquals(first + 50.0, multi.elapsedSec(1, 50.0), 0.001)
        assertEquals(multi.parts.lastIndex, multi.locate(multi.durationSec + 999).first)
        assertEquals(0 to 0.0, multi.locate(-5.0))
    }

    @Test fun tapeSurvivesContinueWatchingRoundTrip() {
        val t = Api.parseTapes(res("ondemand_new.json")).first { it.parts.size > 1 }
        assertEquals(t, Api.parseTape(Api.tapeToJson(t)))
    }

    @Test fun onDemandToleratesJunk() {
        assertEquals(0, Api.parseTapePage("""{"items":[{"title":"no key"},null,{"key":"k","parts":[{"duration":5}]}]}""").items.count { it.playable })
        val t = Api.parseTape(org.json.JSONObject("""{"key":"k","parts":[{"stream_url":"https://x/a.mp4","duration":10},{"stream_url":"https://x/b.mp4","duration":20}]}"""))!!
        assertEquals(30.0, t.durationSec, 0.001) // missing duration -> sum of parts
        assertEquals("https://x/a.mp4", t.fileKey)
    }

    @Test fun railCoversEveryChannelOnce() {
        val channels = Api.parseChannels(res("channels.json"))
        val secs = OdCatalog.buildSections(channels, null, hasContinue = false, thisYear = 2026)
        assertEquals(OdSection.Kind.ARCHIVE, secs[0].kind)
        assertEquals(OdSection.Kind.SEARCH, secs[1].kind)
        assertTrue(secs.none { it.kind == OdSection.Kind.CONTINUE })
        val chIds = secs.flatMap { s -> s.subs.mapNotNull { it.query.channelId } }
        assertEquals(channels.size, chIds.size)
        assertEquals(channels.map { it.id }.toSet(), chIds.toSet())
        val withCw = OdCatalog.buildSections(channels, listOf(Wrestler("Sting", 3)), hasContinue = true, thisYear = 2026)
        assertEquals(OdSection.Kind.CONTINUE, withCw[2].kind)
        val withLater = OdCatalog.buildSections(channels, emptyList(), hasContinue = true, thisYear = 2026, hasLater = true)
        assertEquals(OdSection.Kind.LATER, withLater[3].kind)
        assertEquals("WATCH LATER", withLater[3].title)
        assertEquals("Sting", withCw.first { it.title == "WRESTLERS" }.subs[0].query.wrestler)
        assertEquals(2026, withCw.last().subs[0].query.yearFrom)
        assertEquals("1:05", OnDemandView.hms(65.0))
        assertEquals("2:54:00", OnDemandView.hms(10440.0))
    }

    private fun tape(key: String, title: String, ep: String, year: String = "1985", url: String = "https://x/$key.mp4") =
        Tape(key, "memphis", "item", title, ep, year, 600.0, listOf(TapePart(url, 600.0, title)), emptyList())

    @Test fun groupsRunsOfTheSameShow() {
        val items = listOf(
            tape("a", "Memphis Wrestling", "May 11, 1985"),
            tape("b", "Memphis Wrestling", "May 18, 1985"),
            tape("c", "WCW Bash at the Beach 1994", "Jul 17, 1994", "1994"),
            tape("d", "WCW Bash at the Beach 1996", "Jul 7, 1996", "1996"),
            tape("e", "Great Muta vs. Sting", "Mar 21, 1991", "1991"),
        )
        val rows = OdCatalog.layout(items, true, { emptyList() }, moreComing = false)
        val headers = rows.filterIsInstance<OdItem.Header>()
        assertEquals(listOf("MEMPHIS WRESTLING", "WCW BASH AT THE BEACH"), headers.map { it.text })
        assertEquals("2 TAPES", headers[0].count)
        val tapeRows = rows.filterIsInstance<OdItem.TapeRow>()
        assertEquals(5, tapeRows.size) // nothing dropped
        assertEquals("May 11, 1985", tapeRows[0].primary)          // same title: lead with the date
        assertEquals("WCW Bash at the Beach 1994", tapeRows[2].primary) // different titles keep the title
        assertTrue(rows.contains(OdItem.Divider))
        assertEquals("2+ TAPES", (OdCatalog.layout(items.take(2), true, { emptyList() }, moreComing = true)[0] as OdItem.Header).count)
    }

    @Test fun mixedListsShowEachFileOnceChannelListsKeepAll() {
        val a = tape("njpw|x", "Muta vs. Sting", "", url = "https://x/same.mp4")
        val b = tape("muta|x", "Muta vs. Sting", "", url = "https://x/same.mp4")
        val search = OdList(OdQuery(OdQuery.Kind.SEARCH, q = "sting"))
        assertEquals(1, search.add(listOf(a, b)))
        val channel = OdList(OdQuery(OdQuery.Kind.CHANNEL, channelId = "njpw"))
        assertEquals(2, channel.add(listOf(a, b)))
        assertEquals(0, channel.add(listOf(a))) // a page that overlaps doesn't repeat
    }

    @Test fun searchHelpers() {
        assertEquals(listOf("sting", "hogan"), OdCatalog.words("  Sting & HOGAN "))
        assertEquals("starrcade", OdCatalog.bestWord(listOf("sting", "starrcade", "vs")))
        val t = Tape("k", "wcw", "i", "Hulk Hogan vs. Sting", "Starrcade 1997", "1997", 1.0, emptyList(), listOf("Sting"))
        assertTrue(OdCatalog.matchesAll(t, listOf("sting", "hogan")))
        assertTrue(OdCatalog.matchesAll(t, listOf("starrcade", "1997")))
        assertTrue(!OdCatalog.matchesAll(t, listOf("flair")))
        val url = Api.onDemandUrl("https://h", "great muta", "njpw", null, 1990, 1999, 2)
        assertEquals("https://h/api/ondemand?page=2&q=great+muta&channel_id=njpw&year_from=1990&year_to=1999", url)
        assertEquals(1, OdCatalog.decadeIndex(1960, 1969))
        assertEquals(0, OdCatalog.decadeIndex(null, null))
        assertEquals(2, Api.parseWrestlers("""[{"name":"Sting","tapes":5},{"tapes":2},{"name":"Vader","tapes":1}]""").size)
    }


    @Test fun channelDisplayNameRenamesRandomToSurpriseTv() {
        assertEquals("Surprise TV", ChannelNames.display("rndm", "Random wrestling", "RNDM"))
        assertEquals("Surprise TV", ChannelNames.display("rndm", "Random", "RNDM"))
        assertEquals("WWF", ChannelNames.display("wwf", "wwf", "WWF"))
        assertEquals("WWE", ChannelNames.display("wwe", "Wwe", "WWE"))
        assertEquals("Memphis Wrestling", ChannelNames.display("memphis", "Memphis Wrestling", "MEMPHIS"))
        assertEquals("The Shoot Network", ChannelNames.display("tsn", "The Shoot Network", "TSN"))
    }

    @Test fun parsesNielsenRatingsAndReportPayload() {
        val rows = Api.parseRatings(res("ratings.json"))
        assertEquals(5, rows.size)
        assertEquals("year-1985", rows[0].channelId)
        assertEquals(17, rows[0].share)
        assertEquals("WWF", rows[2].displayName())
        val json = Api.reportWrongChannelPayload("memphis", "foo123", "Memphis Wrestling", "Championship Wrestling")
        org.json.JSONObject(json).let { o ->
            assertEquals("wrong_channel", o.getString("problem"))
            assertEquals("memphis|foo123", o.getString("tape"))
            assertEquals("memphis", o.getString("channel_id"))
            assertEquals("", o.getString("website"))
            assertTrue(o.getString("note").contains("Championship Wrestling"))
        }
    }

    @Test fun onDemandSectionsIncludeSurpriseTsnMemphis() {
        val channels = Api.parseChannels(res("channels_live.json"))
        val sections = OdCatalog.buildSections(channels, emptyList(), hasContinue = false, thisYear = 2026)
        val labels = sections.flatMap { s -> s.subs.map { it.label } }
        assertTrue("Surprise TV should appear in On Demand, got $labels", labels.any { it.equals("Surprise TV", ignoreCase = true) })
        assertTrue(labels.any { it.contains("Memphis", ignoreCase = true) })
        assertTrue(labels.any { it.contains("Shoot Network", ignoreCase = true) })
        val promo = sections.first { it.title == "PROMOTIONS" }.subs.map { it.label }
        assertTrue("Surprise TV belongs with promotions: $promo", promo.any { it.equals("Surprise TV", ignoreCase = true) })
    }
}
