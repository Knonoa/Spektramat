package com.spektra.latent.engine

import com.spektra.latent.model.Look
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LutTextureTest {
    // The two engine methods are internal. Ignore the build variant suffix Kotlin adds on the JVM.
    private fun PrintOrder.block(name: String): FloatArray = PrintOrder::class.java.declaredMethods.single {
        it.name.substringBefore('$') == name && it.parameterCount == 0
    }.invoke(this) as FloatArray

    @Test fun legacyRecipesAndDefaultEditsOmitTexture() {
        val defaults = LutTexture(false, 45f, 55f, 20f)
        assertEquals(defaults, Look().lutTexture)
        assertEquals(defaults, PrintOrder("lut:test", "", false).lutTexture)
        assertFalse(Look(film = "lut:test").toJson().has("lutTexture"))
        for (json in listOf("{}", """{"lutTexture":null}""", """{"lutTexture":42}""", """{"lutTexture":{}}""")) {
            val restored = Look.fromJson(json)
            assertEquals(defaults, restored.lutTexture)
            assertFalse(restored.toJson().has("lutTexture"))
        }
    }

    @Test fun textureJsonClipsEachValueAndRejectsInvalidSwitchesAndNonFiniteAmounts() {
        fun read(texture: String) = Look.fromJson("""{"lutTexture":$texture}""").lutTexture
        assertEquals(LutTexture(enabled = true), read("""{"enabled":true}"""))
        assertEquals(LutTexture(true, 200f, 0f, 100f),
            read("""{"enabled":true,"grain":250,"halation":-5,"paper":300}"""))
        assertEquals(LutTexture(false, 0f, 200f, 0f),
            read("""{"enabled":1,"grain":-2,"halation":220,"paper":-1}"""))
        assertEquals(LutTexture(),
            read("""{"enabled":"true","grain":"NaN","halation":"Infinity","paper":null}"""))
    }

    @Test fun invalidProgrammaticEditsAreBoundedAtSaveAndRenderTime() {
        val raw = LutTexture(true, 999f, Float.NaN, -4f)
        val safe = LutTexture(true, 200f, 55f, 0f)
        val look = Look(film = "lut:test", lutTexture = raw)
        assertEquals(safe, Look.fromJson(look.toJson().toString()).lutTexture)
        assertEquals(safe, look.photoOrder(1L).lutTexture)
        val order = PrintOrder("lut:test", "", false, lutTexture = raw)
        assertArrayEquals(floatArrayOf(1f, 2f, .55f, 0f), order.block("floats").copyOfRange(16, 20), 0f)
    }

    @Test fun bothBlocksKeepTheOriginalSixteenSlotsAndOnlyTheFullBlockAddsTexture() {
        val order = PrintOrder("lut:user:p52:test", "", false, printExposure = 1.25f, yShift = 3f, mShift = -4f,
            interLayer = false, interLayerAmount = .75f, halationAmount = .3f, scatter = 1.2f,
            grain = false, grainAmount = .2f, glareAmount = 1.3f, sharpen = false, filmFormatMm = 60f,
            exposureEv = -.5f, lutIntensity = .6f, lutTexture = LutTexture(true, 150f, 80f, 25f))
        val legacy = floatArrayOf(1.25f, 3f, -4f, 0f, .75f, 1f, .3f, 1.2f, 0f, .2f, 1f, 1.3f, 0f, 60f, -.5f, .6f)
        assertArrayEquals(legacy, order.block("pointwiseFloats"), 0f)
        assertArrayEquals(legacy + floatArrayOf(1f, 1.5f, .8f, .25f), order.block("floats"), 0f)
        val off = order.copy(lutTexture = order.lutTexture.copy(enabled = false))
        assertArrayEquals(legacy, off.block("pointwiseFloats"), 0f)
        assertArrayEquals(legacy + FloatArray(4), off.block("floats"), 0f)
        assertArrayEquals(legacy + FloatArray(4), order.copy(film = Look.DEFAULT_FILM).block("floats"), 0f)
    }

    @Test fun enabledZeroGrainStillOverridesTheBundledGrainWithoutChangingItsControl() {
        val order = PrintOrder("lut:sepia", "", false, grainAmount = 1.7f, lutTexture = LutTexture(true, 0f, 0f, 0f))
        val block = order.block("floats")
        assertEquals(1.7f, block[9], 0f)
        assertArrayEquals(floatArrayOf(1f, 0f, 0f, 0f), block.copyOfRange(16, 20), 0f)
    }
}
