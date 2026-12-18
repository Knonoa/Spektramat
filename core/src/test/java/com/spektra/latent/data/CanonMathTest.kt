package com.spektra.latent.data

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.sqrt

class CanonMathTest {
    private val plane = 224 * 224
    private fun vector(i: Int, v: Float = 1f) = FloatArray(64).apply { this[i] = v }

    @Test fun averageGivesEachImageOneVoteAndDoesNotBorrowTheInput() {
        val a = vector(1); val b = vector(4, -1f)
        val single = checkNotNull(CanonMatch.average(listOf(a)))
        assertNotSame(a, single)
        assertArrayEquals(a, single, 0f)
        val expected = vector(1, 1 / sqrt(2f)).apply { this[4] = -this[1] }
        assertArrayEquals(expected, CanonMatch.average(listOf(a, b)), 1e-7f)
        assertArrayEquals(expected, CanonMatch.average(listOf(b, a)), 1e-7f)
        // Equal vectors from distinct photos are still distinct votes here.
        val weighted = vector(1, 2 / sqrt(5f)).apply { this[4] = -1 / sqrt(5f) }
        assertArrayEquals(weighted, CanonMatch.average(listOf(a, a.copyOf(), b)), 1e-7f)
        assertArrayEquals(a, checkNotNull(CanonMatch.average(List(12) { a })), 0f)
    }

    @Test fun invalidOrInconsistentReferencesDoNotYieldAToken() {
        val a = vector(0)
        assertNull(CanonMatch.average(emptyList()))
        assertNull(CanonMatch.average(List(13) { a }))
        for (bad in listOf(FloatArray(63), FloatArray(64), FloatArray(65), vector(0, .99f),
            vector(0, Float.NaN), vector(0, Float.POSITIVE_INFINITY), vector(0, -1f),
            vector(0, -.99f).apply { this[1] = sqrt(1f - .99f * .99f) })) {
            assertNull(CanonMatch.average(listOf(a, bad)))
        }
    }

    @Test fun halfPixelNchwExtendsEdgesAndDoesNotQuantize() {
        val pixels = intArrayOf(0xff0000ff.toInt(), 0xffff8000.toInt())
        val image = CanonPixels(2, 1, pixels).tensor()
        assertEquals(3 * plane, image.size)
        assertEquals(0f, image[0], 0f)
        assertEquals(1f, image[plane - 1], 0f)
        assertEquals(128 / 255f, image[2 * plane - 1], 1e-7f)
        assertEquals(1f, image[2 * plane], 0f)
        val t = (111.5f * 2 / 224) - .5f
        assertEquals(t, image[111], 1e-7f)
        assertEquals(1 - t, image[2 * plane + 111], 1e-7f)
        assertNotEquals(CanonPixels(2, 1, pixels).fingerprint(), CanonPixels(1, 2, pixels).fingerprint())
        assertEquals(CanonPixels(2, 1, pixels).fingerprint(), CanonPixels(2, 1, pixels.copyOf()).fingerprint())
    }

    @Test fun trilinearRgbIsRedFastAndPrecedesTheFloatResize() {
        val lut = FloatArray(3 * 17 * 17 * 17)
        for (b in 0..16) for (g in 0..16) for (r in 0..16) {
            val p = 3 * (r + 17 * g + 289 * b)
            lut[p] = r * r / 256f
            lut[p+1] = g / 16f - .25f
            lut[p+2] = b / 16f + .25f
        }
        val input = CanonPixels(2, 1, intArrayOf(0xff0000ff.toInt(), 0xffff8000.toInt()))
        val image = input.tensor(lut)
        assertEquals(0f, image[0], 0f)
        assertEquals(1f, image[223], 0f)
        assertEquals(-.25f, image[plane], 0f)
        assertEquals(128 / 255f - .25f, image[plane + 223], 1e-6f)
        assertEquals(1.25f, image[2 * plane], 0f)
        assertEquals(.25f, image[2 * plane + 223], 0f)
        // Scaling the image before applying the nonlinear LUT would give ~.25, not ~.5.
        assertEquals(111.5f * 2 / 224 - .5f, image[111], 1e-7f)
    }

    @Test fun oneCornerContributesItsProductOfThreeFractionalWeights() {
        val lut = FloatArray(3 * 17 * 17 * 17)
        lut[3 * (1 + 17 * 2 + 289 * 3) + 1] = 1f
        val image = CanonPixels(1, 1, intArrayOf(0xff041928.toInt())).tensor(lut)
        val weight = (4 * 16 / 255f) * (25 * 16 / 255f - 1) * (40 * 16 / 255f - 2)
        assertEquals(weight, image[plane], 1e-7f)
        assertEquals(0f, image[2 * plane], 0f)
        assertThrows(IllegalArgumentException::class.java) { CanonPixels(1, 1, intArrayOf(0x7fffffff)) }
        assertThrows(IllegalArgumentException::class.java) { CanonPixels(1, 2, intArrayOf(-1)) }
        assertThrows(IllegalArgumentException::class.java) { CanonPixels(1, 1, intArrayOf(-1)).tensor(FloatArray(3)) }
    }
}
