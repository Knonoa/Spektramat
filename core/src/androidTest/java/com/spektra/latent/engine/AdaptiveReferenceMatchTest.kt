package com.spektra.latent.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.model.Look
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class AdaptiveReferenceMatchTest {
    private val ramp = IntArray(128*64) { i -> (i%128*2).let { Color.rgb(it,it,it) } }
    private val cheek = Color.rgb(200,140,112)

    private fun target(rgb: IntArray) = FilmEngine.estimateReference(ReferenceAnalysis.image(rgb))
    private fun bitmap(rgb: IntArray) = Bitmap.createBitmap(rgb, 128, 64, Bitmap.Config.ARGB_8888)
    private fun identity(): FloatArray {
        val stride = intArrayOf(1,17,289)
        return FloatArray(17*17*17*3) { i -> (i/3 / stride[i%3] % 17)/16f }
    }

    @Before fun start() { assertNull(FilmEngine.start(ApplicationProvider.getApplicationContext<Context>())) }

    @Test fun recommendationIsNotBakedAndBothImportsHaveExactlyTheDraftId() = runBlocking {
        val source = bitmap(ramp)
        try {
            val warm = target(IntArray(ramp.size) { i -> (i%128*2).let { Color.rgb(it,it*9/10,it*7/10) } })
            val original = requireNotNull(ReferenceMatch.fit(source, warm))
            val caution = requireNotNull(ReferenceMatch.fit(source, warm.adjusted(saturation = .95f),
                protectSkin = false, neural = null, skinSamples = intArrayOf(cheek)))
            val id = original.contentId()
            assertTrue(id.matches(Regex("lut:user:[a-f0-9]{64}")))
            assertTrue(caution.recommendedStrength in 0f..100f && original.recommendedStrength in 0f..100f)
            assertTrue(caution.recommendedStrength < original.recommendedStrength)
            assertEquals(id, caution.contentId())
            assertEquals(id, original.saveForBatch("Match-warm").id)
            assertEquals(id, original.save("Match-warm").id)
        } finally { source.recycle() }
    }

    @Test fun spectralRefinementStillRunsAfterAnIdentityPrediction() = runBlocking {
        val source = bitmap(ramp)
        try {
            val table = identity()
            assertNull(ReferenceMatch.fit(source, target(ramp), neural = table to table))
            val warm = target(IntArray(ramp.size) { i -> (i%128*2).let { Color.rgb(it,it*9/10,it*7/10) } })
            val match = requireNotNull(ReferenceMatch.fit(source, warm, neural = table to table))
            FilmEngine.fromBitmap(source).use { image ->
                val l = Look()
                val proof = ReferenceMatch.proof(image, l.photoGrade(), 0f, l.finish(), l.finishTable(), match)
                val p = try { proof.getPixel(76, 0) } finally { proof.recycle() }
                assertTrue(Color.red(p) > Color.blue(p)+6)
            }
        } finally { source.recycle() }
    }

    @Test fun neuralGuardUsesSourceSwatchesAndFallbackIsGeneric() = runBlocking {
        val pixels = ramp.copyOf().apply {
            fill(cheek, 0, 128*8)
            fill(Color.rgb(56,139,202), 128*8, 128*12)
        }
        val source = bitmap(pixels)
        try {
            val reference = target(IntArray(pixels.size) { i ->
                val p = pixels[i]
                Color.rgb(Color.blue(p), Color.green(p), Color.red(p))
            })
            val identity = identity()
            val tables = identity to FloatArray(identity.size) { i -> identity[i/3*3+2-i%3] }
            suspend fun fit(protect: Boolean, vararg swatches: Int) = requireNotNull(
                ReferenceMatch.fit(source, reference, protect, tables, swatches))
            val full = fit(false)
            val generic = fit(true)
            val anchored = fit(true, cheek)
            assertEquals(generic.contentId(), fit(true, Color.GRAY, Color.BLUE).contentId())
            assertEquals(full.contentId(), fit(false, cheek).contentId())
            FilmEngine.fromBitmap(source).use { image ->
                val l = Look()
                fun patches(match: ReferenceMatch?): IntArray {
                    val proof = ReferenceMatch.proof(image, l.photoGrade(), 0f, l.finish(), l.finishTable(), match)
                    return try { intArrayOf(proof.getPixel(20,3),proof.getPixel(20,10)) }
                           finally { proof.recycle() }
                }
                val base = patches(null)
                val off = patches(full); val soft = patches(generic); val near = patches(anchored)
                fun move(p: IntArray) = abs(Color.red(p[0])-Color.red(base[0])) + abs(Color.blue(p[0])-Color.blue(base[0]))
                assertTrue(move(off) > move(soft) && move(soft) > move(near))
                assertNotEquals(base[1],off[1])
                assertEquals(off[1],soft[1])
                assertEquals(off[1],near[1])
            }
        } finally { source.recycle() }
    }
}
