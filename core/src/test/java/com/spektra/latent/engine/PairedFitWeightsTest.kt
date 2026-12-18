package com.spektra.latent.engine

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.util.zip.CRC32

class PairedFitWeightsTest {
    private val paths = mapOf(
        "kodak_portra_400" to "engine/reference-v1.bin",
        "kodak_ektar_100" to "engine/reference-kodak_ektar_100-v1.bin",
        "kodak_gold_200" to "engine/reference-kodak_gold_200-v1.bin",
    )

    private fun stock(id: String) = FilmStock(id = id, name = id, positive = false,
        blackAndWhite = false, cine = false, paper = "kodak_portra_endura")

    @Test fun exactStockAndPaperOnlyAndNoSpeculativeLoads() {
        for ((id, path) in paths) {
            val base = stock(id)
            assertEquals(path, ReferenceNet.assetFor(base))
            for (invalid in listOf(null, base.copy(id = "other"), base.copy(paper = "other"),
                base.copy(positive = true), base.copy(blackAndWhite = true), base.copy(cine = true),
                base.copy(lut = true), base.copy(cubeSize = 33))) {
                assertFalse(ReferenceNet.supports(invalid))
                assertNull(ReferenceNet.load(invalid) { error("Unexpected asset lookup") })
            }
        }
    }

    @Test fun packagedWeightsMatchIndependentSerialFixtures() {
        // Same 512-pixel raster as StockLabRenderTest. The two new fixtures are
        // from evaluate_extra.serial_forward (tools/reference_net/extra-v1.json).
        val pixels = IntArray(512) { i ->
            (255 shl 24) or (((41*i+13)%256) shl 16) or (((i*i*13+7*i+21)%256) shl 8) or ((31*i+i/7)%256)
        }
        val expected = mapOf(
            "kodak_portra_400" to doubleArrayOf(-.12178126,-.138708,-.0645681,-.8798621,-.29767478,-1.7,.36,.06804279,.16883628),
            "kodak_ektar_100" to doubleArrayOf(-.16350204,-.03825964,-.11985366,-.910568,-.26331985,-1.7,.36,.08123789,.15895574),
            "kodak_gold_200" to doubleArrayOf(.10307419,-.02458826,.07502502,-.65565538,-.01352244,-1.54856896,.35656935,.10421076,.19048448),
        )
        for ((id, path) in paths) {
            val model = requireNotNull(ReferenceNet.load(stock(id)) { asset ->
                assertEquals(path, asset)
                assetFile(asset).inputStream()
            })
            assertEquals(path, model.asset)
            assertArrayEquals(id, expected.getValue(id), model.predict(pixels,32), 1e-5)
            assertNull(model.predict(pixels,32,paired = true))
        }
        assertEquals(paths.getValue("kodak_portra_400"), ReferenceNet.ASSET)
    }

    @Test fun missingSwappedOrRepackedWeightsFallBackWithoutAnotherLookup() {
        for ((id, path) in paths) {
            val base = stock(id)
            val bytes = assetFile(path).readBytes()
            fun rejected(raw: ByteArray) {
                val opens = mutableListOf<String>()
                assertNull(ReferenceNet.load(base) { opens.add(it); raw.inputStream() })
                assertEquals(listOf(path), opens)
            }
            for (other in paths.values - path) rejected(assetFile(other).readBytes())
            assertNull(ReferenceNet.load(base) { throw FileNotFoundException(it) })
            rejected(bytes.copyOf(bytes.size-1))
            rejected(bytes+0.toByte())
            rejected(bytes.clone().apply { this[78]++ })
            // Recompute a valid SPN1 checksum: a CRC alone is not a stock identity.
            rejected(bytes.clone().apply {
                this[78]++
                val crc = CRC32()
                crc.update(this, 0, size-4)
                ByteBuffer.wrap(this).putInt(size-4, crc.value.toInt())
            })
            if (path != ReferenceNet.ASSET) assertThrows(IllegalArgumentException::class.java) {
                ReferenceNet.read(bytes.inputStream())
            }
            assertThrows(CancellationException::class.java) {
                ReferenceNet.load(base) { throw CancellationException() }
            }
        }
    }

    @Test fun averagingSaturatedPredictionsStaysInsideMaterialBounds() {
        val saturated = doubleArrayOf(1.7,-1.7,1.7,-1.7,1.7,-1.7,.36,.23,1.5)
        for (n in 1..ReferenceAnalysis.MAX_IMAGES) {
            val averaged = ReferenceNet.average(List(n) { saturated })
            for (i in saturated.indices) assertTrue(kotlin.math.abs(averaged[i]) <= kotlin.math.abs(saturated[i]))
        }
    }
}

internal fun assetFile(path: String): File = generateSequence(File(".").canonicalFile) { it.parentFile }
    .map { it.resolve("engine/src/main/assets/$path") }.first { it.isFile }
