package com.spektra.latent.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Canvas
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.spektra.latent.LatentApp
import com.spektra.latent.Startup
import com.spektra.latent.model.DateBack
import com.spektra.latent.model.Shooting
import com.spektra.latent.model.FilmStrip
import com.spektra.latent.model.Look
import com.spektra.latent.model.StripEdge
import com.spektra.latent.model.StripFrame
import com.spektra.latent.model.StripGate
import com.spektra.latent.model.StripLayout
import com.spektra.latent.model.StripMode
import com.spektra.latent.model.StripProfile
import com.spektra.latent.model.StripStock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class FilmStripTest {
    @Test fun sleeveWrapsInOrderAndReservesTheEmptyPocketPositions() {
        val frames = (1L..5).map { StripFrame(it) }
        val strip = FilmStrip("wrap", frames, StripMode.Sleeve, perRow = 2)
        val layout = StripLayout.output(strip)
        assertEquals(3, layout.rows)
        assertEquals(2, layout.columns)
        assertEquals(layout.cells[0].x, layout.cells[4].x)
        assertEquals(layout.cells[1].y, layout.cells[0].y)
        assertTrue(layout.cells[2].y > layout.cells[0].bottom)
        assertTrue(layout.occupiedLength(2) < layout.rail(2).w)
        assertEquals(listOf(2, 2, 1), List(layout.rows, layout::occupiedIn))
        for (mode in StripMode.entries) {
            val biggest = StripLayout.output(FilmStrip("max", (1L..36).map { StripFrame(it) }, mode, perRow = 1))
            assertTrue(biggest.width <= StripLayout.MAX_EDGE && biggest.height <= StripLayout.MAX_EDGE)
            assertTrue(biggest.width * biggest.height <= StripLayout.MAX_PIXELS)
            assertTrue(biggest.cells.all { it.x >= 0 && it.right <= biggest.width && it.y >= 0 && it.bottom <= biggest.height })
        }
        val left = StripFrame(1, zoom = 2f, x = -1f, y = -1f).crop(80, 120, vertical = false)
        val right = StripFrame(1, zoom = 2f, x = 1f, y = 1f).crop(80, 120, vertical = false)
        assertEquals(0, left.x)
        assertEquals(0, left.y)
        assertEquals(80, right.right)
        assertEquals(120, right.bottom)
    }

    @Test fun viewingRollKeepsItsOrderAndExactGateThroughQueueSerialization() {
        val frames = listOf(40L, 3L, 91L, 12L, 6L).map(::StripFrame)
        val strip = FilmStrip("Viewing roll", frames, StripMode.Sleeve, perRow = 2,
            gate = StripGate.Wide, edge = StripEdge.Perforated, gateShape = "rounded",
            dateBack = DateBack(on = true, face = "dots", order = "dhm"))
        val restored = FilmStrip.fromJson(strip.toJson())
        assertEquals(strip, restored)
        assertEquals(listOf(40L, 3L, 91L, 12L, 6L), restored.frames.map { it.id })
        val layout = StripLayout(restored.mode, frames.size, restored.perRow, 4, restored.gate, restored.edge)
        assertEquals(listOf(2, 2, 1), List(layout.rows, layout::occupiedIn))
        assertTrue(layout.cells.all { it.w * 9 == it.h * 16 })
        val bitmap = Bitmap.createBitmap(layout.width, layout.height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            StripArt.draw(canvas, layout, restored) { null }
            val last = layout.rail(layout.rows - 1)
            val hole = bitmap.getPixel(15, last.y + 13)
            val base = bitmap.getPixel(1, last.y + 13)
            assertNotEquals(hole, base)
            assertEquals(hole, bitmap.getPixel(last.right - 1, last.y + 13))
            StripArt.draw(canvas, layout, restored, negative = true) { null }
            assertNotEquals(base, bitmap.getPixel(1, last.y + 13))
            assertEquals(hole, bitmap.getPixel(15, last.y + 13))
        } finally { bitmap.recycle() }
    }

    @Test fun lightTableShowsThrough135PerforationsAndTheGapsBetweenRows() {
        val strip = FilmStrip("Light table", (1L..3).map(::StripFrame), StripMode.Sleeve, perRow = 2,
            profile = StripProfile.Full135)
        val backlight = Color.rgb(191, 216, 241)
        for (stock in listOf(StripProfile.Full135, StripProfile.Six7)) {
            val roll = strip.withProfile(stock)
            val layout = StripLayout(roll, 12)
            val bmp = Bitmap.createBitmap(layout.width, layout.height, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bmp)
                canvas.drawColor(backlight)
                StripArt.draw(canvas, layout, roll, onLightTable = true) { null }
                val first = layout.rail(0)
                val second = layout.rail(1)
                val holeX = first.x + 48
                val holeY = first.y + 82
                assertEquals(stock == StripProfile.Full135, bmp.getPixel(holeX, holeY) == backlight)
                assertNotEquals(backlight, bmp.getPixel(first.x + 5, holeY))
                assertEquals(backlight, bmp.getPixel(48, (first.bottom + second.y) / 2))
                assertEquals(backlight, bmp.getPixel(second.right - 10, second.y + second.h / 2))
                StripArt.draw(canvas, layout, roll) { null }
                assertNotEquals(backlight, bmp.getPixel(48, (first.bottom + second.y) / 2))
            } finally { bmp.recycle() }
        }
    }

    @Test fun dateBackUsesEachOriginalsTimeAndDoesNotPrintOnXpanOrBorderless() {
        val strip = FilmStrip("Date back", (1L..2).map(::StripFrame), profile = StripProfile.Full135,
            dateBack = DateBack(on = true, order = "dhm"))
        val shot = Shooting(2025, 10, 3, hour = 8, minute = 5)
        assertEquals("3 08:05", shot.dateText("dhm"))
        assertEquals("3 10 '25", shot.dateText("dmy"))
        assertEquals("", Shooting(2025, 10, 3).dateText("dhm"))
        assertTrue(strip.backFor(Look())!!.on)
        assertNull(strip.copy(dateBack = DateBack(on = true, opacity = 0f)).backFor(Look()))
        val custom = strip.copy(dateBack = DateBack(on = true, withData = true, opacity = 38f))
        assertEquals(custom.dateBack, FilmStrip.fromJson(custom.toJson()).dateBack)
        assertNull(strip.withProfile(StripProfile.Pano135).backFor(Look()))
        assertNull(strip.withStock(StripStock.Borderless).backFor(Look()))
        assertEquals("135_xpan", StripProfile.Pano135.format.wire)
    }

    private val gates = mapOf(
        StripGate.Classic to (3 to 2), StripGate.FourThree to (4 to 3), StripGate.FiveFour to (5 to 4),
        StripGate.Square to (1 to 1), StripGate.Wide to (16 to 9), StripGate.Panorama to (65 to 24),
    )

    @Test fun allGatesStayExactAtMaximumRollLength() {
        assertEquals(StripGate.entries.toSet(), gates.keys)
        for ((gate, ratio) in gates) for (mode in StripMode.entries) for (edge in StripEdge.entries) {
            for (perRow in listOf(1, 5, 36)) {
                val frames = List(36) { StripFrame((it + 1).toLong()) }
                val strip = FilmStrip("Full roll", frames, mode, perRow, gate = gate, edge = edge)
                val layout = StripLayout.output(strip)
                val label = "${gate.label} $mode $edge / $perRow"
                val (w, h) = if (mode == StripMode.Vertical) ratio.second to ratio.first else ratio
                val cols = if (mode == StripMode.Sleeve) perRow else frames.size
                assertEquals(label, (frames.size + cols - 1) / cols, layout.rows)
                assertTrue(label, layout.width <= StripLayout.MAX_EDGE && layout.height <= StripLayout.MAX_EDGE)
                assertTrue(label, layout.width.toLong() * layout.height <= StripLayout.MAX_PIXELS)
                layout.cells.forEachIndexed { i, cell ->
                    assertEquals(label, cell.w * h, cell.h * w)
                    assertTrue(label, cell.x >= 0 && cell.y >= 0 && cell.right <= layout.width && cell.bottom <= layout.height)
                    if (i > 0) {
                        val previous = layout.cells[i - 1]
                        assertTrue(label, when {
                            layout.vertical -> cell.y > previous.bottom
                            i % cols == 0 -> cell.y > previous.bottom && cell.x == layout.cells[0].x
                            else -> cell.y == previous.y && cell.x > previous.right
                        })
                    }
                    for ((sourceW, sourceH) in listOf(4032 to 3024, 3024 to 4032)) {
                        val crop = frames[i].crop(sourceW, sourceH, w.toDouble() / h)
                        assertTrue(label, crop.x >= 0 && crop.y >= 0 && crop.right <= sourceW && crop.bottom <= sourceH)
                        assertTrue(label, kotlin.math.abs(crop.w * h - crop.h * w) <= maxOf(w, h))
                    }
                }
            }
        }
    }

    @Test fun physicalProfilesFit36FramesAndPreserveTheApertureAndTrackWidth() {
        val frames = (1L..36).map(::StripFrame)
        for (profile in StripProfile.entries) {
            val draft = FilmStrip("Physical roll", frames).withStock(profile.stock).withProfile(profile)
            assertEquals(profile, FilmStrip.fromJson(draft.toJson()).profile)
            val base = StripLayout(draft, 1)
            assertEquals(if (profile.stock == StripStock.Film135) 70 else 122, base.track)
            assertEquals(profile.gap, base.cells[1].x - base.cells[0].right)
            assertEquals(profile.along, base.cells[0].w)
            assertEquals(profile.across, base.cells[0].h)
            assertEquals((base.track - profile.across) / 2, base.rebate)
            for (mode in StripMode.entries) for (perRow in 1..36) {
                val layout = StripLayout.output(draft.copy(mode = mode, perRow = perRow))
                val label = "${profile.label} $mode / $perRow"
                val (w, h) = if (mode == StripMode.Vertical) profile.across to profile.along else profile.along to profile.across
                val cols = if (mode == StripMode.Sleeve) perRow else frames.size
                assertEquals(label, (frames.size + cols - 1) / cols, layout.rows)
                assertTrue(label, maxOf(layout.width, layout.height) <= StripLayout.MAX_EDGE)
                assertTrue(label, layout.width.toLong() * layout.height <= StripLayout.MAX_PIXELS)
                layout.cells.forEachIndexed { i, cell ->
                    assertEquals(label, cell.w * h, cell.h * w)
                    assertTrue(label, cell.x >= 0 && cell.y >= 0 && cell.right <= layout.width && cell.bottom <= layout.height)
                    if (i > 0) {
                        val prior = layout.cells[i - 1]
                        assertTrue(label, when {
                            layout.vertical || i % cols == 0 -> cell.y > prior.bottom
                            else -> cell.y == prior.y && cell.x > prior.right
                        })
                    }
                }
            }
        }
        assertEquals(StripEdge.Clean, FilmStrip("custom", frames).withProfile(StripProfile.Six6)
            .withStock(StripStock.Borderless).viewingEdge)
    }

    @Test fun only135HasTwoRowsOfSprocketsEvenWithConflictingSavedEdge() {
        for (profile in StripProfile.entries) for (mode in StripMode.entries) for (negative in listOf(false, true)) {
            val strip = FilmStrip("Roll", (1L..3).map(::StripFrame), mode, perRow = 2,
                edge = StripEdge.Perforated, profile = profile)
            val restored = FilmStrip.fromJson(strip.toJson().put("edge", "Perforated"))
            val layout = StripLayout(restored, 10)
            val bitmap = Bitmap.createBitmap(layout.width, layout.height, Bitmap.Config.ARGB_8888)
            try {
                StripArt.draw(Canvas(bitmap), layout, restored, negative = negative) { null }
                val board = Color.rgb(234, 228, 213)
                val rail = layout.rail(0)
                val widthAcross = layout.track * 10
                for ((across, atHoleDepth) in listOf(3 to false, widthAcross - 4 to false,
                        60 to true, widthAcross - 61 to true)) {
                    val pixel = if (layout.vertical) bitmap.getPixel(rail.right - 1 - across, rail.y + 34)
                        else bitmap.getPixel(rail.x + 34, rail.y + across)
                    assertEquals("${profile.label} $mode negative=$negative",
                        profile.stock == StripStock.Film135 && atHoleDepth, pixel == board)
                }
            } finally { bitmap.recycle() }
        }
    }

    @Test fun allGatesAndPhysicalProfilesExportJpegAndSixteenBitPngFromMixedOrientationOriginals() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        val ready = withTimeout(25_000) { app.startup.first { it !is Startup.Loading } } as Startup.Ready
        val project = ready.library.createProject("Roll aspect checks")
        val artifacts = mutableListOf<Uri>()
        try {
            val level = listOf(72, 120, 168)
            val frames = level.mapIndexed { i, grey ->
                val file = File.createTempFile("strip-gate", ".png", app.cacheDir)
                val (width, height) = if (i % 2 == 0) 480 to 320 else 320 to 480
                val source = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    source.eraseColor(Color.rgb(grey, grey, grey))
                    file.outputStream().use { assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    val look = Look(grain = 0f, halation = 0f, glare = 0f, aspect = "1:1")
                    checkNotNull(ready.library.addCapture(file, "gate-${i + 1}.png", look, 0f, project))
                } finally { file.delete(); source.recycle() }
            }
            val ordered = listOf(frames[2], frames[0], frames[1])
            val base = FilmStrip("Exposure test", ordered.map { StripFrame(it.id) }, StripMode.Sleeve, perRow = 2)
            val formats = gates.map { (gate, ratio) -> base.copy(name = gate.label, gate = gate, edge = StripEdge.Clean) to ratio } +
                StripProfile.entries.map { profile -> base.copy(name = profile.name).withProfile(profile) to (profile.along to profile.across) }
            for ((strip, ratio) in formats) for (format in listOf(PrintFormat.JPEG, PrintFormat.PNG)) {
                val stages = mutableListOf<Int>()
                val printed = withTimeout(75_000) { StripPrinter.print(app, strip, ordered, format, false, { false }, stages::add) }
                artifacts += printed.uri
                val label = "${strip.gateLabel} $format"
                val layout = StripLayout.output(strip)
                assertTrue(label, printed.inGallery)
                assertEquals(label, listOf(1, 2, 3), stages)
                val header = ByteArray(26)
                app.contentResolver.openInputStream(printed.uri)!!.use { java.io.DataInputStream(it).readFully(header) }
                if (format == PrintFormat.PNG) {
                    assertEquals(label, 16, header[24].toInt())
                } else {
                    assertEquals(label, 0xff, header[0].toInt() and 255)
                    assertEquals(label, 0xd8, header[1].toInt() and 255)
                }
                val bitmap = app.contentResolver.openInputStream(printed.uri)!!.use { BitmapFactory.decodeStream(it) }!!
                try {
                    assertEquals(label, layout.width, bitmap.width)
                    assertEquals(label, layout.height, bitmap.height)
                    val (w, h) = ratio
                    assertTrue(label, layout.cells.all { it.w * h == it.h * w })
                    val brightness = layout.cells.map { cell ->
                        bitmap.getPixel(cell.x + cell.w / 2, cell.y + cell.h / 2).let {
                            Color.red(it) + Color.green(it) + Color.blue(it)
                        }
                    }
                    assertTrue("$label: $brightness", brightness[0] > brightness[2] && brightness[2] > brightness[1])
                    val rowBackground = bitmap.getPixel(layout.cells[1].x + layout.cells[1].w / 2, layout.cells[2].y + layout.cells[2].h / 2)
                    assertTrue(label, Color.red(rowBackground) > 210 && Color.green(rowBackground) > 205)
                } finally { bitmap.recycle() }
                println("$label ${printed.width}x${printed.height}, cell ${layout.cells[0].w}x${layout.cells[0].h}")
            }
            frames.forEach { assertEquals(it.look, ready.library.frame(it.id)?.look) }
        } finally {
            for (uri in artifacts) app.contentResolver.delete(uri, null, null)
            ready.library.removeProject(project, deleteFiles = true)
        }
    }

    @Test fun cropResamplesInLinearLightAndKeepsSignedAndOverWhiteSamples() {
        val model = com.spektra.latent.engine.PhotoModel(outputCctfEncoding = false)
        val samples = floatArrayOf(.9f, .9f, .9f, -.4f, .3f, 2.1f, -.2f, .7f, 1.5f)
        com.spektra.latent.engine.FilmEngine.outputPixels(3, 1, samples, model).use { image ->
            image.cropScaled(1, 0, 2, 1, 1, 1).use { chosen ->
                val actual = FloatArray(3).also { chosen.pixels().asFloatBuffer().get(it) }
                assertArrayEquals(floatArrayOf(-.3f, .5f, 1.8f), actual, .00001f)
            }
        }
        val encoded = floatArrayOf(0f, 0f, 0f, 1f, 1f, 1f)
        com.spektra.latent.engine.FilmEngine.outputPixels(2, 1, encoded, model.copy(outputCctfEncoding = true)).use { image ->
            image.cropScaled(0, 0, 2, 1, 1, 1).use { chosen ->
                assertEquals(.735357f, chosen.pixels().asFloatBuffer().get(0), .00001f)
            }
        }
    }

    @Test fun queueComposesFiveOriginalsIntoOneSixteenBitSleeveAndOneJpegRoll() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<LatentApp>()
        val ready = withTimeout(25_000) { app.startup.first { it !is Startup.Loading } } as Startup.Ready
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val prefs = app.getSharedPreferences("print-queue", Context.MODE_PRIVATE)
        val old = prefs.getString("orders", null)
        val appearance = app.getSharedPreferences("appearance", Context.MODE_PRIVATE)
        val priorCheck = appearance.getBoolean(HIGHLIGHT_PREF, false)
        val project = ready.library.createProject("Strip instrumentation")
        val created = mutableListOf<Frame>()
        val artifacts = mutableListOf<Uri>()
        try {
            val look = Look(grain = 0f, halation = 0f, glare = 0f)
            for (i in 0..4) {
                val file = File.createTempFile("strip-test", ".png", app.cacheDir)
                val original = Bitmap.createBitmap(if (i % 2 == 0) 120 else 80, if (i % 2 == 0) 80 else 120, Bitmap.Config.ARGB_8888)
                original.eraseColor(Color.rgb(35 + i * 47, 35 + i * 47, 35 + i * 47))
                try {
                    file.outputStream().use { assertTrue(original.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    created += checkNotNull(ready.library.addCapture(file, "strip-${i + 1}.png", look, 0f, project))
                } finally { file.delete(); original.recycle() }
            }
            val ranked = listOf(created[4], created[0], created[1], created[2], created[3])
            val strip = FilmStrip("Five original frames", ranked.map { StripFrame(it.id) }, StripMode.Sleeve, perRow = 2,
                gate = StripGate.FourThree, edge = StripEdge.Perforated, gateShape = "rounded",
                dateBack = DateBack(on = true))
            prefs.edit().remove("orders").commit()
            appearance.edit().putBoolean(HIGHLIGHT_PREF, true).commit()
            val desk = withContext(Dispatchers.Main) { PrintDesk(app, scope, ready.library) }
            suspend fun order(work: FilmStrip, format: PrintFormat): Pair<PrintJob, Printed> {
                val job = withContext(Dispatchers.Main) { checkNotNull(desk.orderStrip(work, format)) }
                withTimeout(110_000) { while (withContext(Dispatchers.Main) { job.active }) delay(50) }
                val end = withContext(Dispatchers.Main) { job.state }
                assertTrue((end as? PrintJob.State.Failed)?.reason.orEmpty(), end is PrintJob.State.Done)
                val printed = (end as PrintJob.State.Done).printed
                if (printed.inGallery) artifacts += printed.uri
                return job to printed
            }
            val (job, printed) = order(strip, PrintFormat.PNG)
            assertTrue(printed.inGallery)
            assertEquals(5, job.stage)
            assertNotNull(printed.highlightReport)
            val layout = StripLayout.output(strip)
            assertEquals(layout.width, printed.width)
            assertEquals(layout.height, printed.height)
            val header = ByteArray(26)
            app.contentResolver.openInputStream(printed.uri)!!.use { java.io.DataInputStream(it).readFully(header) }
            assertEquals(16, header[24].toInt()) // IHDR bit depth
            val png = app.contentResolver.openInputStream(printed.uri)!!.use { BitmapFactory.decodeStream(it) }!!
            try {
                fun brightness(x: Int, y: Int): Int = png.getPixel(x, y).let { Color.red(it) + Color.green(it) + Color.blue(it) }
                val values = layout.cells.map { brightness(it.x + it.w / 2, it.y + it.h / 2) }
                assertEquals(values.sorted(), values.drop(1) + values.first())
                assertTrue(values.distinct().size == 5)
                val last = layout.rail(layout.rows - 1)
                val board = brightness(last.right - 1, last.y)
                assertTrue(board > brightness(last.x, last.y))
                assertTrue(layout.cells.all { it.w * 3 == it.h * 4 })
                val first = layout.cells.first()
                assertEquals(png.getPixel(first.x - 2, first.y + 2), png.getPixel(first.x + 1, first.y + 2))
                assertTrue("The date back must be visible on the PNG rebate", (first.x + first.w / 2 until first.right).any { x ->
                    (first.bottom + 2 until first.bottom + layout.pixelScale.toInt()).any { y -> Color.red(png.getPixel(x, y)) > 100 }
                })
            } finally { png.recycle() }
            val rawFile = File.createTempFile("strip-test-raw", ".dng", app.cacheDir)
            val rawFrame = try {
                InstrumentationRegistry.getInstrumentation().context.assets.open("export-fixtures/sensor14.dng").use { input ->
                    rawFile.outputStream().use { input.copyTo(it) }
                }
                checkNotNull(ready.library.addCapture(rawFile, "strip-test.dng", look, 0f, project))
            } finally { rawFile.delete() }
            assertTrue(rawFrame.raw)
            val continuous = strip.copy(mode = StripMode.Vertical,
                frames = listOf(StripFrame(rawFrame.id, zoom = 1.25f, x = -.5f)) + strip.frames.drop(1))
            val (_, jpeg) = order(continuous, PrintFormat.JPEG)
            assertTrue(jpeg.inGallery)
            assertTrue(jpeg.height > jpeg.width)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            app.contentResolver.openInputStream(jpeg.uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
            assertEquals("image/jpeg", bounds.outMimeType)
            assertEquals(jpeg.height, bounds.outHeight)
            app.contentResolver.openInputStream(jpeg.uri)!!.use { BitmapFactory.decodeStream(it) }!!.let { bitmap ->
                try {
                    val first = StripLayout.output(continuous).cells[1]
                    assertTrue("The date rotates with a vertical JPEG strip", (first.y + first.h / 2 until first.bottom).any { y ->
                        (first.x - 24 until first.x - 3).any { x -> Color.red(bitmap.getPixel(x, y)) > 82 }
                    })
                } finally { bitmap.recycle() }
            }

            val records = JSONArray(prefs.getString("orders", "[]"))
            assertEquals(2, records.length())
            records.getJSONObject(0).put("state", "unfinished")
            prefs.edit().putString("orders", records.toString()).commit()
            val restored = withContext(Dispatchers.Main) { PrintDesk(app, scope, ready.library) }
            val interrupted = restored.jobs.first()
            assertEquals(strip, interrupted.strip)
            assertEquals(job.stripLooks, interrupted.stripLooks)
            assertTrue(interrupted.state is PrintJob.State.Failed)
            assertTrue(restored.canRetry(interrupted))
            assertEquals(jpeg.uri, (restored.jobs.last().state as PrintJob.State.Done).printed.uri)
            assertNull(restored.workbenchJob(ranked.first().id))
        } finally {
            scope.cancel()
            for (uri in artifacts) app.contentResolver.delete(uri, null, null)
            ready.library.removeProject(project, deleteFiles = true)
            appearance.edit().putBoolean(HIGHLIGHT_PREF, priorCheck).commit()
            prefs.edit().apply { if (old == null) remove("orders") else putString("orders", old) }.commit()
        }
    }
}
