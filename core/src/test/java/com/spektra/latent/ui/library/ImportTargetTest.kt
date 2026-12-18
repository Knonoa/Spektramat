package com.spektra.latent.ui.library

import com.spektra.latent.ui.library.ImportTarget.Origin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportTargetTest {
    private val added = listOf(51L, 52L)

    @Test fun aFinishedImportDoesNotReplaceANewEditOrReopenAClosedTab() {
        val request = ImportTarget(1, Origin.Workbench, 11)
        assertTrue(request.shouldOpen(0, 1, null, 11, added))
        assertFalse(request.shouldOpen(0, 2, null, 11, added))
        assertFalse(request.shouldOpen(0, 1, null, 12, added))
        assertFalse(request.shouldOpen(1, 1, 1, 11, added))
        assertFalse(request.shouldOpen(0, null, 1, 11, added))
    }

    @Test fun anEmptyProjectCanAutoSelectOneOfTheIncomingPhotosDuringABatch() {
        val request = ImportTarget(2, Origin.Workbench)
        assertTrue(request.shouldOpen(0, 2, null, null, added))
        assertTrue(request.shouldOpen(0, 2, null, 52, added))
        assertFalse(request.shouldOpen(0, 2, null, 44, added))
        assertFalse(request.shouldOpen(0, 1, null, null, added))
    }

    @Test fun galleryFollowsItsExplicitDestinationAndProjectImportsStayInTheGrid() {
        val request = ImportTarget(2, Origin.Gallery)
        assertTrue(request.shouldOpen(2, 1, 2, 11, added))
        assertFalse(request.shouldOpen(2, 1, null, 11, added))
        assertFalse(request.shouldOpen(0, 2, 2, 11, added))
        assertTrue(ImportTarget(null, Origin.Gallery).shouldOpen(2, 1, null, 11, added))
        assertFalse(ImportTarget(2, Origin.Project).shouldOpen(1, 1, 2, 11, added))
    }
}
