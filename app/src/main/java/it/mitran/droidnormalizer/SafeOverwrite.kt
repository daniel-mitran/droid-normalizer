package it.mitran.droidnormalizer

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.system.Os
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/**
 * Replaces an original with its normalized version without a moment in which a crash
 * or an empty battery could lose the song. The finished file sits in private storage,
 * next to a note saying where it belongs, until the copy is complete; [recover]
 * finishes any copy that was interrupted.
 */
class SafeOverwrite(context: Context) {
    private val cr: ContentResolver = context.contentResolver
    private val dir = File(context.filesDir, "work").apply { mkdirs() }

    val freeBytes: Long get() = dir.usableSpace

    fun input(id: String) = File(dir, "$id.in")
    fun output(id: String) = File(dir, "$id.out")
    private fun ready(id: String) = File(dir, "$id.ready")
    private fun note(id: String) = File(dir, "$id.note")

    fun fetch(uri: Uri, id: String) {
        val src = cr.openInputStream(uri) ?: throw IOException("Fișierul nu poate fi citit")
        src.use { i -> input(id).outputStream().use { o -> i.copyTo(o, 1 shl 18) } }
    }

    fun commit(uri: Uri, id: String) {
        val ready = ready(id)
        if (!output(id).renameTo(ready)) throw IOException("Nu pot pregăti fișierul")
        // The note is what makes recovery act, so it appears whole or not at all.
        val tmp = File(dir, "$id.tmp")
        FileOutputStream(tmp).use { it.write(uri.toString().toByteArray()); it.fd.sync() }
        if (!tmp.renameTo(note(id))) throw IOException("Nu pot pregăti fișierul")
        try {
            write(ready, uri)
        } catch (e: Exception) {
            // Put the original back; if even that fails, the note stays for recover().
            write(input(id), uri)
            clean(id)
            throw e
        }
        clean(id)
    }

    /** True if an overwrite was cut short and its files must be kept for [recover]. */
    fun hasPendingCopy(id: String) = note(id).exists()

    fun clean(id: String) {
        note(id).delete()   // first: without it the rest is just leftovers
        listOf(ready(id), input(id), output(id), File(dir, "$id.tmp")).forEach { it.delete() }
    }

    /** Call only while nothing is being processed. Returns how many files could not be restored yet. */
    fun recover(): Int {
        var stuck = 0
        dir.listFiles { f -> f.name.endsWith(".note") }.orEmpty().forEach { n ->
            val id = n.name.removeSuffix(".note")
            try {
                write(ready(id), Uri.parse(n.readText()))
                clean(id)
            } catch (e: Exception) {
                stuck++
            }
        }
        val keep = dir.list().orEmpty().filter { it.endsWith(".note") }.map { it.removeSuffix(".note") }.toSet()
        dir.listFiles().orEmpty().filter { it.name.substringBeforeLast('.') !in keep }.forEach { it.delete() }
        return stuck
    }

    private fun write(from: File, uri: Uri) {
        val pfd = cr.openFileDescriptor(uri, "rwt") ?: throw IOException("Fișierul nu poate fi scris")
        pfd.use {
            FileInputStream(from).use { i ->
                val o = FileOutputStream(it.fileDescriptor)
                val n = i.copyTo(o, 1 shl 18)
                o.flush()
                try { Os.fsync(it.fileDescriptor) } catch (_: android.system.ErrnoException) { /* pipe-backed provider */ }
                val size = it.statSize
                if (n != from.length() || (size >= 0 && size != n)) throw IOException("Scriere incompletă")
            }
        }
    }
}
