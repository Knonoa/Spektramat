package com.spektra.latent.engine

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.LatentApp
import com.spektra.latent.Startup
import com.spektra.latent.data.Decoder
import com.spektra.latent.model.DateBack
import com.spektra.latent.model.Edge
import com.spektra.latent.model.Look
import com.spektra.latent.model.Shooting
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DateBackRenderingTest {
    @Test fun dateFacesAndEffectsReachTheRenderedImage() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        withTimeout(120_000) { app.startup.first { it is Startup.Ready } }
        val directory = File(app.getExternalFilesDir(null), "date-back-check").apply { mkdirs() }
        val source = File(directory, "source.png")
        Bitmap.createBitmap(720, 480, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(90, 104, 120))
            source.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }; recycle()
        }
        val look = Look(film = "kodak_portra_400", grain = 0f, halation = 0f, glare = 0f,
            edge = Edge(on = true), date = DateBack(on = true, manual = "2026-11-30"))
        val shot = Shooting(2026, 11, 30)
        fun render(l: Look, name: String): Bitmap = Decoder.decode(source, 720, false, l.aspect).use {
            FilmEngine.develop(it, l.photoGrade(), l.photoOrder(13L, shot, 3, 1), l.finish(), l.finishTable(), lane = FilmEngine.THUMB)
        }.also { result -> File(directory, "$name.png").outputStream().use { result.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        val plain = render(look.copy(date = DateBack()), "plain")
        fun different(a: Bitmap, b: Bitmap): Int {
            assertEquals(a.width, b.width); assertEquals(a.height, b.height)
            var n = 0
            for (y in 0 until a.height) for (x in 0 until a.width) {
                val c = a.getPixel(x, y); val d = b.getPixel(x, y)
                if (maxOf(kotlin.math.abs(Color.red(c) - Color.red(d)), kotlin.math.abs(Color.green(c) - Color.green(d)), kotlin.math.abs(Color.blue(c) - Color.blue(d))) > 5) n++
            }
            return n
        }
        for (face in listOf("lcd", "dots")) {
            val l = look.copy(date = look.date.copy(face = face))
            val stamped = render(l, face)
            val count = different(plain, stamped)
            println("DATE_BACK $face visible pixels=$count")
            assertTrue("$face date must be visible, changed=$count", count > 30)
            val effects = render(l.copy(date = l.date.copy(glow = 80f, leaks = 60f, brightness = 5f, size = 150f)), "$face-effects")
            assertTrue("Date controls must change rendered pixels", different(stamped, effects) > 30)
            effects.recycle(); stamped.recycle()
        }
        plain.recycle()
    }

    @Test fun opacityWorksOnWhiteAndBlackWithoutChangingTheRestOfThePrint() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        withTimeout(120_000) { app.startup.first { it is Startup.Ready } }
        val dir = File(app.getExternalFilesDir(null), "date-back-check").apply { mkdirs() }
        val shot = Shooting(2026, 12, 17, .008, 2.8, 3, .3, 35.0)
        for ((name, color) in listOf("white" to Color.WHITE, "black" to Color.BLACK)) {
            val source = File(dir, "$name.png")
            Bitmap.createBitmap(720, 480, Bitmap.Config.ARGB_8888).apply {
                eraseColor(color)
                source.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }
                recycle()
            }
            Decoder.decode(source, 720, false, "").use { decoded ->
                for (stock in listOf("kodak_portra_400", "kodak_tri_x_400", "lut:fuji_superia_400")) {
                    val film = Look().withFilm(stock).copy(grain = 0f, halation = 0f, glare = 0f)
                    fun render(back: DateBack, edge: Boolean = false): Bitmap {
                        val l = film.copy(date = back, edge = Edge(on = edge))
                        return FilmEngine.develop(decoded, l.photoGrade(), l.photoOrder(13L, shot, 3, 1),
                            l.finish(), l.finishTable(), lane = FilmEngine.THUMB)
                    }
                    val stamp = DateBack(on = true, withData = true, size = 140f)
                    val hidden = stamp.copy(opacity = 0f, glow = 100f, leaks = 100f)
                    assertTrue(film.copy(date = hidden).rebate(shot).dateBounds(720, 480, 35f).isEmpty())
                    val plain = render(DateBack())
                    assertTrue(plain.sameAs(render(hidden)))
                    val half = render(stamp.copy(opacity = 45f))
                    val full = render(stamp)
                    File(dir, "$name-${stock.replace(':','-')}.png").outputStream().use {
                        full.compress(Bitmap.CompressFormat.PNG, 100, it)
                    }
                    var visible = 0
                    var strength = 0L
                    var partial = 0L
                    for (y in 0 until plain.height) for (x in 0 until plain.width) {
                        val original = plain.getPixel(x,y)
                        fun difference(pixel: Int) = kotlin.math.abs(Color.red(pixel) - Color.red(original)) +
                            kotlin.math.abs(Color.green(pixel) - Color.green(original)) +
                            kotlin.math.abs(Color.blue(pixel) - Color.blue(original))
                        val delta = difference(full.getPixel(x,y))
                        if (delta > 45) visible++
                        strength += delta
                        partial += difference(half.getPixel(x,y))
                    }
                    assertTrue("$name $stock visible pixels=$visible", visible > 100)
                    assertTrue("$name $stock full=$strength partial=$partial", partial in 1 until strength)
                    assertEquals(plain.getPixel(25,25), full.getPixel(25,25))
                    assertTrue(plain.sameAs(render(hidden)))
                    val bareEdge = render(DateBack(), true)
                    assertTrue(bareEdge.sameAs(render(hidden, true)))
                    listOf(plain, half, full, bareEdge).forEach { it.recycle() }
                }
            }
        }
    }
}
