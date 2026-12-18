package com.spektra.latent.ui.newsroom

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.net.Uri
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import com.spektra.latent.R
import com.spektra.latent.data.Decoder
import com.spektra.latent.data.PrintStorage
import com.spektra.latent.data.ReferencePhotos
import com.spektra.latent.data.SavedPrint
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.i18n.Languages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal class Host(val id: String, val name: String, vararg val poses: Int)

internal enum class Region(val label: Int) {
    US(R.string.news_us), UK(R.string.news_uk), KR(R.string.news_kr),
    JP(R.string.news_jp), CN(R.string.news_cn), Plus(R.string.news_plus);

    val shows by lazy { Template.entries.filter { it.region == this } }
}

/** Hosts are scoped to a programme. A draft only ever has indices into its own cast. */
internal enum class Template(
    val region: Region, val label: Int, val scene: String, val tag: String, private val copies: Int,
    vararg val cast: Host,
) {
    Desk(Region.US, R.string.news_desk, "studio", "BREAKING NEWS", R.array.news_desk_stories,
        Host("claire", "Claire", R.string.news_read, R.string.news_present, R.string.news_laugh,
            R.string.news_listen, R.string.news_notes, R.string.news_pen),
        Host("owen", "Owen", R.string.news_read, R.string.news_present, R.string.news_laugh,
            R.string.news_think, R.string.news_listen, R.string.news_verify),
        Host("ivy", "Ivy", R.string.news_read, R.string.news_listen, R.string.news_present,
            R.string.news_verify, R.string.news_recap, R.string.news_think)),
    Field(Region.US, R.string.news_field, "street", "EYEWITNESS PHOTO", R.array.news_field_stories,
        Host("nia", "Nia", R.string.news_report, R.string.news_point_up, R.string.news_search,
            R.string.news_listen, R.string.news_stop, R.string.news_present),
        Host("leo", "Leo", R.string.news_report, R.string.news_listen, R.string.news_shocked,
            R.string.news_present, R.string.news_search, R.string.news_stop),
        Host("erin", "Erin", R.string.news_report, R.string.news_search, R.string.news_listen,
            R.string.news_present, R.string.news_stop, R.string.news_recap)),
    Split(Region.UK, R.string.news_split, "control", "PHOTO ALERT", R.array.news_split_stories,
        Host("grant", "Grant", R.string.news_doubt, R.string.news_inspect, R.string.news_facepalm,
            R.string.news_read, R.string.news_listen, R.string.news_stop),
        Host("maya", "Maya", R.string.news_analyze, R.string.news_skeptic, R.string.news_giggle,
            R.string.news_pen, R.string.news_listen, R.string.news_present),
        Host("faye", "Faye", R.string.news_read, R.string.news_listen, R.string.news_present,
            R.string.news_verify, R.string.news_recap, R.string.news_think)),
    Evening(Region.CN, R.string.news_evening, "globe", "现场直击", R.array.news_evening_stories,
        Host("zhou", "周衡", R.string.news_address, R.string.news_notes, R.string.news_glasses,
            R.string.news_listen, R.string.news_pen, R.string.news_present),
        Host("shen", "沈悦", R.string.news_address, R.string.news_present, R.string.news_gasp,
            R.string.news_notes, R.string.news_listen, R.string.news_think),
        Host("song", "宋澜", R.string.news_read, R.string.news_listen, R.string.news_present,
            R.string.news_verify, R.string.news_recap, R.string.news_think)),
    Morning(Region.JP, R.string.news_morning, "sunroom", "7:08", R.array.news_morning_stories,
        Host("mio", "美緒", R.string.news_greet, R.string.news_delight, R.string.news_applaud,
            R.string.news_read, R.string.news_present, R.string.news_listen),
        Host("kenji", "健司", R.string.news_smile_read, R.string.news_frame, R.string.news_thumbs_up,
            R.string.news_present, R.string.news_think, R.string.news_listen),
        Host("suzu", "すず", R.string.news_smile_read, R.string.news_present, R.string.news_listen,
            R.string.news_verify, R.string.news_recap, R.string.news_salute)),
    Weather(Region.US, R.string.news_weather, "radar", "WEATHER ALERT", R.array.news_weather_stories,
        Host("iris", "Iris", R.string.news_address, R.string.news_point, R.string.news_check_rain,
            R.string.news_listen, R.string.news_verify, R.string.news_think),
        Host("finn", "Finn", R.string.news_smile, R.string.news_shrug, R.string.news_shade,
            R.string.news_present, R.string.news_listen, R.string.news_read),
        Host("diego", "Diego", R.string.news_read, R.string.news_listen, R.string.news_present,
            R.string.news_verify, R.string.news_recap, R.string.news_think)),
    Six(Region.UK, R.string.news_six, "london", "LIVE", R.array.news_six_stories,
        Host("ruth", "Ruth", R.string.news_serious, R.string.news_think, R.string.news_exasperated,
            R.string.news_read, R.string.news_listen, R.string.news_present),
        Host("ellis", "Ellis", R.string.news_address, R.string.news_notes, R.string.news_tie,
            R.string.news_present, R.string.news_listen, R.string.news_pen),
        Host("kate", "Kate", R.string.news_read, R.string.news_listen, R.string.news_present,
            R.string.news_verify, R.string.news_recap, R.string.news_think)),
    Sport(Region.CN, R.string.news_sport, "arena", "体育快讯", R.array.news_sport_stories,
        Host("lin", "林乔", R.string.news_tablet, R.string.news_point, R.string.news_celebrate,
            R.string.news_listen, R.string.news_notes, R.string.news_recap),
        Host("lu", "陆川", R.string.news_read, R.string.news_explain, R.string.news_verify,
            R.string.news_listen, R.string.news_recap, R.string.news_greet),
        Host("he", "何靖", R.string.news_read, R.string.news_present, R.string.news_listen,
            R.string.news_verify, R.string.news_recap, R.string.news_greet)),
    Travel(Region.JP, R.string.news_travel, "terrace", "LIVE", R.array.news_travel_stories,
        Host("ren", "蓮", R.string.news_smile_read, R.string.news_present, R.string.news_camera,
            R.string.news_listen, R.string.news_verify, R.string.news_recap),
        Host("yui", "結衣", R.string.news_cards, R.string.news_guide, R.string.news_wrap,
            R.string.news_listen, R.string.news_recap, R.string.news_verify),
        Host("dai", "大輔", R.string.news_smile_read, R.string.news_present, R.string.news_listen,
            R.string.news_verify, R.string.news_recap, R.string.news_salute)),
    Coast(Region.UK, R.string.news_coast, "coast", "Coast Watch", R.array.news_coast_stories,
        Host("june", "June", R.string.news_read, R.string.news_present, R.string.news_listen,
            R.string.news_verify, R.string.news_think, R.string.news_pen),
        Host("angus", "Angus", R.string.news_report, R.string.news_present, R.string.news_verify,
            R.string.news_listen, R.string.news_think, R.string.news_recap),
        Host("yasmin", "Yasmin", R.string.news_read, R.string.news_listen, R.string.news_present,
            R.string.news_verify, R.string.news_recap, R.string.news_think)),
    Finance(Region.CN, R.string.news_finance, "finance", "收市直擊", R.array.news_finance_stories,
        Host("leung", "梁敏", R.string.news_read, R.string.news_present, R.string.news_listen,
            R.string.news_verify, R.string.news_think, R.string.news_pen),
        Host("chan", "陳卓", R.string.news_report, R.string.news_present, R.string.news_verify,
            R.string.news_listen, R.string.news_think, R.string.news_recap),
        Host("tong", "唐穎", R.string.news_read, R.string.news_listen, R.string.news_present,
            R.string.news_verify, R.string.news_recap, R.string.news_think)),
    Metro(Region.JP, R.string.news_metro, "metro", "鉄道速報", R.array.news_metro_stories,
        Host("ryo", "涼", R.string.news_read, R.string.news_present, R.string.news_listen,
            R.string.news_verify, R.string.news_think, R.string.news_pen),
        Host("aya", "彩", R.string.news_report, R.string.news_present, R.string.news_verify,
            R.string.news_listen, R.string.news_think, R.string.news_recap),
        Host("taku", "拓海", R.string.news_read, R.string.news_listen, R.string.news_present,
            R.string.news_verify, R.string.news_recap, R.string.news_think)),
    Seoul(Region.KR, R.string.news_seoul, "seoul", "속보", R.array.news_seoul_stories,
        Host("jiu", "지우", R.string.news_read, R.string.news_present, R.string.news_listen,
            R.string.news_verify, R.string.news_think, R.string.news_pen),
        Host("min", "민준", R.string.news_report, R.string.news_present, R.string.news_verify,
            R.string.news_listen, R.string.news_think, R.string.news_recap),
        Host("yuna", "유나", R.string.news_read, R.string.news_listen, R.string.news_present,
            R.string.news_verify, R.string.news_recap, R.string.news_think)),
    Pop(Region.KR, R.string.news_pop, "pop", "ON AIR", R.array.news_pop_stories,
        Host("nari", "나리", R.string.news_smile_read, R.string.news_present, R.string.news_think,
            R.string.news_listen, R.string.news_recap, R.string.news_salute),
        Host("jun", "준", R.string.news_greet, R.string.news_present, R.string.news_verify,
            R.string.news_listen, R.string.news_thumbs_up, R.string.news_think),
        Host("sol", "솔", R.string.news_smile_read, R.string.news_present, R.string.news_listen,
            R.string.news_verify, R.string.news_recap, R.string.news_salute)),
    Busan(Region.KR, R.string.news_busan, "busan", "맛있는 아침", R.array.news_busan_stories,
        Host("hyeon", "현우", R.string.news_smile_read, R.string.news_present, R.string.news_think,
            R.string.news_listen, R.string.news_recap, R.string.news_salute),
        Host("bomi", "보미", R.string.news_greet, R.string.news_present, R.string.news_verify,
            R.string.news_listen, R.string.news_thumbs_up, R.string.news_think),
        Host("seo", "서진", R.string.news_smile_read, R.string.news_present, R.string.news_listen,
            R.string.news_verify, R.string.news_recap, R.string.news_salute)),
    Paws(Region.Plus, R.string.news_paws, "paws", "爪印快报", R.array.news_paws_stories,
        Host("toffee", "橘座", R.string.news_read, R.string.news_present, R.string.news_think,
            R.string.news_listen, R.string.news_inspect, R.string.news_salute),
        Host("pepper", "栗总", R.string.news_read, R.string.news_present, R.string.news_think,
            R.string.news_listen, R.string.news_inspect, R.string.news_salute),
        Host("biscuit", "饼干", R.string.news_read, R.string.news_present, R.string.news_think,
            R.string.news_listen, R.string.news_inspect, R.string.news_salute)),
    Orbit(Region.Plus, R.string.news_orbit, "orbit", "银河快讯", R.array.news_orbit_stories,
        Host("zo", "佐尔", R.string.news_read, R.string.news_present, R.string.news_listen,
            R.string.news_verify, R.string.news_think, R.string.news_stop),
        Host("luna", "露米", R.string.news_read, R.string.news_present, R.string.news_listen,
            R.string.news_verify, R.string.news_think, R.string.news_stop),
        Host("quark", "夸克", R.string.news_read, R.string.news_present, R.string.news_listen,
            R.string.news_verify, R.string.news_think, R.string.news_stop));

    // The resource has alternating headlines and subheadings in the station language.
    val stories by derivedStateOf {
        Languages.texts(copies).asList().chunked(2) { (title, detail) -> Story(title, detail) }
    }

    val fullLength get() = this == Sport || this == Travel
    val band get() = "${name.lowercase()}_band"
    fun portrait(host: Int, pose: Int) = "cast/${name.lowercase()}/${cast[host].id}_${pose + 1}"
}

internal data class Story(val title: String, val caption: String)

/** Null means use the template's copy. A deliberately cleared line must stay empty. */
internal data class Bulletin(
    val template: Template = Template.Desk,
    val hostIndex: Int = 0,
    val poseIndex: Int = 0,
    val fit: Boolean = false,
    val tag: String? = null,
    val headline: String? = null,
    val detail: String? = null,
    val credit: String = "",
    val storyIndex: Int = 0,
    private val remaining: List<Int>? = null,
) : java.io.Serializable {
    val host get() = template.cast[hostIndex]
    init { require(hostIndex in template.cast.indices && poseIndex in host.poses.indices) }
    val kicker get() = tag ?: template.tag
    val title get() = headline ?: template.stories[storyIndex].title
    val caption get() = detail ?: template.stories[storyIndex].caption

    /** Shuffle without replacement. Keep the draw in the draft so preview and export always agree. */
    fun shuffle(): Bulletin {
        val stories = template.stories
        val current = Story(title, caption)
        val deck = remaining.orEmpty().filter { stories[it] != current }.ifEmpty {
            stories.indices.filter { stories[it] != current }.shuffled()
        }
        return copy(storyIndex = deck.first(), remaining = deck.drop(1), headline = null, detail = null)
    }

    fun restoreHeadlines(previous: Bulletin): Bulletin {
        require(previous.template == template)
        return copy(headline = previous.headline, detail = previous.detail,
            storyIndex = previous.storyIndex, remaining = previous.remaining)
    }

    fun resetCopy() = copy(headline = null, detail = null, tag = null, credit = "", storyIndex = 0, remaining = null)

    fun switchTo(next: Template) = if (next == template) this
        else copy(template = next, hostIndex = 0, poseIndex = 0, storyIndex = 0, remaining = null)

    fun selectHost(index: Int) = if (index == hostIndex) this else copy(hostIndex = index, poseIndex = 0)
}

/** Full resolution only for the active station. Each carousel tile needs just its first pose. */
internal class NewsArt(context: Context, val template: Template, thumbnail: Boolean = false) {
    val sample = if (thumbnail) 4 else 1
    private fun Context.load(name: String) = assets.open("newsroom/$name.webp").use {
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeStream(it, null, options) ?: throw IOException("Unreadable newsroom layer: $name")
    }
    val scene = context.load(template.scene)
    val band = context.load(template.band)
    val screen = if (template == Template.Desk) context.load("screen") else null
    val people = List(if (thumbnail) 1 else template.cast.size) { host ->
        List(if (thumbnail) 1 else template.cast[host].poses.size) { pose ->
            context.load(template.portrait(host, pose))
        }
    }
}

private const val OUTPUT_WIDTH = 1920
private const val OUTPUT_HEIGHT = 1080
private val decodeGate = Mutex()

internal class PreviewOnlyPhoto : IOException()

/** Never render a film recipe, a project thumbnail or an embedded RAW preview as the source. */
internal suspend fun newsPhoto(context: Context, file: File?, picked: Uri?): Bitmap = decodeGate.withLock {
    withContext(Dispatchers.IO) {
        if (picked != null) ReferencePhotos.decode(context.contentResolver, picked, OUTPUT_WIDTH)
        else Decoder.decode(requireNotNull(file), OUTPUT_WIDTH, lensShading = false).use { image ->
            currentCoroutineContext().ensureActive()
            if (image.previewOnly) throw PreviewOnlyPhoto()
            FilmEngine.display(image)
        }
    }
}

internal suspend fun exportBulletin(context: Context, art: NewsArt, photo: Bitmap, bulletin: Bulletin): SavedPrint =
    withContext(Dispatchers.IO) {
        require(art.sample == 1 && art.template == bulletin.template)
        PrintStorage.renderGate.withLock {
            val job = currentCoroutineContext()
            val output = Bitmap.createBitmap(OUTPUT_WIDTH, OUTPUT_HEIGHT, Bitmap.Config.ARGB_8888)
            try {
                drawBulletin(Canvas(output), OUTPUT_WIDTH.toFloat(), OUTPUT_HEIGHT.toFloat(), art, photo, bulletin)
                PrintStorage.save(context, "Spektramat_News_${System.currentTimeMillis()}.jpg", "image/jpeg",
                    shouldStop = { job.ensureActive(); false }) { stream ->
                    if (!output.compress(Bitmap.CompressFormat.JPEG, 95, stream)) throw IOException("JPEG encoding failed")
                }
            } finally { output.recycle() }
        }
    }
