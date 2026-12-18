package com.spektra.latent.data

import com.spektra.latent.engine.LutTexture
import com.spektra.latent.engine.PhotoModel
import com.spektra.latent.model.CreativeLook
import com.spektra.latent.model.DateBack
import com.spektra.latent.model.Edge
import com.spektra.latent.model.ExposureLayer
import com.spektra.latent.model.Look
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ProjectWorkflowTest {
    private val base = Look(
        exposure = -.75f, temperature = 19f, tint = -7f, lensShading = false, aspect = "3:2", format = "6x6",
        date = DateBack(manual = "2020-06-10"), edge = Edge(frameNumber = 42),
        creative = CreativeLook(baseWeight = 55f, layers = listOf(ExposureLayer("local", "A"))),
    )
    private val source = Look(
        film = "custom:amber", paper = "neutral", lutIntensity = 47f, printExposure = .2f,
        model = PhotoModel(densityCurveGamma = 1.2f), grain = 120f, lutTexture = LutTexture(true, 35f, 60f, 15f),
        vignette = -35f, gradingBalance = 4f, contrast = 15f, shadows = 10f, saturation = 9f,
        exposure = 1f, temperature = -20f, tint = 5f,
        date = DateBack(on = true, manual = "1998-11-11"), edge = Edge(on = true, frameNumber = 1),
        creative = CreativeLook(softFocus = 20f, flare = 1f, glow = 15f, layers = listOf(ExposureLayer("ref", "B"))),
    )

    private fun frame(id: Long, look: Look = base): Frame {
        val file = File("$id.jpg")
        return Frame(id, 7L, 1, file, file.name, false, 120, 80, 0L, "", "", 0, 0.0, 0.0, 0.0, 0f, look, file, 1)
    }

    @Test fun missingSyncGroupsAreActionableAndRespectConsent() {
        val ref = frame(1, base.copy(date = DateBack(on = true, withData = true, opacity = 65f)))
        val target = frame(2)
        val inputs = listOf(ref, target, target, frame(3, source).copy(pick = Pick.Reject))
        val plain = SyncPlan(ref, inputs, SyncPart.defaults, false)
        assertEquals(1, plain.eligibleCount)
        assertTrue(plain.changes.isEmpty())
        assertEquals(setOf(SyncPart.Border), plain.otherDifferences)
        val approved = SyncPlan(ref, inputs, SyncPart.defaults + plain.otherDifferences, false)
        assertEquals(target to base.copy(date = ref.look.date.copy(manual = base.date.manual)), approved.changes.single())
        val protected = SyncPlan(ref, listOf(target.copy(edited = true)), SyncPart.defaults, false)
        assertEquals(0, protected.eligibleCount)
        assertEquals(1, protected.protected)
        assertTrue(protected.otherDifferences.isEmpty())
        assertTrue(SyncPlan(ref, listOf(target), SyncPart.defaults, true, textureOnly = true).otherDifferences.isEmpty())
    }

    @Test fun defaultSyncKeepsSceneCorrectionsAndPrivateData() {
        assertEquals(base.copy(
            film = source.film, paper = source.paper, lutIntensity = 47f, printExposure = .2f,
            model = source.model, grain = 120f, lutTexture = source.lutTexture, vignette = -35f, gradingBalance = 4f,
            contrast = 15f, shadows = 10f, saturation = 9f,
        ), base.syncedFrom(source, SyncPart.defaults))
    }

    @Test fun exposureAndWhiteBalanceAreIndependentOptIns() {
        assertEquals(base.copy(exposure = 1f), base.syncedFrom(source, setOf(SyncPart.Exposure)))
        assertEquals(base.copy(temperature = -20f, tint = 5f), base.syncedFrom(source, setOf(SyncPart.Balance)))
        assertEquals(base, base.syncedFrom(source, emptySet()))
    }

    @Test fun allGroupsStillKeepFramingOriginalsAndPerPhotoData() {
        val expected = source.copy(
            aspect = base.aspect, format = base.format, lensShading = base.lensShading,
            date = source.date.copy(manual = base.date.manual), edge = source.edge.copy(frameNumber = 42),
            creative = source.creative.copy(layers = base.creative.layers, baseWeight = base.creative.baseWeight),
        )
        assertEquals(expected, base.syncedFrom(source, SyncPart.entries.toSet()))
    }

    @Test fun eachGroupAffectsOnlyItsOwnControls() {
        fun only(part: SyncPart) = base.syncedFrom(source, setOf(part))
        assertEquals(base.copy(film = source.film, paper = source.paper, printExposure = .2f, lutIntensity = 47f,
            model = source.model, grain = 120f, lutTexture = source.lutTexture), only(SyncPart.Film))
        assertEquals(base.copy(vignette = -35f, gradingBalance = 4f), only(SyncPart.Finish))
        assertEquals(base.copy(contrast = 15f, shadows = 10f, saturation = 9f), only(SyncPart.Tone))
        assertEquals(base.copy(edge = base.edge.copy(on = true), date = base.date.copy(on = true)), only(SyncPart.Border))
        assertEquals(base.copy(creative = base.creative.copy(softFocus = 20f, flare = 1f, glow = 15f)), only(SyncPart.Optics))
    }

    @Test fun textureOnlyChangeCanDisableALutAndKeepTheEditedAmounts() {
        val original = base.copy(film = "lut:sepia", lutTexture = LutTexture(enabled = true))
        val next = original.copy(lutTexture = LutTexture(enabled = false, grain = 17f, paper = 0f))
        val ref = frame(1, next)
        val dest = frame(2, original)
        val targets = listOf(dest, frame(3, next))
        assertTrue(SyncPlan(ref, targets, SyncPart.defaults - SyncPart.Film, false).changes.isEmpty())
        assertEquals(listOf(dest to next), SyncPlan(ref, targets, SyncPart.defaults, false).changes)
    }

    @Test fun planNeverTouchesReferenceDuplicatesRejectedUnchangedOrOtherProjects() {
        val ref = frame(1, source)
        val normal = frame(2)
        val edited = frame(3).copy(edited = true)
        val inputs = listOf(ref, normal, edited, frame(4).copy(pick = Pick.Reject, edited = true), normal,
            frame(5).copy(rollId = 6), frame(6, source.copy(exposure = 3f)))
        val safe = SyncPlan(ref, inputs, SyncPart.defaults, false)
        assertEquals(1, safe.protected)
        assertEquals(1, safe.rejected)
        assertEquals(listOf(normal), safe.changes.map { it.first })
        assertEquals(listOf(normal, edited), SyncPlan(ref, inputs, SyncPart.defaults, true).changes.map { it.first })
        assertTrue(SyncPlan(ref, inputs, emptySet(), true).changes.isEmpty())
    }

    @Test fun textureOnlyKeepsPerPhotoTablesStrengthAndMeteredCorrections() {
        val ref = frame(1, source.copy(film = "lut:source"))
        val dest = frame(2, base.copy(film = "lut:individual", lutIntensity = 83f))
        val edited = dest.copy(id = 3, edited = true)
        val targets = listOf(ref, dest, dest, edited, frame(4), dest.copy(id = 5, pick = Pick.Reject),
            dest.copy(id = 6, rollId = 9), dest.copy(id = 7, look = dest.look.copy(lutTexture = source.lutTexture)))
        val readings = mapOf(1L to SceneMeter(.3f, .8f, .4f, .3f), 2L to SceneMeter(.1f, .6f, .1f, .1f))
        val plan = SyncPlan(ref, targets, SyncPart.entries.toSet(), false, readings, textureOnly = true)
        val expected = dest.look.copy(lutTexture = source.lutTexture)
        assertEquals(listOf(dest to expected), plan.changes)
        assertEquals(1, plan.rejected)
        assertEquals(1, plan.protected)
        assertEquals(listOf(dest to expected, edited to expected),
            SyncPlan(ref, targets, emptySet(), true, textureOnly = true).changes)
        assertTrue(SyncPlan(frame(1), targets, SyncPart.defaults, true, textureOnly = true).changes.isEmpty())
        val disabled = ref.copy(look = ref.look.copy(lutTexture = source.lutTexture.copy(enabled = false)))
        assertEquals(dest.look.copy(lutTexture = disabled.look.lutTexture),
            SyncPlan(disabled, listOf(dest), emptySet(), true, textureOnly = true).changes.single().second)
    }

    @Test fun ratedFilterExcludesHighRatedRejectsAndIgnoresEditStatus() {
        val rated = frame(1).copy(rating = 4, pick = Pick.Keep, edited = true)
        val rejected = frame(2).copy(rating = 5, pick = Pick.Reject)
        assertEquals(listOf(PhotoFilter.All, PhotoFilter.Picks, PhotoFilter.Rated, PhotoFilter.Edited),
            PhotoFilter.entries.filter { it.accepts(rated) })
        assertEquals(listOf(PhotoFilter.All, PhotoFilter.Untouched, PhotoFilter.Rejected),
            PhotoFilter.entries.filter { it.accepts(rejected) })
        assertFalse(PhotoFilter.Rated.accepts(rated.copy(rating = 3)))
        assertTrue(PhotoFilter.Rated.accepts(frame(3).copy(rating = 5)))
    }
}
