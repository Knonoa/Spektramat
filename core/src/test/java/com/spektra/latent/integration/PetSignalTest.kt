package com.spektra.latent.integration

import org.junit.Assert.*
import org.junit.Test

class PetSignalTest {
    @Test fun confirmationAlwaysTakesPriorityOverProcessing() {
        assertEquals(PetSignal.Question, petSignal(FilinPhase.Thinking, true, true))
        for (phase in listOf(FilinPhase.ApprovalNeeded, FilinPhase.ForegroundNeeded, FilinPhase.ResumeAvailable))
            assertEquals(PetSignal.Question, petSignal(phase, true, false))
    }
    @Test fun activeTasksAnimateAndTerminalTasksKeepTheirNotice() {
        for (phase in listOf(FilinPhase.Starting, FilinPhase.Thinking, FilinPhase.RunningTool, FilinPhase.Stopping))
            assertEquals(PetSignal.Processing, petSignal(phase, true, false))
        for (phase in listOf(FilinPhase.Done, FilinPhase.Failed, FilinPhase.Interrupted, FilinPhase.Stopped))
            assertEquals(PetSignal.Finished, petSignal(phase, true, false))
        assertEquals(PetSignal.None, petSignal(FilinPhase.Idle, false, false))
        assertEquals(PetSignal.None, petSignal(FilinPhase.Failed, false, false))
    }
    @Test fun readingFinishedReplyClearsNoticeButDoesNotAcknowledgeConfirmation() {
        assertEquals(PetSignal.None, petSignal(FilinPhase.Done, true, false, unread = false))
        assertEquals(PetSignal.Question, petSignal(FilinPhase.ApprovalNeeded, true, true, unread = false))
        assertEquals(PetSignal.Processing, petSignal(FilinPhase.RunningTool, true, false, unread = false))
        assertEquals(PetSignal.None, petSignal(FilinPhase.Idle, true, false, unread = false))
    }
    @Test fun historySummariesUseUserTitleAndReplyToken() {
        val original = FilinRecord(session = "example", view = FilinView(lines = listOf(FilinLine(true, "给照片调色\n更多说明"), FilinLine(false, "完成"))))
        val item = original.conversation(123L)
        assertEquals("给照片调色 更多说明", item.title)
        assertEquals("example", item.id)
        assertEquals(123L, item.updated)
        assertNotEquals("", item.readToken)
        assertNotEquals(item.readToken, original.copy(view = original.view.copy(lines = original.view.lines + FilinLine(false, "新回复"))).conversation(123).readToken)
    }
    @Test fun conversationKeepsFirstUserMessageAfterOldLinesAreTrimmed() {
        val first = "给照片调色，保留自然肤色".repeat(8)
        val original = FilinRecord(view = FilinView(lines = listOf(FilinLine(true, first))))
        val trimmed = original.copy(view = FilinView(lines = listOf(FilinLine(true, "后续问题"), FilinLine(false, "完成"))))
        assertEquals(first, trimmed.conversation(1).title)
        assertEquals("新对话", FilinRecord().conversation(1).title)
    }
}
