package com.spektra.latent.engine

import org.junit.Assert.*
import org.junit.Test

class ReferenceAnalysisTest {
    private fun solid(color: Int, size: Int = 64) = ReferenceAnalysis.image(IntArray(size) { color })

    @Test fun flatPhotographsPopulateAllZonesWithoutInventingAColorGradient() {
        val neutral = solid(0xff808080.toInt())
        assertEquals(List(9) { 1f }, neutral.colors)
        assertEquals(0f, neutral.chroma, .00001f)
        assertEquals(0f, neutral.contrast, .00001f)
        val red = solid(0xffc40000.toInt())
        assertEquals(List(3) { listOf(1f, 0f, 0f) }.flatten(), red.colors)
    }

    @Test fun darkBlueAndWarmHighlightsRemainSeparate() {
        val pixels = IntArray(300) { when (it % 3) {
            0 -> 0xff14204d.toInt(); 1 -> 0xff808080.toInt(); else -> 0xfff9d69a.toInt()
        } }
        val image = ReferenceAnalysis.image(pixels)
        assertTrue(image.colors[2] > image.colors[0])
        assertTrue(image.colors[6] > image.colors[8])
        assertTrue(image.contrast > .5f)
        assertEquals(image.colors, ReferenceAnalysis.image(pixels.reversedArray()).colors)
    }

    @Test fun eachImageCountsOnceAndSelectionOrderIsImmaterial() {
        val a = solid(0xffab0000.toInt(), 32)
        val b = solid(0xff0000ac.toInt(), 16384)
        val both = ReferenceAnalysis.combine(listOf(a, b))
        assertEquals(2, both.count)
        assertEquals(.5f, both.colors[0], .00001f)
        assertEquals(.5f, both.colors[2], .00001f)
        assertEquals(both.colors, ReferenceAnalysis.combine(listOf(b,a)).colors)
        assertEquals(a.colors, ReferenceAnalysis.combine(listOf(a)).colors)
    }

    @Test fun clippedAndTransparentSamplesAreIgnoredAndEmptyInputsRejected() {
        val tone = 0xffa44f15.toInt()
        assertEquals(solid(tone).colors, ReferenceAnalysis.image(intArrayOf(0, -1, 0xff000000.toInt(), tone)).colors)
        for (input in listOf(intArrayOf(), intArrayOf(0), intArrayOf(-1), intArrayOf(0xff000000.toInt())))
            assertThrows(IllegalArgumentException::class.java) { ReferenceAnalysis.image(input) }
        assertThrows(IllegalArgumentException::class.java) { ReferenceAnalysis.combine(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { ReferenceAnalysis.combine(List(13) { solid(tone) }) }
    }
}
