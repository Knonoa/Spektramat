package com.spektra.latent.data

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.spektra.latent.LatentApp
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.model.Look
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.pow
import kotlin.math.exp

@RunWith(AndroidJUnit4::class)
class HdrFormatsTest {
    @Test fun highBitHeifAvifAndPngPreserveTransferPrecisionAndHighlights() {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        assertNull(FilmEngine.start(app))
        for (depth in listOf(10, 12, 16)) for (ext in (if (depth == 16) listOf("png") else listOf("heic", "avif"))) for (transfer in listOf("sdr", "pq", "hlg")) {
            if (depth == 16 && transfer == "sdr") continue
            val name = "${depth}bit-$transfer.$ext"
            val file = File(app.cacheDir, "hdr-${System.nanoTime()}.$ext")
            try {
                InstrumentationRegistry.getInstrumentation().context.assets.open("hdr-formats/$name").use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
                assertArrayEquals(name, intArrayOf(256, 64), Decoder.probe(file))
                for (edge in listOf(0, 128)) Decoder.decode(file, edge).use { image ->
                    val s = if (edge == 0) 1 else 2
                    val samples = image.pixels().asFloatBuffer()
                    fun patch(i: Int) = samples[((32 / s) * image.width + (i * 32 + 16) / s) * 3]
                    assertFalse(image.previewOnly)
                    assertTrue("$name/$edge adjacent ${depth}bit codes collapsed", patch(4) > patch(3))
                    assertEquals("$name midtone", linear((1 shl (depth-1)).toDouble() / ((1 shl depth)-1), transfer).toFloat(), patch(3), .015f)
                    assertEquals("$name white", linear(1.0, transfer).toFloat(), patch(7), .1f)
                    if (transfer != "sdr") assertTrue("$name high whites lost", patch(7) > 4f)
                    if (edge == 0 && transfer == "pq") {
                        // Once the user lowers exposure, distinct HDR whites must become
                        // visible rather than all having been clipped to the same input white.
                        val before = FloatArray(samples.limit()).also { samples.duplicate().get(it) }
                        val look = Look(exposure = -6f)
                        val shown = FilmEngine.adjustPhoto(image, look.grade(0f), look.finish(), look.finishTable())
                        try {
                            val a = android.graphics.Color.red(shown.getPixel(208, 32))
                            val b = android.graphics.Color.red(shown.getPixel(240, 32))
                            assertTrue("$name HDR recovery lost: $a/$b", b > a + 10)
                        } finally { shown.recycle() }
                        assertArrayEquals(before, FloatArray(samples.limit()).also { samples.duplicate().get(it) }, 0f)
                    }
                }
            } finally { file.delete() }
        }
    }
    @Test fun nativeYuvConversionKeepsFootroomAndHeadroom() {
        val app=ApplicationProvider.getApplicationContext<LatentApp>()
        assertNull(FilmEngine.start(app))
        for(name in listOf("extended-yuv.avif","limited-yuv.avif")) {
            val file=File(app.cacheDir,name)
            try {
                InstrumentationRegistry.getInstrumentation().context.assets.open("hdr-formats/$name").use { input -> file.outputStream().use { input.copyTo(it) } }
                val limited=name.startsWith("limited")
                val y=if(limited) (512.0-64)/876 else 512.0/1023
                val cb=-512.0/(if(limited)896 else 1023)
                val cr=511.0/(if(limited)896 else 1023)
                val r=y+2*(1-.2627)*cr
                val b=y+2*(1-.0593)*cb
                val g=(y-.2627*r-.0593*b)/.678
                val expected=floatArrayOf((1.660491*r-.587641*g-.072850*b).toFloat(),
                    (-.124550*r+1.132900*g-.008349*b).toFloat(),(-.018151*r-.100579*g+1.118730*b).toFloat())
                for(edge in listOf(0,8)) Decoder.decode(file,edge).use { image ->
                    val p=image.pixels().asFloatBuffer()
                    for(c in 0..2) assertEquals("$name channel $c",expected[c],p[c],.003f)
                    assertTrue(p[0]>1f);assertTrue(p[2]<0f)
                }
            } finally {file.delete()}
        }
    }
    @Test fun heicGainMapsReconstructAppleAndIsoHighlights() {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        assertNull(FilmEngine.start(app))
        for (name in listOf("apple-gain.heic", "apple-exif-gain.heic", "iso-gain.heic", "iso-gain.avif")) {
            val file = File(app.cacheDir, name)
            try {
                InstrumentationRegistry.getInstrumentation().context.assets.open("hdr-formats/$name").use { input ->
                    file.outputStream().use { input.copyTo(it) }
                }
                assertArrayEquals(name, intArrayOf(256, 64), Decoder.probe(file))
                Decoder.decode(file, 0).use { image ->
                    val data = image.pixels().asFloatBuffer()
                    val mid = data[(32*256+112)*3]
                    val g = 512/1023.0
                    val headroom = if (name.contains("exif")) 8.0 else 4.0
                    val boost = if (name.startsWith("apple")) 1+(headroom-1)*g.pow(1.961) else 2.0.pow(2*g)
                    assertEquals(name, (linear(g,"sdr")*boost).toFloat(), mid, .02f)
                    assertEquals(name, headroom.toFloat(), data[(32*256+240)*3], .05f)
                    assertFalse(image.previewOnly)
                }
            } finally { file.delete() }
        }
    }
    @Test fun wideColorKeepsNegativeAndSuperwhiteChannels() {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        assertNull(FilmEngine.start(app))
        val file = File(app.cacheDir,"wide-color.png")
        try {
            InstrumentationRegistry.getInstrumentation().context.assets.open("hdr-formats/wide-color.png").use { input -> file.outputStream().use { input.copyTo(it) } }
            for (edge in listOf(0,8)) Decoder.decode(file,edge).use { image ->
                val p=image.pixels().asFloatBuffer()
                assertEquals(1.6605f,p[0],.002f)
                assertEquals(-.1246f,p[1],.002f)
                assertEquals(-.0182f,p[2],.002f)
            }
        } finally { file.delete() }
    }
    private fun linear(v: Double, transfer: String) = when (transfer) {
        "pq" -> { val p=v.pow(1/78.84375); ((p-.8359375).coerceAtLeast(0.0)/(18.8515625-18.6875*p)).pow(1/.1593017578125)*10000/203 }
        "hlg" -> (if (v<=.5) v*v/3 else (exp((v-.55991073)/.17883277)+.28466892)/12).pow(1.2)*1000/203
        else -> if (v<=.04045) v/12.92 else ((v+.055)/1.055).pow(2.4)
    }
}
