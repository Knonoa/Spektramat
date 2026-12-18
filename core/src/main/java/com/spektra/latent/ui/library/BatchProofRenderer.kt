package com.spektra.latent.ui.library

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.spektra.latent.data.CreativeSource
import com.spektra.latent.data.PhotoLutCache
import com.spektra.latent.data.PhotoProxyStore
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.LinearImage
import com.spektra.latent.data.Library
import com.spektra.latent.model.Shooting
import com.spektra.latent.gl.PhotoPreviewRenderer
import com.spektra.latent.model.Look
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

internal class ProofPlates(val before: ImageBitmap, val after: ImageBitmap, val embedded: Boolean)

// One page of paired ARGB previews is at most 12.25 MiB. No full-size proof or print jobs.
private const val EDGE = 448
private val batchGate = Mutex()

/** Wait for any previous page's blocking render to drain, without cancelling anyone else's work. */
internal suspend fun renderProofGroup(
    context: Context, photos: List<ProofPhoto>, results: MutableMap<Long, ProofResult<ProofPlates>>,
) = batchGate.withLock {
    val app = context.applicationContext
    val renderer = PhotoPreviewRenderer(app)
    val creative = CreativeSource(app)
    var upload = 0
    try {
        runProofGroup(photos, results) { photo ->
            var before: Bitmap? = null
            var after: Bitmap? = null
            try {
                val plates = withContext(Dispatchers.Default) {
                    val look = photo.after
                    // SyncPlan retains each destination's crop and lens correction.
                    PhotoProxyStore.get(app).acquire(photo.frame, look.aspect, look.lensShading, EDGE).use { source ->
                        val prior = photo.before
                        val compareTexture = (look.lutTexture.enabled && look.lut) ||
                            (prior != null && prior.lutTexture.enabled && prior.lut)
                        // The fast preview cube is pointwise. Use the image pipeline
                        // on both sides if an edge or imprint can change the composition.
                        val imprint = look.edge.on || look.date.on || prior?.edge?.on == true || prior?.date?.on == true
                        val shooting = if (imprint) Shooting.of(photo.frame) else null
                        suspend fun grade(input: LinearImage, identity: String, recipe: Look): Bitmap {
                            currentCoroutineContext().ensureActive()
                            return try {
                                // Compare like for like, including a stock's original grain on the off side.
                                if (imprint || (compareTexture && recipe.lut)) {
                                    val order = recipe.photoOrder(photo.frame.printSeed, shooting, Library.frameSeed(photo.frame), photo.frame.number)
                                    return FilmEngine.develop(input, recipe.photoGrade(), order, recipe.finish(),
                                        recipe.finishTable(), lane = FilmEngine.THUMB)
                                }
                                val cube = PhotoLutCache.get(app, recipe.photoOrder(0L), PhotoLutCache.SAMPLE_SIZE, interactive = false)
                                currentCoroutineContext().ensureActive()
                                renderer.render(input, identity, recipe, cube, adjustmentsOnly = false, maxEdge = EDGE)
                            } catch (failure: IOException) {
                                // A LUT / sampler failure is not an unreadable photograph.
                                throw IllegalStateException(failure)
                            }
                        }

                        currentCoroutineContext().ensureActive()
                        if (prior == null) {
                            before = FilmEngine.display(source)
                        } else if (prior.creative != look.creative) {
                            val old = if (prior.creative.active) creative.apply(source, prior, EDGE) else null
                            try { before = grade(old ?: source, (++upload).toString(), prior) }
                            finally { old?.close() }
                        }
                        currentCoroutineContext().ensureActive()
                        val layer = if (look.creative.active) creative.apply(source, look, EDGE) else null
                        try {
                            // One texture upload for two grades of the same linear composition.
                            val input = layer ?: source
                            val identity = (++upload).toString()
                            after = grade(input, identity, look)
                            if (before == null && prior != null) {
                                before = if (prior == look) after else grade(input, identity, prior)
                            }
                        } finally { layer?.close() }
                        currentCoroutineContext().ensureActive()
                        ProofPlates(checkNotNull(before).asImageBitmap(), checkNotNull(after).asImageBitmap(), source.previewOnly)
                    }
                }
                currentCoroutineContext().ensureActive()
                // Published bitmaps belong to Compose, including during the last draw of an old page.
                before = null
                after = null
                plates
            } finally {
                if (before !== after) before?.recycle()
                after?.recycle()
            }
        }
    } finally { renderer.release() }
}
