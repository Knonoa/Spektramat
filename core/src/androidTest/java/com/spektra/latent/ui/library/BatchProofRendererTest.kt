package com.spektra.latent.ui.library

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.data.Frame
import com.spektra.latent.data.SceneMeter
import com.spektra.latent.data.SyncPart
import com.spektra.latent.data.SyncPlan
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.LutTexture
import com.spektra.latent.model.Look
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class BatchProofRendererTest {
    @Test fun pairedProxiesStayDistinctAndSmartPreviewLeavesSourcesAlone() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        assertNull(FilmEngine.start(app))
        val dir = File(app.cacheDir, "batch-proof-${System.nanoTime()}")
        check(dir.mkdir())
        fun write(file: File, level: Int) {
            val image = Bitmap.createBitmap(640, 320, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(Color.rgb(level, level, level))
                file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { image.recycle() }
        }
        fun frame(id: Long): Frame {
            val file = File(dir, "$id.png")
            return Frame(id, 7L, id.toInt(), file, file.name, false, 640, 320, 0L, "", "", 0, 0.0, 0.0, 0.0,
                0f, Look(), File(dir, "$id-thumb.jpg"), 1)
        }
        val ref = frame(1)
        val missing = frame(2)
        val other = frame(3)
        val selected = listOf(ref, missing, other)
        val result = mutableMapOf<Long, ProofResult<ProofPlates>>()
        fun images(frame: Frame) = (result.getValue(frame.id) as ProofResult.Ready).value
        try {
            write(ref.file, 165)
            write(other.file, 72)
            val original = other.file.readBytes()
            val group = BatchProof.selection(7L, selected)!!.group(0)
            renderProofGroup(app, group, result)
            val first = images(ref)
            assertEquals(ProofResult.Failure.Source, result[missing.id])
            assertEquals(448, first.before.width)
            assertEquals(224, first.after.height)
            assertFalse(first.before.asAndroidBitmap().sameAs(images(other).before.asAndroidBitmap()))
            assertFalse(first.after.asAndroidBitmap().sameAs(images(other).after.asAndroidBitmap()))

            write(missing.file, 120)
            result.remove(missing.id)
            renderProofGroup(app, group, result)
            assertSame(first, images(ref))
            assertTrue(result.values.all { it is ProofResult.Ready })

            val readings = mapOf(ref.id to SceneMeter(.3f, .6f, null, null), other.id to SceneMeter(.1f, .2f, null, null))
            val plan = SyncPlan(ref, listOf(other), SyncPart.defaults, false, readings)
            val sync = BatchProof.sync(plan)!!.group(0)
            assertSame(plan.changes.single().second, sync.last().after)
            result.clear()
            renderProofGroup(app, sync, result)
            assertSame(images(ref).before.asAndroidBitmap(), images(ref).after.asAndroidBitmap())
            assertFalse(images(other).before.asAndroidBitmap().sameAs(images(other).after.asAndroidBitmap()))
            assertEquals(Look(), other.look)

            val stocks = FilmEngine.catalog.luts.filterNot { it.custom }
            val textured = ref.copy(look = Look(film = stocks[0].id, lutTexture = LutTexture(enabled = true, grain = 150f)))
            val target = other.copy(look = Look(film = stocks[1].id, lutIntensity = 61f))
            val onlyTexture = SyncPlan(textured, listOf(target), emptySet(), false, textureOnly = true)
            val plates = BatchProof.sync(onlyTexture)!!.group(0)
            result.clear()
            renderProofGroup(app, plates, result)
            assertEquals(target.look.copy(lutTexture = textured.look.lutTexture), plates.last().after)
            assertFalse("A colour-only cube cannot preview a grain edit",
                images(target).before.asAndroidBitmap().sameAs(images(target).after.asAndroidBitmap()))
            assertEquals(1, other.revision)
            assertArrayEquals(original, other.file.readBytes())
            assertTrue(selected.none { it.thumb.exists() })
        } finally {
            selected.forEach { it.file.delete() }
            dir.delete()
        }
    }
}
