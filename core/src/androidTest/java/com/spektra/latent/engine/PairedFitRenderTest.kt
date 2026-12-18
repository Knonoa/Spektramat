package com.spektra.latent.engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Random

/** Uses the shipped assets, stock catalogue and point renderer. No storage writes. */
@RunWith(AndroidJUnit4::class)
class PairedFitRenderTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun stock(id: String) = requireNotNull(FilmEngine.catalog.film(id))
    private fun weights(base: FilmStock) = requireNotNull(ReferenceNet.load(base) { context.assets.open(it) })

    @Before fun init() { assertNull(FilmEngine.start(context)) }

    private fun fixture(): PatchPair {
        val rng = Random(34L)
        val x = FloatArray(768) { .08f+.84f*rng.nextFloat() }
        return PatchPair.align(x, FloatArray(x.size) { x[it]*.85f+.06f })
    }

    @Test fun shippedNetworkOnlyCompetesOnItsOwnNegative() = runBlocking {
        val pair = fixture()
        val pixels = IntArray(4096) { i ->
            (255 shl 24) or (((41*i+13)%256) shl 16) or (((i*i*13+7*i+21)%256) shl 8) or ((31*i+i/7)%256)
        }
        val portra = stock("kodak_portra_400")
        for (id in listOf("kodak_ektar_100", "kodak_gold_200")) {
            val base = stock(id)
            val net = weights(base)
            val seed = requireNotNull(net.predict(pixels,64,paired = true))
            val set = PairedFit.Samples(listOf(pair),seed,net.asset)
            val result = PairedFit.fit(set,base) { }
            assertNotNull(result.comparison)
            // A previously decoded set cannot start another stock's network.
            val stale = PairedFit.fit(set,portra) { }
            val cold = PairedFit.fit(PairedFit.Samples(listOf(pair)),portra) { }
            assertNull(stale.comparison)
            assertEquals(cold.model.spectra,stale.model.spectra)
            assertEquals(cold.model.biasEv,stale.model.biasEv,0f)
        }
    }

    @Test fun narrowNeutralSliceFreezesExposureSlopeSeparationAndEndpoints() = runBlocking {
        val base = stock("kodak_portra_400")
        val random = Random(267L)
        val values = FloatArray(256) { (5.5f + random.nextInt(5))/16f }
        val x = FloatArray(768) { values[it/3] }
        val pair = PatchPair.align(x,FloatArray(x.size) { x[it]+.04f })
        val set = PairedFit.Samples(listOf(pair),DoubleArray(9) { .1 },weights(base).asset)
        val result = PairedFit.fit(set,base) { }
        assertNull(result.comparison)
        assertTrue(result.guarded && result.active in 1..2)
        assertEquals(0f,result.model.biasEv,0f)
        assertEquals(.64f,result.model.contrast,0f)
        assertEquals(.23f,result.model.chroma,0f)
        assertEquals(result.model.spectra.take(81),result.model.spectra.takeLast(81))
        assertEquals(PairedFit.Confidence.LIMITED,result.confidence(PairedFit.Score(16f,.01f,52)))
    }

    @Test fun removingEveryHoldoutLeavesBothStartsAndTheirSelectionUnchanged() = runBlocking {
        val base = stock("kodak_portra_400")
        val first = fixture()
        val src = first.source.clone(); val dst = first.target.clone()
        for (i in src.indices) if (first.validation[i/3]) { src[i] = 0f; dst[i] = 1f }
        val masked = PatchPair.align(src,dst)
        val seed = DoubleArray(9) { .08 }
        suspend fun fit(pair: PatchPair, log: MutableList<Int>) =
            PairedFit.fit(PairedFit.Samples(listOf(pair),seed,ReferenceNet.ASSET),base) { log.add(it) }
        val a = mutableListOf<Int>(); val b = mutableListOf<Int>()
        val initial = fit(first,a); val result = fit(masked,b)
        assertTrue(a.any { it > 30 })
        assertEquals(a,b)
        assertEquals(initial.evidence,result.evidence)
        assertEquals(initial.comparison!!.choseWarm,result.comparison!!.choseWarm)
        assertEquals(initial.model.spectra,result.model.spectra)
        assertEquals(initial.model.biasEv,result.model.biasEv,0f)
        assertEquals(initial.model.contrast,result.model.contrast,0f)
        assertEquals(initial.model.chroma,result.model.chroma,0f)
        assertFalse(result.score.available)
        assertEquals(PairedFit.Confidence.UNCHECKED,result.confidence(result.score))
        assertEquals(PairedFit.Confidence.NO_GAIN,initial.confidence(PairedFit.Score(1f,1f,52)))
        assertEquals(PairedFit.Confidence.LARGE_ERROR,initial.confidence(PairedFit.Score(9f,4f,52,worst=11f)))
        val set = PairedFit.Samples(listOf(first),seed,ReferenceNet.ASSET)
        try {
            PairedFit.fit(set,base) { if (it > 30) throw CancellationException() }
            fail("The warm path swallowed cancellation")
        } catch (_: CancellationException) { }
    }
}
