package com.slamvision.tv

import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Hits the real site with the app's own loader. Opt-in: set SLAMVISION_LIVE=1. */
class LiveSiteTest {
    private fun load(q: OdQuery, pages: Int = 1): OdList {
        val l = OdList(q)
        repeat(pages) { if (l.hasMore) OdLoader.apply(l, runCatching { OdLoader.fetch(l) }, emptyList()) }
        return l
    }

    @Test fun liveSearchAndShelves() {
        assumeTrue(System.getenv("SLAMVISION_LIVE") != null)
        val s = load(OdQuery(OdQuery.Kind.SEARCH, q = "starrcade"))
        assertTrue(!s.failed && s.total > 20 && s.items.isNotEmpty())
        val multi = load(OdQuery(OdQuery.Kind.SEARCH, q = "sting hogan"), pages = 3)
        assertTrue("multi-word fallback finds tapes", !multi.failed && multi.items.isNotEmpty())
        assertTrue(multi.items.all { OdCatalog.matchesAll(it, listOf("sting", "hogan")) })
        // (channel lineups change as the owner reorganises; memphis is long-lived)
        val ch = load(OdQuery(OdQuery.Kind.CHANNEL, channelId = "memphis"), pages = 2)
        assertTrue(!ch.failed && ch.items.isNotEmpty() && ch.total >= ch.items.size)
        val w = load(OdQuery(OdQuery.Kind.WRESTLER, wrestler = "Sting"))
        assertTrue(w.items.isNotEmpty() && w.items.map { it.fileKey }.toSet().size == w.items.size)
        val dec = load(OdQuery(OdQuery.Kind.CHANNEL, channelId = "memphis", yearFrom = 1980, yearTo = 1989))
        assertTrue(dec.items.isNotEmpty() && dec.items.all { it.year.isBlank() || it.year.toInt() in 1980..1989 })
        val nw = load(OdQuery(OdQuery.Kind.NEW))
        assertTrue(nw.items.isNotEmpty() && !nw.hasMore)
        println("LIVE OK: starrcade=${s.total} 'sting hogan'=${multi.items.size} memphis=${ch.total} sting=${w.items.size} memphis80s=${dec.total} new=${nw.items.size}")
    }

    @Test fun liveArchiveSearch() {
        assumeTrue(System.getenv("SLAMVISION_LIVE") != null)
        for (q in listOf("wcw nitro", "Hulk Hogan", "1985 wrestling", "ECW")) {
            val pg = ArchiveApi.search(q, 1)
            assertTrue("$q finds results", pg.results.isNotEmpty())
            println("LIVE archive '$q' = ${pg.results.size} more=${pg.more} first=${pg.results[0].title}")
        }
        val first = ArchiveApi.search("wcw nitro", 1).results.first { it.playable }
        val item = ArchiveApi.item(first.id)
        assertTrue(item.videoUrl.isNotBlank() || item.episodes.isNotEmpty())
        assertTrue(ArchiveApi.shortcuts().isNotEmpty())
        println("LIVE archive item ${first.id} eps=${item.episodes.size} url=${item.videoUrl.take(60)}")
    }
}
