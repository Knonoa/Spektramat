package com.spektra.latent.data

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.LatentApp
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.LutTexture
import com.spektra.latent.model.Look
import com.spektra.latent.Startup
import com.spektra.latent.ui.darkroom.DarkroomState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Exercises the real catalogue and engine without opening the user's catalogue or originals. */
@RunWith(AndroidJUnit4::class)
class ProjectLibraryTest {
    private lateinit var sandbox: File
    private lateinit var context: IsolatedLibraryContext
    private lateinit var library: Library

    @Before fun createIsolatedLibrary() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        val startup = withTimeout(120_000) { app.startup.first { it !is Startup.Loading } }
        assertTrue("The real film engine must be ready: $startup", startup is Startup.Ready)
        sandbox = File(app.cacheDir, "project-library-test-${UUID.randomUUID()}").apply { mkdirs() }
        context = IsolatedLibraryContext(app, sandbox)
        assertNotEquals(app.filesDir.canonicalPath, context.filesDir.canonicalPath)
        assertNotEquals(app.getDatabasePath("library.db").canonicalPath,
            context.getDatabasePath("library.db").canonicalPath)
        assertSame(context, context.applicationContext)
        library = Library(context)
        library.load()
        assertTrue("Each test starts with its own empty catalogue", library.rolls.value.isEmpty())
    }

    @After fun removeOnlyTheTestSandbox() {
        if (::library.isInitialized) closeLibraryDatabase()
        if (::context.isInitialized) context.closeDatabases()
        if (::sandbox.isInitialized) sandbox.deleteRecursively()
    }

    @Test fun namedProjectsAreNeverAutomaticImportDestinationsAndNotesSurviveReopen() = runBlocking {
        val date = today()
        val manual = library.createProject(" $date ", "  Riverside\nBlue hour  ")
        assertEquals(manual, importOne(source("manual.png", 1), manual).rollId)
        assertEquals(1, library.rolls.value.size)
        val automatic = importOne(source("day.png", 2)).rollId
        assertNotEquals(manual, automatic)
        library.updateProject(automatic, date, "Keep grouping")
        library.renameRoll(manual, "Walk")
        reopenLibrary()
        val edit = library.rolls.value.single { it.id == manual }
        assertEquals("Walk", edit.name)
        assertEquals("Riverside\nBlue hour", edit.notes)
        assertEquals(automatic, importOne(source("same-day.png", 3)).rollId)
        library.renameRoll(automatic, "Evening")
        assertEquals("Keep grouping", library.rolls.value.single { it.id == automatic }.notes)
        val next = importOne(source("next.png", 4)).rollId
        assertNotEquals(automatic, next)
        assertNotEquals(manual, next)
        assertEquals(3, library.rolls.value.size)
    }

    @Test fun aPickerReturningToAnArchivedProjectDoesNotCreateADatedRoll() = runBlocking {
        val id = library.createProject("Picker target")
        assertTrue(library.removeProject(id, deleteFiles = false).projectRemoved)
        val report = library.import(listOf(Uri.fromFile(source("stale.png", 1))), id)
        assertEquals(1, report.failed.size)
        assertTrue(report.added.isEmpty())
        assertTrue(library.rolls.value.isEmpty())
    }

    @Test fun staleMoveToExistingProjectRollsBackEarlierPhotosAndCanBeRetried() = runBlocking {
        val from = library.createProject("Source")
        val to = library.createProject("Destination")
        val elsewhere = library.createProject("Elsewhere")
        val first = importOne(source("first.png", 1), from)
        val stale = importOne(source("stale.png", 2), from)
        val existing = importOne(source("existing.png", 3), to)
        val selected = listOf(first.id, stale.id)
        assertEquals(1, library.moveToProject(listOf(stale.id), elsewhere, from))
        val before = library.rolls.value

        // The first row is valid. Discovering a stale second row must roll back the whole move.
        val failure = runCatching { library.moveToProject(selected, to, from) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(before, library.rolls.value)
        reopenLibrary()
        assertEquals(before, library.rolls.value)

        assertEquals(1, library.moveToProject(listOf(first.id, first.id), to, from))
        reopenLibrary()
        assertEquals(listOf(existing, first.copy(rollId = to, number = existing.number + 1)),
            library.rolls.value.single { it.id == to }.frames)
        assertEquals(elsewhere, library.frame(stale.id)!!.rollId)
        assertTrue(library.rolls.value.single { it.id == from }.frames.isEmpty())
    }

    @Test fun creatingAMoveDestinationIsAtomicEvenForEmptyOrStaleSelections() = runBlocking {
        val from = library.createProject("Source")
        val other = library.createProject("Other")
        val (first, second, stale) = (1..3).map { importOne(source("move-$it.png", it), from) }
        val selected = listOf(second.id, stale.id)
        library.moveToProject(listOf(stale.id), other, from)
        val before = library.rolls.value
        suspend fun move(ids: List<Long>) =
            library.moveToNewProject(ids, from, "  Picks  ", "  Reviewed  ", Look.DEFAULT_FILM)

        assertTrue(runCatching { move(emptyList()) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { move(selected) }.exceptionOrNull() is IllegalStateException)
        assertEquals(before, library.rolls.value)
        reopenLibrary()
        assertEquals("A failed move must leave no destination or reassigned frames", before, library.rolls.value)

        val created = move(listOf(second.id, second.id, first.id))
        reopenLibrary()
        assertEquals(before.size + 1, library.rolls.value.size)
        val destination = library.rolls.value.single { it.id == created }
        assertEquals("Picks", destination.name)
        assertEquals("Reviewed", destination.notes)
        assertEquals(Look.DEFAULT_FILM, destination.defaultFilm)
        assertEquals(listOf(second.copy(rollId = created, number = 1), first.copy(rollId = created, number = 2)),
            destination.frames)
        assertEquals(other, library.frame(stale.id)!!.rollId)
    }

    @Test fun theBenchNeverSelectsAnUnrelatedPhotoAfterMoveHideOrProjectRemoval() = runBlocking {
        val a = library.createProject("A")
        val b = library.createProject("B")
        val empty = library.createProject("Empty")
        val first = importOne(source("first.png", 1), a).id
        val second = importOne(source("second.png", 2), a).id
        val other = importOne(source("other.png", 3), b).id
        val name = "bench-${UUID.randomUUID()}"
        try {
            val store = BenchStore(context.getSharedPreferences(name, Context.MODE_PRIVATE))
            fun frames(id: Long?) = benchFrames(library.rolls.value, id, store.removed.value)
            val cursor = BenchPosition(a, first)
            assertEquals(setOf(first, second), frames(a).map { it.id }.toSet())
            assertEquals(other, frames(b).single().id)
            assertTrue(frames(empty).isEmpty())
            assertEquals(3, frames(null).size)
            library.moveToProject(listOf(first), b)
            assertEquals(second, cursor.select(frames(a))?.id)
            store.remove(second, listOf(second))
            store.remove(first, listOf(first, other))
            assertNull(cursor.select(frames(a)))
            assertEquals(other, frames(null).single().id)
            store.restoreProject(library.rolls.value.single { it.id == a })
            assertEquals(second, frames(a).single().id)
            assertEquals(other, frames(b).single().id)
            library.removeProject(a, deleteFiles = false)
            assertNull(cursor.select(frames(a)))
            assertEquals(other, frames(null).single().id)
        } finally {
            context.deleteSharedPreferences(name)
        }
    }

    @Test fun importingHeicAndMotionPhotoPreservesTheEmbeddedOriginal() = runBlocking {
        assumeTrue(android.os.Build.VERSION.SDK_INT >= 34)
        val assets = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().context.assets
        val project = library.createProject("Phone originals")
        for (name in listOf("sdr.heic", "motion.heic", "motion.jpg", "10bit.heic", "10bit.avif")) {
            val file = File(sandbox, name)
            assets.open("phone-formats/$name").use { file.writeBytes(it.readBytes()) }
            val frame = importOne(file, project)
            assertEquals(project, frame.rollId)
            assertEquals(name.startsWith("motion"), MotionPhoto.read(frame.file) != null)
            if (name.startsWith("10bit")) {
                // HEIF/AVIF use the native float path, not the 8-bit platform fallback.
                Decoder.decode(frame.file, 0).use { image ->
                    assertFalse(image.previewOnly)
                    assertEquals(frame.width, image.width)
                    assertEquals(frame.height, image.height)
                }
            }
        }
        assertEquals(5, library.rolls.value.single().frames.size)
    }

    @Test fun removingAProjectFromTheAppPersistsButPreservesEveryOriginalByte() = runBlocking {
        val project = library.createProject("仅从应用移除")
        val source = source("keep-original.png", 1)
        val sourceBytes = source.readBytes()
        val frame = importOne(source, project)
        val stored = frame.file
        assertArrayEquals(sourceBytes, stored.readBytes())

        val removed = library.removeProject(project, deleteFiles = false)
        assertTrue(removed.projectRemoved)
        assertTrue(removed.archived)
        assertEquals(1, removed.removedFrames)
        assertTrue(removed.failedFiles.isEmpty())
        assertFalse(library.rolls.value.any { it.id == project })
        assertNull(library.frame(frame.id))
        assertArrayEquals("Removing from the app must retain its imported original", sourceBytes, stored.readBytes())
        assertArrayEquals("The external import source must remain untouched", sourceBytes, source.readBytes())

        reopenLibrary()
        assertFalse("Archived projects must stay hidden after reopening the database",
            library.rolls.value.any { it.id == project })
        assertNull(library.frame(frame.id))
        assertArrayEquals(sourceBytes, stored.readBytes())
        assertArrayEquals(sourceBytes, source.readBytes())
    }

    @Test fun deletingProjectFilesPreservesOtherProjectsSourcesAndFinishedPrintTargets() = runBlocking {
        val project = library.createProject("删除此项目")
        val firstSource = source("delete-dated.png", 2)
        val neighbourSource = source("keep-dated.png", 3)
        val flatSource = source("delete-explicit.png", 4)
        val first = importOne(firstSource)
        val neighbour = importOne(neighbourSource)
        // Both originals share a date directory. Deleting one project must
        // delete its exact files, rather than recursively deleting that directory.
        assertEquals(first.file.parentFile, neighbour.file.parentFile)
        library.moveToProject(listOf(first.id), project)
        val flat = importOne(flatSource, project)
        val originalsToDelete = listOf(first.file, flat.file)
        val thumbsToDelete = listOf(first.thumb, flat.thumb)
        val keptBytes = neighbour.file.readBytes()
        val originalSources = listOf(firstSource, neighbourSource, flatSource).associateWith { it.readBytes() }

        // Print URIs deliberately point outside the isolated library, just as
        // exported files and gallery items do. No real user album is modified.
        val exported = source("exports/finished-print.png", 5)
        val album = source("album/finished-print.png", 6)
        val finishedTargets = listOf(exported, album).associateWith { it.readBytes() }
        for (target in finishedTargets.keys) {
            library.addPrint(first.id, Uri.fromFile(target).toString(), 24, 16, first.look.film)
        }
        assertEquals(2, library.prints(first.id).size)

        val removed = library.removeProject(project, deleteFiles = true)
        assertTrue("All selected originals were writable", removed.failedFiles.isEmpty())
        assertTrue(removed.projectRemoved)
        assertFalse(removed.archived)
        assertEquals(2, removed.removedFrames)
        assertFalse(library.rolls.value.any { it.id == project })
        assertNull(library.frame(first.id))
        assertNull(library.frame(flat.id))
        originalsToDelete.forEach { assertFalse("Project original remains: $it", it.exists()) }
        thumbsToDelete.forEach { assertFalse("Project thumbnail remains: $it", it.exists()) }
        assertArrayEquals(keptBytes, neighbour.file.readBytes())
        assertNotNull(library.frame(neighbour.id))
        originalSources.forEach { (file, bytes) -> assertArrayEquals("Import source changed: $file", bytes, file.readBytes()) }
        finishedTargets.forEach { (file, bytes) -> assertArrayEquals("Finished print changed: $file", bytes, file.readBytes()) }

        reopenLibrary()
        assertFalse(library.rolls.value.any { it.id == project })
        assertNull(library.frame(first.id))
        assertNull(library.frame(flat.id))
        assertEquals(neighbour.rollId, library.frame(neighbour.id)!!.rollId)
        assertArrayEquals(keptBytes, library.frame(neighbour.id)!!.file.readBytes())
        finishedTargets.forEach { (file, bytes) -> assertArrayEquals(bytes, file.readBytes()) }
    }

    @Test fun emptyProjectsCanBeRemovedInBothModesAndStayRemoved() = runBlocking {
        val appOnly = library.createProject("空项目，仅从应用移除")
        val disk = library.createProject("空项目，删除文件")
        for ((project, deleteFiles) in listOf(appOnly to false, disk to true)) {
            val removed = library.removeProject(project, deleteFiles)
            assertTrue(removed.projectRemoved)
            assertEquals(0, removed.removedFrames)
            assertTrue(removed.failedFiles.isEmpty())
            assertEquals(!deleteFiles, removed.archived)
            assertFalse(library.rolls.value.any { it.id == project })
        }
        reopenLibrary()
        assertTrue(library.rolls.value.isEmpty())
    }

    @Test fun failedOriginalDeletionKeepsThatFrameAndProjectWhileSuccessfulFilesAreRemoved() = runBlocking {
        val project = library.createProject("部分删除失败")
        val dated = importOne(source("permission-failure.png", 12))
        library.moveToProject(listOf(dated.id), project)
        val flat = importOne(source("permission-success.png", 13), project)
        val retainedBytes = dated.file.readBytes()
        val retainedThumb = dated.thumb.readBytes()
        val finished = source("album/permission-failure-print.png", 16)
        val finishedBytes = finished.readBytes()
        library.addPrint(dated.id, Uri.fromFile(finished).toString(), 24, 16, dated.look.film)
        val protectedDirectory = dated.file.parentFile!!
        assertNotEquals(flat.file.parentFile, protectedDirectory)
        assertTrue("The isolated directory must support permission changes", protectedDirectory.setWritable(false, false))
        try {
            assertFalse("The directory must actually reject unlink operations", protectedDirectory.canWrite())
            val removed = library.removeProject(project, deleteFiles = true)
            assertFalse(removed.projectRemoved)
            assertFalse(removed.archived)
            assertEquals(1, removed.removedFrames)
            assertEquals("The failed original must be identified by its stored relative path",
                listOf(dated.file.relativeTo(File(context.filesDir, "library/originals")).invariantSeparatorsPath),
                removed.failedFiles)
            assertFalse(flat.file.exists())
            assertNull(library.frame(flat.id))
            assertArrayEquals(retainedBytes, dated.file.readBytes())
            assertArrayEquals(retainedThumb, dated.thumb.readBytes())
            assertEquals(Uri.fromFile(finished).toString(), library.prints(dated.id).single().uri)
            assertEquals(listOf(dated.id), library.rolls.value.single { it.id == project }.frames.map { it.id })

            reopenLibrary()
            assertEquals(listOf(dated.id), library.rolls.value.single { it.id == project }.frames.map { it.id })
            assertArrayEquals(retainedBytes, library.frame(dated.id)!!.file.readBytes())
            assertArrayEquals(retainedThumb, library.frame(dated.id)!!.thumb.readBytes())
            assertEquals(Uri.fromFile(finished).toString(), library.prints(dated.id).single().uri)
            assertArrayEquals(finishedBytes, finished.readBytes())
        } finally {
            assertTrue("Restore test-directory permissions for cleanup", protectedDirectory.setWritable(true, false))
        }
        val retried = library.removeProject(project, deleteFiles = true)
        assertTrue(retried.projectRemoved)
        assertTrue(retried.failedFiles.isEmpty())
        assertEquals(1, retried.removedFrames)
        assertFalse(dated.file.exists())
    }

    @Test fun partialPhotoRemovalKeepsFailedHistoryAndRetriesOnlyThatPhotoAfterReopen() = runBlocking {
        val project = library.createProject("Removal")
        val other = library.createProject("Elsewhere")
        val input = source("original.png", 1)
        val blocked = importOne(input, project)
        val removed = importOne(source("removable.png", 2), project)
        val moved = importOne(source("moved.png", 3), project)
        val output = source("album/print.png", 4)
        val originalBytes = input.readBytes()
        val printBytes = output.readBytes()
        val uri = Uri.fromFile(output).toString()
        for (frame in listOf(blocked, removed)) {
            library.saveVersion(frame.id, "Before", frame.look)
            library.addPrint(frame.id, uri, frame.width, frame.height, frame.look.film)
        }
        val ids = listOf(blocked.id, removed.id, blocked.id, removed.id, moved.id, moved.id, -1L)
        library.moveToProject(listOf(moved.id), other, project)
        val before = library.rolls.value
        assertEquals(Library.PhotoRemoval(0, emptyList(), 0), library.removePhotos(emptyList(), project))
        assertEquals(before, library.rolls.value)

        // A directory in place of a file fails deterministically even on a writable test device.
        val backup = File(sandbox, "blocked.png")
        assertTrue(blocked.file.renameTo(backup))
        assertTrue(blocked.file.mkdir())
        val result = library.removePhotos(ids, project)
        assertEquals(Library.PhotoRemoval(1, listOf(blocked.id), 2), result)
        assertTrue(blocked.file.isDirectory)
        assertEquals(blocked, library.rolls.value.single { it.id == project }.frames.single())
        assertFalse(removed.file.exists())
        assertFalse(removed.thumb.exists())
        reopenLibrary()
        assertNull(library.frame(removed.id))
        assertTrue(library.versions(removed.id).isEmpty())
        assertEquals(blocked, library.frame(blocked.id))
        assertEquals(blocked.look, library.versions(blocked.id).single().look)
        assertEquals(uri, library.prints(blocked.id).single().uri)
        assertReadableBitmap(blocked.thumb)

        assertTrue(blocked.file.delete())
        assertTrue(backup.renameTo(blocked.file))
        assertArrayEquals(originalBytes, blocked.file.readBytes())
        assertEquals(Library.PhotoRemoval(1, emptyList(), 0), library.removePhotos(result.failed, project))
        reopenLibrary()
        assertTrue(library.rolls.value.single { it.id == project }.frames.isEmpty())
        assertTrue(library.versions(blocked.id).isEmpty())
        assertFalse(blocked.file.exists())
        assertFalse(blocked.thumb.exists())
        assertEquals(other, library.frame(moved.id)!!.rollId)
        assertTrue(moved.file.isFile)
        assertArrayEquals(originalBytes, input.readBytes())
        assertArrayEquals(printBytes, output.readBytes())
    }

    @Test fun unscopedRemovalProtectsArchivedReferencesAndExternalFilesButClearsMissingOriginals() = runBlocking {
        val project = library.createProject("Visible")
        val archive = library.createProject("Archived")
        val shared = importOne(source("shared.png", 1), project)
        val external = source("external.png", 2)
        val unsafe = importOne(external, project)
        val missing = importOne(source("missing.png", 3), project)
        val hidden = importOne(source("archived.png", 4), archive)
        val sharedBytes = shared.file.readBytes()
        val externalBytes = external.readBytes()
        library.removeProject(archive, deleteFiles = false)
        assertTrue(missing.file.delete())
        // Old absolute paths can alias a relative original, or point outside app-owned originals.
        reopenWithCatalogueChange { db ->
            db.execSQL("UPDATE frame SET file=? WHERE id=?", arrayOf(shared.file.absolutePath, hidden.id))
            db.execSQL("UPDATE frame SET file=? WHERE id=?", arrayOf(external.absolutePath, unsafe.id))
        }
        assertEquals(external, library.frame(unsafe.id)!!.file)
        val ids = listOf(unsafe.id, hidden.id, missing.id, shared.id, shared.id)
        assertEquals(Library.PhotoRemoval(1, listOf(unsafe.id, shared.id), 1), library.removePhotos(ids, null))
        reopenLibrary()
        assertEquals(listOf(shared.id, unsafe.id), library.rolls.value.single().frames.map { it.id })
        assertFalse(missing.thumb.exists())
        assertArrayEquals(sharedBytes, shared.file.readBytes())
        assertArrayEquals(externalBytes, external.readBytes())
    }

    @Test fun defaultImportsReuseTodaysProjectAndUseARealDateDirectoryAcrossReopening() = runBlocking {
        val day = today()
        val first = importOne(source("dated-first.png", 7))
        reopenLibrary()
        val second = importOne(source("dated-second.png", 8))
        // Avoid treating an actual midnight boundary as a date-grouping bug.
        assumeTrue("The two imports must occur on the same local date", day == today())

        assertEquals(first.rollId, second.rollId)
        val project = library.rolls.value.single { it.id == first.rollId }
        assertEquals(day, project.name)
        assertEquals(listOf(first.id, second.id), project.frames.map { it.id })
        val directory = File(context.filesDir, "library/originals/$day").canonicalFile
        assertTrue(directory.isDirectory)
        for (frame in project.frames) {
            assertEquals("The date must be an actual directory, not only a project label",
                directory, frame.file.parentFile!!.canonicalFile)
            assertTrue(frame.file.parentFile!!.name.matches(Regex("\\d{4}-\\d{2}-\\d{2}")))
        }
        assertEquals(1, library.rolls.value.count { it.name == day })
    }

    @Test fun explicitlySelectedProjectImportsKeepTheirProjectAndName() = runBlocking {
        val default = importOne(source("default-project.png", 9))
        val selected = library.createProject("手动指定项目")
        val imported = importOne(source("selected-project.png", 10), selected)
        assertEquals(selected, imported.rollId)
        assertNotEquals(default.rollId, imported.rollId)
        assertEquals("手动指定项目", library.rolls.value.single { it.id == selected }.name)
        assertEquals(File(context.filesDir, "library/originals").canonicalFile,
            imported.file.parentFile!!.canonicalFile)

        reopenLibrary()
        assertEquals(selected, library.frame(imported.id)!!.rollId)
        assertEquals("手动指定项目", library.rolls.value.single { it.id == selected }.name)
        assertEquals(listOf(imported.id), library.rolls.value.single { it.id == selected }.frames.map { it.id })
    }

    @Test fun switchingProjectsRightAfterUndoRestoresTheOriginalLook() = runBlocking {
        val a = library.createProject("First")
        val b = library.createProject("Second")
        val first = importOne(source("first-edit.png", 5), a)
        val other = importOne(source("untouched.png", 6), b)
        val editorScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        val editor = withContext(Dispatchers.Main) { DarkroomState(app, library, first, editorScope) }
        try {
            val changed = first.look.copy(exposure = 1f)
            withContext(Dispatchers.Main) {
                editor.change(changed)
                editor.commit()
            }
            withTimeout(10_000) { library.rolls.first { library.frame(first.id)?.look == changed } }
            withContext(Dispatchers.Main) { editor.undo() }
        } finally {
            // Leaving the project before the normal 700 ms write must flush this undo.
            withContext(Dispatchers.Main) { editor.dispose() }
            editorScope.cancel()
        }
        withTimeout(5_000) { library.rolls.first { library.frame(first.id)?.look == first.look } }
        val restored = library.frame(first.id)!!
        assertEquals(first.revision + 2, restored.revision)
        assertEquals(other.revision, library.frame(other.id)!!.revision)
        withTimeout(30_000) { while (!restored.thumb.isFile) delay(25) }
        reopenLibrary()
        assertEquals(first.look, library.frame(first.id)!!.look)
    }

    @Test fun editsPersistImmediatelyAndOnlyTheLatestThumbnailIsPublished() = runBlocking {
        val original = importOne(source("async-edit.png", 19))
        val originalBytes = original.file.readBytes()
        for (ev in listOf(-1f, 1f, .5f)) {
            val edited = original.look.copy(exposure = ev)
            library.saveLook(original.id, edited)
            assertEquals("Recipe persistence must not wait for thumbnail rendering", edited, library.frame(original.id)!!.look)
        }
        val finalFrame = library.frame(original.id)!!
        assertEquals(original.revision + 3, finalFrame.revision)
        withTimeout(90_000) { while (!finalFrame.thumb.isFile) delay(25) }
        assertReadableBitmap(finalFrame.thumb)
        assertArrayEquals(originalBytes, original.file.readBytes())
    }

    @Test fun legacyFlatOriginalPathsStillLoadAndRenderAfterReopening() = runBlocking {
        val imported = importOne(source("legacy-original.png", 11))
        val bytes = imported.file.readBytes()
        val flat = File(context.filesDir, "library/originals/${imported.file.name}")
        closeLibraryDatabase()
        context.closeDatabases()
        imported.file.copyTo(flat, overwrite = true)
        assertTrue(imported.file.delete())
        // Emulate the pre-date-folder catalogue without changing its recipe or
        // metadata. The original schema stored only a basename in frame.file.
        context.openOrCreateDatabase("library.db", Context.MODE_PRIVATE, null).use { db ->
            assertEquals(1, db.update("frame", ContentValues().apply { put("file", flat.name) },
                "id=?", arrayOf(imported.id.toString())))
        }
        reopenLibrary()

        val loaded = library.frame(imported.id)
        assertNotNull(loaded)
        assertEquals(flat.canonicalFile, loaded!!.file.canonicalFile)
        assertArrayEquals(bytes, loaded.file.readBytes())
        val proxy = library.proxy(loaded, longEdge = 48)
        assertNotNull("A legacy original must remain readable by the full engine", proxy)
        assertReadableBitmap(proxy!!)
    }

    @Test fun versionThreeMigrationReusesOnlyTheDateRollWithAMatchingOriginalFolder() = runBlocking {
        val date = today()
        val original = importOne(source("dated.png", 1))
        val manual = library.createProject(date)
        val other = importOne(source("manual.png", 2), manual)
        closeLibraryDatabase()
        context.closeDatabases()
        // v3 already has picked/tethered on frame, but neither notes nor routing keys on roll.
        context.openOrCreateDatabase("library.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE old_roll (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, created INTEGER NOT NULL, archived INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("INSERT INTO old_roll SELECT id,name,created,archived FROM roll")
            db.execSQL("DROP TABLE roll")
            db.execSQL("ALTER TABLE old_roll RENAME TO roll")
            removeNewFrameFields(db, keepPick = true)
            db.execSQL("UPDATE frame SET picked=1 WHERE id=?", arrayOf(other.id))
            db.version = 3
        }
        reopenLibrary()
        assumeTrue(date == today())
        assertEquals(original.rollId, importOne(source("next.png", 3)).rollId)
        assertEquals(2, library.rolls.value.size)
        assertTrue(library.rolls.value.all { it.notes.isEmpty() })
        assertEquals(other.id, library.rolls.value.single { it.id == manual }.frames.single().id)
        assertEquals(Pick.Keep, library.frame(other.id)!!.pick)
    }

    /** v4 fresh installs and v4 upgrades differed: only the latter had the dormant picked column. */
    private fun removeNewFrameFields(db: SQLiteDatabase, keepPick: Boolean) {
        val columns = "id, roll_id, number, file, name, raw, width, height, taken, camera, lens, iso, shutter, " +
            "aperture, focal, metered, look, revision, tethered" + if (keepPick) ", picked" else ""
        // CREATE TABLE ... AS SELECT drops the integer primary key and defaults. A subsequent
        // import then gets a valid rowid but no frame id, unlike a real upgraded library.
        val pickColumn = if (keepPick) ", picked INTEGER NOT NULL DEFAULT 0" else ""
        db.execSQL("""CREATE TABLE old_frame (
            id INTEGER PRIMARY KEY AUTOINCREMENT, roll_id INTEGER NOT NULL, number INTEGER NOT NULL,
            file TEXT NOT NULL, name TEXT NOT NULL, raw INTEGER NOT NULL,
            width INTEGER NOT NULL, height INTEGER NOT NULL, taken INTEGER NOT NULL,
            camera TEXT NOT NULL DEFAULT '', lens TEXT NOT NULL DEFAULT '', iso INTEGER NOT NULL DEFAULT 0,
            shutter REAL NOT NULL DEFAULT 0, aperture REAL NOT NULL DEFAULT 0, focal REAL NOT NULL DEFAULT 0,
            metered REAL NOT NULL DEFAULT 0, look TEXT NOT NULL, revision INTEGER NOT NULL DEFAULT 1,
            tethered INTEGER NOT NULL DEFAULT 0$pickColumn)""")
        db.execSQL("INSERT INTO old_frame ($columns) SELECT $columns FROM frame")
        db.execSQL("DROP TABLE frame")
        db.execSQL("ALTER TABLE old_frame RENAME TO frame")
    }

    @Test fun freshVersionFourMigratesNotesEditsAndMissingPickColumn() = runBlocking {
        val id = library.createProject("Winter", "By the lake")
        val f = importOne(source("fresh.png", 15), id)
        closeLibraryDatabase()
        context.closeDatabases()
        context.openOrCreateDatabase("library.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("""CREATE TABLE old_roll (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL,
                created INTEGER NOT NULL, archived INTEGER NOT NULL DEFAULT 0, notes TEXT NOT NULL DEFAULT '', auto_key TEXT)""")
            db.execSQL("INSERT INTO old_roll SELECT id, name, created, archived, notes, auto_key FROM roll")
            db.execSQL("DROP TABLE roll")
            db.execSQL("ALTER TABLE old_roll RENAME TO roll")
            removeNewFrameFields(db, keepPick = false)
            db.execSQL("UPDATE frame SET revision=3, look=?", arrayOf(f.look.copy(exposure = .5f).toJson().toString()))
            db.version = 4
        }
        reopenLibrary()
        val roll = library.rolls.value.single()
        assertEquals("By the lake", roll.notes)
        assertNull(roll.defaultFilm)
        val frame = roll.frames.single()
        assertTrue(frame.edited)
        assertEquals(.5f, frame.look.exposure, 0f)
        assertEquals(Pick.None, frame.pick)
        assertEquals(0, frame.rating)
        assertEquals(1, library.mark(id, listOf(f.id), Pick.Keep, 4))
        val next = importOne(source("after-v4.png", 16), id)
        assertTrue(next.id > f.id)
        assertEquals(Pick.None, next.pick)
        assertFalse(next.edited)
        assertEquals(3, library.frame(f.id)!!.revision)
    }

    @Test fun projectImportUsesStockAndPaperWithoutRetrofittingOldOrMovedFrames() = runBlocking {
        val mono = FilmEngine.catalog.films.first { it.blackAndWhite && !it.positive && it.paper.isNotEmpty() }
        val lut = FilmEngine.catalog.luts.first { !it.archived }
        val a = library.createProject("A", defaultFilm = mono.id)
        val b = library.createProject("B", defaultFilm = lut.id)
        val first = importOne(source("first.png", 1), a)
        assertEquals(mono.id, first.look.film)
        assertEquals(mono.paper, first.look.paper)
        assertFalse(first.edited)
        library.renameRoll(b, "LUT")
        library.updateProject(a, "A", "new look", lut.id)
        reopenLibrary()
        assertTrue(library.rolls.value.all { it.defaultFilm == lut.id })
        val next = importOne(source("next.png", 2), a)
        assertEquals(lut.id, next.look.film)
        assertEquals(first.look, library.frame(first.id)!!.look)
        library.moveToProject(listOf(first.id), b)
        assertEquals(first.look, library.frame(first.id)!!.look)
        library.updateProject(a, "A", "cleared", null)
        assertEquals(Look.DEFAULT_FILM, importOne(source("clear.png", 3), a).look.film)
        assertEquals(lut.id, library.frame(next.id)!!.look.film)
    }

    @Test fun automaticDateRollDefaultsAndMissingMaterialsFallBackWithoutLosingImports() = runBlocking {
        val first = importOne(source("date.png", 2))
        val id = first.rollId
        val name = library.rolls.value.single().name
        val lut = FilmEngine.catalog.luts.first { !it.archived }
        library.updateProject(id, name, "", lut.id)
        assumeTrue(name == today())
        assertEquals(lut.id, importOne(source("next.png", 3)).look.film)
        library.updateProject(id, name, "", "missing:stock")
        assertEquals(Look.DEFAULT_FILM, importOne(source("missing.png", 4), id).look.film)
        assertEquals(Look.DEFAULT_FILM, library.frame(first.id)!!.look.film)
    }

    @Test fun marksPersistWithoutChangingRenderRevisionOrCrossingProjectBoundaries() = runBlocking {
        val a = library.createProject("A")
        val b = library.createProject("B")
        val first = importOne(source("a.png", 2), a)
        val other = importOne(source("b.png", 3), b)
        assertEquals(1, library.mark(a, listOf(first.id, first.id, other.id), Pick.Keep, 5))
        library.mark(a, listOf(first.id), Pick.Reject)
        library.delete(listOf(other.id), a)
        reopenLibrary()
        val marked = library.frame(first.id)!!
        assertEquals(first.copy(pick = Pick.Reject, rating = 5), marked)
        assertEquals(other, library.frame(other.id))
        assertTrue(first.file.isFile && first.thumb.isFile)
        assertTrue(runCatching { library.mark(a, listOf(first.id), rating = 6) }.isFailure)
        library.mark(a, listOf(first.id), rating = 0)
        assertEquals(Pick.Reject, library.frame(first.id)!!.pick)
        library.mark(a, listOf(first.id), Pick.None)
        assertEquals(first, library.frame(first.id))
    }

    @Test fun recipeReportsOnlyChangedIdsAndLeavesUnchangedPhotosUndoableAfterReopen() = runBlocking {
        val project = library.createProject("Recipe")
        val other = library.createProject("Elsewhere")
        val (same, corrected, plain, away) = (1..4).map { importOne(source("recipe-$it.png", it), project) }
        val ids = listOf(plain.id, same.id, away.id, plain.id, -1L, corrected.id)
        val recipe = plain.look.copy(vignette = -24f, exposure = 1f, temperature = 20f)
        // Between selection and confirmation, two photos were edited together and one moved.
        val corrections = corrected.look.copy(exposure = -.5f, temperature = 12f, contrast = 18f)
        assertEquals(2, library.applyMatchedStyles(project, listOf(
            same to same.look.copy(vignette = -24f, exposure = .75f), corrected to corrections)))
        val unchanged = library.frame(same.id)!!
        library.moveToProject(listOf(away.id), other, project)
        val moved = library.frame(away.id)!!

        assertEquals(listOf(plain.id, corrected.id), library.applyRecipe(project, ids, recipe))
        assertTrue(library.applyRecipe(project, ids, recipe).isEmpty())
        awaitThumbnails()
        reopenLibrary()
        assertEquals(unchanged, library.frame(same.id))
        assertEquals(moved, library.frame(away.id))
        val applied = library.frame(plain.id)!!
        val adjusted = library.frame(corrected.id)!!
        assertEquals(plain.look.copy(vignette = -24f), applied.look)
        assertEquals(plain.revision + 1, applied.revision)
        assertTrue(applied.edited)
        assertEquals(corrections.copy(vignette = -24f), adjusted.look)
        assertEquals(corrected.revision + 2, adjusted.revision)

        val undo = checkNotNull(library.lastSync.value)
        assertEquals(listOf(same.id), undo.originals.map { it.id })
        assertEquals(1, library.undoSync(undo))
        awaitThumbnails()
        reopenLibrary()
        assertNull(library.lastSync.value)
        val restored = library.frame(same.id)!!
        assertEquals(same.look, restored.look)
        assertFalse(restored.edited)
        assertEquals(same.revision + 2, restored.revision)
        assertEquals(adjusted, library.frame(corrected.id))
        assertEquals(applied, library.frame(plain.id))
    }

    @Test fun aVersionIsAnIndependentSnapshotThatFollowsOnlyItsOriginal() = runBlocking {
        val a = library.createProject("A")
        val b = library.createProject("B")
        val f = importOne(source("window.png", 12), a)
        val other = importOne(source("other.png", 2), a)
        val snapshot = f.look.copy(exposure = -.45f, temperature = 12f, contrast = 17f)
        val v = library.saveVersion(f.id, "  cooler ", snapshot)
        library.saveVersion(f.id, "original", f.look)
        assertEquals(f,library.frame(f.id))
        assertEquals(0,library.removeVersion(other.id,v))
        library.moveToProject(listOf(f.id),b)
        reopenLibrary()
        assertEquals(f.file,library.frame(f.id)!!.file)
        val versions = library.versions(f.id)
        assertEquals(listOf("original","cooler"),versions.map { it.name })
        assertEquals(snapshot,versions.last().look)
        assertTrue(library.versions(other.id).isEmpty())
        val proof = library.proof(f,snapshot)
        assertTrue(proof.width > 0); proof.recycle()
        assertEquals(1,library.removeVersion(f.id,v))
        assertEquals(f.look,library.frame(f.id)!!.look)
        library.delete(listOf(f.id),b)
        assertTrue(library.versions(f.id).isEmpty())
        assertTrue(runCatching { library.saveVersion(f.id,"missing",snapshot) }.isFailure)
    }

    @Test fun syncFromTheWorkbenchSeesTheLastEditAndUndoWithoutWaitingForAutosave() = runBlocking {
        val first = importOne(source("quick-sync.png", 7))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        withContext(Dispatchers.Main) {
            val editor = DarkroomState(app, library, first, scope)
            try {
                val changed = first.look.copy(contrast = 42f)
                editor.change(changed)
                assertTrue(editor.prepareSync())
                assertEquals(changed, library.frame(first.id)!!.look)
                editor.undo()
                assertTrue(editor.prepareSync())
                assertEquals(first.look, library.frame(first.id)!!.look)
                assertEquals(first.revision + 2, library.frame(first.id)!!.revision)
            } finally { editor.dispose(); scope.cancel() }
        }
        withTimeout(30_000) { while (!library.frame(first.id)!!.thumb.isFile) delay(25) }
    }

    @Test fun projectStyleFitsEachOriginalAndCommitsOnlyReviewedPhotos() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        val project = library.createProject("Two subjects")
        val other = library.createProject("Private")
        val photos = (1..4).map { importOne(source("match-$it.png", it), project) }
        val stranger = importOne(source("match-elsewhere.png", 5), other)
        val (first, second, edit, reject) = photos
        library.saveLook(edit.id, edit.look.copy(exposure = .3f))
        library.mark(project, listOf(reject.id), pick = Pick.Reject)
        val input = photos.map { checkNotNull(library.frame(it.id)) } + first + stranger
        val selection = StyleSelection(project, input)
        assertEquals(listOf(first.id,second.id), selection.targets(false).map { it.id })
        assertEquals(3, selection.targets(true).size)
        val reference = source("reference.png", 7)
        val refs = ReferencePhotos.forMatch(context.contentResolver, listOf(Uri.fromFile(reference))) { }
        val style = library.saveProjectStyle(project, "Afternoon", refs.model)
        assertTrue(reference.delete())
        val stocks = FilmEngine.catalog.stocks
        val batch = selection.analyze(app, style, includeEdited = false, protect = SkinGuard.Auto, ai = false) { }
        assertEquals(0, batch.failed); assertEquals(0, batch.skipped)
        assertEquals(2, batch.plates.size)
        assertEquals(2, batch.plates.map { it.match.contentId() }.distinct().size)
        assertEquals(stocks, FilmEngine.catalog.stocks)
        assertNull(library.lastSync.value)
        assertEquals(2, batch.apply(library))
        for (plate in batch.plates) {
            val actual = checkNotNull(library.frame(plate.frame.id)).look
            assertEquals(plate.frame.look.copy(film = plate.match.contentId(), lutIntensity = plate.match.recommendedStrength), actual)
            PhotoProxyStore.get(app).acquire(plate.frame, actual.aspect, actual.lensShading, 280).use { proxy ->
                val replay = FilmEngine.develop(proxy, actual.photoGrade(), actual.photoOrder(1L), actual.finish(), actual.finishTable())
                assertTrue(replay.sameAs(plate.after))
                replay.recycle()
            }
        }
        assertEquals(0, batch.apply(library)) // stale review
        assertEquals(.3f, library.frame(edit.id)!!.look.exposure, 1e-6f)
        assertEquals(reject.look, library.frame(reject.id)!!.look)
        assertEquals(stranger.look, library.frame(stranger.id)!!.look)
        assertEquals(2, library.undoSync(checkNotNull(library.lastSync.value)))
        withTimeout(30_000) { while (photos.any { !library.frame(it.id)!!.thumb.isFile }) delay(25) }
        reopenLibrary()
        assertEquals(style.model.spectra, library.projectStyles(project).single().model.spectra)
        assertEquals(first.look, library.frame(first.id)!!.look)
        assertEquals(second.look, library.frame(second.id)!!.look)
        val next = StyleSelection(project, listOf(first,second).map { library.frame(it.id)!! })
            .analyze(app, style, includeEdited = true, protect = SkinGuard.Auto, ai = false) { }
        assertEquals(0, next.apply(library, setOf(first.id, second.id)))
        assertNull(library.lastSync.value)
        assertEquals(1, next.apply(library, setOf(first.id)))
        assertEquals(first.look, library.frame(first.id)!!.look)
        assertNotEquals(second.look, library.frame(second.id)!!.look)
        assertEquals(1, library.undoSync(library.lastSync.value!!))
        withTimeout(30_000) { while (!library.frame(second.id)!!.thumb.isFile) delay(25) }
    }

    @Test fun smartBalanceReducesNeutralCastWithActualEngineGains() {
        val reference = SceneMeter(.25f, .5f, 0f, 0f)
        val matcher = SmartMatch(Look(), reference)
        for ((red, green, blue) in listOf(Triple(.28f,.25f,.23f), Triple(.22f,.26f,.27f), Triple(.24f,.21f,.24f))) {
            val pixels = FloatArray(900) { when (it % 3) { 0 -> red; 1 -> green; else -> blue } }
            val meter = requireNotNull(SceneMeter.measure(java.nio.FloatBuffer.wrap(pixels)))
            val adjusted = matcher.apply(Look(), meter)
            val gains = FilmEngine.whiteBalance(adjusted.temperature, adjusted.tint)
            val rgb = listOf(red*gains[0], green*gains[1], blue*gains[2])
            assertTrue(rgb.max()/rgb.min() < maxOf(red,green,blue)/minOf(red,green,blue))
        }
    }

    @Test fun textureOnlySyncPreservesEachLutAndRestoresOriginalLooksAfterReopen() = runBlocking {
        val (sourceLut, plainLut, editedLut) = FilmEngine.catalog.luts.filter { !it.custom && !it.archived }
        val project = library.createProject("Texture", defaultFilm = plainLut.id)
        val other = library.createProject("Elsewhere", defaultFilm = plainLut.id)
        val photos = (1..5).map { importOne(source("texture-$it.png", it), project) }
        val stranger = importOne(source("texture-elsewhere.png", 6), other)
        val (base, plain, custom, reject, stock) = photos
        val texture = LutTexture(enabled = true, grain = 123f, halation = 74f, paper = 33f)
        val previousTexture = LutTexture(enabled = false, grain = 12f, halation = 0f, paper = 7f)
        library.saveLook(base.id, base.look.withFilm(sourceLut.id).copy(
            lutIntensity = 135f, exposure = 1f, temperature = 20f, contrast = 32f, grain = 85f, lutTexture = texture))
        library.saveLook(custom.id, custom.look.withFilm(editedLut.id).copy(
            lutIntensity = 61f, exposure = -.5f, temperature = -15f, tint = 3f, contrast = -12f, halation = 80f,
            lutTexture = previousTexture))
        // A material film may retain an enabled but dormant texture. It must neither send nor receive it.
        library.saveLook(stock.id, stock.look.withFilm(Look.DEFAULT_FILM).copy(lutTexture = texture.copy(grain = 9f)))
        library.mark(project, listOf(reject.id), Pick.Reject)
        val ref = library.frame(base.id)!!
        val edited = library.frame(custom.id)!!
        val material = library.frame(stock.id)!!
        val targets = listOf(plain, edited)
        val unchanged = listOf(ref, material, library.frame(reject.id)!!, stranger)
        val selection = targets + unchanged + plain
        assertEquals(texture, ref.look.lutTexture)
        assertEquals(previousTexture, edited.look.lutTexture)
        assertFalse(material.look.film.startsWith("lut:"))
        assertTrue(SyncPlan(material, targets, SyncPart.defaults, true, textureOnly = true).changes.isEmpty())
        val guarded = SyncPlan(ref, selection, emptySet(), false, textureOnly = true)
        assertEquals(listOf(plain to plain.look.copy(lutTexture = texture)), guarded.changes)
        assertEquals(1, guarded.rejected)
        assertEquals(1, guarded.protected)

        // Even a full selection and conflicting meter readings must leave each photo's corrections alone.
        val meters = mapOf(ref.id to SceneMeter(.25f, .5f, 0f, 0f), plain.id to SceneMeter(.1f, .3f, .1f, 0f),
            edited.id to SceneMeter(.5f, .9f, 0f, -.1f))
        val plan = SyncPlan(ref, selection, SyncPart.entries.toSet(), true, meters, textureOnly = true)
        val expected = targets.associateWith { it.look.copy(lutTexture = texture) }
        assertEquals(expected, plan.changes.toMap())
        suspend fun reopenAfterThumbnails() {
            withTimeout(30_000) { while (photos.any { !library.frame(it.id)!!.thumb.isFile }) delay(25) }
            reopenLibrary()
            for (before in unchanged) assertEquals(before, library.frame(before.id))
        }

        assertEquals(2, library.sync(plan))
        reopenAfterThumbnails()
        for ((before, look) in expected) {
            val applied = library.frame(before.id)!!
            assertEquals(look, applied.look)
            assertTrue(applied.edited)
            assertEquals(before.revision + 1, applied.revision)
        }
        val journal = checkNotNull(library.lastSync.value)
        assertEquals(targets.map { it.id }.toSet(), journal.originals.map { it.id }.toSet())
        assertEquals(2, library.undoSync(journal))
        reopenAfterThumbnails()
        assertNull(library.lastSync.value)
        for (before in targets) {
            val restored = library.frame(before.id)!!
            assertEquals(before.look, restored.look)
            assertEquals(before.edited, restored.edited)
            assertEquals(before.revision + 2, restored.revision)
        }
    }

    @Test fun failedUndoRestoresTheEntireJournalAndCanBeRetriedAfterReopen() = runBlocking {
        val project = library.createProject("Undo retry")
        val originals = (1..2).map { importOne(source("undo-$it.png", it), project) }
        val changes = originals.map { it to it.look.copy(contrast = 32f) }
        assertEquals(2, library.applyMatchedStyles(project, changes))
        awaitThumbnails()
        val applied = library.rolls.value
        // Both frames are edited. Fail the second update regardless of journal read order.
        reopenWithCatalogueChange { db ->
            db.execSQL("""CREATE TRIGGER fail_undo BEFORE UPDATE OF look ON frame
                WHEN EXISTS (SELECT 1 FROM frame WHERE edited=0)
                BEGIN SELECT RAISE(ABORT, 'undo interrupted'); END""")
        }
        val interrupted = checkNotNull(library.lastSync.value)
        val failure = runCatching { library.undoSync(interrupted) }.exceptionOrNull()
        assertTrue(failure is SQLiteException)
        assertSame(interrupted, library.lastSync.value)
        assertEquals(applied, library.rolls.value)

        reopenWithCatalogueChange { it.execSQL("DROP TRIGGER fail_undo") }
        assertEquals(applied, library.rolls.value)
        val retry = checkNotNull(library.lastSync.value)
        assertTrue(retry.matched)
        assertEquals(originals.map { it.id }.toSet(), retry.originals.map { it.id }.toSet())
        assertEquals(0, library.undoSync(interrupted))
        assertEquals(2, library.undoSync(retry))
        awaitThumbnails()
        reopenLibrary()
        assertNull(library.lastSync.value)
        for (original in originals) {
            val restored = library.frame(original.id)!!
            assertEquals(original.look, restored.look)
            assertEquals(original.edited, restored.edited)
            assertEquals(original.revision + 2, restored.revision)
        }
    }

    @Test fun syncJournalSurvivesRestartAndSkipsMovedAndChangedFrames() = runBlocking {
        val a = library.createProject("Journal")
        val b = library.createProject("Elsewhere")
        val frames = (1..4).map { importOne(source("journal-$it.png",it),a) }
        val (ref,first,later,moved) = frames
        library.saveLook(ref.id,ref.look.copy(contrast = 22f))
        val readings = meterPhotos(frames) { }
        assertTrue(readings.isNotEmpty())
        val plan = SyncPlan(library.frame(ref.id)!!,frames,SyncPart.defaults,false,readings)
        assertEquals(3,library.sync(plan))
        library.saveLook(later.id,later.look.copy(exposure = -1f))
        library.moveToProject(listOf(moved.id),b)
        withTimeout(30_000) { while (frames.any { !library.frame(it.id)!!.thumb.isFile }) delay(25) }
        reopenLibrary()
        val restored = library.lastSync.value!!
        assertFalse(restored.matched)
        assertEquals(listOf(first.id),restored.originals.map { it.id })
        assertEquals(1,library.undoSync(restored))
        withTimeout(30_000) { while (!library.frame(first.id)!!.thumb.isFile) delay(25) }
        reopenLibrary()
        assertNull(library.lastSync.value)
        assertEquals(first.look,library.frame(first.id)!!.look)
        assertFalse(library.frame(first.id)!!.edited)
        assertEquals(-1f,library.frame(later.id)!!.look.exposure,0f)
        assertEquals(22f,library.frame(moved.id)!!.look.contrast,0f)
    }

    @Test fun syncAndUndoNeverClobberPhotoEditsOrFollowMovedTargets() = runBlocking {
        val a = library.createProject("A")
        val b = library.createProject("B")
        val photos = (1..5).map { importOne(source("sync-$it.png", it), a) }
        val (ref, plain, later, moved, edited) = photos
        library.saveLook(ref.id, ref.look.copy(exposure = 1f, temperature = 20f, contrast = 32f, grain = 135f))
        library.saveLook(edited.id, edited.look.copy(contrast = 30f))
        val roll = library.rolls.value.single { it.id == a }
        val source = library.frame(ref.id)!!
        val plan = SyncPlan(source, roll.frames, SyncPart.defaults, false)
        assertEquals(3, library.sync(plan))
        val undo = library.lastSync.value!!
        assertEquals(0, library.sync(plan))
        assertEquals(source, library.frame(ref.id))
        assertEquals(plain.look.copy(contrast = 32f, grain = 135f), library.frame(plain.id)!!.look)
        assertEquals(30f, library.frame(edited.id)!!.look.contrast, 0f)
        val changed = library.frame(later.id)!!.look.copy(exposure = -1f)
        library.saveLook(later.id, changed)
        library.mark(a, listOf(plain.id), Pick.Keep, 5)
        library.moveToProject(listOf(moved.id), b)
        assertEquals(1, library.undoSync(undo))
        assertEquals(0, library.undoSync(undo))
        assertNull(library.lastSync.value)
        withTimeout(30_000) { while (photos.any { !library.frame(it.id)!!.thumb.isFile }) delay(25) }
        reopenLibrary()
        val restored = library.frame(plain.id)!!
        assertFalse(restored.edited)
        assertEquals(plain.look, restored.look)
        assertEquals(plain.revision + 2, restored.revision)
        assertEquals(Pick.Keep, restored.pick)
        assertEquals(5, restored.rating)
        assertEquals(changed, library.frame(later.id)!!.look)
        assertEquals(32f, library.frame(moved.id)!!.look.contrast, 0f)
        assertReadableBitmap(restored.thumb)
    }

    @Test fun explicitOverwriteDoesNotIncludeEditsAfterReviewOrNewImports() = runBlocking {
        val id = library.createProject("Street")
        val ref = importOne(source("ref.png", 7), id)
        val first = importOne(source("first.png", 8), id)
        val next = importOne(source("next.png", 9), id)
        library.saveLook(ref.id, ref.look.copy(contrast = 40f))
        library.saveLook(first.id, first.look.copy(contrast = 10f))
        fun plan() = SyncPlan(library.frame(ref.id)!!, library.rolls.value.single().frames, SyncPart.defaults, true)
        val staleSource = plan()
        library.saveLook(ref.id, ref.look.copy(contrast = 60f))
        assertEquals(0, library.sync(staleSource))
        val staleTarget = plan()
        library.saveLook(first.id, first.look.copy(contrast = 30f))
        assertEquals(0, library.sync(staleTarget))
        assertEquals(next, library.frame(next.id))
        assertNull(library.lastSync.value)
        val approved = plan()
        val late = importOne(source("late.png", 10), id)
        assertEquals(2, library.sync(approved))
        assertEquals(late, library.frame(late.id))
        val undo = library.lastSync.value!!
        assertEquals(2, library.undoSync(undo))
        assertTrue(library.frame(first.id)!!.edited)
        assertEquals(30f, library.frame(first.id)!!.look.contrast, 0f)
        assertFalse(library.frame(next.id)!!.edited)
        withTimeout(30_000) { while (library.rolls.value.single().frames.any { !it.thumb.isFile }) delay(25) }
    }

    @Test fun newRejectOrMoveInvalidatesTheWholePreviewBeforeWriting() = runBlocking {
        val a = library.createProject("A")
        val b = library.createProject("B")
        val first = importOne(source("a.png", 1), a)
        val second = importOne(source("b.png", 2), a)
        val third = importOne(source("c.png", 3), a)
        library.saveLook(first.id, first.look.copy(contrast = 80f))
        val plan = SyncPlan(library.frame(first.id)!!, listOf(second, third), SyncPart.defaults, true)
        library.mark(a, listOf(second.id), Pick.Reject)
        assertEquals(0, library.sync(plan))
        library.moveToProject(listOf(second.id), b)
        assertEquals(0, library.sync(plan))
        assertEquals(third, library.frame(third.id))
        assertNull(library.lastSync.value)
        withTimeout(20_000) { while (!library.frame(first.id)!!.thumb.isFile) delay(25) }
    }

    @Test fun versionOneCatalogueMigratesWithoutLosingFramesPrintsOrAppRemovalPersistence() = runBlocking {
        val project = library.createProject("原有版本项目")
        val imported = importOne(source("version-one.png", 14), project)
        val bytes = imported.file.readBytes()
        val target = source("album/version-one-print.png", 15)
        val targetBytes = target.readBytes()
        closeLibraryDatabase()
        context.closeDatabases()
        assertTrue(SQLiteDatabase.deleteDatabase(context.getDatabasePath("library.db")))

        // The exact old schema has no project-archive column. Opening Library
        // must run the real onUpgrade path, rather than merely load a v2 DB.
        context.openOrCreateDatabase("library.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("CREATE TABLE roll (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, created INTEGER NOT NULL)")
            db.execSQL("""CREATE TABLE frame (
                id INTEGER PRIMARY KEY AUTOINCREMENT, roll_id INTEGER NOT NULL, number INTEGER NOT NULL,
                file TEXT NOT NULL, name TEXT NOT NULL, raw INTEGER NOT NULL,
                width INTEGER NOT NULL, height INTEGER NOT NULL, taken INTEGER NOT NULL,
                camera TEXT NOT NULL DEFAULT '', lens TEXT NOT NULL DEFAULT '', iso INTEGER NOT NULL DEFAULT 0,
                shutter REAL NOT NULL DEFAULT 0, aperture REAL NOT NULL DEFAULT 0, focal REAL NOT NULL DEFAULT 0,
                metered REAL NOT NULL DEFAULT 0, look TEXT NOT NULL, revision INTEGER NOT NULL DEFAULT 1)""")
            db.execSQL("CREATE INDEX frame_roll ON frame (roll_id, number)")
            db.execSQL("""CREATE TABLE print (
                id INTEGER PRIMARY KEY AUTOINCREMENT, frame_id INTEGER NOT NULL, uri TEXT NOT NULL,
                width INTEGER NOT NULL, height INTEGER NOT NULL, created INTEGER NOT NULL, film TEXT NOT NULL)""")
            db.insertOrThrow("roll", null, ContentValues().apply {
                put("id", project); put("name", "原有版本项目"); put("created", imported.taken)
            })
            db.insertOrThrow("frame", null, ContentValues().apply {
                put("id", imported.id); put("roll_id", project); put("number", imported.number)
                put("file", imported.file.name); put("name", imported.name); put("raw", 0)
                put("width", imported.width); put("height", imported.height); put("taken", imported.taken)
                put("metered", imported.meteredEv.toDouble())
                put("look", imported.look.toJson().toString()); put("revision", imported.revision)
            })
            db.insertOrThrow("print", null, ContentValues().apply {
                put("frame_id", imported.id); put("uri", Uri.fromFile(target).toString())
                put("width", 24); put("height", 16); put("created", imported.taken); put("film", imported.look.film)
            })
            db.version = 1
        }
        reopenLibrary()
        assertEquals("原有版本项目", library.rolls.value.single { it.id == project }.name)
        assertEquals("", library.rolls.value.single { it.id == project }.notes)
        val migrated = library.frame(imported.id)!!
        assertEquals(imported.number, migrated.number)
        assertEquals(imported.look, migrated.look)
        assertEquals(imported.meteredEv, migrated.meteredEv, 0f)
        assertArrayEquals(bytes, migrated.file.readBytes())
        assertEquals(Uri.fromFile(target).toString(), library.prints(imported.id).single().uri)
        val removed = library.removeProject(project, deleteFiles = false)
        assertTrue(removed.projectRemoved)
        assertTrue(removed.archived)
        reopenLibrary()
        assertFalse(library.rolls.value.any { it.id == project })
        assertNull(library.frame(imported.id))
        assertArrayEquals(bytes, imported.file.readBytes())
        assertArrayEquals(targetBytes, target.readBytes())
    }

    private suspend fun importOne(source: File, projectId: Long? = null): Frame {
        val report = library.import(listOf(Uri.fromFile(source)), projectId)
        assertTrue("Import failed: ${report.failed}", report.failed.isEmpty())
        assertEquals(1, report.added.size)
        return library.frame(report.added.single())!!.also {
            assertTrue(it.file.isFile)
            assertArrayEquals("Import must copy exact source bytes", source.readBytes(), it.file.readBytes())
            assertReadableBitmap(it.thumb)
        }
    }

    private suspend fun awaitThumbnails() {
        withTimeout(30_000) {
            while (library.rolls.value.any { roll -> roll.frames.any { !it.thumb.isFile } }) delay(25)
        }
    }

    private suspend fun reopenWithCatalogueChange(change: (SQLiteDatabase) -> Unit) {
        closeLibraryDatabase()
        context.closeDatabases()
        context.openOrCreateDatabase("library.db", Context.MODE_PRIVATE, null).use(change)
        reopenLibrary()
    }

    private suspend fun reopenLibrary() {
        closeLibraryDatabase()
        context.closeDatabases()
        library = Library(context)
        library.load()
    }

    private fun closeLibraryDatabase() {
        // Library currently has no close API. Newer SQLiteOpenHelper versions
        // can bypass Context.openOrCreateDatabase, so close this connection
        // explicitly as well as any connections tracked by the test context.
        val field = Library::class.java.getDeclaredField("db").apply { isAccessible = true }
        val database = field.get(library) as SQLiteDatabase
        if (database.isOpen) database.close()
    }

    private fun assertReadableBitmap(file: File) {
        assertTrue("The real engine must produce a thumbnail/proxy: $file", file.isFile)
        val bitmap = BitmapFactory.decodeFile(file.path)
        assertNotNull("Rendered thumbnail/proxy must decode: $file", bitmap)
        bitmap!!.recycle()
    }

    private fun source(name: String, variant: Int): File {
        val file = File(sandbox, "outside-library/$name").apply { parentFile!!.mkdirs() }
        val bitmap = Bitmap.createBitmap(24, 16, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                bitmap.setPixel(x, y, Color.rgb(25 + (x * 7 + variant * 13) % 205,
                    25 + (y * 11 + variant * 19) % 205, 25 + (x * 3 + y * 5 + variant * 23) % 205))
            }
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
        return file
    }

    private fun today(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    /** SQLiteOpenHelper uses applicationContext and openOrCreateDatabase, not just getDatabasePath. */
    private class IsolatedLibraryContext(base: Context, private val sandbox: File) : ContextWrapper(base) {
        private val databases = ArrayList<SQLiteDatabase>()

        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = File(sandbox, "files").apply { mkdirs() }
        override fun getCacheDir(): File = File(sandbox, "cache").apply { mkdirs() }
        override fun getDatabasePath(name: String): File =
            File(sandbox, "databases/$name").apply { parentFile!!.mkdirs() }

        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?): SQLiteDatabase =
            openOrCreateDatabase(name, mode, factory, null)

        override fun openOrCreateDatabase(name: String, mode: Int, factory: SQLiteDatabase.CursorFactory?,
            errorHandler: DatabaseErrorHandler?): SQLiteDatabase =
            SQLiteDatabase.openDatabase(getDatabasePath(name).path, factory, SQLiteDatabase.CREATE_IF_NECESSARY, errorHandler)
                .also { databases += it }

        fun closeDatabases() {
            databases.forEach { if (it.isOpen) it.close() }
            databases.clear()
        }
    }
}
