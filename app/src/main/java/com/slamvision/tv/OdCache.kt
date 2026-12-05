package com.slamvision.tv

import java.io.File
import java.security.MessageDigest

/**
 * On Demand response cache (memory + disk). Used for stale-while-revalidate:
 * show the last good list instantly, then refresh from the site in the background
 * so content changes still show up.
 */
object OdCache {
    private const val MAX_MEM = 40
    private const val MAX_DISK_BYTES = 8L * 1024 * 1024
    private const val HEADER = "SVOD1"

    data class Entry(val text: String, val savedAt: Long)

    private val lock = Any()
    private val mem = object : LinkedHashMap<String, Entry>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > MAX_MEM
    }
    private var dir: File? = null

    fun init(cacheDir: File) {
        synchronized(lock) {
            dir = File(cacheDir, "od").also { it.mkdirs() }
        }
    }

    fun get(key: String): Entry? {
        synchronized(lock) {
            mem[key]?.let { return it }
            val f = fileFor(key) ?: return null
            if (!f.exists()) return null
            return runCatching {
                val raw = f.readText()
                val nl1 = raw.indexOf('\n')
                val nl2 = raw.indexOf('\n', nl1 + 1)
                if (nl1 < 0 || nl2 < 0) return null
                if (raw.substring(0, nl1) != HEADER) return null
                val savedAt = raw.substring(nl1 + 1, nl2).toLong()
                val text = raw.substring(nl2 + 1)
                Entry(text, savedAt).also { mem[key] = it }
            }.getOrNull()
        }
    }

    fun put(key: String, text: String) {
        val e = Entry(text, System.currentTimeMillis())
        synchronized(lock) {
            mem[key] = e
            val folder = dir ?: return
            val f = fileFor(key) ?: return
            val tmp = File(folder, f.name + ".tmp")
            runCatching {
                tmp.writeText("$HEADER\n${e.savedAt}\n$text")
                if (!tmp.renameTo(f)) {
                    f.delete()
                    tmp.renameTo(f)
                }
                evictDiskLocked(folder)
            }.onFailure { runCatching { tmp.delete() } }
        }
    }

    fun evictMemory() {
        synchronized(lock) { mem.clear() }
    }

    fun clear() {
        synchronized(lock) {
            mem.clear()
            dir?.listFiles()?.forEach { it.delete() }
        }
    }

    private fun fileFor(key: String): File? {
        val folder = dir ?: return null
        val md = MessageDigest.getInstance("SHA-256")
        val name = md.digest(key.toByteArray(Charsets.UTF_8)).joinToString("") { b ->
            val v = b.toInt() and 0xff
            val hex = "0123456789abcdef"
            "${hex[v shr 4]}${hex[v and 15]}"
        }
        return File(folder, name)
    }

    private fun evictDiskLocked(folder: File) {
        val files = folder.listFiles { f -> f.isFile && !f.name.endsWith(".tmp") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_DISK_BYTES) return
        files.sortedBy { it.lastModified() }.forEach { f ->
            if (total <= MAX_DISK_BYTES) return
            total -= f.length()
            f.delete()
        }
    }
}
