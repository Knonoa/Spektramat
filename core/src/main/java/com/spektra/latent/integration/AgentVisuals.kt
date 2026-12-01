package com.spektra.latent.integration

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import com.spektra.latent.data.CreativeSource
import com.spektra.latent.data.Frame
import com.spektra.latent.data.PhotoProxyStore
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.gl.PhotoPreviewRenderer
import com.spektra.latent.model.Look
import com.spektra.latent.model.Shooting
import com.spektra.latent.plugin.Content
import com.spektra.latent.plugin.ToolResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/** Render explicit look snapshots; never return a thumbnail from an earlier edit. */
internal class AgentVisuals(private val host: Integrations) {
    private val gate = Mutex()
    private val library get() = host.ready.library

    private fun active(id: Long) = host.darkroom?.takeIf { host.darkroomFrame == id }
    fun look(frame: Frame): Look = active(frame.id)?.look ?: frame.look
    fun currentId(): Long? = host.currentPhoto?.invoke() ?: queue().let { ids ->
        host.app.getSharedPreferences("bench", android.content.Context.MODE_PRIVATE).getLong("frame", -1).takeIf { it in ids }
            ?: ids.firstOrNull()
    }
    fun queue(): List<Long> = host.benchPhotos?.invoke() ?: run {
        val removed = host.app.getSharedPreferences("bench", android.content.Context.MODE_PRIVATE)
            .getStringSet("removedFrames", emptySet()).orEmpty()
        library.rolls.value.flatMap { it.frames }.sortedByDescending { it.taken }.filterNot { it.id.toString() in removed }.map { it.id }
    }

    fun info(frame: Frame): JSONObject = obj("id" to frame.id, "name" to frame.name,
        "project_id" to frame.rollId, "revision" to frame.revision, "look_token" to visualLookToken(look(frame)),
        "current" to (frame.id == currentId()), "film" to look(frame).film,
        "width" to frame.width, "height" to frame.height)

    private data class Snapshot(val frame: Frame, val look: Look, val view: String)
    private fun snapshot(id: Long, requested: String): Snapshot {
        val frame = library.frame(id) ?: error("照片 $id 不存在。")
        val view = if (requested == "current") {
            if (active(id)?.adjustmentsOnly == true) "adjustments" else "effect"
        } else requested
        require(view in setOf("original", "adjustments", "effect")) { "未知预览方式。" }
        return Snapshot(frame, look(frame), view)
    }
    private fun fresh(s: Snapshot): Boolean = library.frame(s.frame.id)?.let { look(it) == s.look } == true
    private fun metadata(s: Snapshot, image: Bitmap, includeLook: Boolean = true) = obj("id" to s.frame.id, "name" to s.frame.name,
        "revision" to s.frame.revision, "film" to s.look.film, "look_token" to visualLookToken(s.look))
        .put("view", s.view).put("preview_width", image.width).put("preview_height", image.height)
        .put("preview_only", true).also { if (includeLook) it.put("look", s.look.toJson()) }

    suspend fun preview(id: Long, view: String = "current", edge: Int = 960, expected: Look? = null): ToolResult = gate.withLock {
        val shot = snapshot(id, view)
        check(expected == null || shot.look == expected) { "参数在调节后已改变，请重新读取预览。" }
        val result = withContext(Dispatchers.Default) {
            val image = render(shot, edge)
            try { metadata(shot, image) to encode(image) } finally { image.recycle() }
        }
        check(fresh(shot)) { "预览生成期间参数已改变，请重新读取预览。" }
        ToolResult(listOf(Content.Text(result.first.toString()), Content.Image(result.second, "image/jpeg")), structured = result.first)
    }

    suspend fun contact(ids: List<Long>, offset: Int): ToolResult = gate.withLock {
        val shots = ids.map { snapshot(it, "current") }
        val current = currentId()
        val result = withContext(Dispatchers.Default) {
            val sheet = Bitmap.createBitmap(900, ((shots.size + 2) / 3) * 268, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(sheet); canvas.drawColor(Color.rgb(24, 24, 28))
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { color = Color.WHITE; textSize = 20f }
                val items = JSONArray()
                shots.forEachIndexed { index, shot ->
                    currentCoroutineContext().ensureActive()
                    val image = render(shot, 260)
                    try {
                        val x = (index % 3) * 300f; val y = (index / 3) * 268f
                        canvas.drawBitmap(image, x + (300 - image.width) / 2f, y + (232 - image.height) / 2f, paint)
                        canvas.drawText("${offset + index + 1} · ID ${shot.frame.id}${if (shot.frame.id == current) " *" else ""}", x + 12, y + 257, paint)
                        items.put(metadata(shot, image, includeLook = false))
                    } finally { image.recycle() }
                }
                obj("photos" to items, "offset" to offset, "legend" to "数字为队列顺序，ID 为照片编号，* 为当前图片；仅预览代理") to encode(sheet)
            } finally { sheet.recycle() }
        }
        check(shots.all(::fresh)) { "队列预览生成期间参数已改变，请重新读取。" }
        ToolResult(listOf(Content.Text(result.first.toString()), Content.Image(result.second, "image/jpeg")), structured = result.first)
    }

    private suspend fun render(s: Snapshot, edge: Int): Bitmap {
        val l = s.look
        val source = PhotoProxyStore.get(host.app).acquire(s.frame,
            if (s.view == "original") "" else l.aspect, s.view != "original" && l.lensShading, edge)
        val developed = source.use { input ->
            when (s.view) {
                "original" -> FilmEngine.display(input)
                "adjustments" -> {
                    val renderer = PhotoPreviewRenderer(host.app)
                    try { renderer.render(input, "agent:${s.frame.id}:${visualLookToken(l)}", l, null, true, edge) }
                    finally { renderer.release() }
                }
                else -> {
                    val creative = if (l.creative.active) CreativeSource(host.app).apply(input, l, edge) else null
                    try {
                        FilmEngine.develop(creative ?: input, l.photoGrade(),
                            l.photoOrder(s.frame.id * 7919L + 1L, Shooting.of(s.frame), com.spektra.latent.data.Library.frameSeed(s.frame), s.frame.number),
                            l.finish(), l.finishTable(), lane = FilmEngine.THUMB)
                    } finally { creative?.close() }
                }
            }
        }
        // The model receives a standard sRGB display copy, including when the recipe exports P3 or linear light.
        val rendered = if (developed.config == Bitmap.Config.ARGB_8888 &&
            developed.colorSpace == android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB)) developed else
            Bitmap.createBitmap(developed.width, developed.height, Bitmap.Config.ARGB_8888).also {
                Canvas(it).drawBitmap(developed, 0f, 0f, null)
                developed.recycle()
            }
        val scale = minOf(1f, edge.toFloat() / maxOf(rendered.width, rendered.height))
        if (scale == 1f) return rendered
        return try { Bitmap.createScaledBitmap(rendered, (rendered.width * scale).toInt().coerceAtLeast(1),
            (rendered.height * scale).toInt().coerceAtLeast(1), true) } finally { rendered.recycle() }
    }

    private fun encode(image: Bitmap): ByteArray = ByteArrayOutputStream().use { output ->
        check(image.compress(Bitmap.CompressFormat.JPEG, 88, output)) { "预览编码失败。" }
        output.toByteArray()
    }
}

internal fun visualLookToken(look: Look): String = MessageDigest.getInstance("SHA-256")
    .digest(look.toJson().toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
