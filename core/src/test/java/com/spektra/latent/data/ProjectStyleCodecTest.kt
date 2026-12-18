package com.spektra.latent.data

import com.spektra.latent.engine.ReferenceAnalysis
import com.spektra.latent.engine.ReferenceModel
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class ProjectStyleCodecTest {
    private val bands = ReferenceModel.BANDS
    private val values = List(3 * bands) { i -> ((i + 7 * (i / bands)) % bands + 1) / bands.toFloat() }
    private val model = ReferenceModel.fromAnalysis(values, .37f, .65f, 3, -.42f)

    @Test fun exactSpectraAndAllScalarsSurviveWithoutRetainingTheCallersList() {
        val mutable = values.toMutableList()
        val original = ReferenceModel.fromAnalysis(mutable, 0f, 1f, ReferenceAnalysis.MAX_IMAGES)
        mutable.fill(0f)
        assertEquals(values, original.spectra)
        for (input in listOf(original, model)) {
            val output = requireNotNull(ProjectStyles.decodeModel(ProjectStyles.encodeModel(input)))
            assertEquals(values, output.spectra)
            assertEquals(input.contrast, output.contrast, 0f)
            assertEquals(input.chroma, output.chroma, 0f)
            assertEquals(input.biasEv, output.biasEv, 0f)
            assertEquals(input.count, output.count)
            assertEquals(input.paired, output.paired)
        }
    }

    @Test fun untrustedModelsCannotBeRescaledOrClampedIntoValidity() {
        fun reject(samples: List<Float> = values, contrast: Float = .5f, chroma: Float = .5f,
                   count: Int = 1, ev: Float = 0f) {
            assertThrows(IllegalArgumentException::class.java) {
                ReferenceModel.fromAnalysis(samples, contrast, chroma, count, ev)
            }
        }
        reject(values.dropLast(1)); reject(values + 1f)
        for (zone in 0..2) reject(values.mapIndexed { i, f -> if (i / bands == zone) f * .99f else f })
        for (invalid in listOf(-.01f, 1.01f, Float.NaN, Float.POSITIVE_INFINITY)) {
            reject(values.toMutableList().apply { this[0] = invalid })
            reject(contrast = invalid); reject(chroma = invalid)
        }
        reject(count = 0); reject(count = ReferenceAnalysis.MAX_IMAGES + 1)
        reject(ev = -1.6f); reject(ev = 1.6f); reject(ev = Float.NaN)
    }

    @Test fun pairedModelsAreNotUsableMatchReferences() {
        val paired = ReferenceModel.fromAnalysis(values, .37f, .65f, 3, paired = true)
        assertThrows(IllegalArgumentException::class.java) { ProjectStyles.encodeModel(paired) }
    }

    @Test fun unknownTruncatedAndCorruptModelRecordsAreSkipped() {
        val bytes = ProjectStyles.encodeModel(model)
        assertNull(ProjectStyles.decodeModel(bytes.copyOf(bytes.size - 1)))
        assertNull(ProjectStyles.decodeModel(bytes + 0))
        fun badWord(index: Int, value: Int) {
            val damaged = bytes.clone()
            ByteBuffer.wrap(damaged).putInt(index * 4, value)
            assertNull(ProjectStyles.decodeModel(damaged))
        }
        badWord(0, 0); badWord(1, Float.NaN.toBits()); badWord(3, 2f.toBits())
        badWord(4, 0); badWord(5, 1); badWord(5, 2); badWord(6, Float.NEGATIVE_INFINITY.toBits())
        badWord(6 + bands - 1, .99f.toBits()) // Lost the only unit peak of the first zone.
    }

    @Test fun onlyFiniteUnitTokensOfExactly64ComponentsAreAcceptedInEitherDirection() {
        val token = FloatArray(64) { if (it % 2 == 0) .125f else -.125f }
        val bytes = ProjectStyles.encodeEmbedding(token)
        assertArrayEquals(token, ProjectStyles.decodeEmbedding(bytes), 0f)
        assertNull(ProjectStyles.decodeEmbedding(bytes + 0))
        val invalid = listOf(token.copyOf(63), token.copyOf(65), FloatArray(64), FloatArray(64) { 1f },
            token.clone().apply { this[15] = Float.NaN }, token.clone().apply { this[0] = Float.NEGATIVE_INFINITY })
        for (vector in invalid) {
            assertThrows(IllegalArgumentException::class.java) { ProjectStyles.encodeEmbedding(vector) }
            val unsafe = ByteBuffer.allocate(vector.size * 4).apply { asFloatBuffer().put(vector) }.array()
            assertNull(ProjectStyles.decodeEmbedding(unsafe))
        }
    }

    @Test fun labelsMustBeBoundedSingleLineNamesRatherThanReferenceLocations() {
        assertTrue(ProjectStyles.validName("蓝调 · 03 / O'Brien"))
        assertTrue(ProjectStyles.validName("a".repeat(40)))
        for (bad in listOf("", "  ", "x".repeat(41), "a\u0000b", "a\nb", "content://media/2", "FILE:///x",
            "x\u2028y", "x\u2029y", "x\uD800", "mailto:test@example.org", "src https://example.org/x",
            "/storage/emulated/0/reference", "C:\\ref.png", "data:image/png;base64,xyz")) {
            assertFalse(ProjectStyles.validName(bad))
        }
    }
}
