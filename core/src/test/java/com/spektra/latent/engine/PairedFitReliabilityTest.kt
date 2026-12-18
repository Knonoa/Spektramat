package com.spektra.latent.engine

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import kotlin.math.roundToInt

class PairedFitReliabilityTest {
    private fun rgb(r: Int, g: Int, b: Int) = (255 shl 24) or (r shl 16) or (g shl 8) or b
    private fun gray(x: Int) = rgb(x,x,x)
    private fun tile(x: Int, y: Int, w: Int, h: Int) = y*16/h*16 + x*16/w
    private fun held(k: Int) = (k%16 + 2*(k/16))%5 == 0
    private fun proxy(w: Int = 64, h: Int = w, pixel: (x: Int, y: Int) -> Int) =
        PairProxy(w, h, IntArray(w*h) { pixel(it%w, it/w) })
    private fun palette(seed: Long): IntArray {
        val random = Random(seed)
        fun code() = 20 + random.nextInt(200)
        return IntArray(256) { rgb(code(),code(),code()) }
    }
    private fun photo(colors: IntArray, w: Int = 64, h: Int = w) = proxy(w,h) { x,y -> colors[tile(x,y,w,h)] }
    private fun rejection(a: PairProxy, b: PairProxy) =
        assertThrows(PairFailure::class.java) { PatchPair.match(a,b) }.reason

    @Test fun matchingAllowsGlobalToneAndColourChangesNotGeometryOrMotion() {
        val colors = palette(6492)
        val source = photo(colors)
        fun transformed(x: Int, y: Int): Int {
            val p = colors[tile(x.coerceIn(0,63), y.coerceIn(0,63), 64,64)]
            fun c(shift: Int) = ((p ushr shift and 255)*.82).roundToInt()
            return rgb(33+c(16),19+c(8),12+c(0))
        }
        val accepted = PatchPair.match(source,proxy { x,y -> transformed(x,y) }).first
        val evidence = PairedFit.Samples(listOf(accepted)).evidence
        assertTrue(evidence.minAgreement > .95)
        assertFalse(evidence.limited)
        assertEquals(204,evidence.trainingCells)
        assertEquals(100,evidence.shadows+evidence.midtones+evidence.highlights)
        for (offset in listOf(1,2,4,-1,-4)) {
            assertEquals(PairFailure.Reason.ALIGNMENT,rejection(source,proxy { x,y -> transformed(x+offset,y) }))
            assertEquals(PairFailure.Reason.ALIGNMENT,rejection(source,proxy { x,y -> transformed(x,y+offset) }))
        }
        assertEquals(PairFailure.Reason.ALIGNMENT,rejection(source,photo(palette(113))))
        assertEquals(PairFailure.Reason.ALIGNMENT,rejection(source,proxy { x,y -> transformed(63-y,x) }))
        assertEquals(PairFailure.Reason.ALIGNMENT,rejection(source,proxy { x,y ->
            transformed((32+(x-32)*.94).roundToInt(),(32+(y-32)*.94).roundToInt())
        }))
        assertEquals(PairFailure.Reason.ALIGNMENT,rejection(source,proxy { x,y ->
            transformed(if (x in 16..47 && y in 16..47) x+4 else x,y)
        }))
    }

    @Test fun lowInformationAndAmbiguousTranslationsAreNotEvidenceOfAStyle() {
        val ramp = proxy { x,_ -> gray(20+14*(x/4)) }
        val shifted = proxy { x,_ -> gray(20+14*(x/4-1).coerceAtLeast(0)) }
        assertEquals(PairFailure.Reason.TEXTURE,rejection(ramp,ramp))
        assertTrue(rejection(ramp,shifted) in setOf(PairFailure.Reason.TEXTURE, PairFailure.Reason.ALIGNMENT))
        val repeating = proxy { x,y -> gray(20+12*((x/4)%4 + 4*((y/4)%4))) }
        assertEquals(PairFailure.Reason.TEXTURE,rejection(repeating,repeating))
        val flat = proxy { _,_ -> gray(120) }
        assertEquals(PairFailure.Reason.TONES,rejection(flat,flat))
        repeat(16) { seed ->
            val random = Random(seed.toLong())
            val two = photo(IntArray(256) { gray(if (random.nextBoolean()) 97 else 163) })
            assertEquals(PairFailure.Reason.TONES,rejection(two,two))
        }
        // Different mixing ratios within each cell create artificial strata,
        // but the source still contains only two distinct gray levels.
        val random = Random(4191)
        val split = IntArray(256) { random.nextInt(65) }
        val mixed = proxy(128) { x,y ->
            gray(if ((y%8)*8+x%8 < split[tile(x,y,128,128)]) 97 else 163)
        }
        assertEquals(PairFailure.Reason.TONES,rejection(mixed,mixed))
        val codes = palette(553)
        val mono = photo(IntArray(256) { gray(codes[it] and 255) })
        val evidence = PairedFit.Samples(listOf(PatchPair.match(mono,mono).first)).evidence
        assertTrue(evidence.narrowColour && evidence.limited)
        assertEquals(0,evidence.hues)
    }

    @Test fun unverifiedScoresCannotDisplayAsMatches() {
        assertFalse(PairedFit.Score(8f, .2f, 7).available)
        assertFalse(PairedFit.Score(Float.NaN, .2f, 52).available)
        assertFalse(PairedFit.Score(8f, Float.NaN, 52).available)
        assertFalse(PairedFit.Score(8f, .2f, 52, worst = Float.POSITIVE_INFINITY).available)
        assertFalse(PairedFit.Comparison(.2f, Float.NaN, choseWarm = false).available)
    }

    @Test fun sizeAspectAndJointPixelMaskGiveSpecificReasons() {
        assertEquals(PairFailure.Reason.SIZE,assertThrows(PairFailure::class.java) {
            proxy(31) { _,_ -> gray(64) }
        }.reason)
        val colors = palette(12)
        val src = photo(colors)
        assertEquals(PairFailure.Reason.ASPECT,rejection(src,photo(colors,65,83)))
        for (invalid in listOf(0, rgb(255,110,37), rgb(44,0,190), rgb(80,160,255))) {
            val left = proxy { x,y -> if (x%4 < 2) invalid else colors[tile(x,y,64,64)] }
            val right = proxy { x,y -> if (x%4 >= 2) invalid else colors[tile(x,y,64,64)] }
            // Each alone has half a cell, but no corresponding pixels survive.
            assertEquals(PairFailure.Reason.COVERAGE,rejection(left,right))
            val pair = PatchPair.match(left,src).first
            val sample = PairedFit.Samples(listOf(pair))
            assertArrayEquals(pair.target,sample.reduce(sample.input),1e-6f)
        }
    }

    @Test fun maskingOrChangingEitherHoldoutCannotAffectRegistrationSeedOrTraining() = runBlocking {
        val colors = palette(170)
        val a = photo(colors,115,91); val b = photo(colors,83,66)
        val net = assetFile(ReferenceNet.ASSET).inputStream().use(ReferenceNet::read)
        fun changed(image: PairProxy, color: Int) = proxy(image.width,image.height) { x,y ->
            val k = tile(x,y,image.width,image.height)
            if (held(k)) color else colors[k]
        }
        suspend fun trajectory(pair: PatchPair): List<List<Double>> {
            val samples = PairedFit.Samples(listOf(pair))
            val log = mutableListOf<List<Double>>()
            samples.solve({ p ->
                log.add(p.toList())
                val prediction = samples.reduce(samples.input)
                FloatArray(prediction.size) { prediction[it] + (.04+p[it%3]).toFloat() }
            }, {})
            return log
        }
        val (first,seed) = PatchPair.match(a,b,net)
        assertNotNull(seed)
        val original = PairedFit.Samples(listOf(first))
        val steps = trajectory(first)
        for ((x,y) in listOf(a to changed(b,gray(33)),changed(a,gray(210)) to b,
            changed(a,0) to b, a to changed(b,gray(255)))) {
            val (pair,estimate) = PatchPair.match(x,y,net)
            val samples = PairedFit.Samples(listOf(pair))
            assertEquals(original.evidence, samples.evidence)
            assertArrayEquals(seed,estimate,0.0)
            assertEquals(steps,trajectory(pair))
            val error = samples.error(samples.reduce(samples.input))
            if (!pair.validation.contains(true)) {
                assertTrue(error.isNaN())
                // The good pair must not mask an uncheckable second pair.
                val mixed = PairedFit.Samples(listOf(first,pair))
                assertFalse(mixed.canCheck)
                assertTrue(mixed.error(mixed.reduce(mixed.input)).isNaN())
            } else assertTrue(error > 30)
        }
    }
}
