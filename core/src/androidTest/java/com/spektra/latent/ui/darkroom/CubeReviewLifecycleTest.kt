package com.spektra.latent.ui.darkroom

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.spektra.latent.MainActivity
import com.spektra.latent.data.LutBatch
import com.spektra.latent.engine.FilmEngine
import kotlinx.coroutines.runBlocking
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import com.spektra.latent.ui.LocalOverlays
import com.spektra.latent.ui.OverlayHost
import com.spektra.latent.ui.Overlays
import com.spektra.latent.ui.Sheet
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The sheet lives in a separate composition: both its footer and its body must observe the read. */
@RunWith(AndroidJUnit4::class)
class CubeReviewLifecycleTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private fun await(message: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 15_000
        while (SystemClock.uptimeMillis() < end) {
            var ready = false
            instrumentation.runOnMainSync { ready = condition() }
            if (ready) return
            SystemClock.sleep(40)
        }
        fail(message)
    }

    @Test fun searchNeverChangesSelectionOrAppliesAHiddenResult() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        assertNull(FilmEngine.start(app))
        val catalog = FilmEngine.catalog
        val file = File.createTempFile("batch-", ".zip", app.cacheDir)
        try {
            for (count in listOf(1, 10)) {
                ZipOutputStream(file.outputStream()).use { zip ->
                    repeat(count) { i ->
                        zip.putNextEntry(ZipEntry(if (i == 9) "SLog3toRec709.cube" else "Style-$i.cube"))
                        zip.write("# Review $i\nLUT_1D_SIZE 2\n0 0 0\n1 1 1\n".toByteArray())
                        zip.closeEntry()
                    }
                }
                LutBatch().use { batch ->
                    batch.read(app, listOf(Uri.fromFile(file)))
                    val doc = CubeReviewState().apply { loaded(batch, 1, catalog) }
                    assertFalse(doc.applyCurrent)
                    assertEquals(count, doc.rows.size)
                    assertEquals(minOf(count, 9), doc.rows.count { it.included })
                    doc.applyCurrent = true
                    doc.search("missing", catalog)
                    assertNull(doc.review)
                    assertFalse(doc.applyCurrent)
                    assertTrue(doc.matching(catalog).isEmpty())
                    doc.search("", catalog)
                    assertSame(doc.rows.first(), doc.review)
                    doc.rows.first().name = "   "
                    assertEquals("Style-0", doc.rows.first().label(catalog))
                    if (count > 1) {
                        doc.applyCurrent = true
                        doc.search("slog", catalog)
                        assertSame(doc.rows.last(), doc.review)
                        assertFalse(doc.applyCurrent)
                        assertFalse(doc.rows.last().included)
                        assertEquals(9, doc.rows.count { it.included })
                        doc.include(doc.rows.last(), true)
                        doc.search("", catalog)
                        assertSame(doc.rows.last(), doc.review)
                        assertTrue(doc.rows.all { it.included })
                    }
                }
            }
        } finally { file.delete() }
    }

    @Test fun reselectingSameDocumentUpdatesBothOverlaySlotsAndReleasesDraft() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        assertNull(FilmEngine.start(app))
        fun drafts() = File(app.cacheDir, "lut-review").list().orEmpty().filter { it.startsWith("review-") }.toSet()
        val before = drafts()
        val file = File.createTempFile("provider-", ".cube", app.cacheDir)
        val version = mutableIntStateOf(0)
        val open = mutableStateOf(true)
        val host = Overlays()
        var rejected = false
        var enabled = false
        var grid: Int? = null
        try {
            file.writeText("LUT_1D_SIZE 3\n0 0 0\n1 1 1\n")
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        CompositionLocalProvider(LocalOverlays provides host) {
                            if (open.value) {
                                val doc = rememberCubeReview(listOf(Uri.fromFile(file)), version.intValue, null, FilmEngine.catalog)
                                Sheet(true, {}, foot = {
                                    val ready = doc.ready(null) != null
                                    SideEffect { enabled = ready }
                                }) {
                                    val failed = doc.issues.isNotEmpty()
                                    val size = doc.review?.file?.size
                                    SideEffect { rejected = failed; grid = size }
                                }
                            }
                            OverlayHost(host)
                        }
                    }
                }
                await("Missing actionable error") { rejected && !enabled && grid == null }
                file.writeText("LUT_3D_SIZE 2\n0 0 0\n1 0 0\n0 1 0\n1 1 0\n0 0 1\n1 0 1\n0 1 1\n1 1 1\n")
                instrumentation.runOnMainSync { version.intValue++ }
                await("Stale error or disabled save after reselect") { !rejected && enabled && grid == 2 }
                assertEquals(1, (drafts() - before).size)
                instrumentation.runOnMainSync { open.value = false }
                await("Draft leaked after dismissal") { drafts() == before }
            }
        } finally { file.delete() }
    }
}
