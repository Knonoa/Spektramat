package com.spektra.latent.data

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.engine.CubeDraft
import com.spektra.latent.engine.FilmEngine
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class LutBatchTest {
    private val app get() = ApplicationProvider.getApplicationContext<Context>()
    private val identity = "LUT_1D_SIZE 2\n0 0 0\n1 1 1\n"
    private fun drafts() = File(app.cacheDir, "lut-review").list().orEmpty().filter { it.startsWith("review-") }.toSet()
    @Before fun start() { assertNull(FilmEngine.start(app)) }
    private fun ZipOutputStream.add(name: String, text: String) {
        putNextEntry(ZipEntry(name)); write(text.toByteArray()); closeEntry()
    }
    private suspend fun archive(write: ZipOutputStream.() -> Unit, verify: suspend (Uri) -> Unit) {
        val before = drafts()
        val file = File.createTempFile("pack", ".zip", app.cacheDir)
        try {
            ZipOutputStream(file.outputStream()).use(write)
            verify(Uri.fromFile(file))
        } finally { file.delete() }
        assertEquals(before, drafts())
    }

    @Test fun mixedSourcesKeepGoodFilesDeduplicateByBytesAndPreserveCautions() = runBlocking {
        val before = FilmEngine.catalog.stocks
        val direct = File.createTempFile("single", ".cube", app.cacheDir).apply { writeText(identity) }
        try {
            archive({
                add("Folder/帧.CUBE", "# ok\n$identity")
                add("Camera/V-Log.cube", identity)
                add("__MACOSX/thumb.cube", identity)
                add(".hidden/ignore.cube", identity)
                add("incomplete.cube", "LUT_1D_SIZE 3\n0 0 0\n")
                add("readme.txt", "hey")
                add("More.zip", identity)
                add("Filter.png", "not png")
            }) { uri -> LutBatch().use { batch ->
                batch.read(app, listOf(Uri.fromFile(direct), uri))
                assertEquals(2, batch.items.size)
                assertTrue(batch.items[0].caution)
                assertFalse(batch.items[1].caution)
                assertTrue(batch.items[1].label.endsWith("帧.CUBE"))
                assertEquals(4, batch.ignored)
                assertEquals(1, batch.issues.count { it.reason == LutBatch.Reason.Duplicate })
                assertEquals(2, batch.issues.count { it.reason == LutBatch.Reason.Invalid })
                assertTrue(batch.issues.any { it.problem == CubeDraft.Problem.Shaper })
                assertEquals(before, FilmEngine.catalog.stocks)
            } }
        } finally { direct.delete() }
    }

    @Test fun forgedDirectoryCountsAndCrcMismatchCannotRegister() = runBlocking {
        archive({ add("A.cube", identity); add("B.cube", "# Second\n$identity") }) { uri ->
            val file = File(requireNotNull(uri.path))
            val bytes = file.readBytes()
            // Central directory CRC, not the local data: a valid table with a bad checksum.
            val central = (0..bytes.size-4).first { i ->
                bytes[i].toInt() == 80 && bytes[i+1].toInt() == 75 && bytes[i+2].toInt() == 1 && bytes[i+3].toInt() == 2
            }
            bytes[central+16] = (bytes[central+16].toInt() xor 1).toByte()
            file.writeBytes(bytes)
            LutBatch().use { batch ->
                batch.read(app, listOf(uri))
                assertEquals(LutBatch.Reason.Zip, batch.issues.single().reason)
                assertTrue(batch.items.single().label.endsWith("B.cube"))
            }
            bytes[bytes.size-22+8] = 1; bytes[bytes.size-22+10] = 1
            file.writeBytes(bytes)
            LutBatch().use { batch ->
                batch.read(app, listOf(uri))
                assertEquals(LutBatch.Reason.Zip, batch.issues.single().reason)
                assertTrue(batch.items.isEmpty())
            }
        }
    }

    @Test fun oversizedMemberIsSkippedAndBatchStopsAtCap() = runBlocking {
        archive({
            putNextEntry(ZipEntry("huge.cube"))
            val padding = ByteArray(65536)
            repeat(257) { write(padding) }; closeEntry()
            repeat(LutBatch.LIMIT) { add("ok-$it.cube", "# $it\n$identity") }
        }) { uri -> LutBatch().use { batch ->
            batch.read(app, listOf(uri))
            assertEquals(LutBatch.LIMIT - 1, batch.items.size)
            assertEquals(CubeDraft.Problem.TooLarge, batch.issues.first().problem)
            assertEquals(LutBatch.Reason.Limit, batch.issues.last().reason)
        } }
        archive({ repeat(1025) { add("$it.txt", "") } }) { uri -> LutBatch().use { batch ->
            batch.read(app, listOf(uri))
            assertEquals(LutBatch.Reason.Limit, batch.issues.single().reason)
        } }
    }

    @Test fun interruptedReviewsAreDiscardedWithoutDeletingOtherFiles() {
        val dir = File(app.cacheDir, "lut-review").apply { mkdirs() }
        val temps = listOf(".cube", ".zip", ".other").map { File.createTempFile("review-", it, dir) }
        val unrelated = File.createTempFile("photo-", ".cube", dir)
        try {
            LutBatch.discardInterruptedReviews(app)
            assertFalse(temps[0].exists() || temps[1].exists())
            assertTrue(temps[2].exists() && unrelated.exists())
        } finally { (temps + unrelated).forEach { it.delete() } }
    }

    @Test fun cancellationAfterFirstDraftAndInvalidZipLeaveNothingBehind() = runBlocking {
        archive({ repeat(4) { add("$it.cube", "# $it\n$identity") } }) { uri ->
            val work = launch {
                LutBatch().use { batch -> batch.read(app, listOf(uri)) { n, _ -> if (n == 2) cancel() } }
            }
            work.join()
            assertTrue(work.isCancelled)
            File(requireNotNull(uri.path)).writeText("PK\u0003\u0004broken")
            LutBatch().use { batch ->
                batch.read(app, listOf(uri))
                assertTrue(batch.items.isEmpty())
                assertEquals(LutBatch.Reason.Zip, batch.issues.single().reason)
            }
        }
    }
}
