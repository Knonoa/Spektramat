package com.spektra.latent.integration

import android.graphics.Bitmap
import android.graphics.Canvas
import com.spektra.latent.data.SavedPrint
import com.spektra.latent.i18n.tr
import com.spektra.latent.plugin.*
import com.spektra.latent.ui.newsroom.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** Bound only while the actual newsroom is open. A picked URI never enters tool output. */
internal class NewsroomSession(
    val state: () -> JSONObject,
    val edit: (JSONObject) -> Unit,
    val pick: () -> Unit,
    val preview: suspend () -> ToolResult,
    val export: suspend () -> SavedPrint,
    val share: () -> Unit,
    val close: () -> Unit,
)

internal fun Bulletin.updated(args: JSONObject): Bulletin {
    var next = args.optString("template").takeIf { it.isNotEmpty() }?.let { switchTo(Template.valueOf(it)) } ?: this
    if (args.has("host")) {
        val index = next.template.cast.indexOfFirst { it.id == args.getString("host") }
        require(index >= 0) { "该节目没有这位主持人，请查询 newsroom__templates。" }
        next = next.selectHost(index)
    }
    if (args.has("pose")) next = next.copy(poseIndex = args.getInt("pose") - 1)
    if (args.optBoolean("reset_copy")) next = next.resetCopy()
    if (args.optBoolean("shuffle_copy")) next = next.shuffle()
    fun field(key: String, previous: String?, max: Int): String? {
        if (!args.has(key)) return previous
        val text = args.getString(key)
        require(text.length <= max && '\n' !in text && '\r' !in text) { "$key 必须是单行文字，最多 $max 个字符。" }
        return text
    }
    return next.copy(fit = args.optBoolean("fit", next.fit), tag = field("tag", next.tag, 24),
        headline = field("headline", next.headline, 54), detail = field("detail", next.detail, 80),
        credit = field("credit", next.credit, 32).orEmpty())
}

internal fun Bulletin.describe() = obj("template" to template.name, "host" to host.id, "pose" to poseIndex + 1,
    "tag" to kicker, "headline" to title, "detail" to caption, "credit" to credit, "fit" to fit)

internal suspend fun newsPreview(art: NewsArt, image: Bitmap, draft: Bulletin) = withContext(Dispatchers.Default) {
    check(art.template == draft.template && art.sample == 1)
    val preview = Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888)
    try {
        drawBulletin(Canvas(preview), 960f, 540f, art, image, draft)
        val jpeg = ByteArrayOutputStream().use {
            check(preview.compress(Bitmap.CompressFormat.JPEG, 88, it))
            it.toByteArray()
        }
        ToolResult.image(jpeg, note = draft.describe().toString())
    } finally { preview.recycle() }
}

internal suspend fun Integrations.installNewsroom() {
    val integration = this
    fun current(): NewsroomSession {
        check(visible && windows?.configuring != true) { "请先返回演播室。" }
        check(windows?.top?.name == "newsroom") { "请先用 newsroom__open 打开彩蛋演播室。" }
        return checkNotNull(newsroom) { "演播室正在打开，请稍候再查询。" }
    }
    install(plugin("newsroom", "彩蛋演播室", Capability.LIBRARY_READ, Capability.PRINTS) {
        tool("templates", "查询彩蛋节目、主持人和动作编号", Schema.obj(
            "template" to Schema.string("仅查看这个节目", Template.entries.map { it.name }),
            "region" to Schema.string("节目分区", Region.entries.map { it.name })),
            read = true, external = false) { args ->
            val station = args.string("template")
            val region = args.string("region")
            val shows = Template.entries.filter {
                (station == null || it.name == station) && (region == null || it.region.name == region)
            }
            ToolResult.json(JSONArray(shows.map { show ->
                obj("template" to show.name, "name" to tr(show.label), "region" to tr(show.region.label), "region_id" to show.region.name,
                    "hosts" to JSONArray(show.cast.map { person ->
                        obj("host" to person.id, "name" to person.name, "poses" to JSONArray(
                            person.poses.mapIndexed { index, label -> obj("pose" to index + 1, "title" to tr(label)) }))
                    }))
            }))
        }
        val photo = "photo" to Schema.integer("片库照片 ID；不传则沿用当前照片", 1)
        tool("open", "打开新闻演播室彩蛋", Schema.obj(photo), external = false,
            detail = "打开彩蛋。可指定片库照片，随后用 newsroom__state 等待草稿就绪。") { c ->
            val id = c.long("photo")
            if (id != null) check(ready.library.frame(id) != null) { "照片不存在。" }
            if (windows?.top?.name == "newsroom") {
                if (id != null) current().edit(obj("photo" to id))
            } else {
                check(windows?.top?.name == "activity" && windows?.top?.sheet == null) { "请先返回主页面或关闭当前面板。" }
                checkNotNull(integration.openNewsroom) { "请先打开应用。" }(id)
            }
            ToolResult.json(obj("opening" to true, "photo" to id))
        }
        tool("state", "查看演播室当前草稿、照片和导出状态", read = true, external = false) {
            ToolResult.json(if (windows?.top?.name == "newsroom") current().state() else obj("open" to false))
        }
        tool("edit", "调整当前彩蛋草稿", Schema.obj(photo,
            "template" to Schema.string("节目", Template.entries.map { it.name }),
            "host" to Schema.string("节目下的主持人 ID"),
            "pose" to Schema.integer("动作编号", 1,
                Template.entries.maxOf { show -> show.cast.maxOf { it.poses.size } }.toLong()),
            "fit" to Schema.bool("true 保留完整照片，false 填满画框"),
            "headline" to Schema.string("标题，最多 54 字"), "detail" to Schema.string("副标题，最多 80 字"),
            "tag" to Schema.string("角标，最多 24 字"), "credit" to Schema.string("署名，最多 32 字"),
            "shuffle_copy" to Schema.bool("在本台随机换一组主副标题，保留角标与署名"),
            "reset_copy" to Schema.bool("恢复节目默认文案"), "panel" to Schema.string("编辑页", listOf("Show","Photo","Copy"))),
            external = false, detail = "只修改演播室草稿。先查 templates 选择节目和主持人。可同时修改照片、文案、构图，返回后用 state 核对。") { c ->
            require(c.arguments.length() > 0)
            current().edit(c.arguments)
            ToolResult.json(obj("updated" to true, "check" to "newsroom__state"))
        }
        tool("pick", "打开演播室系统照片选择器", external = false) {
            current().pick()
            ToolResult.json(obj("awaiting_user" to true))
        }
        tool("preview", "查看当前演播室合成预览", external = false,
            detail = "仅在图像输入开启时返回 960×540 合成图，不包含聊天窗口或原始文件。") {
            current().preview()
        }
        tool("export", "保存当前演播室 JPEG 成片", Schema.obj(
            "draft" to Schema.string("上次 state 返回的 draft"), required = listOf("draft")), external = false) { c ->
            val session = current()
            val state = session.state()
            check(state.optBoolean("ready") && !state.isNull("draft") && c.require("draft") == state.getString("draft")) {
                "草稿已改变或照片尚未就绪，请重新检查 newsroom__state。"
            }
            val saved = session.export()
            ToolResult.json(obj("saved" to true, "in_gallery" to saved.inGallery,
                "width" to 1920, "height" to 1080, "format" to "JPEG"))
        }
        tool("share", "打开系统分享面板分享已导出彩蛋", Schema.obj(
            "draft" to Schema.string("已保存的当前草稿 ID"), required = listOf("draft")),
            external = false, confirm = true) { c ->
            val session = current()
            val state = session.state()
            check(state.optBoolean("saved") && !state.isNull("draft") && state.getString("draft") == c.require("draft")) {
                "草稿已变化或尚未保存，请重新核对。"
            }
            session.share()
            ToolResult.json(obj("chooser_opened" to true))
        }
        tool("close", "关闭彩蛋演播室并返回原页面", external = false) {
            current().close()
            ToolResult.json(obj("closed" to true))
        }
    })
}
