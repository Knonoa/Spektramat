package com.spektra.latent.data

import android.content.Context
import android.graphics.Bitmap
import com.spektra.latent.engine.ReferenceMatch
import com.spektra.latent.engine.ReferenceModel
import com.spektra.latent.model.Look
import kotlinx.coroutines.*

/** Auto avoids suppressing sunsets or warm walls on images without usable cheek samples. */
internal enum class SkinGuard { Auto, On, Off }

/** Both the editor and project batches fit the corrected pre-LUT source. Never fit
 * the displayed film or bake the user's finishing controls into the new table. */
internal object MatchPipeline {
    class Unavailable : Exception()
    class Result(val match: ReferenceMatch, val face: Boolean)

    suspend fun available(context: Context): Boolean = withContext(Dispatchers.IO) {
        CanonMatch.isAvailable(context)
    }

    suspend fun encode(context: Context, samples: List<Bitmap>): FloatArray =
        CanonMatch.embedding(context, samples) ?: throw Unavailable()

    suspend fun fit(context: Context, input: Bitmap, model: ReferenceModel, protect: SkinGuard,
                    embedding: FloatArray?): Result? = withContext(Dispatchers.Default) {
        val anchors = if (protect != SkinGuard.Off) PortraitSamples.detect(input) else intArrayOf()
        ensureActive()
        val seed = embedding?.let { vector ->
            val pair = CanonMatch.predict(context, input, vector) ?: throw Unavailable()
            pair.canonicalizer to pair.restyler
        }
        ensureActive()
        val guarded = protect == SkinGuard.On || anchors.isNotEmpty()
        ReferenceMatch.fit(input, model, guarded, seed, anchors)?.let { Result(it, anchors.isNotEmpty()) }
    }
}

/** Freeze the selection before analysis. Capping drafts bounds both working memory
 * and the number of distinct 33³ files an accidental selection could create. */
internal class StyleSelection(val rollId: Long, selected: List<Frame>) {
    private val snapshot = selected.filter { it.rollId == rollId }.distinctBy { it.id }
    val rejected = snapshot.count { it.pick == Pick.Reject }
    val edited = snapshot.count { it.edited && it.pick != Pick.Reject }
    fun targets(includeEdited: Boolean) = snapshot.filter { it.pick != Pick.Reject && (includeEdited || !it.edited) }

    companion object { const val LIMIT = 24 }

    suspend fun analyze(context: Context, style: ProjectStyle, includeEdited: Boolean, protect: SkinGuard, ai: Boolean,
                        progress: (Int) -> Unit): StyleBatch {
        val frames = targets(includeEdited)
        require(style.rollId == rollId && frames.size in 1..LIMIT && !style.model.paired)
        val embedding = if (ai) requireNotNull(style.embedding) else null
        val app = context.applicationContext
        val creative = CreativeSource(app)
        val plates = mutableListOf<StylePlate>()
        var failed = 0
        for ((index, frame) in frames.withIndex()) {
            currentCoroutineContext().ensureActive()
            progress(index+1)
            try {
                val plate = withContext(Dispatchers.Default) {
                    val l = frame.look
                    val edge = ReferenceMatch.EDGE
                    PhotoProxyStore.get(app).acquire(frame, l.aspect, l.lensShading, edge).use { source ->
                        val layer = if (l.creative.active) creative.apply(source, l, edge) else null
                        try {
                            val corrected = layer ?: source
                            val neutral = Look()
                            val input = ReferenceMatch.proof(corrected, l.photoGrade(), l.exposure, neutral.finish(), neutral.finishTable())
                            val fit = try { MatchPipeline.fit(app, input, style.model, protect, embedding) }
                                      finally { input.recycle() }
                            if (fit == null) return@withContext null
                            val match = fit.match
                            if (l.film == match.contentId() && l.lutIntensity == match.recommendedStrength) return@withContext null
                            ensureActive()
                            // Preview the precise unpublished tables we will persist, not a second fit.
                            corrected.scaled(280).use { small ->
                                val before = ReferenceMatch.proof(small, l.photoGrade(), l.exposure, l.finish(), l.finishTable())
                                val after = ReferenceMatch.proof(small, l.photoGrade(), l.exposure, l.finish(), l.finishTable(),
                                    match, match.recommendedStrength / 100f)
                                StylePlate(frame, match, before, after)
                            }
                        } finally { layer?.close() }
                    }
                }
                if (plate != null) plates += plate
            } catch (e: CancellationException) { throw e }
            catch (e: MatchPipeline.Unavailable) { throw e }
            catch (_: Exception) { failed++ }
        }
        return StyleBatch(style, plates, failed, frames.size - plates.size - failed)
    }
}

internal class StylePlate(val frame: Frame, val match: ReferenceMatch, val before: Bitmap, val after: Bitmap)

internal class StyleBatch(val style: ProjectStyle, val plates: List<StylePlate>, val failed: Int, val skipped: Int) {
    suspend fun apply(library: Library, excluded: Set<Long> = emptySet()): Int = withContext(Dispatchers.IO) {
        val approved = plates.filterNot { it.frame.id in excluded }
        if (approved.isEmpty() || !library.hasProjectStyle(style.rollId, style.id)) return@withContext 0
        // Reject a stale batch before writing assets. Library checks revisions again under the catalogue lock.
        if (approved.any { plate ->
            val now = library.frame(plate.frame.id)
            now == null || now.rollId != style.rollId || now.revision != plate.frame.revision || now.pick == Pick.Reject
        }) return@withContext 0
        val changes = approved.map { plate ->
            ensureActive()
            val frame = plate.frame
            val stock = plate.match.saveForBatch("${style.name.take(29)} · ${frame.number}")
            frame to frame.look.withReviewedLut(stock.id, plate.match.recommendedStrength)
        }
        library.applyMatchedStyles(style.rollId, changes, style.id)
    }
}
