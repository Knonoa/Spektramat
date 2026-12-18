package com.spektra.latent.data

import com.spektra.latent.model.Look
import java.nio.FloatBuffer
import kotlin.math.exp
import org.junit.Assert.*
import org.junit.Test

class SmartSyncTest {
    private fun flat(r: Float, g: Float = r, b: Float = r) = SceneMeter.measure(
        FloatBuffer.wrap(FloatArray(900) { when(it%3) { 0 -> r; 1 -> g; else -> b } }))
    private fun match(ref: SceneMeter, source: Look = Look()) = SmartMatch(source,ref) { t,m ->
        floatArrayOf(exp(.005f*t),exp(-.005f*m),exp(-.005f*t))
    }

    @Test fun clippedAndBrokenPixelsAreNotEvidence() {
        assertNull(flat(0f)); assertNull(flat(Float.NaN)); assertNull(flat(1f)); assertNull(flat(-1f))
        assertNull(flat(.8f,.02f,.02f)!!.warm)
    }

    @Test fun boundedMatchingLeavesSomeSceneContrastAndProtectsHighlights() {
        val ref = flat(.2f)!!
        val m = match(ref)
        assertEquals(.65f,m.apply(Look(),flat(.1f)!!).exposure,.001f)
        assertEquals(.85f,m.apply(Look(),flat(.02f)!!).exposure,.001f)
        assertEquals(0f,m.apply(Look(),flat(.1f)!!.copy(high=.9f)).exposure,0f)
        assertEquals(-.85f,m.apply(Look(),flat(.8f)!!).exposure,.001f)
    }

    @Test fun warmCastIsCooledAndLowConfidenceRetainsTargetBalance() {
        val m = match(flat(.25f)!!)
        val look = Look(temperature = 36f, tint = -38f, contrast = 48f)
        val fixed = m.apply(look,flat(.3f,.25f,.22f)!!)
        assertTrue(fixed.temperature in -18f..-1f)
        val vivid = m.apply(look,flat(.8f,.02f,.02f)!!)
        assertEquals(look,vivid.copy(exposure=look.exposure))
    }
}
