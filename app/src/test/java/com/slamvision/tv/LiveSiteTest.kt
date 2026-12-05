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
        val ch = load(OdQuery(OdQuery.Kind.CHANNEL, channelId = "wcw-ppv"), pages = 2)
        assertTrue(ch.items.size == 48 && ch.total > 100)
        val w = load(OdQuery(OdQuery.Kind.WRESTLER, wrestler = "Sting"))
        assertTrue(w.items.isNotEmpty() && w.items.map { it.fileKey }.toSet().size == w.items.size)
        val dec = load(OdQuery(OdQuery.Kind.CHANNEL, channelId = "memphis", yearFrom = 1980, yearTo = 1989))
        assertTrue(dec.items.isNotEmpty() && dec.items.all { it.year.isBlank() || it.year.toInt() in 1980..1989 })
        val nw = load(OdQuery(OdQuery.Kind.NEW))
        assertTrue(nw.items.isNotEmpty() && !nw.hasMore)
        println("LIVE OK: starrcade=${s.total} 'sting hogan'=${multi.items.size} wcw-ppv=${ch.total} sting=${w.items.size} memphis80s=${dec.total} new=${nw.items.size}")
    }
}
