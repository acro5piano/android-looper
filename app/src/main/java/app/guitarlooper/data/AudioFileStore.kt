package app.guitarlooper.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * App-private, persistent audio storage. New recordings are written to a
 * `.tmp` file, flushed, then renamed into place, so a crash never leaves a
 * half-written file under a final name.
 */
class AudioFileStore(val dir: File) {
    init {
        dir.mkdirs()
    }

    fun fileFor(fileName: String): File = File(dir, fileName)
    fun tempFor(fileName: String): File = File(dir, "$fileName.tmp")

    @Throws(IOException::class)
    fun finalize(fileName: String) {
        val tmp = tempFor(fileName)
        val dst = fileFor(fileName)
        if (!tmp.exists()) throw IOException("temporary recording is missing")
        if (!tmp.renameTo(dst)) throw IOException("could not move recording into place")
        // Best effort: flush the directory entry.
        runCatching { FileOutputStream(dst, true).use { it.fd.sync() } }
    }

    fun delete(fileName: String) {
        fileFor(fileName).delete()
        tempFor(fileName).delete()
    }

    fun freeBytes(): Long = dir.usableSpace

    /** Removes interrupted writes and files no database row refers to. */
    fun reconcile(knownFileNames: Set<String>): Int {
        var removed = 0
        dir.listFiles()?.forEach { f ->
            if (f.name.endsWith(".tmp") || (f.isFile && f.name !in knownFileNames)) {
                if (f.delete()) removed++
            }
        }
        return removed
    }
}
