package com.spektra.latent.ui.darkroom

import com.spektra.latent.data.DetailProof
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PixelWindowTest {
    @Test fun centresSmallPrintsWithoutEnlargementAndClampsLargeOnes() {
        val small = PixelWindow(41, 70, 100, 149, 1, ProofFocus(.1f, .9f))
        assertEquals(29, small.left); assertEquals(39, small.top)
        assertEquals(0f, small.x0, 0f); assertEquals(1f, small.y1, 0f)
        assertEquals(ProofFocus(), small.pan(50f, 900f))
        val zoom = PixelWindow(41, 70, 100, 149, 2, ProofFocus())
        assertEquals(9, zoom.left); assertEquals(4, zoom.top)
        val edge = PixelWindow(1000, 1200, 400, 800, 2, ProofFocus(1f, 0f))
        assertEquals(-1600, edge.left); assertEquals(0, edge.top)
        // If the original focus was at the extreme edge, dragging back must respond immediately.
        val back = PixelWindow(1000, 1200, 400, 800, 2, edge.pan(7f, -17f))
        assertEquals(-1593, back.left); assertEquals(-17, back.top)
    }

    @Test fun fittedPreviewAndRotatedCroppedGateMapToFinishedCoordinates() {
        val focus = ProofFocus.fromPreview(800f, 400f, 160f, -100f)
        assertEquals(.3f, focus.x, 1e-6f); assertEquals(.75f, focus.y, 1e-6f)
        assertEquals(ProofFocus(), ProofFocus.fromPreview(0f, 400f, 160f, Float.NaN))
        val gate = floatArrayOf(.1f,.25f,.9f,.75f, .9f,.2f, .9f,.8f, .1f,.8f, .1f,.2f)
        assertSame(focus, focus.inPrint(gate))
        val mapped = focus.copy(source = true).inPrint(gate)
        assertEquals(.1f, mapped.x, 1e-5f); assertEquals(.35f, mapped.y, 1e-5f)
        assertFalse(mapped.source)
        assertEquals(ProofFocus(.9f,.2f), ProofFocus(0f, 0f, true).inPrint(gate))
    }

    @Test fun navigationWindowStaysWithinImageOnBothAxes() {
        val random = Random(1047)
        repeat(1800) {
            val w = random.nextInt(1, 32001); val h = random.nextInt(1, 32001)
            val vw = random.nextInt(1, 4096); val vh = random.nextInt(1, 4096)
            val z = random.nextInt(1, 3)
            val focus = ProofFocus.fromPreview(w.toFloat(), h.toFloat(), random.nextInt(-w,w).toFloat(), random.nextInt(-h,h).toFloat())
            val view = PixelWindow(w,h,vw,vh,z,focus)
            assertTrue(view.x0 in 0f..view.x1 && view.x1 <= 1f)
            assertTrue(view.y0 in 0f..view.y1 && view.y1 <= 1f)
            assertEquals(minOf(1f, vw.toFloat() / (w * z)), view.x1 - view.x0, 1e-6f)
            assertEquals(minOf(1f, vh.toFloat() / (h * z)), view.y1 - view.y0, 1e-6f)
        }
    }

    @Test fun estimateAccountsForUncroppedDecodeCreativeLayerAndOversizedRebate() {
        val px = 1_000_000L
        val budget = DetailProof.estimate(px,px,px,0,false)
        assertTrue(DetailProof.estimate(30*px,px,px,0,false) > budget)
        assertTrue(DetailProof.estimate(px,px,px,18*px,true) > budget)
        assertTrue(DetailProof.estimate(px,px,3*px,0,false) > budget)
        for (invalid in listOf(-1L,0L,129*px,Long.MAX_VALUE)) {
            assertEquals(Long.MAX_VALUE, DetailProof.estimate(invalid,px,px,0,false))
        }
        assertEquals(Long.MAX_VALUE, DetailProof.estimate(px,px,px,Long.MAX_VALUE,true))
    }
}
