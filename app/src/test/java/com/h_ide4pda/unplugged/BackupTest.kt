package com.h_ide4pda.unplugged

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class BackupTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Prefs(val map: MutableMap<String, Map<String, Any?>> = mutableMapOf()) : PrefsAccess {
        var failOnce = false
        override fun names() = map.keys.toSet()
        override fun read(name: String) = map[name].orEmpty()
        override fun replace(name: String, values: Map<String, Any?>): Boolean {
            if (failOnce) {
                failOnce = false
                return false
            }
            map[name] = values
            return true
        }
    }

    private val pkg = "com.h_ide4pda.unplugged"
    private val settings = mapOf<String, Any?>(
        "notify" to false, "limit_manual" to 80, "session_rev" to 5_000_000_000L,
        "f" to 1.5f, "unit" to "SHARE", "set" to setOf("a", "b"),
    )

    private fun dir(name: String, vararg files: Pair<String, String>): File = tmp.newFolder(name).also { d ->
        files.forEach { (path, text) -> File(d, path).apply { parentFile!!.mkdirs() }.writeText(text) }
    }

    private fun export(dir: File, prefs: Prefs, packageName: String = pkg): ByteArray =
        ByteArrayOutputStream().also { Backup.export(it, dir, prefs, packageName, "1.0.0", 16, 1L) }.toByteArray()

    private fun read(bytes: ByteArray) = Backup.read(ByteArrayInputStream(bytes), pkg)

    private fun contents(dir: File) = dir.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(dir).invariantSeparatorsPath to it.readText() }

    private val data = arrayOf(
        "session.json" to "{\"a\":1}", "charge.json" to "{}", "charges.json" to "[]",
        "history.json" to "{\"b\":2}", "timeline.csv" to "1,2,3,1,1,0\n", "sub/x" to "Ω",
    )

    @Test fun roundTripGivesIdenticalFilesAndSettings() {
        val from = dir("from", *data, "profileInstalled" to "x", "session.json.new" to "half")
        val source = Prefs(mutableMapOf("settings" to settings, "charge" to mapOf("sign" to -1)))
        val to = dir("to", "session.json" to "old", "stale.json" to "gone", "profileInstalled" to "keep")
        val target = Prefs(mutableMapOf("settings" to mapOf("notify" to true), "other" to mapOf("k" to 1)))
        Backup.apply(read(export(from, source)), to, target)
        assertEquals(data.toMap() + ("profileInstalled" to "keep"), contents(to))
        assertEquals(settings, target.map["settings"])
        assertEquals(mapOf("sign" to -1), target.map["charge"])
        assertEquals(emptyMap<String, Any?>(), target.map["other"])
        assertArrayEquals(File(from, "sub/x").readBytes(), File(to, "sub/x").readBytes())
    }

    private fun refused(bytes: ByteArray): BackupProblem {
        try {
            read(bytes)
        } catch (e: BackupException) {
            return e.problem
        }
        throw AssertionError("accepted")
    }

    @Test fun brokenAndForeignArchivesAreRefused() {
        val good = export(dir("g", *data), Prefs(mutableMapOf("settings" to settings)))
        assertEquals(BackupProblem.NOT_A_BACKUP, refused("not a zip".toByteArray()))
        assertEquals(BackupProblem.NOT_A_BACKUP, refused(ByteArray(0)))
        for (cut in listOf(40, good.size / 3, good.size / 2)) {
            assertEquals(BackupProblem.NOT_A_BACKUP, refused(good.copyOf(cut)))
        }
        val foreign = export(dir("f", *data), Prefs(), "com.example")
        assertEquals(BackupProblem.FOREIGN, refused(foreign))
    }

    @Test fun failedWriteKeepsTheCurrentData() {
        val backup = read(export(dir("from", *data), Prefs(mutableMapOf("settings" to settings))))
        val to = dir("to", "session.json" to "old", "stale.json" to "stays")
        val target = Prefs(mutableMapOf("settings" to mapOf("notify" to true))).apply { failOnce = true }
        try {
            Backup.apply(backup, to, target)
            throw AssertionError("applied")
        } catch (e: BackupException) {
            assertEquals(BackupProblem.WRITE_FAILED, e.problem)
        }
        assertEquals(mapOf("session.json" to "old", "stale.json" to "stays"), contents(to))
        assertEquals(mapOf("notify" to true), target.map["settings"])
        assertTrue(!File(to, ".import").exists())
    }
}
