package com.spektra.latent.engine

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

class StockLabTest {
    private fun pack(payload: ByteArray = "cube data".toByteArray()) = ByteArrayOutputStream().apply {
        StockPackage.write(this, "光谱 / stock", payload.size.toLong(), if (payload.isEmpty()) null else payload.inputStream())
    }.toByteArray()

    @Test fun envelopeRoundTripsBothTypes() {
        for (data in listOf(byteArrayOf(), ByteArray(170003) { it.toByte() })) {
            val out = ByteArrayOutputStream()
            assertEquals("光谱 / stock", StockPackage.read(pack(data).inputStream(), out))
            assertArrayEquals(data, out.toByteArray())
        }
    }

    @Test fun rejectsTruncatedCorruptedOrExtendedPackages() {
        val p = pack()
        for (bad in listOf(p.copyOf(6), p.copyOf(p.size-1), p + byteArrayOf(0), p.clone().apply { this[22]++ },
            p.clone().apply { this[0]++ }, p.clone().apply { this[8]++ }, p.clone().apply { this[lastIndex]++ },
            p.clone().apply { ByteBuffer.wrap(this).putInt(9, 1000000) },
            p.clone().apply { ByteBuffer.wrap(this).putInt(13, Int.MAX_VALUE) })) {
            assertTrue(runCatching { StockPackage.read(bad.inputStream(), ByteArrayOutputStream()) }.isFailure)
        }
    }

    @Test fun gridIsRedFastAndIncludesEndpoints() {
        for (n in listOf(33,65)) {
            val g = StockLab.grid(n); val step = 1f/(n-1)
            assertEquals(n*n*n*3, g.size)
            assertArrayEquals(floatArrayOf(0f,0f,0f,step,0f,0f), g.copyOf(6), 0f)
            assertEquals(step, g[n*3+1], 0f); assertEquals(step, g[n*n*3+2], 0f)
            assertTrue(g.takeLast(3).all { it == 1f })
        }
        assertThrows(IllegalArgumentException::class.java) { StockLab.grid(256) }
    }

    private val src = FloatArray(256*3) { .12f + it/3%16/20f }
    private fun pair(offset: Float) = PatchPair.align(src, FloatArray(src.size) { src[it]+offset })

    @Test fun rejectsLowContrastMismatchedAndEmptyInputs() {
        val bad = listOf(FloatArray(src.size), FloatArray(src.size) { .5f }, FloatArray(src.size) { 1-src[it] })
        for (b in bad) assertThrows(IllegalArgumentException::class.java) { PatchPair.align(src,b) }
        assertThrows(IllegalArgumentException::class.java) { PatchPair.patches(40,40, IntArray(7)) }
        assertThrows(IllegalArgumentException::class.java) { PairedFit.Samples(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { PairedFit.Samples(List(7) { pair(.02f) }) }
    }

    @Test fun heldOutPatchesDoNotDriveSolver() = runBlocking {
        val first = pair(.055f)
        val target = first.target.clone()
        for (i in target.indices) if (first.validation[i/3]) target[i] = src[i] - .09f
        val second = PatchPair.align(src,target)
        suspend fun fitted(pair: PatchPair): DoubleArray {
            val samples = PairedFit.Samples(listOf(pair))
            return samples.solve({ values -> FloatArray(src.size) { src[it] + values[0].toFloat() } }, {})
        }
        assertArrayEquals(fitted(first), fitted(second), 1e-7)
        assertEquals(.055, fitted(second)[0], .0001)
        assertTrue(PairedFit.Samples(listOf(second)).error(first.target) > 30f)
    }

    @Test fun eachPairCountsOnceEvenWhenDifferentNumbersOfTilesSurvive() {
        val a = pair(.04f)
        val b = PatchPair.align(src, FloatArray(src.size) { if (it/3<88) 0f else src[it]+.08f })
        val both = PairedFit.Samples(listOf(a,b))
        assertEquals(.06f*255, both.error(both.input), .0001f)
    }

    @Test fun stratifiedSamplesKeepFractionalCellsAndExcludeTransparentRegions() {
        val w = 83; val h = 69
        val pixels = IntArray(w*h) { i ->
            if (i%w < 6 || i%11 == 0) 0 else {
                val value = 16 + (i%w)*2 + (i%5)*14
                0xff000000.toInt() or (value*0x010101)
            }
        }
        val means = PatchPair.patches(w, h, pixels)
        val grid = PatchPair.sourcePatches(w, h, pixels)
        assertTrue(grid.take(PatchPair.STRATA*3).all { it.isNaN() })
        val sample = PairedFit.Samples(listOf(PatchPair.align(grid, means), pair(0f)))
        assertEquals(0f, sample.error(sample.reduce(sample.input)), .0001f)
    }

    @Test fun nonlinearResponsePrecedesAveragingAndHoldoutUsesWholeCells() {
        val pixels = IntArray(64*64) { i ->
            val code = if (i%2 == 0) 8 else 66 + i%64*3
            0xff000000.toInt() or (code*0x010101)
        }
        val means = PatchPair.patches(64,64,pixels)
        val source = PatchPair.sourcePatches(64,64,pixels)
        val pair = PatchPair.align(source,means)
        val samples = PairedFit.Samples(listOf(pair))
        assertEquals(52, pair.validation.count { it })
        val squared = samples.reduce(FloatArray(source.size) { source[it]*source[it] })
        assertTrue(squared.indices.all { squared[it] > means[it]*means[it] })
        assertEquals(0f, samples.error(samples.reduce(source)), .0001f)
    }

    @Test fun patchGridRespectsAlphaAndCellOrientation() {
        val colors = IntArray(64*64) { i -> when {
            i/64 < 4 -> 0
            i%64 < 4 -> 0xffff0000.toInt()
            else -> 0xff0000ff.toInt()
        } }
        val v = PatchPair.patches(64,64,colors)
        assertTrue(v.take(48).all { it.isNaN() })
        assertArrayEquals(floatArrayOf(1f,0f,0f,0f,0f,1f), v.copyOfRange(48,54), 0f)
    }
}
