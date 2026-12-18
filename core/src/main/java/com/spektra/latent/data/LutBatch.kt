package com.spektra.latent.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.spektra.latent.engine.CubeDraft
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.*
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipFile

/** Owns every staged byte until the review closes. ZIP names are labels, never paths.
 * Read the central directory from a bounded snapshot so an oversized or unrelated
 * member can be skipped without inflating it to reach the next LUT. */
internal class LutBatch : AutoCloseable {
    companion object {
        const val LIMIT = 96
        const val MAX_MIB = 128
        private const val MAX_BYTES = MAX_MIB * 1024L * 1024
        private const val MAX_ENTRIES = 1024
        // Dedicated directory, separate from unrelated application and provider files.
        private const val REVIEW_CACHE = "lut-review"
        fun discardInterruptedReviews(context: Context) {
            val directory = File(context.cacheDir, REVIEW_CACHE)
            directory.listFiles()?.forEach { file ->
                if (file.name.startsWith("review-") && file.extension in setOf("cube", "zip") && file.isFile) file.delete()
            }
        }
        private val formats = setOf("cube", "3dl", "png")
        private fun clean(raw: String) = raw.filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
            .trim().takeLast(180).ifBlank { "LUT" }
    }

    data class Item(val label: String, val draft: CubeDraft, val encodingWarning: Boolean) {
        val caution get() = encodingWarning || draft.info.hald != 0
    }
    enum class Reason { File, Zip, Empty, Invalid, Duplicate, Limit }
    data class Issue(val label: String, val reason: Reason, val problem: CubeDraft.Problem? = null)
    private val found = linkedMapOf<String, Item>()
    val items get() = found.values.toList()
    val issues = mutableListOf<Issue>()
    var archiveSelected = false
        private set
    var ignored = 0
        private set
    private var candidates = 0
    private var members = 0
    private var sourceBytes = 0L
    private var expanded = 0L
    private class LimitReached : IOException()
    private class BadArchive : IOException()

    override fun close() { found.values.forEach { it.draft.close() } }

    suspend fun read(context: Context, selected: List<Uri>, progress: (Int, String) -> Unit = { _, _ -> }) =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val cache = File(context.cacheDir, REVIEW_CACHE).apply { mkdirs() }
            val job = currentCoroutineContext()
            fun bounded(source: InputStream, member: Boolean) = object : FilterInputStream(source) {
                private val single = ByteArray(1)
                override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 255
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    job.ensureActive()
                    val remaining = MAX_BYTES - if (member) expanded else sourceBytes
                    val n = super.read(b, off, minOf(len.toLong(), remaining+1).toInt())
                    if (n > remaining) throw LimitReached()
                    if (n == 0 && len > 0) throw IOException("Empty stream read")
                    if (n > 0) { if (member) expanded += n else sourceBytes += n }
                    return n
                }
            }
            fun start(label: String) {
                job.ensureActive()
                if (candidates >= LIMIT) throw LimitReached()
                progress(++candidates, label)
            }
            fun stage(label: String, source: InputStream, crc: Long? = null, length: Long? = null) {
                var staged: CubeDraft? = null
                val checked = CheckedInputStream(source, CRC32())
                try {
                    val draft = CubeDraft.read(cache, checked).also { staged = it }
                    job.ensureActive()
                    if (crc != null && (checked.checksum.value != crc || draft.bytes != length)) throw BadArchive()
                    val id = draft.id()
                    val encodingWarning = draft.checkEncoding(label)
                    val prior = found[id]
                    if (prior != null) {
                        // A renamed copy must not suppress a warning from the other source.
                        if (encodingWarning && !prior.encodingWarning) found[id] = prior.copy(encodingWarning = true)
                        issues += Issue(label, Reason.Duplicate)
                    } else {
                        found[id] = Item(label, draft, encodingWarning)
                        staged = null
                    }
                } catch (bad: CubeDraft.Invalid) {
                    issues += Issue(label, Reason.Invalid, bad.problem)
                } finally { staged?.close() }
            }
            fun archive(label: String, input: InputStream) {
                val file = File.createTempFile("review-", ".zip", cache)
                try {
                    file.outputStream().use { input.copyTo(it, 65536) }
                    preflight(file)
                    ZipFile(file).use { zip ->
                        if (zip.size() > MAX_ENTRIES - members) throw LimitReached()
                        val before = candidates
                        val entries = zip.entries()
                        while (entries.hasMoreElements()) {
                            job.ensureActive()
                            if (++members > MAX_ENTRIES) throw LimitReached()
                            val entry = entries.nextElement()
                            val path = entry.name.replace('\\','/')
                            if (entry.isDirectory) continue
                            if (path.startsWith('/') || path.split('/').any { it.startsWith('.') || it == "__MACOSX" } ||
                                path.substringAfterLast('.', "").lowercase() !in formats) {
                                ignored++; continue
                            }
                            val name = clean("$label / $path")
                            start(name)
                            if (entry.size > CubeDraft.MAX_BYTES) {
                                issues += Issue(name, Reason.Invalid, CubeDraft.Problem.TooLarge); continue
                            }
                            if (entry.size > MAX_BYTES - expanded) throw LimitReached()
                            try {
                                zip.getInputStream(entry).use { stream ->
                                    stage(name, bounded(stream, true), entry.crc, entry.size)
                                }
                            } catch (e: LimitReached) { throw e }
                            catch (_: IOException) { issues += Issue(name, Reason.Zip) }
                        }
                        if (before == candidates) issues += Issue(label, Reason.Empty)
                    }
                } finally { file.delete() }
            }
            for (uri in selected.distinct().take(LIMIT)) {
                job.ensureActive()
                val label = clean(try {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }
                } catch (_: Exception) { null } ?: uri.lastPathSegment?.substringAfterLast('/').orEmpty())
                var zip = label.endsWith(".zip", true)
                try {
                    if (candidates >= LIMIT) throw LimitReached()
                    checkNotNull(resolver.openInputStream(uri)).use { stream ->
                        val input = bounded(stream, false).buffered(65536)
                        input.mark(4)
                        val sig = ByteArray(4) { input.read().toByte() }
                        input.reset()
                        zip = zip || (sig[0] == 80.toByte() && sig[1] == 75.toByte() && sig[2].toInt() in listOf(3,5,7))
                        if (zip) { archiveSelected = true; progress(candidates, label); archive(label, input) }
                        else { start(label); stage(label, input) }
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: LimitReached) { issues += Issue(label, Reason.Limit); return@withContext }
                catch (_: Exception) { issues += Issue(label, if (zip) Reason.Zip else Reason.File) }
            }
            if (selected.size > LIMIT) issues += Issue("", Reason.Limit)
        }

    // Bound the entry count before java.util.zip allocates its directory index.
    // No split archives, ZIP64, or unbounded central directories on mobile.
    private fun preflight(file: File) {
        val tail = ByteArray(minOf(file.length(), 65535L+22).toInt())
        RandomAccessFile(file, "r").use { it.seek(it.length()-tail.size); it.readFully(tail) }
        fun u16(i: Int) = (tail[i].toInt() and 255) or ((tail[i+1].toInt() and 255) shl 8)
        for (i in tail.size-22 downTo 0) {
            if (u16(i)!=0x4b50 || u16(i+2)!=0x0605 || i+22+u16(i+20)!=tail.size) continue
            if (u16(i+4)!=0 || u16(i+6)!=0 || u16(i+8)!=u16(i+10)) throw BadArchive()
            val count = u16(i+10)
            if (count > MAX_ENTRIES-members || u16(i+14)>=32) throw LimitReached()
            val bytes = u16(i+12) + (u16(i+14) shl 16)
            val offset = u16(i+16) + (u16(i+18).toLong() shl 16)
            // Validate the actual entry count too. A forged EOCD must not be able to
            // feed a much larger directory to ZipFile. Reject split and ZIP64 layouts.
            if (offset + bytes != file.length() - tail.size + i) throw BadArchive()
            val directory = ByteArray(bytes)
            RandomAccessFile(file, "r").use { it.seek(offset); it.readFully(directory) }
            fun field(at: Int) = (directory[at].toInt() and 255) or ((directory[at+1].toInt() and 255) shl 8)
            var pos = 0
            repeat(count) {
                if (pos + 46 > bytes || field(pos)!=0x4b50 || field(pos+2)!=0x0201 ||
                    (field(pos+8) and 1) != 0 || field(pos+34) != 0) throw BadArchive()
                pos += 46 + field(pos+28) + field(pos+30) + field(pos+32)
            }
            if (pos != bytes) throw BadArchive()
            return
        }
        throw BadArchive()
    }
}
