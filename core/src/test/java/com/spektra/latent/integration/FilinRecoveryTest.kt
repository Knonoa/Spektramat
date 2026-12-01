package com.spektra.latent.integration

import com.spektra.latent.agent.AgentCheckpoint
import org.junit.Assert.*
import org.junit.Test

class FilinRecoveryTest {
    private val work = FilinWork("run", "Print", AgentCheckpoint("[]", 1, 1))
    private val record = FilinRecord(work = work, view = FilinView(phase = FilinPhase.Thinking,
        steps = listOf(FilinStep(1, "Print", true))))

    @Test fun completedToolBatchCanResumeWithItsOriginalProgress() {
        val restored = record.afterProcessLoss()
        assertEquals(FilinPhase.ResumeAvailable, restored.view.phase)
        assertEquals(work, restored.work)
        assertEquals(record.view.steps, restored.view.steps)
    }

    @Test fun unacknowledgedBatchIsNeverReplayed() {
        val restored = record.copy(work = work.copy(pendingEffects = true)).afterProcessLoss()
        assertEquals(FilinPhase.Interrupted, restored.view.phase)
        assertNull(restored.work)
        assertEquals(record.view.steps, restored.view.steps)
    }

    @Test fun finishedOrStoppedTurnCannotBeResurrected() {
        for (phase in listOf(FilinPhase.Done, FilinPhase.Stopped)) {
            val terminal = record.finish(phase, "terminal")
            assertNull(terminal.work)
            assertEquals(terminal, terminal.afterProcessLoss())
        }
    }
}
