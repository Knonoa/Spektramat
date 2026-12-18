package com.spektra.latent.ui.library

import com.spektra.latent.data.Frame
import com.spektra.latent.data.SyncPlan
import com.spektra.latent.model.Look
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

/** Null before means the ungraded source. Sync, including smart matching, uses the actual plan. */
internal data class ProofPhoto(val frame: Frame, val before: Look?, val after: Look)

internal class BatchProof private constructor(val photos: List<ProofPhoto>, val sync: Boolean) {
    val groups = maxOf(1, (photos.size - 1 + TARGETS - 1) / TARGETS)

    /** Each page has the same reference and at most seven new targets. */
    fun group(index: Int): List<ProofPhoto> {
        require(index in 0 until groups)
        val start = 1 + index * TARGETS
        return listOf(photos.first()) + photos.subList(start, minOf(start + TARGETS, photos.size))
    }

    companion object {
        private const val TARGETS = 7

        fun selection(projectId: Long, selected: List<Frame>): BatchProof? {
            val photos = selected.filter { it.rollId == projectId }.distinctBy { it.id }
                .map { ProofPhoto(it, null, it.look) }
            return if (photos.isEmpty()) null else BatchProof(photos, sync = false)
        }

        fun sync(plan: SyncPlan): BatchProof? {
            if (plan.changes.isEmpty()) return null
            val source = plan.source
            val reference = ProofPhoto(source, source.look, source.look)
            return BatchProof(listOf(reference) + plan.changes.map { (frame, next) ->
                ProofPhoto(frame, frame.look, next)
            }, sync = true)
        }
    }
}

internal sealed interface ProofResult<out T> {
    class Ready<T>(val value: T) : ProofResult<T>
    enum class Failure : ProofResult<Nothing> { Source, Render, Memory }
}

/** Caller owns the page and its results. Retry removes failed keys only; resume fills holes. */
internal suspend fun <T> runProofGroup(
    photos: List<ProofPhoto>, results: MutableMap<Long, ProofResult<T>>, render: suspend (ProofPhoto) -> T,
) {
    for (photo in photos) {
        currentCoroutineContext().ensureActive()
        val id = photo.frame.id
        if (id in results) continue
        val result = try {
            ProofResult.Ready(render(photo))
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: OutOfMemoryError) {
            ProofResult.Failure.Memory
        } catch (failure: Exception) {
            // Native allocation failures can arrive as an IOException rather than a VM error.
            when {
                failure.message?.contains("out of memory", ignoreCase = true) == true -> ProofResult.Failure.Memory
                failure is IOException -> ProofResult.Failure.Source
                else -> ProofResult.Failure.Render
            }
        }
        // A blocking decode or GL upload may finish after leaving the screen.
        currentCoroutineContext().ensureActive()
        results[id] = result
        if (result == ProofResult.Failure.Memory) break
    }
}
