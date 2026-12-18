package com.spektra.latent.ui.newsroom

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.integration.updated
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NewsroomTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun templateDefaultsDoNotOverwriteCustomOrClearedText() {
        val original = Bulletin(fit = true, headline = "快门慢了一秒", detail = "", credit = "上海")
        val host = original.selectHost(1).copy(poseIndex = 2)
        assertSame(host, host.selectHost(1))
        assertSame(host, host.switchTo(Template.Desk))
        assertEquals(0, host.selectHost(0).poseIndex)
        val report = host.switchTo(Template.Field)
        assertEquals(0, report.hostIndex)
        assertEquals(0, report.poseIndex)
        assertSame(Template.Field.cast[0], report.host)
        assertEquals("street", report.template.scene)
        assertTrue(runCatching { host.copy(hostIndex = 3) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { host.copy(poseIndex = -1) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals("EYEWITNESS PHOTO", report.kicker)
        assertEquals(original.title, report.title)
        assertEquals("", report.caption)
        assertEquals("上海", report.credit)
        assertTrue(report.fit)
        assertEquals("決定的瞬間、撮れた？", Bulletin(Template.Morning).title)
        assertEquals("珍贵画面曝光，拍摄者拒绝重拍", Bulletin(Template.Evening).title)
        assertEquals("独家", report.copy(tag = "独家").switchTo(Template.Split).kicker)
    }

    @Test fun stationsOwnAllTheirLayersAndNeverAcceptAnotherCast() {
        val expected = mutableSetOf("screen.webp")
        val hosts = mutableSetOf<String>()
        val proof = Bitmap.createBitmap(256, 144, Bitmap.Config.ARGB_8888)
        assertEquals(17, Template.entries.size)
        for (region in Region.entries) {
            assertEquals(if (region == Region.Plus) 2 else 3, region.shows.size)
        }
        assertEquals(2, Template.entries.count { it.fullLength })
        for (station in Template.entries) {
            assertTrue(expected.add("${station.scene}.webp"))
            assertTrue(expected.add("${station.band}.webp"))
            assertEquals(3, station.cast.size)
            for ((i, host) in station.cast.withIndex()) {
                assertTrue(hosts.add(host.id))
                assertEquals(6, host.poses.distinct().size)
                for (pose in host.poses.indices) assertTrue(expected.add("${station.portrait(i, pose)}.webp"))
            }
            val preview = NewsArt(context, station, thumbnail = true)
            drawBulletin(Canvas(proof), 256f, 144f, preview, null, Bulletin(station))
            val other = Template.entries.first { it != station }
            val error = runCatching { drawBulletin(Canvas(proof), 256f, 144f, preview, null, Bulletin(other)) }
            assertTrue(error.exceptionOrNull() is IllegalArgumentException)
        }
        proof.recycle()
        fun layers(path: String): List<String> = context.assets.list("newsroom/$path").orEmpty().flatMap {
            if (it.endsWith(".webp")) listOf(path + it) else layers("$path$it/")
        }
        assertEquals(51, hosts.size)
        assertEquals(341, expected.size)
        assertEquals(expected, layers("").toSet())
    }

    @Test fun everyTemplateUsesIndependentLayersAndKeepsThePhotoOutOfTheType() {
        val source = Bitmap.createBitmap(80, 320, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        val proof = Bitmap.createBitmap(1024, 576, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(1024 * 400)
        val canvas = Canvas(proof)
        try {
            for (template in Template.entries) {
                val art = NewsArt(context, template)
                assertTrue(art.people.flatten().all { it.hasAlpha() && Color.alpha(it.getPixel(0, 0)) == 0 })
                if (template == Template.Desk) assertEquals(0, Color.alpha(art.screen!!.getPixel(300, 200)))
                fun draw(draft: Bulletin) = drawBulletin(canvas, 1024f, 576f, art, source, draft)
                val draft = Bulletin(template)
                val x = when (template) {
                    Template.Desk -> 695
                    Template.Field -> 629
                    Template.Split -> 343
                    Template.Evening, Template.Weather -> 315
                    Template.Morning -> 681
                    Template.Six -> 712
                    Template.Sport -> 614
                    Template.Travel -> 365
                    Template.Coast, Template.Metro, Template.Pop, Template.Paws -> 704
                    Template.Finance, Template.Seoul, Template.Busan, Template.Orbit -> 320
                }
                val variants = mutableSetOf<Int>()
                for (i in template.cast.indices) for (j in template.cast[i].poses.indices) {
                    draw(draft.copy(hostIndex = i, poseIndex = j))
                    assertEquals(Color.MAGENTA, proof.getPixel(x, 210))
                    proof.getPixels(pixels, 0, 1024, 0, 0, 1024, 400)
                    variants += pixels.contentHashCode()
                }
                assertEquals(template.name, 18, variants.size)
                draw(draft)
                assertEquals(Color.MAGENTA, proof.getPixel(x + 140, 210))
                draw(draft.copy(fit = true))
                assertEquals(Color.MAGENTA, proof.getPixel(x, 210))
                assertNotEquals(Color.MAGENTA, proof.getPixel(x + 140, 210))
                val band = IntArray(1024 * 145)
                proof.getPixels(band, 0, 1024, 0, 419, 1024, 145)
                draw(draft.copy(fit = true, headline = "快讯".repeat(27), detail = "X".repeat(80)))
                val edited = IntArray(band.size)
                proof.getPixels(edited, 0, 1024, 0, 419, 1024, 145)
                assertFalse(band.contentEquals(edited))
                assertEquals(Color.MAGENTA, proof.getPixel(x, 210))
            }
            assertEquals(Color.MAGENTA, source.getPixel(12, 92))
        } finally { proof.recycle(); source.recycle() }
    }

    @Test fun fitProtectsWidePhotoCornersForBothPresenters() {
        val photo = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.MAGENTA) }
        val proof = Bitmap.createBitmap(1024, 576, Bitmap.Config.ARGB_8888)
        try {
            for ((template, corner) in listOf(Template.Evening to (604 to 394), Template.Weather to (626 to 431))) {
                val art = NewsArt(context, template)
                for (i in template.cast.indices) for (j in template.cast[i].poses.indices) {
                    val draft = Bulletin(template, i, j, fit = true)
                    drawBulletin(Canvas(proof), 1024f, 576f, art, photo, draft)
                    assertEquals(template.name, Color.MAGENTA, proof.getPixel(corner.first, corner.second))
                }
            }
        } finally { proof.recycle(); photo.recycle() }
    }

    @Test fun shuffleStaysWithinStationAndPreservesManualFields() {
        for (t in Template.entries) {
            val options = t.stories
            assertEquals(t.name, 6, options.distinct().size)
            assertTrue(options.all { it.title.length in 1..54 && it.caption.length in 1..80 })
            val original = Bulletin(t, hostIndex = 2, poseIndex = 5, fit = true, tag = "LIVE", credit = "London")
            var draft = original
            val seen = mutableSetOf<Story>()
            repeat(6) {
                assertTrue(seen.add(Story(draft.title, draft.caption)))
                val next = draft.shuffle()
                assertNotEquals(next.title, draft.title)
                assertEquals(original.host, next.host)
                assertEquals(5, next.poseIndex)
                assertEquals("LIVE", next.kicker)
                assertEquals("London", next.credit)
                assertTrue(next.fit)
                draft = next
            }
            assertEquals(options.toSet(), seen)
            assertEquals(original.title, draft.resetCopy().title)
            val nextStation = Template.entries.first { it != t }
            assertEquals(nextStation.stories.first().title, draft.switchTo(nextStation).title)
            assertEquals("", draft.copy(headline = "").switchTo(nextStation).title)
        }
    }

    @Test fun undoRestoresOnlyTheTwoEditedLines() {
        val typed = Bulletin(Template.Paws, headline = "追球现场", detail = "", credit = "London")
        val changed = typed.shuffle().shuffle().copy(credit = "上海", tag = "LIVE", hostIndex = 2, poseIndex = 5)
        assertEquals(typed.copy(credit = "上海", tag = "LIVE", hostIndex = 2, poseIndex = 5), changed.restoreHeadlines(typed))
    }

    @Test fun sixthPoseAndStorySelectionAreAvailableToTheEditorBridge() {
        val draft = Bulletin().updated(JSONObject().put("template", "Orbit").put("host", "quark").put("pose", 6))
        assertEquals(5, draft.poseIndex)
        assertTrue(runCatching { draft.updated(JSONObject().put("host", "toffee")) }.isFailure)
        assertTrue(runCatching { draft.updated(JSONObject().put("pose", 7)) }.isFailure)
        val other = draft.updated(JSONObject().put("shuffle_copy", true))
        assertNotEquals(draft.title, other.title)
        assertEquals(draft, other.updated(JSONObject().put("reset_copy", true)))
    }

    @Test fun publishedJpegDecodesAtFullSize() = runBlocking {
        val app = context
        val source = Bitmap.createBitmap(240, 160, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val saved = try { exportBulletin(app, NewsArt(app, Template.Desk), source, Bulletin()) } finally { source.recycle() }
        try {
            val bytes = app.contentResolver.openInputStream(saved.uri)!!.use { it.readBytes() }
            assertEquals(0xff, bytes[0].toInt() and 255)
            assertEquals(0xd8, bytes[1].toInt() and 255)
            val jpeg = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            try {
                assertEquals(1920, jpeg.width)
                assertEquals(1080, jpeg.height)
                assertTrue(Color.green(jpeg.getPixel(1300, 430)) > 240)
            } finally { jpeg.recycle() }
        } finally { app.contentResolver.delete(saved.uri, null, null) }
    }
}
