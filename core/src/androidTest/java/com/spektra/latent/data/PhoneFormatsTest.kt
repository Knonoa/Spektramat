package com.spektra.latent.data

import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.spektra.latent.LatentApp
import com.spektra.latent.R
import com.spektra.latent.i18n.tr
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException

@RunWith(AndroidJUnit4::class)
class PhoneFormatsTest {
    @Test fun heicAndAvifAreDiscoveredWithoutExtensionsAndKeepFullSizeForNativeRender() {
        for (asset in listOf("sdr.heic", "sdr.avif", "sdr.webp")) fixture(asset) { file ->
            assertArrayEquals(asset, intArrayOf(64, 32), Decoder.probe(file))
            Decoder.decode(file, 0).use { original ->
                assertEquals(asset, 64, original.width)
                assertEquals(32, original.height)
                val rgb = original.pixels().asFloatBuffer()
                assertTrue("$asset left red", rgb[(16 * 64 + 10) * 3] > 0.45f)
                assertTrue("$asset right blue", rgb[(16 * 64 + 54) * 3 + 2] > 0.35f)
            }
            Decoder.decode(file, 16).use { proxy ->
                assertEquals(16, proxy.width)
                assertEquals(8, proxy.height)
            }
        }
    }

    @Test fun rotatedHeicProbesTheSameDimensionsItDecodes() {
        assumeTrue(Build.VERSION.SDK_INT >= 28)
        fixture("rotated.heic") { file ->
            val dimensions = Decoder.probe(file)
            Decoder.decode(file, 0).use { original ->
                assertEquals("header=${dimensions?.contentToString()} decoded=${original.width}x${original.height}", 64, original.width)
                assertEquals(128, original.height)
                assertArrayEquals(intArrayOf(64, 128), dimensions)
                val rgb = original.pixels().asFloatBuffer()
                assertTrue("blue at top after the irot transform", rgb[(20 * 64 + 30) * 3 + 2] > 0.35f)
                assertTrue("red at bottom after the irot transform", rgb[(100 * 64 + 30) * 3] > 0.45f)
            }
        }
    }

    @Test fun highBitDepthHeicAndAvifUseNativeFloatDecoding() {
        for (asset in listOf("10bit.heic", "10bit.avif")) fixture(asset) { file ->
            val size = Decoder.probe(file)!!
            Decoder.decode(file, 0).use { image ->
                assertArrayEquals(asset, size, intArrayOf(image.width, image.height))
                assertFalse(image.previewOnly)
                val samples = image.pixels().asFloatBuffer()
                assertTrue((0 until samples.limit()).all { samples[it].isFinite() })
            }
        }
    }

    @Test fun markerWithoutGainMapNeverFallsBackToSdr() = fixture("hdr-marker.jpg") { file ->
        assertEquals(PhoneImageFormat.Kind.HdrJpeg, PhoneImageFormat.jpegKind(file))
        for (e in listOf(
            assertThrows(IOException::class.java) { Decoder.probe(file) },
            assertThrows(IOException::class.java) { Decoder.decode(file, 0).close() },
        )) {
            assertEquals(tr(R.string.ui_0901), e.message)
            assertNotNull("The native HDR decoding failure should be retained", e.cause)
        }
    }

    @Test fun adobeGainMapPreservesShadowsHighlightsAndOrientationAtBothSizes() =
        fixture("ultra-hdr-adobe.jpg") { file ->
            assertArrayEquals(intArrayOf(64, 128), Decoder.probe(file))
            for (edge in intArrayOf(0, 64)) Decoder.decode(file, edge).use { img ->
                val step = if (edge == 0) 1 else 2
                assertEquals(64 / step, img.width)
                assertEquals(128 / step, img.height)
                val samples = img.pixels().asFloatBuffer()
                fun pixel(y: Int) = samples[((y / step) * img.width + img.width / 2) * 3]
                assertEquals(-0.0625f, pixel(16), 0.005f)
                assertEquals(0.80094f, pixel(48), 0.015f)
                assertTrue(pixel(80) > 3.60f)
                assertTrue(pixel(112) > 3.15f)
                assertTrue("adjacent superwhite patches remain distinct", pixel(80) - pixel(112) > 0.3f)
            }
        }

    @Test fun isoGainMapAppliesIndependentRgbGainsWhileSdrStillUsesNormalDecoder() {
        fixture("ultra-hdr-iso.jpg") { file ->
            assertArrayEquals(intArrayOf(128, 64), Decoder.probe(file))
            Decoder.decode(file, 0).use { img ->
                val samples = img.pixels().asFloatBuffer()
                val i = (32 * img.width + 112) * 3
                val base = 0.83077f
                assertEquals(base * 4 - .0625f, samples[i], .04f)
                assertEquals(base * 2 - .0625f, samples[i + 1], .04f)
                assertEquals(base - .0625f, samples[i + 2], .04f)
            }
        }
        fixture("ultra-hdr-sdr-control.jpg") { file ->
            assertEquals(PhoneImageFormat.Kind.Jpeg, PhoneImageFormat.jpegKind(file))
            Decoder.decode(file, 0).use { img ->
                val samples = img.pixels().asFloatBuffer()
                assertEquals(0.83077f, samples[(32 * img.width + 112) * 3], .015f)
            }
        }
    }

    @Test fun embeddedMotionHasReadableVideoAndAnIndependentlyDecodableCover() {
        assumeTrue(Build.VERSION.SDK_INT >= 28)
        for (asset in listOf("motion.jpg", "legacy-motion.jpg", "motion.heic")) fixture(asset) { file ->
            val bytes = file.readBytes()
            val clip = MotionPhoto.read(file) ?: error("Missing clip in $asset")
            val retriever = MediaMetadataRetriever()
            try {
                file.inputStream().use { retriever.setDataSource(it.fd, clip.offset, clip.length) }
                assertEquals("yes", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
                assertNotNull(retriever.getFrameAtTime(300_000L)?.also { it.recycle() })
            } finally { retriever.release() }
            if (asset == "motion.heic") {
                // This fixture's coded image is 64×64 with a 64×32 clean aperture.
                // Older Android decoders can ignore the aperture in both still and motion HEIC.
                fixture("sdr.heic") { still ->
                    assertArrayEquals(still.readBytes(), bytes.copyOfRange(0, clip.offset.toInt() - 8))
                    assertArrayEquals(asset, Decoder.probe(still), Decoder.probe(file))
                    for (edge in listOf(0, 16)) Decoder.decode(still, edge).use { expected ->
                        Decoder.decode(file, edge).use { cover ->
                            assertEquals(asset, expected.width, cover.width)
                            assertEquals(asset, expected.height, cover.height)
                            assertEquals(asset, expected.pixels().asFloatBuffer(), cover.pixels().asFloatBuffer())
                        }
                    }
                }
            } else {
                assertArrayEquals(asset, intArrayOf(64, 32), Decoder.probe(file))
                Decoder.decode(file, 0).use { assertEquals(asset, 64, it.width); assertEquals(asset, 32, it.height) }
                Decoder.decode(file, 16).use { assertEquals(asset, 16, it.width); assertEquals(asset, 8, it.height) }
            }
            assertArrayEquals(bytes, file.readBytes())
        }
        fixture("sdr.heic") { assertNull(MotionPhoto.read(it)) }
        fixture("motion.jpg") { file ->
            val clip = MotionPhoto.read(file)!!
            file.writeBytes(file.readBytes().copyOf(clip.offset.toInt()))
            assertNull(MotionPhoto.read(file))
            Decoder.decode(file, 0).use { assertEquals(64, it.width) }
        }
    }

    private fun fixture(asset: String, check: (File) -> Unit) {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        val file = File.createTempFile("phone-format-", null, app.cacheDir)
        try {
            InstrumentationRegistry.getInstrumentation().context.assets.open("phone-formats/$asset").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            check(file)
        } finally { file.delete() }
    }
}
