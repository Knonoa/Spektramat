package com.spektra.latent.data

import com.spektra.latent.model.Look
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class ProjectStyleBatchTest {
    private fun frame(id: Long): Frame {
        val file = File("$id.png")
        return Frame(id, 7L, id.toInt(), file, file.name, false, 32, 24, 0L, "", "", 0, 0.0, 0.0, 0.0,
            0f, Look(), file, 1)
    }

    private val first = frame(1)
    private val second = frame(2).copy(revision = 3, edited = true, look = Look(contrast = 5f))
    private val project = Roll(7L, "A", 0L, listOf(first, second))
    private val cool = Look(temperature = -10f)
    private val warm = Look(temperature = 15f)

    @Test fun independentTargetsUseCurrentUndoValuesAndSkipUnchangedLooks() {
        val copy = second.copy(look = Look(), edited = false)
        val applied = project.verifiedSyncChanges(listOf(copy to warm, first to cool))
        assertEquals(listOf(second to warm, first to cool), applied)
        assertSame(second, applied.first().first)
        assertEquals(listOf(first to cool), project.verifiedSyncChanges(listOf(copy to second.look, first to cool)))
        assertTrue(project.verifiedSyncChanges(listOf(first to first.look)).isEmpty())
        assertTrue(project.verifiedSyncChanges(emptyList()).isEmpty())
    }

    @Test fun oneInvalidTargetRejectsTheEntireBatchEvenForUnchangedOrDuplicateIds() {
        val valid = first to cool
        for (invalid in listOf(first, frame(3), second.copy(rollId = 8), second.copy(revision = 2),
            second.copy(pick = Pick.Reject))) {
            assertTrue(project.verifiedSyncChanges(listOf(valid, invalid to warm)).isEmpty())
        }
        assertTrue(project.verifiedSyncChanges(listOf(first to first.look, valid)).isEmpty())
        for (current in listOf(second.copy(pick = Pick.Reject), second.copy(rollId = 8), second.copy(revision = 4))) {
            val now = project.copy(frames = listOf(first, current))
            assertTrue(now.verifiedSyncChanges(listOf(valid, second to second.look)).isEmpty())
        }
    }

    @Test fun syncStillChecksSourceButMatchesNeedNoSource() {
        val changes = listOf(first to warm)
        assertEquals(changes, project.verifiedSyncChanges(changes, second))
        for (source in listOf(second.copy(revision = 2), second.copy(rollId = 8), frame(3), first)) {
            assertTrue(project.verifiedSyncChanges(changes, source).isEmpty())
        }
        assertEquals(changes, project.copy(frames = listOf(first)).verifiedSyncChanges(changes))
    }
}
