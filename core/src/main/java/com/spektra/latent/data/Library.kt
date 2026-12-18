package com.spektra.latent.data

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import com.spektra.latent.Journal
import com.spektra.latent.LatentApp
import androidx.core.database.sqlite.transaction
import androidx.exifinterface.media.ExifInterface
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.LinearImage
import com.spektra.latent.engine.Rebate
import com.spektra.latent.engine.ReferenceModel
import com.spektra.latent.model.Look
import com.spektra.latent.model.Shooting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.max

/** One photograph in the library: the original file, what is known about it, and how it is developed. */
data class Frame(
    val id: Long,
    val rollId: Long,
    /** Its place on the roll, from 1: the frame number printed under it. */
    val number: Int,
    val file: File,
    val name: String,
    val raw: Boolean,
    val width: Int,
    val height: Int,
    /** When it was taken (EXIF), else when it was imported. Milliseconds. */
    val taken: Long,
    val camera: String,
    val lens: String,
    val iso: Int,
    val shutter: Double,
    val aperture: Double,
    val focal: Double,
    /** Legacy capture/import metering metadata; never applied to saved-photo rendering. */
    val meteredEv: Float,
    val look: Look,
    /** The thumbnail on disk shows the look as of this revision. */
    val thumb: File,
    val revision: Int,
    val tethered: Boolean = false,
    val pick: Pick = Pick.None,
    val rating: Int = 0,
    val edited: Boolean = revision > INITIAL_REVISION,
) {
    val longEdge: Int get() = max(width, height)
    /** Stable between workbench, contact sheet, project previews and the full print. */
    internal val printSeed: Long get() = id * 7919L + 1L

    companion object {
        /** Imported and captured photos start here, even when captured with a custom look. */
        internal const val INITIAL_REVISION = 1
    }
}

data class Roll(
    val id: Long, val name: String, val created: Long, val frames: List<Frame>,
    val notes: String = "", val defaultFilm: String? = null,
)

/** Validate the whole preview against one locked catalogue snapshot. Removing each ID from
 * the index rejects duplicate targets (even no-ops) and prevents syncing onto the source. */
internal fun Roll.verifiedSyncChanges(changes: List<Pair<Frame, Look>>, source: Frame? = null): List<Pair<Frame, Look>> {
    if (changes.isEmpty()) return emptyList()
    val current = frames.associateByTo(HashMap()) { it.id }
    if (source != null && (source.rollId != id || current.remove(source.id)?.revision != source.revision)) return emptyList()
    val verified = ArrayList<Pair<Frame, Look>>()
    for ((before, look) in changes) {
        val latest = current.remove(before.id) ?: return emptyList()
        if (before.rollId != id || latest.rollId != id || latest.revision != before.revision ||
            before.pick == Pick.Reject || latest.pick == Pick.Reject) return emptyList()
        // Journal the catalogue values, not caller-supplied copies of the previous look/edited flag.
        if (latest.look != look) verified += latest to look
    }
    return verified
}

/** A finished print of a frame, saved to the phone's gallery. */
data class Print(val id: Long, val frameId: Long, val uri: String, val width: Int, val height: Int, val created: Long, val film: String)

class ImportReport(val added: List<Long>, val failed: List<String>)

/** The result of hiding a project, or removing its registered app-owned originals. */
data class ProjectRemoval(
    val projectId: Long,
    /** Hidden frames for an archive; successfully deleted catalogue entries for a disk removal. */
    val removedFrames: Int,
    val failedFiles: List<String>,
    val projectRemoved: Boolean,
    val archived: Boolean,
)

/**
 * The library: originals copied into the app's own storage, a SQLite catalogue
 * of them, and their thumbnails.
 *
 * Originals are never modified and never depend on where they came from: an
 * import copies the bytes, so a later change in the gallery or a revoked
 * permission cannot take a photograph away. Edits are a [Look] in the
 * catalogue; a thumbnail is that look rendered small.
 */
class Library(context: Context) {
    private val app = context.applicationContext
    private val root = File(app.filesDir, "library")
    private val originals = File(root, "originals").apply { mkdirs() }
    private val thumbs = File(root, "thumbs").apply { mkdirs() }
    private val db = Db(app).writableDatabase
    // File writes and catalogue changes form one operation. In particular, a
    // project cannot disappear between choosing its id and filing an original.
    private val catalogue = Mutex()
    private val thumbnailJobs = HashMap<Long, Job>()
    private val thumbnailGate = Mutex()
    private val thumbnailScope = (app as? LatentApp)?.scope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _rolls = MutableStateFlow<List<Roll>>(emptyList())
    val rolls: StateFlow<List<Roll>> = _rolls

    /** An import in progress: how many of how many are in. Null when none is running. */
    private val _importing = MutableStateFlow<Pair<Int, Int>?>(null)
    val importing: StateFlow<Pair<Int, Int>?> = _importing

    /** What the last import could not read, for the screen to show once. */
    private val _importFailures = MutableStateFlow<List<String>>(emptyList())
    val importFailures: StateFlow<List<String>> = _importFailures
    fun clearImportFailures() { _importFailures.value = emptyList() }


    suspend fun load() = withContext(Dispatchers.IO) {
        catalogue.withLock {
            migrateLooks()
            publish()
            _lastSync.value = readSync()
        }
    }

    /** Rebuild old-algorithm previews after the catalogue is available. */
    suspend fun refreshPreviews() = withContext(Dispatchers.IO) {
        val frames = catalogue.withLock { _rolls.value.flatMap { it.frames } }
        for (frame in frames) ensureThumbnail(frame)
    }

    internal suspend fun ensureThumbnail(frame: Frame) = withContext(Dispatchers.IO) {
        currentCoroutineContext().ensureActive()
        if (frame.thumb.exists()) return@withContext
        val pending = File(thumbs, frame.thumb.name + ".${UUID.randomUUID()}.pending")
        try {
            Decoder.decode(frame.file, THUMB_EDGE, frame.look.lensShading, frame.look.aspect).use {
                currentCoroutineContext().ensureActive()
                renderThumb(it, frame.look, pending, frame)
            }
            catalogue.withLock {
                if (this@Library.frame(frame.id)?.revision == frame.revision && !frame.thumb.exists()) {
                    if (!pending.renameTo(frame.thumb)) throw IOException("thumbnail could not be published")
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Journal.w(TAG, "thumbnail failed for ${frame.name}", e)
        } finally {
            pending.delete()
        }
    }

    private fun thumbFile(file: File, revision: Int) =
        File(thumbs, "${file.nameWithoutExtension}_${revision}_${FilmEngine.renderCacheKey}.jpg")

    private fun migrateLooks() {
        val changes = ArrayList<Pair<Long, Look>>()
        db.rawQuery("SELECT id, look FROM frame", null).use { cursor ->
            while (cursor.moveToNext()) {
                val json = try { org.json.JSONObject(cursor.getString(1)) } catch (_: Exception) { continue }
                if (json.optInt("algorithmSchema") >= com.spektra.latent.engine.PhotoModel.SCHEMA) continue
                val look = Look.fromJson(json.toString())
                if (json.optDouble("interLayer", 100.0) > 150.0)
                    Journal.i(TAG, "migrated frame ${cursor.getLong(0)} DIR to reference maximum 1.5")
                changes += cursor.getLong(0) to look
            }
        }
        if (changes.isEmpty()) return
        db.beginTransaction()
        try {
            for ((id, look) in changes) db.update("frame", ContentValues().apply {
                put("look", look.toJson().toString())
            }, "id=?", arrayOf(id.toString()))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        Journal.i(TAG, "migrated ${changes.size} photo recipes to reference algorithm schema ${com.spektra.latent.engine.PhotoModel.SCHEMA}")
    }

    fun frame(id: Long): Frame? = _rolls.value.firstNotNullOfOrNull { r -> r.frames.firstOrNull { it.id == id } }

    /** Copies pictures into an explicit project, or today's shared import project and date directory. */
    suspend fun import(uris: List<Uri>, projectId: Long? = null): ImportReport =
        withContext(Dispatchers.IO) {
            catalogue.withLock {
                val added = ArrayList<Long>()
                val failed = ArrayList<String>()
                val day = dayName()
                val directory = if (projectId == null) File(originals, day) else originals
                var rollId = projectId ?: automaticId(day)
                // One material for the whole import. Archived looks continue to render on
                // existing photos but aren't assigned to new originals.
                val stock = rolls.value.firstOrNull { it.id == rollId }?.defaultFilm
                    ?.let { FilmEngine.catalog.film(it) }?.takeUnless { it.archived }
                val look = if (stock == null) Look() else Look().withFilm(stock.id)
                try {
                    uris.forEachIndexed { index, uri ->
                        _importing.value = index to uris.size
                        val name = displayName(uri) ?: tr(R.string.ui_0909, (index + 1))
                        var copy: File? = null
                        var thumb: File? = null
                        var registered = false
                        try {
                            if (projectId != null) requireVisibleProject(projectId)
                            if (!directory.isDirectory && !directory.mkdirs()) throw IOException(tr(R.string.ui_0910))
                            val original = File(directory, UUID.randomUUID().toString() + extension(name))
                            copy = original
                            (app.contentResolver.openInputStream(uri) ?: throw IOException(tr(R.string.ui_0890))).use { input ->
                                original.outputStream().use { input.copyTo(it, 1 shl 16) }
                            }
                            val size = Decoder.probe(original) ?: throw IOException(tr(R.string.ui_0911))
                            val preview = thumbFile(original, 1)
                            thumb = preview
                            Decoder.decode(original, THUMB_EDGE, look.lensShading).use { small ->
                                renderThumb(small, look, preview)
                            }
                            val destination = rollId ?: dailyRoll(day).also { rollId = it }
                            added += insertFrame(destination, original, name, size, 0f, look)
                            registered = true
                        } catch (e: Exception) {
                            Journal.w(TAG, "import failed: $name", e)
                            if (!registered) {
                                copy?.delete()
                                thumb?.delete()
                                thumb?.let { File(it.parentFile, it.name + ".tmp").delete() }
                            }
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            failed += "$name：${e.message ?: "无法读取"}"
                        }
                        if (registered) publish()
                    }
                } finally {
                    _importing.value = null
                }
                if (failed.isNotEmpty()) _importFailures.value = failed
                ImportReport(added, failed)
            }
        }

    /**
     * A picture the app's own camera has just taken. The file is moved in (it
     * is the app's own temporary file) and filed on today's camera roll with
     * the look of the film that was in the camera.
     *
     * [metered] is optional legacy capture metadata. The saved image keeps
     * its existing exposure; neither import nor rendering meters it again.
     */
    suspend fun addCapture(
        shot: File, name: String, look: Look, metered: Float?, roll: Long? = null, keepOnFailure: Boolean = false, tethered: Boolean = false,
        generateThumbnail: Boolean = true,
    ): Frame? = withContext(Dispatchers.IO) {
        catalogue.withLock {
            val copy = File(originals, UUID.randomUUID().toString() + extension(name))
            var registered = false
            try {
                // A tether destination can have been removed while a camera was
                // downloading. Preserve the new photograph on today's camera roll.
                val destination = roll?.takeIf(::visibleProject)
                if (!shot.renameTo(copy)) {
                    shot.copyTo(copy, overwrite = true)
                    shot.delete()
                }
                val size = Decoder.size(copy) ?: throw IOException(tr(R.string.ui_0912))
                val ev = metered ?: 0f
                val id = insertFrame(destination ?: cameraRoll(), copy, name, size, ev, look, tethered)
                registered = true
                publish()
                val filed = frame(id) ?: throw IOException(tr(R.string.ui_0913))
                // the thumbnail needs the frame itself: its number and date go onto the film's edge.
                // The photograph is filed by now; a thumbnail that fails does not unfile it.
                if (generateThumbnail) {
                    try {
                        Decoder.decode(copy, THUMB_EDGE, look.lensShading, look.aspect).use {
                            renderThumb(it, look, filed.thumb, filed)
                        }
                    } catch (e: Exception) {
                        Journal.w(TAG, "no thumbnail for $name", e)
                    }
                }
                return@withLock filed
            } catch (e: Exception) {
                Journal.w(TAG, "capture not filed: $name", e)
                // Keep a durable original even if publishing its catalogue failed.
                if (!registered) {
                    if (keepOnFailure) {
                        // the caller has no other copy: the file goes back where it came from
                        if (copy.exists() && !shot.exists() && !copy.renameTo(shot)) copy.copyTo(shot, overwrite = true)
                        copy.delete()
                    } else {
                        copy.delete()
                        shot.delete()
                    }
                }
                if (e is kotlinx.coroutines.CancellationException) throw e
                null
            }
        }
    }

    /** Persist the recipe immediately; slow thumbnail work never holds the catalogue lock. */
    suspend fun saveLook(frameId: Long, look: Look) = withContext(Dispatchers.IO) {
        catalogue.withLock {
            val f = frame(frameId) ?: return@withLock
            if (f.look == look) return@withLock
            val revision = f.revision + 1
            writeLook(f, look)
            publish()
            queueThumbnail(f, look, revision)
        }
    }

    /** Apply to the latest looks, preserving per-photo corrections, and publish the batch once. */
    internal suspend fun applyRecipe(rollId: Long, frameIds: Collection<Long>, recipe: Look): List<Long> = withContext(Dispatchers.IO) {
        catalogue.withLock {
            val frames = _rolls.value.firstOrNull { it.id == rollId }?.frames.orEmpty().associateBy { it.id }
            val targets = frameIds.distinct().mapNotNull(frames::get)
            val changes = targets.mapNotNull { f -> f.look.withRecipe(recipe).takeIf { it != f.look }?.let { f to it } }
            if (changes.isNotEmpty()) writeBatch(changes)
            changes.map { it.first.id }
        }
    }

    internal data class Version(val id: Long, val name: String, val look: Look)

    internal suspend fun versions(id: Long): List<Version> = withContext(Dispatchers.IO) {
        catalogue.withLock {
            db.rawQuery("SELECT id,name,look FROM edit_version WHERE frame_id=? ORDER BY id DESC", arrayOf(id.toString())).use { c ->
                buildList { while (c.moveToNext()) add(Version(c.getLong(0), c.getString(1), Look.fromJson(c.getString(2)))) }
            }
        }
    }

    /** Snapshot the live editor, even during the debounce window. No original or proxy is duplicated. */
    internal suspend fun saveVersion(id: Long, name: String, look: Look) = withContext(Dispatchers.IO) {
        catalogue.withLock {
            require(visibleFrame(id) && name.trim().length in 1..40)
            db.insertOrThrow("edit_version", null, ContentValues().apply {
                put("frame_id", id); put("name", name.trim()); put("look", look.toJson().toString())
            })
        }
    }

    internal suspend fun removeVersion(id: Long, version: Long) = withContext(Dispatchers.IO) {
        catalogue.withLock {
            db.delete("edit_version", "frame_id=? AND id=?", arrayOf(id.toString(), version.toString()))
        }
    }

    internal suspend fun proof(frame: Frame, look: Look): Bitmap = withContext(Dispatchers.IO) {
        Decoder.decode(frame.file, 640, look.lensShading, look.aspect).use {
            picture(it, look, frame)
        }
    }

    // One durable sync journal. Only restore eligible records; never follow a move or overwrite a newer edit.
    private fun readSync(): SyncUndo? {
        val photos = rolls.value.flatMap { it.frames }.associateBy { it.id }
        val originals = mutableListOf<Frame>()
        var matched = false
        db.rawQuery("SELECT frame_id,roll_id,revision,look,edited,matched FROM sync_before", null).use { c ->
            while (c.moveToNext()) {
                val current = photos[c.getLong(0)] ?: continue
                val before = c.getInt(2)
                if (current.rollId != c.getLong(1) || current.revision != before+1) continue
                matched = c.getInt(5) != 0
                originals += current.copy(revision = before, look = Look.fromJson(c.getString(3)), edited = c.getInt(4) != 0)
            }
        }
        return originals.firstOrNull()?.let { SyncUndo(it.rollId, originals, matched) }
    }

    private val _lastSync = MutableStateFlow<SyncUndo?>(null)
    internal val lastSync: StateFlow<SyncUndo?> = _lastSync

    internal suspend fun sync(plan: SyncPlan): Int = commitSync(plan.source.rollId, plan.changes, plan.source)

    /** A match computes a separate look per target. There is no source frame to follow. */
    internal suspend fun applyMatchedStyles(projectId: Long, changes: List<Pair<Frame, Look>>, styleId: Long? = null): Int =
        commitSync(projectId, changes, source = null, styleId = styleId)

    /** Invalid previews and no-ops leave the previous undo journal intact. */
    private suspend fun commitSync(projectId: Long, changes: List<Pair<Frame, Look>>, source: Frame?,
                                   styleId: Long? = null): Int =
        withContext(Dispatchers.IO) {
            catalogue.withLock {
                val project = rolls.value.firstOrNull { it.id == projectId } ?: return@withLock 0
                if (styleId != null && ProjectStyles.list(db, projectId, styleId).isEmpty()) return@withLock 0
                val verified = project.verifiedSyncChanges(changes, source)
                if (verified.isEmpty()) return@withLock 0
                writeBatch(verified) {
                    db.delete("sync_before", null, null)
                    for ((before, _) in verified) db.insertOrThrow("sync_before", null, ContentValues().apply {
                        put("frame_id", before.id); put("roll_id", projectId); put("revision", before.revision)
                        put("look", before.look.toJson().toString()); put("edited", if (before.edited) 1 else 0)
                        put("matched", if (source == null) 1 else 0)
                    })
                }
                _lastSync.value = SyncUndo(projectId, verified.map { it.first }, matched = source == null)
                verified.size
            }
        }

    /** Never undo later edits or follow moved photos into another project. Revisions remain monotonic. */
    internal suspend fun undoSync(batch: SyncUndo): Int = withContext(Dispatchers.IO) {
        catalogue.withLock {
            if (_lastSync.value !== batch) return@withLock 0
            val current = rolls.value.firstOrNull { it.id == batch.projectId }?.frames.orEmpty().associateBy { it.id }
            val changes = batch.originals.mapNotNull { before ->
                current[before.id]?.takeIf { it.revision == before.revision + 1 }?.let { it to before.look }
            }
            writeBatch(changes, batch.originals.associate { it.id to it.edited }) {
                db.delete("sync_before", null, null)
            }
            _lastSync.value = null
            changes.size
        }
    }

    private fun writeBatch(changes: List<Pair<Frame, Look>>, restoreEdited: Map<Long, Boolean> = emptyMap(),
                           journal: (() -> Unit)? = null) {
        if (changes.isEmpty() && journal == null) return
        db.beginTransaction()
        try {
            journal?.invoke()
            for ((f, look) in changes) check(writeLook(f, look, restoreEdited[f.id] ?: true) == 1)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        publish()
        for ((f, look) in changes) queueThumbnail(f, look, f.revision + 1)
    }

    /** A mark is never a deletion, and never invalidates a preview or changes the photo's look. */
    internal suspend fun mark(projectId: Long, ids: Collection<Long>, pick: Pick? = null, rating: Int? = null): Int =
        withContext(Dispatchers.IO) {
            require(pick != null || rating != null)
            require(rating == null || rating in 0..5)
            catalogue.withLock {
                val selected = ids.toSet()
                val targets = rolls.value.firstOrNull { it.id == projectId }?.frames.orEmpty().filter { it.id in selected }
                if (targets.isEmpty()) return@withLock 0
                val patch = ContentValues().apply {
                    if (pick != null) put("picked", pick.code)
                    if (rating != null) put("rating", rating)
                }
                db.beginTransaction()
                try {
                    for (f in targets) db.update("frame", patch, "id=? AND roll_id=?", arrayOf(f.id.toString(), projectId.toString()))
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                // Flags never change a recipe or thumbnail. Don't decode the whole library's
                // recipe JSON for every star tap; publish only the touched project after commit.
                _rolls.value = rolls.value.map { roll ->
                    if (roll.id != projectId) roll else roll.copy(frames = roll.frames.map { frame ->
                        if (frame.id !in selected) frame else frame.copy(pick = pick ?: frame.pick, rating = rating ?: frame.rating)
                    })
                }
                targets.size
            }
        }

    private fun writeLook(f: Frame, look: Look, edited: Boolean = true): Int {
        return db.update("frame", ContentValues().apply {
            put("look", look.toJson().toString())
            put("revision", f.revision + 1)
            put("edited", if (edited) 1 else 0)
        }, "id=?", arrayOf(f.id.toString()))
    }

    private fun queueThumbnail(f: Frame, look: Look, revision: Int) {
        val frameId = f.id
        thumbnailJobs.remove(frameId)?.cancel()
        thumbnailJobs[frameId] = thumbnailScope.launch(Dispatchers.IO) {
            val out = thumbFile(f.file, revision)
            val pending = File(thumbs, out.name + ".${UUID.randomUUID()}.pending")
            try {
                kotlinx.coroutines.delay(350)
                currentCoroutineContext().ensureActive()
                thumbnailGate.withLock {
                    PhotoProxyStore.get(app).acquire(f, look.aspect, look.lensShading, THUMB_EDGE).use {
                        currentCoroutineContext().ensureActive()
                        renderThumb(it, look, pending, f)
                    }
                }
                currentCoroutineContext().ensureActive()
                catalogue.withLock {
                    val current = frame(frameId)
                    if (current?.revision == revision && current.look == look) {
                        if (!pending.renameTo(out)) throw IOException("thumbnail could not be published")
                        f.thumb.delete()
                        thumbs.listFiles { file -> file.name.startsWith(f.file.nameWithoutExtension + "_${f.revision}_p") }
                            ?.forEach { it.delete() }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Journal.w(TAG, "thumbnail failed for ${f.name}; recipe saved", e)
            } catch (e: OutOfMemoryError) {
                Journal.w(TAG, "no memory for thumbnail of ${f.name}; recipe saved", e)
            } finally {
                pending.delete()
                File(pending.parentFile, pending.name + ".tmp").delete()
                val completedJob = currentCoroutineContext()[Job]
                withContext(NonCancellable) {
                    catalogue.withLock {
                        if (thumbnailJobs[frameId] == completedJob) thumbnailJobs.remove(frameId)
                    }
                }
            }
        }
    }

    suspend fun delete(frameIds: Collection<Long>, projectId: Long? = null) {
        removePhotos(frameIds, projectId)
    }

    internal data class PhotoRemoval(val removed: Int, val failed: List<Long>, val unavailable: Int)

    /** Filesystem removals can succeed individually. Keep the surviving records selectable. */
    internal suspend fun removePhotos(frameIds: Collection<Long>, projectId: Long?): PhotoRemoval = withContext(Dispatchers.IO) {
        catalogue.withLock {
            val requested = frameIds.distinct()
            val selected = requested.mapNotNull(::frame).filter { projectId == null || it.rollId == projectId }
            val retained = retainedOriginals(selected.mapTo(HashSet()) { it.id })
            val failed = mutableListOf<Long>()
            try {
                for (f in selected) {
                    if (deleteOriginal(storedOriginal(f.file), retained)) removeFrameRecord(f.id, f.file)
                    else failed += f.id
                }
            } finally {
                publish()
            }
            PhotoRemoval(selected.size - failed.size, failed, requested.size - selected.size)
        }
    }

    /**
     * App removal hides the catalogue while retaining original bytes and their
     * index. Disk removal only unlinks this project's registered files inside
     * originals; an unsafe path or failed unlink leaves that frame recoverable.
     * Exported print URIs and import source URIs are never opened or deleted.
     */
    suspend fun removeProject(projectId: Long, deleteFiles: Boolean): ProjectRemoval = withContext(Dispatchers.IO) {
        catalogue.withLock {
            val exists = db.rawQuery("SELECT id FROM roll WHERE id=?", arrayOf(projectId.toString()))
                .use { it.moveToFirst() }
            if (!exists) return@withLock ProjectRemoval(projectId, 0, emptyList(), false, false)
            val originalsInProject = ArrayList<Pair<Long, String>>()
            db.rawQuery("SELECT id, file FROM frame WHERE roll_id=?", arrayOf(projectId.toString())).use { cursor ->
                while (cursor.moveToNext()) originalsInProject += cursor.getLong(0) to cursor.getString(1)
            }
            if (!deleteFiles) {
                removeProjectEntry(projectId, archive = true)
                originalsInProject.forEach { (id, _) -> thumbnailJobs.remove(id)?.cancel() }
                publish()
                return@withLock ProjectRemoval(projectId, originalsInProject.size, emptyList(), true, true)
            }

            val retained = retainedOriginals(originalsInProject.mapTo(HashSet()) { it.first })
            val failed = ArrayList<String>()
            var removed = 0
            for ((id, path) in originalsInProject) {
                if (deleteOriginal(path, retained)) {
                    removeFrameRecord(id, originalFile(path))
                    removed++
                } else {
                    failed += path
                }
            }
            val projectRemoved = failed.isEmpty()
            if (projectRemoved) removeProjectEntry(projectId, archive = false)
            publish()
            ProjectRemoval(projectId, removed, failed, projectRemoved, false)
        }
    }

    /** A failed file deletion leaves the project (and its styles) available for a retry. */
    private fun removeProjectEntry(projectId: Long, archive: Boolean) {
        val args = arrayOf(projectId.toString())
        db.transaction {
            delete("project_style", "roll_id=?", args)
            val changed = if (archive) update("roll", ContentValues().apply { put("archived", 1) }, "id=?", args)
                          else delete("roll", "id=?", args)
            check(changed == 1)
        }
    }

    /** Projects share the existing roll catalogue; creating one never copies originals. */
    private fun insertProject(name: String, notes: String, defaultFilm: String?) =
        db.insertOrThrow("roll", null, ContentValues().apply {
            put("name", name.trim().ifEmpty { tr(R.string.ui_0914) })
            put("notes", notes.trim())
            put("default_film", defaultFilm)
            put("created", System.currentTimeMillis())
        })

    suspend fun createProject(name: String, notes: String = "", defaultFilm: String? = null): Long = withContext(Dispatchers.IO) {
        catalogue.withLock {
            val id = insertProject(name, notes, defaultFilm)
            publish()
            id
        }
    }

    /** Styles belong to the visible project, not to any particular frame or globally installed LUT. */
    suspend fun projectStyles(rollId: Long): List<ProjectStyle> = withContext(Dispatchers.IO) {
        catalogue.withLock { ProjectStyles.list(db, rollId) }
    }

    internal suspend fun hasProjectStyle(rollId: Long, id: Long): Boolean = withContext(Dispatchers.IO) {
        catalogue.withLock { ProjectStyles.list(db, rollId, id).isNotEmpty() }
    }

    suspend fun saveProjectStyle(rollId: Long, name: String, model: ReferenceModel,
                                 embedding: FloatArray? = null): ProjectStyle = withContext(Dispatchers.IO) {
        catalogue.withLock {
            db.transaction {
                requireVisibleProject(rollId)
                ProjectStyles.insert(db, rollId, name, model, embedding)
            }
        }
    }

    suspend fun removeProjectStyle(rollId: Long, id: Long): Int = withContext(Dispatchers.IO) {
        catalogue.withLock {
            if (!visibleProject(rollId)) return@withLock 0
            db.delete("project_style", "roll_id=? AND id=?", arrayOf(rollId.toString(), id.toString()))
        }
    }

    // A selection made inside one project must never follow photos that have since moved.
    // Creating the destination and transferring the frames share one transaction.
    private suspend fun moveFrames(frameIds: Collection<Long>, fromProject: Long?,
                                   expected: Map<Long, Long>? = null, destination: () -> Long): Pair<Long, Int> = withContext(Dispatchers.IO) {
        catalogue.withLock {
            val ids = frameIds.distinct()
            val projectId: Long
            var moved = 0
            db.beginTransaction()
            try {
                if (fromProject != null) {
                    require(ids.isNotEmpty())
                    requireVisibleProject(fromProject)
                }
                projectId = destination()
                requireVisibleProject(projectId)
                var n = db.rawQuery("SELECT COALESCE(MAX(number),0) FROM frame WHERE roll_id=?",
                    arrayOf(projectId.toString())).use { it.moveToFirst(); it.getInt(0) }
                for (id in ids) {
                    val current = db.rawQuery(
                        "SELECT frame.roll_id FROM frame JOIN roll ON roll.id=frame.roll_id WHERE frame.id=? AND roll.archived=0",
                        arrayOf(id.toString())).use { if (it.moveToFirst()) it.getLong(0) else null }
                    if (expected != null) check(current == expected.getValue(id)) { tr(R.string.flow_stale) }
                    if (fromProject != null) check(current == fromProject && current != projectId)
                    if (current == null || current == projectId) continue
                    check(db.update("frame", ContentValues().apply { put("roll_id", projectId); put("number", ++n) },
                        "id=? AND roll_id=?", arrayOf(id.toString(), current.toString())) == 1)
                    moved++
                }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            publish()
            projectId to moved
        }
    }

    /** The assistant can select across projects. Verify each original membership in one transaction. */
    internal suspend fun moveVerified(sources: Map<Long, Long>, projectId: Long): Int =
        moveFrames(sources.keys, fromProject = null, expected = sources) { projectId }.second

    suspend fun moveToProject(frameIds: Collection<Long>, projectId: Long, fromProject: Long? = null): Int =
        moveFrames(frameIds, fromProject) { projectId }.second

    internal suspend fun moveToNewProject(frameIds: Collection<Long>, fromProject: Long, name: String,
                                          notes: String, defaultFilm: String?): Long =
        moveFrames(frameIds, fromProject) { insertProject(name, notes, defaultFilm) }.first

    suspend fun renameRoll(rollId: Long, name: String) = updateProject(rollId, name)

    /** Renaming a dated roll makes it a manual project. A notes-only edit does not. */
    suspend fun updateProject(rollId: Long, name: String, notes: String? = null) =
        editProject(rollId, name, notes, false, null)

    internal suspend fun updateProject(rollId: Long, name: String, notes: String, defaultFilm: String?) =
        editProject(rollId, name, notes, true, defaultFilm)

    private suspend fun editProject(rollId: Long, name: String, notes: String?, changeFilm: Boolean, defaultFilm: String?) = withContext(Dispatchers.IO) {
        catalogue.withLock {
            val label = name.trim()
            require(label.isNotEmpty())
            requireVisibleProject(rollId)
            db.update("roll", ContentValues().apply {
                put("name", label)
                if (notes != null) put("notes", notes.trim())
                if (changeFilm) put("default_film", defaultFilm)
                if (rolls.value.firstOrNull { it.id == rollId }?.name != label) putNull("auto_key")
            }, "id=? AND archived=0", arrayOf(rollId.toString()))
            publish()
        }
    }

    suspend fun addPrint(frameId: Long, uri: String, width: Int, height: Int, film: String) = withContext(Dispatchers.IO) {
        catalogue.withLock {
            if (!visibleFrame(frameId)) return@withLock -1L
            db.query("print", arrayOf("id"), "frame_id=? AND uri=?", arrayOf(frameId.toString(), uri),
                null, null, null, "1").use { if (it.moveToFirst()) return@withLock it.getLong(0) }
            db.insert("print", null, ContentValues().apply {
                put("frame_id", frameId); put("uri", uri); put("width", width); put("height", height)
                put("created", System.currentTimeMillis()); put("film", film)
            })
        }
    }

    suspend fun prints(frameId: Long): List<Print> = withContext(Dispatchers.IO) {
        catalogue.withLock {
            if (!visibleFrame(frameId)) return@withLock emptyList()
            val out = ArrayList<Print>()
            db.rawQuery(
                "SELECT id, frame_id, uri, width, height, created, film FROM print WHERE frame_id=? ORDER BY created DESC",
                arrayOf(frameId.toString()),
            ).use { c ->
                while (c.moveToNext()) {
                    out += Print(c.getLong(0), c.getLong(1), c.getString(2), c.getInt(3), c.getInt(4), c.getLong(5), c.getString(6))
                }
            }
            out
        }
    }

    // ---- thumbnails

    private suspend fun renderThumb(small: LinearImage, look: Look, out: File, frame: Frame? = null) {
        val rendered = picture(small, look, frame)
        val bitmap = if (rendered.config == Bitmap.Config.ARGB_8888 &&
            rendered.colorSpace == android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)) rendered else
            Bitmap.createBitmap(rendered.width, rendered.height, Bitmap.Config.ARGB_8888).also {
                android.graphics.Canvas(it).drawBitmap(rendered, 0f, 0f, null)
                rendered.recycle()
            }
        val tmp = File(out.parentFile, out.name + ".tmp")
        try {
            tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            if (!tmp.renameTo(out)) throw IOException("thumbnail could not be saved")
        } finally {
            tmp.delete()
            bitmap.recycle()
        }
    }

    /** Persisted previews keep legacy grain unchanged; custom LUT texture follows the photo. */
    private suspend fun picture(small: LinearImage, look: Look, frame: Frame?): Bitmap {
        val rebate = frame?.let { rebateOf(it, look) } ?: Rebate()
        val seed = if (frame != null && look.lutTexture.enabled && look.lut) frame.printSeed else 1L
        val base = look.photoOrder(seed)
        val order = if (rebate.idle) base else base.copy(rebate = rebate)
        val creative = if (look.creative.active) CreativeSource(app).apply(small, look, maxOf(small.width, small.height)) else null
        return try {
            FilmEngine.develop(creative ?: small, look.photoGrade(), order, look.finish(), look.finishTable(), lane = FilmEngine.THUMB)
        } finally { creative?.close() }
    }

    /** What [frame] puts on its negative besides the picture, with [look]. */
    fun rebateOf(frame: Frame, look: Look): Rebate =
        if (!look.edge.on && !look.date.on) Rebate() else look.rebate(Shooting.of(frame), frameSeed(frame), frame.number)

    /**
     * A larger copy of the frame as it prints, for places that show it bigger
     * than a thumbnail (the light table). Made once per revision and kept on
     * disk; null when the original cannot be read.
     */
    suspend fun proxy(frame: Frame, longEdge: Int = PROXY_EDGE): File? = withContext(Dispatchers.IO) {
        val current = catalogue.withLock { this@Library.frame(frame.id) } ?: return@withContext null
        val file = File(thumbs, "${current.file.nameWithoutExtension}_${current.revision}_p${longEdge}_${FilmEngine.renderCacheKey}.jpg")
        if (file.exists()) return@withContext file
        val pending = File(thumbs, file.name + ".${UUID.randomUUID()}.pending")
        try {
            Decoder.decode(current.file, longEdge, current.look.lensShading, current.look.aspect).use {
                currentCoroutineContext().ensureActive()
                renderThumb(it, current.look, pending, current)
            }
            catalogue.withLock {
                if (this@Library.frame(frame.id)?.revision != current.revision) return@withLock null
                if (!file.exists() && !pending.renameTo(file)) throw IOException("proxy could not be published")
                file
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Journal.w(TAG, "no proxy for ${frame.name}", e)
            null
        } catch (e: OutOfMemoryError) {
            null
        } finally {
            pending.delete()
        }
    }

    // ---- catalogue

    private fun dayName(now: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(now))

    private fun dailyRoll(day: String): Long = automaticRoll(day)

    // A display name is not a routing key. A same-named manual project must never
    // receive an unrelated import or camera capture.
    private fun automaticId(label: String): Long? = db.rawQuery(
        "SELECT id FROM roll WHERE auto_key=? AND archived=0 ORDER BY id DESC LIMIT 1", arrayOf(label),
    ).use { if (it.moveToFirst()) it.getLong(0) else null }

    private fun automaticRoll(label: String): Long {
        automaticId(label)?.let { return it }
        return db.insertOrThrow("roll", null, ContentValues().apply {
            put("name", label); put("auto_key", label); put("created", System.currentTimeMillis())
        })
    }

    /** The roll a tethered camera's pictures go onto today. */
    suspend fun tetherRoll(): Long = withContext(Dispatchers.IO) {
        catalogue.withLock {
            val id = cameraRoll(tr(R.string.ui_0915))
            publish()
            id
        }
    }

    /** One roll per day for what the camera shoots; a roll that was renamed is left alone and a new one begun. */
    private fun cameraRoll(kind: String = tr(R.string.ui_0293)): Long = automaticRoll("$kind ${dayName()}")

    private fun insertFrame(rollId: Long, file: File, name: String, size: IntArray, metered: Float, look: Look, tethered: Boolean = false): Long {
        requireVisibleProject(rollId)
        val exif = try { ExifInterface(file) } catch (e: Exception) { null }
        val number = db.rawQuery("SELECT COALESCE(MAX(number), 0) + 1 FROM frame WHERE roll_id=?", arrayOf(rollId.toString()))
            .use { if (it.moveToFirst()) it.getInt(0) else 1 }
        return db.insertOrThrow("frame", null, ContentValues().apply {
            put("roll_id", rollId); put("number", number)
            put("file", storedOriginal(file)); put("name", name)
            put("raw", if (FilmEngine.isRaw(file.path)) 1 else 0)
            put("width", size[0]); put("height", size[1])
            put("taken", exif?.let(::takenAt) ?: System.currentTimeMillis())
            put("camera", listOfNotNull(exif?.getAttribute(ExifInterface.TAG_MAKE), exif?.getAttribute(ExifInterface.TAG_MODEL))
                .joinToString(" ") { it.trim() }.trim())
            put("lens", exif?.getAttribute(ExifInterface.TAG_LENS_MODEL)?.trim() ?: "")
            put("iso", exif?.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0) ?: 0)
            put("shutter", exif?.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0) ?: 0.0)
            put("aperture", exif?.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0) ?: 0.0)
            put("focal", exif?.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0) ?: 0.0)
            put("metered", metered.toDouble())
            put("look", look.toJson().toString())
            put("revision", Frame.INITIAL_REVISION)
            put("tethered", if (tethered) 1 else 0)
        })
    }

    private fun visibleProject(projectId: Long): Boolean =
        db.rawQuery("SELECT id FROM roll WHERE id=? AND archived=0", arrayOf(projectId.toString()))
            .use { it.moveToFirst() }

    private fun requireVisibleProject(projectId: Long) {
        require(visibleProject(projectId)) { tr(R.string.ui_0916) }
    }

    private fun visibleFrame(frameId: Long): Boolean = db.rawQuery(
        "SELECT frame.id FROM frame JOIN roll ON roll.id=frame.roll_id WHERE frame.id=? AND roll.archived=0",
        arrayOf(frameId.toString()),
    ).use { it.moveToFirst() }

    /** New rows use relative paths; old absolute paths and flat basenames remain readable. */
    private fun storedOriginal(file: File): String = file.relativeTo(originals).invariantSeparatorsPath

    private fun originalFile(path: String): File = File(path).let { if (it.isAbsolute) it else File(originals, path) }

    /** Files referenced by another frame are retained even if an old catalogue shares a path. */
    private fun retainedOriginals(removing: Set<Long>): Set<String> {
        val retained = HashSet<String>()
        db.rawQuery("SELECT id, file FROM frame", null).use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getLong(0) !in removing) {
                    runCatching { originalFile(cursor.getString(1)).canonicalPath }.getOrNull()?.let(retained::add)
                }
            }
        }
        return retained
    }

    private fun deleteOriginal(path: String, retained: Set<String>): Boolean = try {
        val directory = originals.canonicalFile
        val file = originalFile(path).canonicalFile
        when {
            !file.path.startsWith(directory.path + File.separator) -> false
            file.path in retained -> false
            !file.exists() -> true
            !file.isFile -> false
            else -> file.delete()
        }
    } catch (e: Exception) {
        Journal.w(TAG, "could not delete registered original: $path", e)
        false
    }

    private fun removeFrameRecord(id: Long, original: File) {
        thumbnailJobs.remove(id)?.cancel()
        db.beginTransaction()
        try {
            db.delete("edit_version", "frame_id=?", arrayOf(id.toString()))
            db.delete("sync_before", "frame_id=?", arrayOf(id.toString()))
            db.delete("print", "frame_id=?", arrayOf(id.toString()))
            db.delete("frame", "id=?", arrayOf(id.toString()))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        thumbs.listFiles { file -> file.name.startsWith(original.nameWithoutExtension + "_") }?.forEach { it.delete() }
    }

    private fun publish() {
        val frames = HashMap<Long, ArrayList<Frame>>()
        db.rawQuery(
            "SELECT frame.id, roll_id, number, file, frame.name, raw, width, height, taken, camera, lens, iso, shutter, aperture, focal, metered, look, revision, tethered, picked, rating, edited FROM frame JOIN roll ON roll.id=frame.roll_id WHERE roll.archived=0 ORDER BY roll_id, number",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val file = originalFile(c.getString(3))
                val revision = c.getInt(17)
                frames.getOrPut(c.getLong(1)) { ArrayList() } += Frame(
                    id = c.getLong(0), rollId = c.getLong(1), number = c.getInt(2), file = file, name = c.getString(4),
                    raw = c.getInt(5) != 0, width = c.getInt(6), height = c.getInt(7), taken = c.getLong(8),
                    camera = c.getString(9), lens = c.getString(10), iso = c.getInt(11), shutter = c.getDouble(12),
                    aperture = c.getDouble(13), focal = c.getDouble(14), meteredEv = c.getFloat(15),
                    look = Look.fromJson(c.getString(16)),
                    thumb = thumbFile(file, revision), revision = revision, tethered = c.getInt(18) != 0,
                    pick = Pick.entries.firstOrNull { it.code == c.getInt(19) } ?: Pick.None,
                    rating = c.getInt(20).coerceIn(0, 5), edited = c.getInt(21) != 0,
                )
            }
        }
        val rolls = ArrayList<Roll>()
        db.rawQuery("SELECT id, name, created, notes, default_film FROM roll WHERE archived=0 ORDER BY created DESC, id DESC", null).use { c ->
            while (c.moveToNext()) {
                val list = frames[c.getLong(0)] ?: arrayListOf()
                rolls += Roll(c.getLong(0), c.getString(1), c.getLong(2), list, c.getString(3), c.getString(4))
            }
        }
        _rolls.value = rolls
    }

    /** EXIF's "2026:11:11 15:04:05" as local time; null when absent or malformed. */
    private fun takenAt(exif: ExifInterface): Long? {
        val text = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
            ?: return null
        return try {
            SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(text.trim())?.time?.takeIf { it > 0 }
        } catch (e: Exception) {
            null
        }
    }

    private fun displayName(uri: Uri): String? = try {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment
    } catch (e: Exception) {
        uri.lastPathSegment
    }

    private fun extension(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        return if (ext.length in 1..5 && ext.all { it.isLetterOrDigit() }) ".$ext" else ""
    }

    private class Db(context: Context) : SQLiteOpenHelper(context, "library.db", null, 8) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.enableWriteAheadLogging()
        }

        private fun history(db: SQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS edit_version (id INTEGER PRIMARY KEY AUTOINCREMENT,
                frame_id INTEGER NOT NULL, name TEXT NOT NULL, look TEXT NOT NULL)""")
            db.execSQL("CREATE INDEX IF NOT EXISTS versions_by_frame ON edit_version (frame_id,id)")
            db.execSQL("""CREATE TABLE IF NOT EXISTS sync_before (frame_id INTEGER PRIMARY KEY, roll_id INTEGER NOT NULL,
                revision INTEGER NOT NULL, look TEXT NOT NULL, edited INTEGER NOT NULL, matched INTEGER NOT NULL DEFAULT 0)""")
        }

        private fun styles(db: SQLiteDatabase) {
            db.execSQL("""CREATE TABLE IF NOT EXISTS project_style (id INTEGER PRIMARY KEY AUTOINCREMENT,
                roll_id INTEGER NOT NULL, name TEXT NOT NULL, model BLOB NOT NULL, embedding_version TEXT, embedding BLOB)""")
            db.execSQL("CREATE INDEX IF NOT EXISTS styles_by_roll ON project_style (roll_id,id)")
        }

        override fun onCreate(db: SQLiteDatabase) {
            history(db)
            styles(db)
            db.execSQL("CREATE TABLE roll (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, created INTEGER NOT NULL, archived INTEGER NOT NULL DEFAULT 0, notes TEXT NOT NULL DEFAULT '', auto_key TEXT, default_film TEXT)")
            db.execSQL(
                """CREATE TABLE frame (
                    id INTEGER PRIMARY KEY AUTOINCREMENT, roll_id INTEGER NOT NULL, number INTEGER NOT NULL,
                    file TEXT NOT NULL, name TEXT NOT NULL, raw INTEGER NOT NULL,
                    width INTEGER NOT NULL, height INTEGER NOT NULL, taken INTEGER NOT NULL,
                    camera TEXT NOT NULL DEFAULT '', lens TEXT NOT NULL DEFAULT '', iso INTEGER NOT NULL DEFAULT 0,
                    shutter REAL NOT NULL DEFAULT 0, aperture REAL NOT NULL DEFAULT 0, focal REAL NOT NULL DEFAULT 0,
                    metered REAL NOT NULL DEFAULT 0, look TEXT NOT NULL, revision INTEGER NOT NULL DEFAULT 1,
                    tethered INTEGER NOT NULL DEFAULT 0, picked INTEGER NOT NULL DEFAULT 0,
                    rating INTEGER NOT NULL DEFAULT 0, edited INTEGER NOT NULL DEFAULT 0)""",
            )
            db.execSQL("CREATE INDEX frame_roll ON frame (roll_id, number)")
            db.execSQL(
                """CREATE TABLE print (
                    id INTEGER PRIMARY KEY AUTOINCREMENT, frame_id INTEGER NOT NULL, uri TEXT NOT NULL,
                    width INTEGER NOT NULL, height INTEGER NOT NULL, created INTEGER NOT NULL, film TEXT NOT NULL)""",
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 6) history(db)
            if (oldVersion < 7) styles(db)
            // Older sync journals contain ordinary sync operations. Preserve their undo history.
            // Older catalogues create the current history schema above. Existing v6/7 rows are syncs.
            if (oldVersion in 6..7) {
                val missing = db.rawQuery("SELECT * FROM sync_before LIMIT 0", null).use { it.getColumnIndex("matched") < 0 }
                if (missing) db.execSQL("ALTER TABLE sync_before ADD COLUMN matched INTEGER NOT NULL DEFAULT 0")
            }
            if (oldVersion < 2) db.execSQL("ALTER TABLE roll ADD COLUMN archived INTEGER NOT NULL DEFAULT 0")
            if (oldVersion < 3) {
                db.execSQL("ALTER TABLE frame ADD COLUMN picked INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE frame ADD COLUMN tethered INTEGER NOT NULL DEFAULT 0")
            }
            if (oldVersion < 4) {
                db.execSQL("ALTER TABLE roll ADD COLUMN notes TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE roll ADD COLUMN auto_key TEXT")
                // Only continue legacy dates with matching on-disk import folders.
                db.execSQL("""UPDATE roll SET auto_key=name WHERE name GLOB '[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]'
                    AND EXISTS (SELECT 1 FROM frame WHERE frame.roll_id=roll.id AND frame.file LIKE roll.name || '/%')""")
            }
            if (oldVersion < 5) {
                db.execSQL("ALTER TABLE roll ADD COLUMN default_film TEXT")
                // v3/4 upgrades created picked, but fresh installations of those versions did not.
                val columns = db.rawQuery("PRAGMA table_info(frame)", null).use { cursor ->
                    buildSet { while (cursor.moveToNext()) add(cursor.getString(1)) }
                }
                if ("picked" !in columns) db.execSQL("ALTER TABLE frame ADD COLUMN picked INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE frame ADD COLUMN rating INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE frame ADD COLUMN edited INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE frame SET edited=1 WHERE revision>1")
            }
        }
    }

    companion object {
        private const val TAG = "latent-library"
        /** Long edge of saved-photo thumbnails. */
        const val THUMB_EDGE = 640
        /** Long edge of the larger copies the light table shows. */
        const val PROXY_EDGE = 1600

        /** The advance and scan of one frame: the same every time it is printed. */
        fun frameSeed(frame: Frame): Int = (frame.id % 9973L).toInt() + 1
    }
}
