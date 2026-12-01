package com.spektra.latent.data

import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.spektra.latent.LatentApp
import com.spektra.latent.Startup
import com.spektra.latent.engine.PhotoModel
import com.spektra.latent.model.Look
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/** Optional real-camera samples pushed into the test application's external files. */
@RunWith(AndroidJUnit4::class)
class PhoneHdrSamplesTest {
    @Test fun originalCameraHdrDecodesEditsAndExports() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        val directory = File(app.filesDir, "hdr-samples")
        Log.i("PhoneHdrSamplesTest", "Samples context=${app.packageName}, directory=$directory")
        val samples = directory.listFiles()?.filter { it.extension == "jpg" }.orEmpty()
        assumeTrue("Push the optional camera samples before running this test", samples.isNotEmpty())
        val ready = withTimeout(120_000) { app.startup.first { it is Startup.Ready } as Startup.Ready }
        for (file in samples) {
            val hash = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
            assertEquals(file.name, PhoneImageFormat.Kind.HdrJpeg, PhoneImageFormat.jpegKind(file))
            val size = Decoder.probe(file)!!
            var hi = Float.NEGATIVE_INFINITY
            Decoder.decode(file, 0).use { image ->
                assertEquals(size[0], image.width); assertEquals(size[1], image.height)
                assertFalse(image.previewOnly)
                val p = image.pixels().asFloatBuffer()
                for (i in 0 until p.limit()) { assertTrue(p[i].isFinite()); hi = maxOf(hi, p[i]) }
                assertTrue("${file.name}: lost HDR highlights $hi", hi > 1f)
            }
            Decoder.decode(file, 256).use { image ->
                assertEquals(256, maxOf(image.width, image.height)); assertFalse(image.previewOnly)
            }
            val look = Look(grain=0f,halation=0f,glare=0f,interLayer=0f,model=PhotoModel(outputCctfEncoding=false))
            val frame = Frame(-88772L,-1L,1,file,file.name,false,size[0],size[1],0L,"","",0,0.0,0.0,0.0,0f,look,file,1)
            for (format in PrintFormat.entries) {
                val printed = Printer.print(app, ready.library, frame, look, 512, format) {}
                try {
                    assertTrue(printed.inGallery)
                    assertEquals(512,maxOf(printed.width,printed.height))
                    assertTrue(app.contentResolver.openInputStream(printed.uri)!!.use { it.read() } >= 0)
                } finally { printed.shown.recycle(); app.contentResolver.delete(printed.uri,null,null) }
            }
            assertArrayEquals(hash, MessageDigest.getInstance("SHA-256").digest(file.readBytes()))
            Log.i("PhoneHdrSamplesTest", "${file.name}: ${size[0]}x${size[1]}, HDR max=$hi, JPEG/PNG/DNG exports passed")
        }
    }
}
