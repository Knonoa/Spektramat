package com.spektra.latent.engine

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class PairedFitQualityTest {
    @Test fun overlappingLuminanceDoesNotAverageAwayOpponentColours() {
        // Each row has two different hues of nearly identical luma. The row
        // gradient interleaves the hues under a luminance-only sort.
        val w = 128
        val pixels = IntArray(w*w) { i ->
            val v = 64 + (i%w)/8*7 + (i/w)%8*2
            val sign = if (i%2 == 0) 1 else -1
            (0xff shl 24) or ((v+44*sign) shl 16) or ((v-8*sign) shl 8) or (v-48*sign)
        }
        val means = PatchPair.patches(w,w,pixels)
        val source = PatchPair.sourcePatches(w,w,pixels)
        val samples = PairedFit.Samples(listOf(PatchPair.align(source, means)))
        assertArrayEquals(means, samples.reduce(source), 1e-6f)
        // Nonlinear response (R-B)^2 is constant on the original pixels.
        val response = FloatArray(source.size) { i ->
            val j = i/3*3
            val d = source[j] - source[j+2]
            d*d
        }
        val expected = (92f/255)*(92f/255)
        assertTrue(samples.reduce(response).all { abs(it-expected) < 1e-6f })
        val flipped = IntArray(pixels.size) { pixels[it xor 7] }
        assertArrayEquals(source, PatchPair.sourcePatches(w,w,flipped), 0f)
    }

    private val input = FloatArray(256*3) { .2f + (it/3%16)*.035f }

    @Test fun exactTrainingFitNeedsNoJacobianEvenWhenValidationDisagrees() = runBlocking {
        val pair = PatchPair.align(input, input)
        for (i in input.indices) if (pair.validation[i/3]) pair.target[i] += .1f
        val samples = PairedFit.Samples(listOf(pair))
        var calls = 0
        val solution = samples.solve({ calls++; input }, {})
        assertArrayEquals(DoubleArray(9), solution, 0.0)
        assertEquals(1, calls)
        assertEquals(25.5f, samples.error(input), .0001f)
    }

    @Test fun boundedRefinementReducesPriorBiasAndIgnoresValidation() = runBlocking {
        // Nine independently observable directions, each with a weak response.
        val truth = doubleArrayOf(.4,-.2,.3,-.5,.5,-.4,.1,-.1,.3)
        fun predict(p: DoubleArray) = FloatArray(input.size) { input[it] + (.08*p[it%9]).toFloat() }
        val pair = PatchPair.align(input, predict(truth))
        suspend fun solve(): DoubleArray {
            var calls = 0
            val p = PairedFit.Samples(listOf(pair)).solve({ calls++; predict(it) }, {})
            assertTrue(calls <= 1 + 3*(9+3))
            return p
        }
        val first = solve()
        assertTrue(first.indices.all { abs(first[it]-truth[it]) < .006 })
        for (i in input.indices) if (pair.validation[i/3]) pair.target[i] = 1f-pair.target[i]
        assertArrayEquals(first, solve(), 0.0)
    }
}
