package com.h_ide4pda.unplugged

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Why a backup was refused. Nothing is changed in any of these cases. */
enum class BackupProblem { NOT_A_BACKUP, FOREIGN, NEWER, WRITE_FAILED }

class BackupException(val problem: BackupProblem, cause: Throwable? = null) : Exception(problem.name, cause)

/** SharedPreferences, behind an interface so the whole round trip runs in unit tests. */
interface PrefsAccess {
    fun names(): Set<String>
    fun read(name: String): Map<String, Any?>
    /** Replaces the whole file [name]; false when it could not be written. */
    fun replace(name: String, values: Map<String, Any?>): Boolean
}

class BackupData(val files: Map<String, ByteArray>, val prefs: Map<String, Map<String, Any?>>)

/**
 * The ZIP of "Export / import data": manifest.json, prefs.json and files/… (everything in filesDir).
 * Debug and release builds share the package name and the formats, so one imports into the other.
 */
object Backup {
    const val FORMAT = 1
    private const val MANIFEST = "manifest.json"
    private const val PREFS = "prefs.json"
    private const val FILES = "files/"
    private const val MAX_BYTES = 200L * 1024 * 1024
    private const val STAGING = ".import"

    /** Service files of libraries and of unfinished writes; they are neither exported nor replaced. */
    fun skipped(path: String): Boolean = path == "profileInstalled" || path.startsWith("profileinstaller") ||
        path.startsWith(STAGING) || path.endsWith(".tmp") || path.endsWith(".new") || path.endsWith(".bak")

    private fun files(dir: File): Map<String, File> = dir.walkTopDown().filter { it.isFile }
        .associateBy { it.relativeTo(dir).invariantSeparatorsPath }
        .filterKeys { !skipped(it) }

    fun export(
        out: OutputStream, filesDir: File, prefs: PrefsAccess,
        packageName: String, versionName: String, versionCode: Long, now: Long,
    ) {
        val data = files(filesDir).mapValues { it.value.readBytes() }
        val manifest = JSONObject()
            .put("format", FORMAT)
            .put("package", packageName)
            .put("versionName", versionName)
            .put("versionCode", versionCode)
            .put("exportedAt", now)
            // The sizes make a cut-off archive detectable.
            .put("files", JSONObject().apply { data.forEach { (path, bytes) -> put(path, bytes.size) } })
        ZipOutputStream(out).use { zip ->
            fun put(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            put(MANIFEST, manifest.toString().toByteArray())
            put(PREFS, prefsJson(prefs.names().associateWith(prefs::read)).toString().toByteArray())
            data.forEach { (path, bytes) -> put(FILES + path, bytes) }
        }
    }

    /** Reads and checks the whole archive before anything is touched. */
    fun read(input: InputStream, packageName: String): BackupData {
        val entries = LinkedHashMap<String, ByteArray>()
        try {
            var total = 0L
            ZipInputStream(input).use { zip ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val bytes = ByteArrayOutputStream()
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        total += n
                        check(total <= MAX_BYTES)
                        bytes.write(buffer, 0, n)
                    }
                    entries[entry.name] = bytes.toByteArray()
                }
            }
            val manifest = JSONObject(String(entries.getValue(MANIFEST)))
            if (manifest.getString("package") != packageName) throw BackupException(BackupProblem.FOREIGN)
            if (manifest.getInt("format") > FORMAT) throw BackupException(BackupProblem.NEWER)
            val listed = manifest.getJSONObject("files")
            val files = listed.keys().asSequence().associateWith { path ->
                check(path.split('/').none { it == ".." || it.isEmpty() } && !skipped(path))
                entries.getValue(FILES + path).also { check(it.size == listed.getInt(path)) }
            }
            return BackupData(files, prefsFrom(JSONObject(String(entries.getValue(PREFS)))))
        } catch (e: BackupException) {
            throw e
        } catch (e: Exception) {
            throw BackupException(BackupProblem.NOT_A_BACKUP, e)
        }
    }

    /** Replaces the data: the new files are written aside first, and a failure puts the old ones back. */
    fun apply(data: BackupData, filesDir: File, prefs: PrefsAccess) {
        // Log is a stub in unit tests.
        runCatching { android.util.Log.i("Unplugged", "import: replacing the data with ${data.files.keys.sorted()}") }
        val staging = File(filesDir, STAGING)
        val incoming = File(staging, "new")
        val outgoing = File(staging, "old")
        val oldPrefs = prefs.names().associateWith(prefs::read)
        val movedOut = ArrayList<String>()
        val movedIn = ArrayList<String>()
        fun move(from: File, to: File) {
            to.parentFile?.mkdirs()
            check(from.renameTo(to)) { "rename failed: ${from.name}" }
        }
        try {
            staging.deleteRecursively()
            data.files.forEach { (path, bytes) ->
                File(incoming, path).apply { parentFile?.mkdirs() }.writeBytes(bytes)
            }
            files(filesDir).forEach { (path, file) ->
                move(file, File(outgoing, path))
                movedOut += path
            }
            data.files.keys.forEach { path ->
                move(File(incoming, path), File(filesDir, path))
                movedIn += path
            }
            (oldPrefs.keys + data.prefs.keys).forEach {
                check(prefs.replace(it, data.prefs[it].orEmpty())) { "preferences were not written" }
            }
        } catch (e: Exception) {
            movedIn.forEach { File(filesDir, it).delete() }
            movedOut.forEach { File(outgoing, it).renameTo(File(filesDir, it)) }
            oldPrefs.forEach { (name, values) -> prefs.replace(name, values) }
            throw BackupException(BackupProblem.WRITE_FAILED, e)
        } finally {
            staging.deleteRecursively()
        }
    }

    /** JSON has no types of its own for Int, Long and Float, so each value carries one. */
    private fun prefsJson(prefs: Map<String, Map<String, Any?>>) = JSONObject().apply {
        prefs.forEach { (name, values) ->
            val file = JSONObject()
            values.forEach { (key, value) ->
                val typed: Pair<String, Any>? = when (value) {
                    is Boolean -> "b" to value
                    is Int -> "i" to value
                    is Long -> "l" to value
                    is Float -> "f" to value.toString()
                    is String -> "s" to value
                    is Set<*> -> "set" to JSONArray().apply { value.forEach { put(it) } }
                    else -> null
                }
                if (typed != null) file.put(key, JSONObject().put("t", typed.first).put("v", typed.second))
            }
            put(name, file)
        }
    }

    private fun prefsFrom(json: JSONObject): Map<String, Map<String, Any?>> =
        json.keys().asSequence().associateWith { name ->
            check(name.matches(Regex("[A-Za-z0-9_.-]+")))
            val values = json.getJSONObject(name)
            values.keys().asSequence().associateWith { key ->
                val o = values.getJSONObject(key)
                val value: Any = when (o.getString("t")) {
                    "b" -> o.getBoolean("v")
                    "i" -> o.getInt("v")
                    "l" -> o.getLong("v")
                    "f" -> o.getString("v").toFloat()
                    "s" -> o.getString("v")
                    "set" -> o.getJSONArray("v").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }
                    else -> error("unknown type")
                }
                value
            }
        }
}
