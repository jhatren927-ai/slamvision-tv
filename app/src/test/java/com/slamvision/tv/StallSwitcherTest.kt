package com.slamvision.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StallSwitcherTest {
    private var now = 1_000_000L
    private val tape = "https://archive.org/download/WAR-1997/1997-04-21.ia.mp4"
    private val us = FastSource("https://dn600201.us.archive.org/0/items/WAR-1997/1997-04-21.ia.mp4", "dn600201.us.archive.org", 16.2, false, null)
    private val ca = FastSource("https://dn720301.ca.archive.org/0/items/WAR-1997/1997-04-21.ia.mp4", "dn720301.ca.archive.org", 9.7, false, null)

    private fun switcher() = StallSwitcher { now }.also { it.reset(tape); it.played = true }

    @Test fun threeStallsInTwoMinutesAskForAFasterServer() {
        val s = switcher()
        assertFalse(s.onStall())
        now += 30_000
        assertFalse(s.onStall())
        now += 30_000
        assertTrue(s.onStall())
    }

    @Test fun stallsSpreadOutDoNotCount() {
        val s = switcher()
        repeat(5) {
            assertFalse(s.onStall())
            now += 70_000  // one stall every 70 s: never 3 within 2 minutes
        }
    }

    @Test fun waitsBeforeThePictureAndAfterASeekAreNotStalls() {
        val s = StallSwitcher { now }.also { it.reset(tape) }
        repeat(4) { assertFalse(s.onStall()) }  // still tuning in
        s.played = true
        s.seeking()
        repeat(4) { assertFalse(s.onStall()) }
        assertFalse(s.stallCounts())
        now += StallSwitcher.GRACE_MS + 1
        assertTrue(s.stallCounts())
    }

    @Test fun picksEachServerOnceAndStopsAfterThreeSwitches() {
        val s = switcher()
        assertEquals(us, s.pick(listOf(us, ca)))
        assertEquals(ca, s.pick(listOf(us, ca)))  // the fastest one was tried already
        assertNull(s.pick(listOf(us, ca)))
        assertEquals(2, s.switches)
        val lite = FastSource("https://dn600201.us.archive.org/0/items/x/x_512kb.mp4", "dn600201.us.archive.org", 16.2, true, "240p")
        assertEquals(lite, s.pick(listOf(lite)))
        assertFalse(s.canSwitch())
    }

    @Test fun onlyArchiveTapesSwitchAndANewTapeStartsOver() {
        val s = StallSwitcher { now }
        s.reset("https://www.youtube.com/watch?v=abc")
        assertFalse(s.canSwitch())
        s.reset(tape)
        assertTrue(s.canSwitch())
        s.pick(listOf(us))
        s.reset("https://archive.org/download/other/file.mp4")
        assertEquals(0, s.switches)
        assertEquals(us, s.pick(listOf(us)))
    }

    @Test fun parsesTheServersList() {
        val json = """{"url":"$tape","file_mbps":7.96,"sources":[
            {"url":"${us.url}","host":"${us.host}","mbps":16.2,"lighter":false,"label":null},
            {"url":"${ca.url}","host":"${ca.host}","mbps":null,"lighter":true,"label":"480p"},
            {"host":"broken"}]}"""
        val list = Api.parseFaster(json)
        assertEquals(2, list.size)
        assertEquals(us, list[0])
        assertEquals(FastSource(ca.url, ca.host, null, true, "480p"), list[1])
        assertTrue(Api.fasterUrl("https://x.test", tape, 125).startsWith("https://x.test/api/archive/faster?url=https%3A%2F%2Farchive.org"))
        assertTrue(Api.fasterUrl("https://x.test", tape, 125).endsWith("&at=125"))
    }
}
