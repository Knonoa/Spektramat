package com.spektra.latent.ui.library

import com.spektra.latent.data.Frame
import com.spektra.latent.data.Pick
import com.spektra.latent.data.SyncPart
import com.spektra.latent.data.SyncPlan
import com.spektra.latent.model.Look
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException

class BatchProofTest {
    private fun frame(id: Int): Frame {
        val file = File("$id.jpg")
        return Frame(id.toLong(), 7L, id, file, file.name, false, 120, 80, 0L, "", "", 0, 0.0, 0.0, 0.0,
            0f, Look(exposure = id / 10f), file, 1)
    }

    @Test fun selectionIsFrozenOrderedAndLimitedToOneProject() {
        val ref = frame(3).copy(pick = Pick.Reject)
        val selection = mutableListOf(ref, frame(2).copy(rollId = 8), frame(1), frame(3))
        val proof = BatchProof.selection(7, selection)!!
        selection.clear()
        assertFalse(proof.sync)
        assertEquals(listOf(ref, frame(1)), proof.photos.map { it.frame })
        assertTrue(proof.photos.all { it.before == null && it.after === it.frame.look })
        assertNull(BatchProof.selection(8, listOf(ref)))
        assertNull(BatchProof.selection(7, emptyList()))
    }

    @Test fun pagesPinOneReferenceAndNeverRepeatOrSkipTargets() {
        for (size in listOf(1, 2, 8, 9, 15, 16, 300)) {
            val frames = (1..size).map(::frame)
            val proof = BatchProof.selection(7, frames)!!
            val pages = (0 until proof.groups).map(proof::group)
            assertTrue(pages.all { it.size <= 8 && it.first().frame === frames.first() })
            assertTrue(size == 1 || pages.all { it.size >= 2 })
            assertEquals(frames.drop(1), pages.flatMap { it.drop(1) }.map { it.frame })
        }
    }

    @Test fun syncShowsOnlyActualChangesWithoutRecomputingTheRecipe() {
        val ref = frame(5)
        val dest = frame(2)
        val selection = listOf(dest, frame(1).copy(edited = true), frame(3).copy(pick = Pick.Reject), ref,
            frame(6).copy(rollId = 8), dest, frame(7).copy(look = ref.look))
        val plan = SyncPlan(ref, selection, setOf(SyncPart.Exposure), false)
        val proof = BatchProof.sync(plan)!!
        assertTrue(proof.sync)
        assertEquals(listOf(ref, dest), proof.photos.map { it.frame })
        assertSame(ref.look, proof.photos.first().before)
        assertSame(ref.look, proof.photos.first().after)
        assertSame(dest.look, proof.photos.last().before)
        assertSame(plan.changes.single().second, proof.photos.last().after)
        assertEquals(.2f, dest.look.exposure, 0f)
        assertNull(BatchProof.sync(SyncPlan(ref, selection, emptySet(), true)))
    }

    private val photos = BatchProof.selection(7, (1..4).map(::frame))!!.group(0)

    @Test fun failuresAreIsolatedAndRetrySkipsEveryRetainedResult() = runBlocking {
        val results = mutableMapOf<Long, ProofResult<Long>>()
        val calls = mutableListOf<Long>()
        runProofGroup(photos, results) { photo ->
            val id = photo.frame.id
            calls.add(id)
            when (id) {
                2L -> throw IOException()
                3L -> error("render")
                else -> id
            }
        }
        assertEquals(listOf(1L, 2L, 3L, 4L), calls)
        assertEquals(ProofResult.Failure.Source, results[2L])
        assertEquals(ProofResult.Failure.Render, results[3L])
        val original = results[1L]
        results.remove(2L)
        runProofGroup(photos, results) { calls.add(it.frame.id); it.frame.id }
        assertEquals(listOf(1L, 2L, 3L, 4L, 2L), calls)
        assertSame(original, results[1L])
        assertEquals(ProofResult.Failure.Render, results[3L])
    }

    @Test fun cancellationDropsLateResultAndResumeDoesNotRedoCompletedFrames() = runBlocking {
        val results = mutableMapOf<Long, ProofResult<Long>>()
        val calls = mutableListOf<Long>()
        val job = launch {
            runProofGroup(photos, results) { photo ->
                val id = photo.frame.id
                calls.add(id)
                if (id == 2L) currentCoroutineContext().cancel()
                id
            }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(setOf(1L), results.keys)
        runProofGroup(photos, results) { calls.add(it.frame.id); it.frame.id }
        assertEquals(listOf(1L, 2L, 2L, 3L, 4L), calls)
        assertTrue(results.values.all { it is ProofResult.Ready })
    }

    @Test fun nativeMemoryErrorAlsoStopsBeforeLoadingTheNextSource() = runBlocking {
        val results = mutableMapOf<Long, ProofResult<Long>>()
        runProofGroup(photos, results) { throw IOException("Out of memory during decode") }
        assertEquals(setOf(1L), results.keys)
        assertEquals(ProofResult.Failure.Memory, results[1L])
    }

    @Test fun memoryFailureStopsThePageUntilExplicitRetry() = runBlocking {
        val results = mutableMapOf<Long, ProofResult<Long>>()
        runProofGroup(photos, results) { throw OutOfMemoryError() }
        assertEquals(setOf(1L), results.keys)
        assertEquals(ProofResult.Failure.Memory, results[1L])
        results.remove(1L)
        runProofGroup(photos, results) { it.frame.id }
        assertEquals(4, results.size)
    }
}
