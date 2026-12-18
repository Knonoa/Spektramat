package com.spektra.latent.ui.newsroom

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.graphics.withSave
import com.spektra.latent.R
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** Preview, template thumbnails and JPEG all use the original 1024 × 576 layer coordinates. */
internal fun drawBulletin(canvas: Canvas, width: Float, height: Float, art: NewsArt, photo: Bitmap?, copy: Bulletin) {
    require(art.template == copy.template)
    canvas.withSave {
        scale(width / 1024f, height / 576f)
        clipRect(0f, 0f, 1024f, 576f)
        Broadcast(this, art, photo, copy).draw()
    }
}

private val screenGestures = setOf(R.string.news_explain, R.string.news_guide, R.string.news_point, R.string.news_present)
private val heavy = Typeface.create("sans-serif-black", Typeface.NORMAL)
private val condensed = Typeface.create("sans-serif-condensed", Typeface.BOLD)
private val slanted = Typeface.create("sans-serif-condensed", Typeface.BOLD_ITALIC)
private val bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
private val serif = Typeface.create(Typeface.SERIF, Typeface.BOLD)
private val navy = Color.rgb(6, 20, 48)
private val red = Color.rgb(193, 0, 7)
private val silver = Color.rgb(211, 221, 236)
private const val WHITE = Color.WHITE

private class Broadcast(val canvas: Canvas, art: NewsArt, val photo: Bitmap?, val copy: Bulletin) {
    private val scene = art.scene
    private val sample = art.sample.toFloat()
    private val person = art.people[copy.hostIndex][copy.poseIndex]
    private val screen = art.screen
    private val band = art.band
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        when (copy.template) {
            Template.Morning, Template.Travel, Template.Metro -> textLocale = Locale.JAPAN
            Template.Evening, Template.Sport -> textLocale = Locale.SIMPLIFIED_CHINESE
            Template.Finance -> textLocale = Locale.TRADITIONAL_CHINESE
            Template.Seoul, Template.Pop, Template.Busan -> textLocale = Locale.KOREA
            else -> Unit
        }
    }

    private fun box(l: Float, t: Float, r: Float, b: Float, color: Int) {
        paint.color = color
        canvas.drawRect(l, t, r, b, paint)
    }

    private fun gradient(t: Float, b: Float, vararg colors: Int) {
        paint.shader = LinearGradient(0f, t, 0f, b, colors, null, Shader.TileMode.CLAMP)
        box(0f, t, 1024f, b, WHITE)
        paint.shader = null
    }

    // Bitmap pixel positions must not depend on Android's device/resource density.
    private fun layer(bitmap: Bitmap, x: Float, y: Float, scale: Float = sample) {
        canvas.drawBitmap(bitmap, null, RectF(x, y, x + bitmap.width * scale, y + bitmap.height * scale), bitmapPaint)
    }

    private fun picture(bitmap: Bitmap?, l: Float, t: Float, r: Float, b: Float, fit: Boolean = false) {
        if (bitmap == null) {
            // Empty library: keep the programme visible around an unmistakably empty photo slot.
            gradientSlot(l, t, r, b)
            return
        }
        val sx = (r - l) / bitmap.width
        val sy = (b - t) / bitmap.height
        val scale = if (fit) min(sx, sy) else max(sx, sy)
        canvas.withSave {
            clipRect(l, t, r, b)
            if (fit) box(l, t, r, b, navy)
            layer(bitmap, (l + r - bitmap.width * scale) / 2, (t + b - bitmap.height * scale) / 2, scale)
        }
    }

    private fun gradientSlot(l: Float, t: Float, r: Float, b: Float) {
        paint.shader = LinearGradient(l, t, r, b, navy, 0xFF3A577E.toInt(), Shader.TileMode.CLAMP)
        box(l, t, r, b, WHITE)
        paint.shader = null
        val x = (l + r) / 2
        val y = (t + b) / 2
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 5f
        paint.color = silver
        canvas.drawRoundRect(x - 57, y - 40, x + 57, y + 40, 9f, 9f, paint)
        canvas.drawLine(x - 21, y, x + 21, y, paint)
        canvas.drawLine(x, y - 21, x, y + 21, paint)
        paint.style = Paint.Style.FILL
    }

    /** Fit the complete line (including CJK fallback) into its band, never into the network bug. */
    private fun line(text: String, left: Float, right: Float, centerY: Float, size: Float,
                     color: Int = WHITE, face: Typeface = bold, centered: Boolean = false) {
        if (text.isBlank()) return
        paint.color = color
        paint.typeface = face
        paint.textSize = size
        val width = paint.measureText(text)
        if (width > right - left) paint.textSize *= (right - left) / width
        val x = if (centered) (left + right - paint.measureText(text)) / 2 else left
        canvas.drawText(text, x, centerY - (paint.ascent() + paint.descent()) / 2, paint)
    }

    fun draw() {
        box(0f, 0f, 1024f, 576f, navy)
        when (copy.template) {
            Template.Desk -> desk()
            Template.Field -> field()
            Template.Split -> split()
            Template.Evening -> evening()
            Template.Morning -> morning()
            Template.Weather -> weather()
            Template.Six -> six()
            Template.Sport -> sport()
            Template.Travel -> travel()
            Template.Coast -> studio(true, 0xFF084744, 0xFFEAC25B, 146f, 28f, 74f, WHITE, 0xFF073A38.toInt(), serif)
            Template.Finance -> studio(false, 0xFF05412F, 0xFFFFC94C, 158f, 40f, 88f, WHITE, 0xFF2D1B07.toInt())
            Template.Metro -> studio(true, 0xFF06286F, 0xFFFFD719, 211f, 43f, 108f, 0xFF03225A.toInt(), WHITE, heavy)
            Template.Seoul -> studio(false, 0xFF10328E, 0xFFFFAF38, 119f, 34f, 90f, 0xFF112857.toInt(), WHITE, heavy)
            Template.Pop -> studio(true, 0xFF883392, 0xFFFFC4EF, 151f, 67f, 117f, WHITE, 0xFF351449.toInt())
            Template.Busan -> studio(false, 0xFF1C493A, 0xFFFFBC73, 172f, 51f, 103f, 0xFF572E13.toInt(), WHITE, heavy)
            Template.Paws -> studio(true, 0xFF6E370B, 0xFFFFC25F, 155f, 50f, 104f, 0xFF632B0C.toInt(), WHITE, heavy)
            Template.Orbit -> studio(false, 0xFF331777, 0xFF71E9F6, 163f, 55f, 105f, WHITE, 0xFFABFFFF.toInt())
        }
        val leftBug = copy.template == Template.Desk || copy.template == Template.Split
        val x = if (leftBug) 16f else 806f
        box(x, 12f, x + 202f, 36f, 0xD408101E.toInt())
        box(x, 12f, x + 9f, 36f, red)
        line("SPEKTRAMAT  /  PARODY", x + 16f, x + 195f, 24f, 16f)
        if (leftBug && copy.credit.isNotBlank()) {
            box(663f, 8f, 1006f, 34f, 0xAA08101E.toInt())
            line(copy.credit, 670f, 999f, 21f, 17f, centered = true)
        }
    }

    private fun presenter(center: Float, top: Float) {
        val scale = (576f - top) / person.height
        layer(person, center - person.width * scale / 2, top, scale)
    }

    /** Anchor the feet rather than the bounding box when a hand reaches out to the video wall. */
    private fun standing(center: Float, floor: Float, reach: Float) {
        val scale = 470f / person.height
        val offset = if (copy.host.poses[copy.poseIndex] in screenGestures) reach else 0f
        canvas.withSave {
            translate(center, floor - 3f)
            scale(1f, .15f)
            paint.shader = RadialGradient(0f, 0f, 85f, 0x83051120.toInt(), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            drawCircle(0f, 0f, 85f, paint)
            paint.shader = null
        }
        layer(person, center + offset - person.width * scale / 2, floor - 470f, scale)
    }

    /** Plate heights and baselines come from the independent, cropped station artwork. */
    private fun studio(
        hostLeft: Boolean, brand: Long, accent: Long, textX: Float, headlineY: Float, detailY: Float,
        headline: Int, detail: Int, face: Typeface = bold,
    ) {
        layer(scene, 0f, 0f)
        val left = if (hostLeft) 407f else 23f
        val right = left + 594f
        val bottom = 398f
        val bandY = 576f - band.height * sample
        val center = if (hostLeft) 202f else 822f
        // Keep both the hairline and the gesturing hand clear of the photo and both corner labels.
        val scale = minOf(508f / person.height, 396f / person.width)
        val top = maxOf(57f, bandY + 39f - scale * person.height)
        layer(person, center - person.width * scale / 2, top, scale)
        box(left - 6, 57f, right + 6, bottom + 6, brand.toInt())
        box(left - 3, 60f, right + 3, bottom + 3, accent.toInt())
        picture(photo, left, 63f, right, bottom, copy.fit)
        gradient(402f, 576f, Color.TRANSPARENT, 0xDE050914.toInt())
        layer(band, 0f, bandY)
        line(copy.title, textX, 965f, bandY + headlineY, 43f, headline, face)
        line(copy.caption, textX + 1, 997f, bandY + detailY, 25f, detail)
        slug(22f, 12f, 34f, 22f, brand.toInt())
    }

    private fun desk() {
        layer(scene, 0f, 0f)
        // Leave the fingertips clear of the metal edge on the wide, open-palm gesture.
        presenter(if (copy.hostIndex == 0 && copy.poseIndex == 1) 168f else 191f, 48f)
        // Map a flat photo onto the aperture. The silver frame covers the few pixels of bleed.
        canvas.withSave {
            val plane = Matrix().apply {
                setPolyToPoly(floatArrayOf(0f, 0f, 606f, 0f, 606f, 371f, 0f, 371f), 0,
                    floatArrayOf(395f, 56f, 1001f, 41f, 1001f, 426f, 395f, 412f), 0, 4)
            }
            concat(plane)
            picture(photo, 0f, 0f, 606f, 371f, copy.fit)
        }
        layer(checkNotNull(screen), 391f, 37f)
        gradient(415f, 576f, Color.TRANSPARENT, 0xE0000000.toInt(), Color.BLACK)
        gradient(0f, 44f, 0x99000000.toInt(), Color.TRANSPARENT)
        layer(band, 16f, 418f)
        line(copy.kicker, 30f, 310f, 437f, 31f, face = heavy, centered = true)
        line(copy.title, 35f, 822f, 490f, 51f, Color.BLACK, condensed)
        line(copy.caption, 36f, 822f, 543f, 24f)
    }

    /** Field and split inserts crop at the frame, not at an arbitrary edge of a cutout. */
    private fun window(l: Float, t: Float, r: Float, b: Float, border: Float) {
        box(l - border, t - border, r + border, b + border, silver)
        canvas.withSave {
            clipRect(l, t, r, b)
            picture(scene, l, t, r, b)
            val height = b - t
            val scale = height * (if (copy.template == Template.Field) 1.25f else 1.14f) / person.height
            layer(person, (l + r - person.width * scale) / 2, t + height * .04f, scale)
        }
    }

    private fun field() {
        if (copy.fit) picture(photo, 248f, 44f, 1010f, 437f, fit = true)
        else picture(photo, 0f, 0f, 1024f, 576f)
        window(25f, 21f, 234f, 227f, 2f)
        box(25f, 202f, 90f, 227f, red)
        line("LIVE", 31f, 84f, 214f, 21f, face = heavy, centered = true)
        if (copy.credit.isNotBlank()) {
            box(23f, 229f, 236f, 254f, navy)
            line(copy.credit, 31f, 228f, 241f, 17f)
        }
        gradient(440f, 576f, Color.TRANSPARENT, 0xD0000000.toInt())
        layer(band, 0f, 443f)
        line(copy.kicker, 24f, 265f, 456f, 22f, face = heavy)
        line(copy.title, 29f, 842f, 493f, 35f, face = heavy)
        line(copy.caption, 30f, 841f, 531f, 28f, face = Typeface.DEFAULT)
        paint.color = Color.BLACK
        canvas.drawCircle(887f, 512f, 29f, paint)
        line("snn", 864f, 910f, 510f, 27f, face = heavy, centered = true)
        line("NEWS", 919f, 1004f, 512f, 30f, face = serif)
    }

    private fun split() {
        gradient(0f, 576f, navy, Color.rgb(31, 62, 115), navy)
        gradient(38f, 419f, 0xFF91A6CF.toInt(), WHITE, 0xFF6E81A0.toInt())
        box(3f, 42f, 1021f, 415f, navy)
        picture(photo, 5f, 44f, 678f, 413f, copy.fit)
        window(685f, 44f, 1018f, 413f, 3f)
        layer(band, 17f, 419f)
        line(copy.kicker, 175f, 1005f, 439f, 32f, face = condensed)
        line(copy.title, 174f, 1004f, 490f, 48f, navy, condensed)
        line(copy.caption, 175f, 1005f, 542f, 26f, face = condensed)
    }

    /** Live slug and optional byline size to the supplied text. */
    private fun slug(left: Float, top: Float, height: Float, size: Float, color: Int = red,
                     textColor: Int = WHITE, slant: Float = 0f) {
        var x = left
        if (copy.kicker.isNotBlank()) {
            val face = if (slant > 0f) slanted else heavy
            paint.typeface = face
            paint.textSize = size
            val width = min(280f, paint.measureText(copy.kicker)) + 30f
            paint.color = color
            canvas.drawPath(Path().apply {
                moveTo(x, top); lineTo(x + width + slant, top)
                lineTo(x + width, top + height); lineTo(x, top + height); close()
            }, paint)
            line(copy.kicker, x + 15f, x + width - 15f, top + height / 2, size, textColor, face, true)
            x += width + slant
        }
        if (copy.credit.isNotBlank()) {
            paint.typeface = bold
            paint.textSize = 21f
            val width = min(280f, paint.measureText(copy.credit)) + 24f
            box(x, top, x + width, top + height, WHITE)
            line(copy.credit, x + 12f, x + width - 12f, top + height / 2, 21f, navy)
        }
    }

    private fun evening() {
        layer(scene, 0f, 0f)
        // For fit, the photo must also clear the widest presenter's sleeve.
        if (copy.fit) presenter(799f, 50f)
        box(21f, 65f, 610f, 403f, 0xFFFFD188.toInt())
        picture(photo, 23f, 67f, 608f, 401f, copy.fit)
        if (!copy.fit) presenter(799f, 50f)
        slug(21f, 14f, 39f, 27f, 0xFFA00B0D.toInt())
        layer(band, 0f, 472f)
        line(copy.title, 219f, 1000f, 501f, 44f, Color.BLACK, heavy)
        line(copy.caption, 220f, 1000f, 546f, 22f)
    }

    private fun morning() {
        layer(scene, 0f, 0f)
        presenter(177f, if (copy.hostIndex == 1) 112f else 84f)
        val rect = RectF(365f, 53f, 998f, 420f)
        paint.color = WHITE
        canvas.drawRoundRect(359f, 47f, 1004f, 426f, 11f, 11f, paint)
        canvas.withSave {
            clipPath(Path().apply { addRoundRect(rect, 6f, 6f, Path.Direction.CW) })
            picture(photo, rect.left, rect.top, rect.right, rect.bottom, copy.fit)
        }
        if (copy.kicker.isNotBlank()) {
            val orange = Color.rgb(239, 113, 5)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 7f
            paint.strokeJoin = Paint.Join.ROUND
            line(copy.kicker, 28f, 266f, 42f, 56f, orange, heavy)
            paint.style = Paint.Style.FILL
            line(copy.kicker, 28f, 266f, 42f, 56f, WHITE, heavy)
            val sun = 66f + paint.measureText(copy.kicker)
            paint.color = orange
            canvas.withSave {
                repeat(10) { drawRoundRect(sun - 2f, 15f, sun + 2f, 22f, 2f, 2f, paint); rotate(36f, sun, 41f) }
            }
            canvas.drawCircle(sun, 41f, 17f, paint)
            paint.color = Color.rgb(255, 194, 31)
            canvas.drawCircle(sun, 41f, 14f, paint)
        }
        if (copy.credit.isNotBlank()) {
            box(365f, 10f, 740f, 38f, 0xEAFFFAE7.toInt())
            line(copy.credit, 375f, 730f, 24f, 19f, 0xFF542F15.toInt(), centered = true)
        }
        layer(band, 23f, 409f)
        line(copy.title, 211f, 934f, 479f, 62f, 0xFF482410.toInt(), heavy, true)
        line(copy.caption, 199f, 943f, 541f, 27f, 0xFF073E38.toInt(), bold, true)
    }

    private fun weather() {
        layer(scene, 0f, 0f)
        if (copy.fit) {
            box(0f, 0f, 690f, 576f, navy)
            presenter(833f, 46f)
            picture(photo, 0f, 60f, 630f, 455f, fit = true)
        } else {
            picture(photo, 0f, 0f, 690f, 576f)
            presenter(833f, 46f)
        }
        slug(0f, 17f, 35f, 27f, 0xFFFFCB26.toInt(), navy, slant = 17f)
        layer(band, 0f, 448f)
        line(copy.title, 68f, 773f, 486f, 48f, WHITE, slanted)
        line(copy.caption, 65f, 748f, 535f, 27f, navy, condensed)
    }

    private fun six() {
        layer(scene, 0f, 0f)
        presenter(207f, 54f)
        box(418f, 66f, 1006f, 420f, WHITE)
        picture(photo, 420f, 68f, 1004f, 418f, copy.fit)
        slug(20f, 17f, 30f, 22f, 0xFFAC0000.toInt())
        layer(band, 19f, 465f)
        line(copy.title, 139f, 1000f, 493f, 39f, Color.BLACK)
        line(copy.caption, 139f, 1000f, 539f, 25f)
    }

    private fun sport() {
        layer(scene, 0f, 0f)
        box(245f, 50f, 984f, 401f, 0xFF35E4E5.toInt())
        picture(photo, 248f, 53f, 981f, 398f, copy.fit)
        layer(band, 248f, 398f)
        line(copy.title, 363f, 905f, 421f, 36f, face = heavy)
        line(copy.caption, 364f, 899f, 459f, 21f, 0xFF70F7F2.toInt())
        standing(112f, 532f, if (copy.hostIndex == 0) 27f else 8f)
        slug(20f, 12f, 32f, 22f, 0xFF00E6D0.toInt(), navy, slant = 12f)
    }

    private fun travel() {
        layer(scene, 0f, 0f)
        box(44f, 62f, 686f, 394f, WHITE)
        picture(photo, 48f, 66f, 682f, 390f, copy.fit)
        layer(band, 48f, 390f)
        line(copy.title, 157f, 598f, 414f, 34f, 0xFF142E42.toInt(), heavy)
        line(copy.caption, 158f, 588f, 451f, 20f, 0xFF11646E.toInt())
        standing(837f, 536f, -32f)
        slug(44f, 15f, 35f, 24f, 0xFFDA412C.toInt())
    }
}
