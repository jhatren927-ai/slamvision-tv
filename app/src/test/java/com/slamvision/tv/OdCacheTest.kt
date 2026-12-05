package com.slamvision.tv

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream

class OdCacheTest {
    private lateinit var dir: File

    private fun res(name: String) = javaClass.classLoader!!.getResource(name)!!.readText()

    @Before fun setup() {
        OdCache.clear()
        dir = File(System.getProperty("java.io.tmpdir"), "odcache-test-${System.nanoTime()}").also { it.mkdirs() }
        OdCache.init(dir)
    }

    @After fun tear() {
        OdCache.clear()
        dir.deleteRecursively()
    }

    @Test fun putGetRoundTripAndSurvivesMemoryDrop() {
        OdCache.put("k", """{"ok":true}""")
        assertEquals("""{"ok":true}""", OdCache.get("k")!!.text)
        OdCache.evictMemory()
        val e = OdCache.get("k")
        assertNotNull(e)
        assertEquals("""{"ok":true}""", e!!.text)
        assertTrue(e.savedAt > 0)
    }

    @Test fun gzipBodyIsUnwrapped() {
        val bytes = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write("hello-tapes".toByteArray()) }
        }.toByteArray()
        assertEquals("hello-tapes", Api.readBody("gzip", ByteArrayInputStream(bytes)))
        assertEquals("hello-tapes", Api.readBody("GZIP", ByteArrayInputStream(bytes)))
        assertEquals("plain", Api.readBody(null, ByteArrayInputStream("plain".toByteArray())))
        assertEquals("plain", Api.readBody("identity", ByteArrayInputStream("plain".toByteArray())))
    }

    @Test fun cachedPageShowsThenRefreshReplacesWithSiteChanges() {
        val list = OdList(OdQuery(OdQuery.Kind.CHANNEL, channelId = "memphis"))
        val json = res("od_memphis.json")
        OdCache.put(OdLoader.urlFor(list, 1), json)

        val cached = OdLoader.readCached(list, 1)
        assertNotNull(cached)
        assertEquals(24, cached!!.page.items.size)
        val firstTitle = cached.page.items[0].title
        OdLoader.applyCached(list, cached)
        assertEquals(24, list.items.size)
        assertTrue(list.needsRefresh)
        assertEquals(firstTitle, list.items[0].title)

        val updated = JSONObject(json)
        updated.getJSONArray("items").getJSONObject(0).put("title", "NEW TITLE FROM SITE")
        val fresh = OdLoader.parseResponse(list, updated.toString(), 1)
        list.refreshing = true
        OdLoader.apply(list, Result.success(fresh), emptyList())
        assertEquals("NEW TITLE FROM SITE", list.items[0].title)
        assertEquals(24, list.items.size)
        assertTrue(!list.needsRefresh)
        assertTrue(!list.refreshing)
        assertTrue(!list.loading)
        assertEquals(2, list.nextPage)
    }

    @Test fun failedRefreshKeepsCachedTapes() {
        val list = OdList(OdQuery(OdQuery.Kind.NEW))
        OdCache.put(OdLoader.urlFor(list, 1), res("od_new40.json"))
        OdLoader.applyCached(list, OdLoader.readCached(list, 1)!!)
        val n = list.items.size
        assertTrue(n > 0)
        list.loading = true
        list.refreshing = true
        OdLoader.apply(list, Result.failure(RuntimeException("timeout")), emptyList())
        assertEquals(n, list.items.size)
        assertTrue(!list.failed)
        assertTrue(!list.loading)
    }

    @Test fun memoryGetIsFastComparedToSiteWait() {
        val payload = res("od_memphis.json")
        OdCache.put("timing", payload)
        val start = System.nanoTime()
        repeat(100) { assertEquals(payload.length, OdCache.get("timing")!!.text.length) }
        val ms = (System.nanoTime() - start) / 1_000_000.0
        // The live site often sits at ~8s TTFB. Reading the same page from cache 100 times must be instant.
        assertTrue("cache 100 reads took ${ms}ms, expected under 200ms", ms < 200)
        println("CACHE TIMING: 100 memory reads of a 24-tape page in ${"%.2f".format(ms)}ms")
    }
}
