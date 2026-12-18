package com.spektra.latent.data

import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.LatentApp
import com.spektra.latent.Startup
import com.spektra.latent.engine.ReferenceModel
import com.spektra.latent.model.Look
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Real SQLite migrations, commits and rollbacks, never the app's working catalogue. */
@RunWith(AndroidJUnit4::class)
class ProjectStyleLibraryTest {
    private lateinit var sandbox: File
    private lateinit var context: Context
    private lateinit var library: Library
    private val db get() = Library::class.java.getDeclaredField("db").apply { isAccessible = true }
        .get(library) as SQLiteDatabase
    private val model = ReferenceModel.fromAnalysis(List(3 * ReferenceModel.BANDS) { if (it % 5 == 0) 1f else .2f },
        .44f, .58f, 3, -.25f)
    private fun vector() = FloatArray(64) { if (it == 7) -1f else 0f }

    @Before fun openSandbox() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        assertTrue(withTimeout(120_000) { app.startup.first { it !is Startup.Loading } } is Startup.Ready)
        sandbox = File(app.cacheDir, "style-test-${UUID.randomUUID()}").apply { check(mkdirs()) }
        context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = File(sandbox, "files").apply { mkdirs() }
            override fun getCacheDir() = File(sandbox, "cache").apply { mkdirs() }
            override fun getDatabasePath(name: String) = File(sandbox, name)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?) =
                openOrCreateDatabase(name, mode, factory, null)
            override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?,
                                              errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
                SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
        }
        reopen()
        assertEquals(context.getDatabasePath("library.db").canonicalFile, File(db.path!!).canonicalFile)
    }

    private suspend fun reopen() {
        if (::library.isInitialized) db.close()
        library = Library(context)
        library.load()
    }

    @After fun closeSandbox() {
        if (::library.isInitialized && db.isOpen) db.close()
        if (::sandbox.isInitialized) sandbox.deleteRecursively()
    }

    @Test fun namesAreNotKeysAndOnlyAnalysisSnapshotsSurviveReopening() = runBlocking {
        val a = library.createProject("Twin")
        val b = library.createProject("Twin")
        val input = vector()
        val first = library.saveProjectStyle(a, "  蓝调  ", model, input)
        input.fill(0f)
        assertArrayEquals(vector(), first.embedding, 0f)
        first.embedding!!.fill(0f)
        val second = library.saveProjectStyle(a, "蓝调", model.adjusted(slope = .9f))
        val warm = library.saveProjectStyle(a, "暖调", model)
        val other = library.saveProjectStyle(b, "蓝调", model)
        assertEquals(0, library.removeProjectStyle(b, first.id))
        library.renameRoll(a, "Renamed")
        reopen()
        val styles = library.projectStyles(a)
        assertEquals(listOf(warm.id, second.id, first.id), styles.map { it.id })
        assertEquals(listOf("暖调", "蓝调", "蓝调"), styles.map { it.name })
        assertTrue(styles.all { it.rollId == a })
        assertNull(styles[1].embedding)
        assertEquals(.9f, styles[1].model.contrast, 0f)
        assertEquals(model.spectra, styles.last().model.spectra)
        assertEquals(model.count, styles.last().model.count)
        assertArrayEquals(vector(), styles.last().embedding, 0f)
        assertTrue(library.rolls.value.all { it.frames.isEmpty() })
        assertFalse(File(context.filesDir, "library").walk().any { it.isFile })
        assertEquals(1, library.removeProjectStyle(a, first.id))
        assertEquals(0, library.removeProjectStyle(a, first.id))
        reopen()
        assertEquals(listOf(warm.id, second.id), library.projectStyles(a).map { it.id })
        assertEquals(other.id, library.projectStyles(b).single().id)
    }

    @Test fun badWritesAndDamagedRowsCannotPoisonTheRestOfTheProject() = runBlocking {
        val a = library.createProject("A")
        for (name in listOf("   ", "content://media/1", "x".repeat(41))) {
            assertTrue(runCatching { library.saveProjectStyle(a, name, model) }.exceptionOrNull() is IllegalArgumentException)
        }
        for (bad in listOf(FloatArray(63), FloatArray(64), vector().apply { this[3] = Float.NaN })) {
            assertTrue(runCatching { library.saveProjectStyle(a, "Invalid", model, bad) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(library.projectStyles(a).isEmpty())
        val good = library.saveProjectStyle(a, "Good", model, vector())
        val old = library.saveProjectStyle(a, "Other weights", model, vector())
        val broken = library.saveProjectStyle(a, "Bad vector", model, vector())
        db.execSQL("UPDATE project_style SET embedding_version='unknown' WHERE id=?", arrayOf(old.id))
        db.execSQL("UPDATE project_style SET embedding=zeroblob(256) WHERE id=?", arrayOf(broken.id))
        for (damage in listOf("model=zeroblob(length(model))", "model=zeroblob(4194304)", "name=' '")) {
            val bad = library.saveProjectStyle(a, "Broken", model)
            db.execSQL("UPDATE project_style SET $damage WHERE id=?", arrayOf(bad.id))
        }
        reopen()
        val styles = library.projectStyles(a)
        assertEquals(listOf(broken.id, old.id, good.id), styles.map { it.id })
        assertTrue(styles.take(2).all { it.embedding == null && it.model.spectra == model.spectra })
        assertArrayEquals(vector(), styles.last().embedding, 0f)
    }

    @Test fun v6GainsStyleStorageWithoutRewritingExistingProjectsPhotosOrVersions() = runBlocking {
        val a = library.createProject("V6", "Original notes")
        val original = capture(a)
        val version = library.saveVersion(original.id, "First", original.look)
        db.execSQL("DROP TABLE project_style")
        db.execSQL("DROP TABLE sync_before")
        db.execSQL("CREATE TABLE sync_before (frame_id INTEGER PRIMARY KEY, roll_id INTEGER NOT NULL, " +
            "revision INTEGER NOT NULL, look TEXT NOT NULL, edited INTEGER NOT NULL)")
        db.version = 6
        reopen()
        assertTrue(db.version >= 8)
        db.rawQuery("SELECT matched FROM sync_before", null).use { assertEquals(0, it.count) }
        assertTrue(library.projectStyles(a).isEmpty())
        val style = library.saveProjectStyle(a, "New", model)
        reopen()
        assertEquals(style.id, library.projectStyles(a).single().id)
        assertEquals("Original notes", library.rolls.value.single().notes)
        assertEquals(original, library.frame(original.id))
        assertEquals(version, library.versions(original.id).single().id)
    }

    @Test fun bothRemovalModesCommitOrRollBackStylesWithOnlyTheirProject() = runBlocking {
        val keep = library.createProject("Keep")
        val other = library.saveProjectStyle(keep, "Keep", model)
        for (disk in listOf(false, true)) {
            val a = library.createProject("Remove")
            val saved = library.saveProjectStyle(a, "One", model)
            val op = if (disk) "DELETE" else "UPDATE OF archived"
            db.execSQL("CREATE TRIGGER fail_roll BEFORE $op ON roll BEGIN SELECT RAISE(ABORT, 'rollback'); END")
            assertTrue(runCatching { library.removeProject(a, disk) }.exceptionOrNull() is SQLiteException)
            db.execSQL("DROP TRIGGER fail_roll")
            assertEquals(saved.id, library.projectStyles(a).single().id)
            assertTrue(library.removeProject(a, disk).projectRemoved)
            reopen()
            assertTrue(library.projectStyles(a).isEmpty())
            assertEquals(0, library.removeProjectStyle(a, saved.id))
            assertTrue(runCatching { library.saveProjectStyle(a, "Late", model) }.exceptionOrNull() is IllegalArgumentException)
            db.rawQuery("SELECT id FROM project_style", null).use {
                assertEquals(1, it.count); assertTrue(it.moveToFirst()); assertEquals(other.id, it.getLong(0))
            }
        }
    }

    @Test fun partialDiskRemovalPreservesStylesUntilTheFinalRetry() = runBlocking {
        val a = library.createProject("Partial")
        val style = library.saveProjectStyle(a, "One", model)
        val frame = capture(a)
        capture(a)
        // An unsafe catalogue path is deliberately not unlinked, even on a privileged emulator.
        db.execSQL("UPDATE frame SET file='..' WHERE id=?", arrayOf(frame.id))
        val result = library.removeProject(a, deleteFiles = true)
        assertFalse(result.projectRemoved)
        assertEquals(1, result.removedFrames)
        db.execSQL("UPDATE frame SET file=? WHERE id=?", arrayOf(frame.file.name, frame.id))
        reopen()
        assertEquals(style.id, library.projectStyles(a).single().id)
        assertTrue(library.removeProject(a, deleteFiles = true).projectRemoved)
        assertTrue(library.projectStyles(a).isEmpty())
    }

    private suspend fun capture(projectId: Long): Frame {
        val file = File(sandbox, "${UUID.randomUUID()}.png")
        val image = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(0xff778899.toInt())
            file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { image.recycle() }
        return requireNotNull(library.addCapture(file, file.name, Look(), null, projectId, generateThumbnail = false))
    }

    private suspend fun thumbnails(vararg frames: Frame) = withTimeout(30_000) {
        while (frames.any { !library.frame(it.id)!!.thumb.isFile }) delay(25)
    }

    @Test fun independentPerPhotoMatchesUseTheDurableSyncUndoAndRestoreEditedFlags() = runBlocking {
        val a = library.createProject("Matches")
        val first = capture(a)
        val second = capture(a)
        library.saveLook(first.id, first.look.copy(contrast = 12f))
        val edited = library.frame(first.id)!!
        val looks = listOf(edited to edited.look.copy(contrast = 35f), second to second.look.copy(exposure = -.5f))
        assertEquals(2, library.applyMatchedStyles(a, looks))
        for ((before, look) in looks) {
            val current = library.frame(before.id)!!
            assertEquals(look, current.look)
            assertEquals(before.revision + 1, current.revision)
            assertTrue(current.edited)
        }
        thumbnails(first, second)
        reopen()
        val undo = requireNotNull(library.lastSync.value)
        assertEquals(a, undo.projectId)
        assertTrue(undo.matched)
        assertEquals(2, library.undoSync(undo))
        assertEquals(0, library.undoSync(undo))
        for ((before, _) in looks) {
            val current = library.frame(before.id)!!
            assertEquals(before.look, current.look)
            assertEquals(before.edited, current.edited)
            assertEquals(before.revision + 2, current.revision)
        }
        thumbnails(first, second)
        reopen()
        assertNull(library.lastSync.value)
    }

    @Test fun invalidBatchesAndStaleSyncSourceNeverReplacePreviousUndoOrWriteAPrefix() = runBlocking {
        val a = library.createProject("A")
        val b = library.createProject("B")
        val source = capture(a)
        val first = capture(a)
        val second = capture(a)
        val other = capture(b)
        val changed = first.look.copy(contrast = 35f)
        library.saveLook(source.id, source.look.copy(contrast = 12f))
        val oldSource = library.frame(source.id)!!
        val stale = SyncPlan(oldSource, listOf(first), SyncPart.defaults, true)
        assertEquals(1, stale.changes.size)
        assertEquals(1, library.applyMatchedStyles(a, listOf(oldSource to changed)))
        val previous = requireNotNull(library.lastSync.value)
        assertEquals(0, library.sync(stale))
        suspend fun reject(vararg changes: Pair<Frame, Look>) {
            assertEquals(0, library.applyMatchedStyles(a, changes.toList()))
            assertSame(previous, library.lastSync.value)
            assertEquals(first, library.frame(first.id))
        }
        reject()
        reject(first to first.look)
        reject(first to changed, first to changed)
        reject(first to changed, oldSource to oldSource.look)
        reject(first to changed, first.copy(id = Long.MAX_VALUE) to changed)
        reject(first to changed, other to changed)
        reject(first to changed, second.copy(rollId = b) to changed)
        library.mark(a, listOf(second.id), Pick.Reject)
        reject(first to changed, second to changed)
        library.mark(a, listOf(second.id), Pick.None)
        library.moveToProject(listOf(second.id), b)
        reject(first to changed, second to changed)
        assertEquals(0, library.applyMatchedStyles(b, listOf(second to changed)))
        thumbnails(source)
        reopen()
        assertEquals(first, library.frame(first.id))
        assertEquals(source.id, library.lastSync.value!!.originals.single().id)
    }

    @Test fun failedSecondWriteRollsBackTheFirstLookAndRestoresThePreviousSyncJournal() = runBlocking {
        val a = library.createProject("Rollback")
        val source = capture(a)
        val synced = capture(a)
        val first = capture(a)
        val second = capture(a)
        library.saveLook(source.id, source.look.copy(contrast = 42f))
        val plan = SyncPlan(library.frame(source.id)!!, listOf(synced), SyncPart.defaults, true)
        assertEquals(1, library.sync(plan))
        val undo = requireNotNull(library.lastSync.value)
        db.execSQL("""CREATE TRIGGER fail_second BEFORE UPDATE OF look ON frame WHEN OLD.id=${second.id}
                      BEGIN SELECT RAISE(ABORT, 'rollback'); END""")
        val changes = listOf(first to first.look.copy(exposure = 1f), second to second.look.copy(exposure = -1f))
        assertTrue(runCatching { library.applyMatchedStyles(a, changes) }.exceptionOrNull() is SQLiteException)
        db.execSQL("DROP TRIGGER fail_second")
        assertSame(undo, library.lastSync.value)
        thumbnails(source, synced)
        reopen()
        assertEquals(first, library.frame(first.id))
        assertEquals(second, library.frame(second.id))
        assertEquals(synced.id, library.lastSync.value!!.originals.single().id)
    }
}
