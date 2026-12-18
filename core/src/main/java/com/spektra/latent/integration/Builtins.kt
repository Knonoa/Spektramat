package com.spektra.latent.integration

import android.content.Context
import android.net.Uri
import com.spektra.latent.LatentApp
import com.spektra.latent.camera.CameraRig
import com.spektra.latent.camera.Mode
import com.spektra.latent.camera.RigStatus
import com.spektra.latent.data.*
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.model.*
import com.spektra.latent.plugin.*
import com.spektra.latent.ui.settings.LaunchPage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal fun obj(vararg data: Pair<String, Any?>) = JSONObject().also { o -> data.forEach { (k, v) -> o.put(k, v ?: JSONObject.NULL) } }
private fun out(vararg data: Pair<String, Any?>) = ToolResult.json(obj(*data))
private fun ToolCall.ids() = array("ids").let { a -> (0 until a.length()).map { a.getLong(it) }.distinct() }
private fun ToolCall.flag(key: String) = if (arguments.has(key)) arguments.getBoolean(key) else null
private fun ToolCall.id() = requireLong("id")
private val id = Schema.integer("对象 ID", 1)
private val ids = "ids" to Schema.ids("照片 ID，按所需顺序排列")
private val jsonText = Schema.string("JSON 对象文本；用对应读取工具查询当前字段")
private val size = Schema.integer("原尺寸填 0，否则填导出长边像素", 0, 16384)
private val outputFormat = Schema.string("导出格式，缺省为 JPEG", PrintFormat.entries.map { it.name })
private fun ToolCall.output() = string("format")?.let(PrintFormat::valueOf) ?: PrintFormat.JPEG
private fun ToolCall.json(name: String) = try { JSONObject(require(name)) } catch (_: org.json.JSONException) { throw IllegalArgumentException("$name 必须是 JSON 对象文本。") }
private fun JSONObject.merge(patch: JSONObject): JSONObject = apply {
    patch.keys().forEach { k ->
        require(has(k)) { "不支持的字段：$k" }
        val changed = patch.get(k)
        val old = opt(k)
        if (old is JSONObject && changed is JSONObject) old.merge(changed) else {
            require((old is Number && changed is Number) || (old is Boolean && changed is Boolean) ||
                (old is String && changed is String) || (old is JSONArray && changed is JSONArray)) { "字段 $k 的类型不正确。" }
            put(k, changed)
        }
    }
}

private class Builtin(override val info: PluginInfo, private val content: PluginScope.() -> Unit) : SpektraPlugin {
    override suspend fun start(scope: PluginScope) = scope.content()
}
internal fun plugin(id: String, title: String, vararg caps: Capability, init: PluginScope.() -> Unit): SpektraPlugin =
    Builtin(PluginInfo(id, title, "1.0", capabilities = caps.toSet()), init)
internal fun PluginScope.tool(name: String, title: String, schema: JSONObject = Schema.obj(), read: Boolean = false,
    confirm: Boolean = false, external: Boolean = true, detail: String = title, action: suspend (ToolCall) -> ToolResult) {
    addTool(PluginTool(name, detail, schema, title, read, confirm, external, action))
}
private fun Frame.summary() = obj("id" to id, "name" to name, "projectId" to rollId,
    "width" to width, "height" to height, "raw" to raw, "film" to look.film, "edited" to edited, "pick" to pick.name, "rating" to rating)

/** App-level plugin contributions; callbacks are set by the real page when it is visible. */
internal suspend fun Integrations.installBuiltins(app: LatentApp) {
    val lib = ready.library
    val desk = ready.prints
    val recipes = ready.recipes
    val monitor = ready.monitor
    val table = ready.table
    val appearance = app.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    fun frame(id: Long) = lib.frame(id) ?: error("照片 $id 不存在。")
    suspend fun saveLook(f: Frame, look: Look) {
        val editor = darkroom?.takeIf { place.value == "library" && darkroomFrame == f.id }
        if (editor != null) editor.applyToolLook(look) else lib.saveLook(f.id, look)
    }
    fun project(id: Long) = lib.rolls.value.firstOrNull { it.id == id } ?: error("项目 $id 不存在。")
    fun selection(c: ToolCall) = c.ids().also { require(it.isNotEmpty()) { "请选择照片。" } }.map(::frame)
    fun state(job: PrintJob) = obj("id" to job.id, "title" to job.title, "frame" to job.frame.id, "format" to job.format.name,
        "stage" to job.stage, "state" to job.state.javaClass.simpleName, "error" to (job.state as? PrintJob.State.Failed)?.reason,
        "saved_in_gallery" to (job.state as? PrintJob.State.Done)?.printed?.inGallery)
    fun job(c: ToolCall) = desk.jobs.firstOrNull { it.id == c.id() } ?: error("冲印任务不存在。")
    fun look(base: Look, c: ToolCall): Look = Look.fromJson(base.toJson().merge(c.json("patch")).toString()).let { updated ->
        // Match the exposure slider: the print compensation must not cancel the requested EV.
        if (c.json("patch").has("exposure")) updated.copy(model = updated.model.copy(printExposureCompensation = false)) else updated
    }.also { updated ->
        require(FilmEngine.catalog.film(updated.film) != null) { "胶片 ID 不存在。" }
        require(FilmEngine.catalog.papers.any { it.id == updated.paper }) { "相纸 ID 不存在。" }
        require(updated.creative.layers == base.creative.layers) { "请用多重曝光工具管理照片来源。" }
    }
    fun tableAction(): (((TableDoc) -> TableDoc) -> Unit) {
        require(place.value == "table") { "请先打开观片台。" }
        return checkNotNull(modifyTable) { "观片台还未就绪。" }
    }
    fun descriptor(page: String, label: String, order: Int, live: Boolean = false, bottom: Boolean = false) =
        Page(page, label, null, order = order, live = live, bottom = bottom) { LocalBuiltInPage.current?.invoke(page) }
    install(plugin("app", "导航") {
        tool("pages", "列出页面和当前界面", read = true) { out("current" to place.value, "surface" to if (it.caller == Caller.INSIDE) surfaceState() else null, "pages" to JSONArray(plugins.value.flatMap { it.pages }.map { obj("id" to it.id, "title" to it.title) })) }
        tool("open", "打开应用页面", Schema.obj("page" to Schema.string("先用 app__pages 查询 ID"), required = listOf("page"))) { requireBaseWindow(); host.open(it.require("page")); out("page" to it.require("page")) }
        installUiTools(this@installBuiltins)
        tool("back", "返回上一页") { out("returned" to host.back()) }
        addPrompt(PluginPrompt("start", "从应用可用工具开始。") { listOf(PromptMessage(PromptRole.USER, "先查看 Spektramat 的当前页面和可用功能，再询问我想做什么。")) })
    })
    installNewsroom()
    installStudio()
    install(plugin("library", "片库和工作台", Capability.LIBRARY_READ, Capability.LIBRARY_WRITE) {
        addPage(descriptor("library", "冲印室", 30))
        tool("workspace", "读取工作台图片队列和当前图片", Schema.obj("offset" to Schema.integer("起始位置", 0),
            "limit" to Schema.integer("最多 60 张", 1, 60)), read = true) { c ->
            val queue = visuals.queue(); val offset = (c.long("offset") ?: 0).coerceAtMost(queue.size.toLong()).toInt()
            out("current_photo" to visuals.currentId()?.let(lib::frame)?.let(visuals::info), "total" to queue.size,
                "offset" to offset, "photos" to JSONArray(queue.drop(offset).take(c.long("limit")?.toInt() ?: 30).mapNotNull(lib::frame).map(visuals::info)))
        }
        tool("queue_preview", "查看带编号的工作台队列图片", Schema.obj("offset" to Schema.integer("起始位置", 0),
            "limit" to Schema.integer("每页最多 6 张", 1, 6)),
            detail = "返回工作台队列的实际图片拼图，标注顺序与照片 ID。分页查看；会将小尺寸代理发送给模型服务商。外部调用需要手机确认。") { c ->
            val queue = visuals.queue(); val offset = (c.long("offset") ?: 0).coerceAtMost(queue.size.toLong()).toInt()
            val selected = queue.drop(offset).take(c.long("limit")?.toInt() ?: 6)
            if (selected.isEmpty()) out("total" to queue.size, "photos" to JSONArray()) else visuals.contact(selected, offset)
        }
        tool("projects", "列出项目", read = true) { ToolResult.json(JSONArray(lib.rolls.value.take(100).map { obj("id" to it.id, "name" to it.name, "count" to it.frames.size, "defaultFilm" to it.defaultFilm) })) }
        tool("photos", "列出照片", Schema.obj("project" to id, "offset" to Schema.integer("从第几条开始", 0), "limit" to Schema.integer("最多 60 条", 1, 60)), read = true) { c ->
            val all = c.long("project")?.let { project(it).frames } ?: lib.rolls.value.flatMap { it.frames }
            val offset = c.long("offset")?.coerceAtMost(all.size.toLong())?.toInt() ?: 0
            out("total" to all.size, "photos" to JSONArray(all.drop(offset).take(c.long("limit")?.toInt() ?: 30).map(Frame::summary)))
        }
        tool("open_photo", "在工作台打开照片", Schema.obj("id" to id, required = listOf("id"))) { c ->
            requireBaseWindow()
            val f = frame(c.id()); checkNotNull(workbench) { "请先打开应用。" }(f.id); ToolResult.json(f.summary())
        }
        tool("remove_from_bench", "从工作台移除照片（保留文件）", Schema.obj("id" to id, required = listOf("id"))) { c ->
            val f = frame(c.id()); checkNotNull(removeBench) { "请先打开应用。" }(f.id); out("id" to f.id)
        }
        tool("pick_photos", "打开系统照片选择器", Schema.obj("table" to Schema.bool("导入到观片台"))) { c ->
            requireBaseWindow()
            checkNotNull(requestPhotos) { "请先打开应用。" }(c.flag("table") == true); ToolResult.text("已打开选择器，请在手机上选择照片。")
        }
        tool("create_project", "创建项目", Schema.obj("name" to Schema.string(), required = listOf("name"))) { c -> out("id" to lib.createProject(c.require("name").take(100))) }
        tool("rename_project", "重命名项目", Schema.obj("id" to id, "name" to Schema.string(), required = listOf("id", "name"))) { c ->
            val r = project(c.id()); lib.renameRoll(r.id, c.require("name").take(100)); out("id" to r.id)
        }
        tool("move_photos", "将照片移入项目", Schema.obj("project" to id, ids, required = listOf("project", "ids"))) { c ->
            val r = project(c.requireLong("project"))
            val selected = selection(c)
            out("count" to lib.moveVerified(selected.associate { it.id to it.rollId }, r.id))
        }
        tool("remove_project", "从片库移除项目", Schema.obj("id" to id, "delete_files" to Schema.bool("为 true 时删除 App 管理的原片文件"), required = listOf("id")), confirm = true, detail = "移除项目；delete_files=true 会删除 App 管理的原片。需要手机确认。") { c ->
            val r = lib.removeProject(project(c.id()).id, c.flag("delete_files") == true)
            out("archived" to r.archived, "removed" to r.projectRemoved, "frames" to r.removedFrames, "failed" to r.failedFiles.size)
        }
        tool("photo", "读取一张照片的完整信息", Schema.obj("id" to id, required = listOf("id")), read = true) { c ->
            val f = frame(c.id())
            // exposure time in seconds, aperture as the f-number, focal length in millimetres; 0 when the file does not say
            out("photo" to f.summary(), "number" to f.number, "taken" to f.taken, "camera" to f.camera, "lens" to f.lens,
                "iso" to f.iso, "exposure_seconds" to f.shutter, "aperture" to f.aperture, "focal_mm" to f.focal,
                "paper" to f.look.paper, "revision" to f.revision, "bytes" to f.file.length(), "prints" to lib.prints(f.id).size)
        }
        tool("preview", "查看当前图片、原图或修改后的效果", Schema.obj("id" to id,
            "view" to Schema.string("current 跟随编辑页；effect 含胶片、片边与日期；original 未调原图；adjustments 仅基础调整", listOf("current", "effect", "original", "adjustments")),
            "long_edge" to Schema.integer("代理长边，默认 960 像素", 256, 1280)),
            detail = "省略 id 时查看工作台当前图片。按实时参数重新渲染低分辨率代理，返回图像及 revision、look_token、view、look；不会读取旧缩略图或发送原始文件。调参后用 effect 核对完整效果。外部调用需要手机确认。") { c ->
            visuals.preview(c.long("id") ?: visuals.currentId() ?: error("工作台没有当前图片，请指定照片 ID。"),
                c.string("view") ?: "current", c.long("long_edge")?.toInt() ?: 960)
        }
        tool("delete_photos", "从片库删除照片", Schema.obj(ids, required = listOf("ids")), confirm = true,
            detail = "从片库移除所选照片。App 管理的原片随之删除；仍被成片或别的照片共用的原片会保留。需要手机确认。") { c ->
            val selected = selection(c)
            val result = lib.removePhotos(selected.map { it.id }, null)
            out("deleted" to selected.map { it.id }.filter { lib.frame(it) == null }, "failed" to result.failed, "unavailable" to result.unavailable)
        }
        tool("import", "把手机上的图片导入片库", Schema.obj("uris" to Schema.array(Schema.string("图片位置：/sdcard/Download/a.jpg 这样的路径，或 content:// 地址"),
            "要导入的图片，一次最多 60 张"), "project" to Schema.integer("导入到哪个项目；不填则归入当天的导入项目"), required = listOf("uris")),
            detail = "把图片复制进片库或指定项目，不改动原文件。路径以 / 开头时读取手机共享存储里的文件，App 需要有存储读取权限。外部修改需要在手机上确认。") { c ->
            val given = c.array("uris")
            require(given.length() in 1..60) { "一次导入 1–60 张。" }
            val uris = (0 until given.length()).map { i ->
                val text = given.getString(i).trim()
                when {
                    text.startsWith("content://") || text.startsWith("file://") -> Uri.parse(text)
                    text.startsWith("/") -> Uri.fromFile(File(text))
                    else -> throw IllegalArgumentException("图片位置要以 / 或 content:// 开头。")
                }
            }
            val report = lib.import(uris, c.long("project"))
            out("added" to report.added, "failed" to JSONArray(report.failed))
        }
        tool("import_status", "查看正在进行的导入与没能导入的文件", read = true) {
            val now = lib.importing.value
            out("importing" to (now != null), "done" to now?.first, "total" to now?.second, "failed" to JSONArray(lib.importFailures.value.take(50)))
        }
        tool("prints", "列出一张照片已保存的成片", Schema.obj("id" to id, required = listOf("id")), read = true) { c ->
            val f = frame(c.id())
            ToolResult.json(JSONArray(lib.prints(f.id).map { p ->
                obj("id" to p.id, "uri" to p.uri, "width" to p.width, "height" to p.height, "created" to p.created, "film" to p.film)
            }))
        }
        addResource(PluginResource("spektra://library/projects", "项目数量", mimeType = "application/json") {
            ResourceContents.Text(obj("count" to lib.rolls.value.size).toString(), "application/json")
        })
    })
    install(plugin("darkroom", "胶片和调色", Capability.LIBRARY_READ, Capability.LIBRARY_WRITE) {
        tool("catalog", "列出胶片、相纸、LUT 外观和片幅", read = true) {
            val catalog = FilmEngine.catalog
            out("films" to JSONArray(catalog.films.map { obj("id" to it.id, "name" to it.name) }),
                "papers" to JSONArray(catalog.papers.map { obj("id" to it.id, "name" to it.name) }),
                // LUT color replaces material conversion; borders/date and optional sidecar grain remain available.
                "luts" to JSONArray(catalog.luts.map { obj("id" to it.id, "name" to it.name) }),
                "formats" to JSONArray(Format.entries.map { it.id }))
        }
        tool("look", "读取照片调节与胶片参数", Schema.obj("id" to id, required = listOf("id")), read = true) { c ->
            val f = frame(c.id()); out("photo" to visuals.info(f), "look" to visuals.look(f).toJson())
        }
        tool("edit", "调整照片（完整胶片算法用于最终冲印）", Schema.obj("id" to id, "patch" to jsonText, required = listOf("id", "patch")),
            detail = "按 JSON 对象文本修改照片的曝光、色温、胶片、相纸、白位、曲线、色彩、片边、日期、柔焦、眩光、辉光等。先用 darkroom__look 查询字段，patch 只填要改的项。内置视觉模型调参后直接收到本次参数的完整效果图；preview_error 表示参数已保存但须重新查看，勿重复提交。") { c ->
            val f = frame(c.id()); val next = look(visuals.look(f), c); saveLook(f, next)
            val metadata = obj("id" to f.id, "look" to next.toJson(), "look_token" to visualLookToken(next), "saved" to true)
            if (c.caller == Caller.INSIDE && providerStore.load().imageInput) {
                try {
                    val preview = visuals.preview(f.id, "effect", expected = next)
                    ToolResult(listOf(Content.Text(metadata.toString())) + preview.content, structured = metadata)
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { ToolResult.json(metadata.put("preview_error", "参数已保存，但预览生成失败；请调用 library__preview 重试，不要重复提交修改。")) }
            } else ToolResult.json(metadata)
        }
        tool("add_exposure_layers", "打开照片选择器添加多重曝光图层", Schema.obj("id" to id, required = listOf("id")), detail = "选择底片后，在手机文件选择器导入多重曝光图层，最多五张（含底图）。") { c ->
            val f = frame(c.id()); require(f.look.creative.layers.size < CreativeLook.MAX_LAYERS) { "已达到多重曝光图层上限。" }
            checkNotNull(pickLayers) { "请先打开应用。" }(f.id); ToolResult.text("请在手机上选择叠加照片。")
        }
        tool("edit_exposure_layer", "调整多重曝光图层的权重与构图", Schema.obj("id" to id, "layer" to Schema.string("从 darkroom__look 查询图层 ID"), "patch" to jsonText, required = listOf("id", "layer", "patch"))) { c ->
            val f = frame(c.id()); val layer = f.look.creative.layers.firstOrNull { it.id == c.require("layer") } ?: error("图层不存在。")
            val patch = c.json("patch"); require(!patch.has("id") && !patch.has("name")) { "不能修改图层身份。" }
            val next = checkNotNull(ExposureLayer.fromJson(layer.toJson().merge(patch)))
            saveLook(f, f.look.copy(creative = f.look.creative.copy(layers = f.look.creative.layers.map { if (it.id == layer.id) next else it })))
            ToolResult.json(next.toJson())
        }
        tool("remove_exposure_layer", "移除多重曝光图层", Schema.obj("id" to id, "layer" to Schema.string(), required = listOf("id", "layer")), confirm = true) { c ->
            val f = frame(c.id()); val remaining = f.look.creative.layers.filterNot { it.id == c.require("layer") }
            require(remaining.size < f.look.creative.layers.size) { "图层不存在。" }
            saveLook(f, f.look.copy(creative = f.look.creative.copy(layers = remaining))); out("layers" to remaining.size)
        }
        fun display() = showEditor?.takeIf { place.value == "library" } ?: error("请先打开工作台上的照片。")
        tool("display", "读取工作台的对比方式、直方图和编辑页", read = true) { ToolResult.json(display()(null)) }
        tool("configure_display", "切换工作台编辑页、原图对比与直方图", Schema.obj(
            "mode" to Schema.string(enum = listOf("Hold", "Split")),
            "position" to obj("type" to "number", "minimum" to 0, "maximum" to 1, "description" to "对比分割线位置"),
            "original" to Schema.bool("长按模式下是否显示原图"), "histogram" to Schema.bool(),
            "tab" to Schema.string(enum = listOf("Film", "Tone", "Edge", "Creative")),
        )) { c -> ToolResult.json(display()(c.arguments)) }
        tool("history", "撤销或重做当前工作台照片的调节", Schema.obj("redo" to Schema.bool())) { c ->
            val editor = darkroom?.takeIf { place.value == "library" } ?: error("请先打开工作台上的照片。")
            val redo = c.flag("redo") == true
            val available = if (redo) editor.canRedo else editor.canUndo
            if (available) { if (redo) editor.redo() else editor.undo() }
            out("changed" to available)
        }
        tool("reset", "还原照片全部调节", Schema.obj("id" to id, required = listOf("id")), confirm = true) { c ->
            val f = frame(c.id()); saveLook(f, Look()); out("id" to f.id)
        }
    })
    install(plugin("recipes", "配方", Capability.LIBRARY_READ, Capability.LIBRARY_WRITE) {
        tool("list", "列出配方", read = true) { ToolResult.json(JSONArray(recipes.all.value.take(100).map { obj("id" to it.id, "name" to it.name) })) }
        tool("save", "从照片保存新配方", Schema.obj("id" to id, "name" to Schema.string(), required = listOf("id", "name"))) { c ->
            val recipe = recipes.save(c.require("name").take(80), frame(c.id()).look, replace = false); out("id" to recipe.id, "name" to recipe.name)
        }
        tool("apply", "给项目中的所选照片批量套用配方", Schema.obj("recipe" to id, "project" to id, ids, required = listOf("project", "recipe", "ids")), confirm = true) { c ->
            val recipe = recipes.find(c.requireLong("recipe")) ?: error("配方不存在。")
            val roll = project(c.requireLong("project")); val frames = selection(c)
            require(frames.all { it.rollId == roll.id }) { "选中的照片必须属于同一个指定项目。" }
            out("changed" to lib.applyRecipe(roll.id, frames.map { it.id }, recipe.look).size)
        }
        tool("delete", "删除配方", Schema.obj("id" to id, required = listOf("id")), confirm = true) { c ->
            require(recipes.find(c.id()) != null) { "配方不存在。" }; recipes.remove(c.id()); out("id" to c.id())
        }
    })
    install(plugin("prints", "冲印队列", Capability.PRINTS) {
        addPage(descriptor("prints", "冲印队列", 50))
        tool("queue", "查看冲印队列", read = true) { ToolResult.json(JSONArray(desk.jobs.takeLast(100).map(::state))) }
        tool("export", "在后台冲印所选照片到相册", Schema.obj(ids, "format" to outputFormat, "long_edge" to size, required = listOf("ids"))) { c ->
            val selected = selection(c); val format = c.output(); val edge = c.long("long_edge")?.toInt() ?: 0
            val first = desk.jobs.size
            desk.orderBatch(selected, edge, format)
            out("jobs" to JSONArray(desk.jobs.drop(first).map(::state)))
        }
        tool("cancel", "停止冲印任务", Schema.obj("id" to id, required = listOf("id")), confirm = true) { c ->
            val j = job(c); require(j.active) { "任务已经结束。" }; desk.stop(j); ToolResult.json(state(j))
        }
        tool("retry", "重试冲印任务", Schema.obj("id" to id, required = listOf("id"))) { c ->
            ToolResult.json(state(desk.retry(job(c)) ?: error("当前任务不能重试。")))
        }
        tool("share", "打开系统分享面板分享成片", Schema.obj(ids, required = listOf("ids")), confirm = true,
            detail = "ids 是冲印任务 ID（用 prints__queue 查询），仅分享已保存的成片，由用户选择发送对象。") { c ->
            val selected = c.ids(); require(selected.isNotEmpty()) { "请选择冲印任务。" }
            val files = selected.map { id ->
                val item = desk.jobs.firstOrNull { it.id == id } ?: error("找不到任务 $id。")
                val printed = (item.state as? PrintJob.State.Done)?.printed ?: error("任务 $id 尚未保存成片。")
                printed.uri to item.format.mime
            }
            checkNotNull(sharePrints) { "请先打开应用。" }(files); out("count" to files.size)
        }
        tool("clear", "清除已结束的队列记录", confirm = true) { desk.clearFinished(); ToolResult.text("队列记录已清理。") }
    })
    install(plugin("table", "观片台", Capability.TABLE, Capability.LIBRARY_READ) {
        addPage(descriptor("table", "观片台", 40))
        tool("state", "读取桌面摆放和整卷状态", read = true) { out("table" to (tableState?.takeIf { place.value == "table" }?.invoke() ?: table.load()).toJson(), "roll" to activeRoll?.invoke()?.toJson(), "negative" to activeRoll?.invoke()?.let { rollNegative?.invoke() }) }
        tool("place", "把选中照片放在观片台上", Schema.obj(ids, required = listOf("ids"))) { c ->
            require(place.value == "table") { "请先打开观片台。" }
            val frames = selection(c); checkNotNull(addTablePhotos)(frames); out("added" to frames.size)
        }
        tool("transform", "移动、旋转、缩放或锁定台上的单张照片", Schema.obj("id" to id,
            "x" to Schema.number("中心 X", -100000.0, 100000.0), "y" to Schema.number("中心 Y", -100000.0, 100000.0),
            "width" to Schema.number("照片宽度", 30.0, 4000.0), "rotation" to Schema.number("角度", -360.0, 360.0),
            "locked" to Schema.bool(), required = listOf("id"))) { c ->
            tableAction().invoke { doc ->
                val item = doc.placements.firstOrNull { it.id == c.id() } ?: error("台面上没有这个摆放 ID。")
                val move = listOf("x", "y", "width", "rotation").any { c.arguments.has(it) }
                require(!move || !item.locked || c.flag("locked") == false) { "照片已锁定，请先解锁。" }
                val next = item.copy(cx = c.double("x")?.toFloat() ?: item.cx, cy = c.double("y")?.toFloat() ?: item.cy,
                    w = c.double("width")?.toFloat() ?: item.w, rot = c.double("rotation")?.toFloat() ?: item.rot, locked = c.flag("locked") ?: item.locked)
                doc.copy(placements = doc.placements.map { if (it.id == item.id) next else it })
            }
            out("id" to c.id())
        }
        tool("remove", "从台面拿走照片或放大镜", Schema.obj("id" to id, "loupe" to Schema.bool(), required = listOf("id"))) { c ->
            tableAction().invoke { doc ->
                if (c.flag("loupe") == true) doc.copy(loupes = doc.loupes.filterNot { it.id == c.id() })
                else doc.copy(placements = doc.placements.filterNot { it.id == c.id() })
            }
            out("id" to c.id())
        }
        tool("loupe", "在观片台上摆放放大镜", Schema.obj("x" to Schema.number("中心 X", -100000.0, 100000.0), "y" to Schema.number("中心 Y", -100000.0, 100000.0),
            "zoom" to Schema.number("倍率", 1.0, 8.0))) { c ->
            var added = -1L
            tableAction().invoke { doc ->
                require(doc.loupes.size < 32) { "台面上的放大镜过多。" }
                added = doc.nextId
                doc.copy(loupes = doc.loupes + Loupe(added, c.double("x")?.toFloat() ?: 0f, c.double("y")?.toFloat() ?: 0f, zoom = c.double("zoom")?.toFloat() ?: 2.5f))
            }
            out("id" to added)
        }
        tool("undo", "撤销或重做观片台摆放", Schema.obj("redo" to Schema.bool())) { c ->
            require(place.value == "table") { "请先打开观片台。" }; out("changed" to (tableHistory?.invoke(c.flag("redo") == true) == true))
        }
        tool("view", "设置台面背光、导出比例或整理台面", Schema.obj("fit" to Schema.bool(), "arrange" to Schema.bool(), "light" to Schema.bool(),
            "kelvin" to Schema.integer("背光色温 K", 2700, 9300), "brightness" to Schema.integer("亮度百分比", 20, 100),
            "ratio" to Schema.string("导出比例，例如 free、1:1、4:5、3:2、16:9、9:16"))) { c ->
            require(place.value == "table") { "请先打开观片台。" }
            checkNotNull(tableView) { "观片台还未就绪。" }(c.flag("fit") == true, c.flag("arrange") == true,
                c.flag("light"), c.long("kelvin")?.toInt(), c.long("brightness")?.toInt(), c.string("ratio"))
            ToolResult.text("已设置观片台。")
        }
        tool("export_table", "导出当前观片台虚线框内的全部照片") {
            require(place.value == "table" && exportTable?.invoke() == true) { "请打开有照片的观片台并等待当前导出结束。" }
            ToolResult.text("已开始导出，请在观片台查看保存结果。")
        }
        tool("view_roll", "按指定顺序进入整卷观片", Schema.obj("ids" to Schema.ids("按观片顺序传入至少两张不同照片的 ID"), "name" to Schema.string(), "per_row" to Schema.integer("每行张数，不可超过传入的照片数", 1),
            "profile" to Schema.string("135/120 画幅", StripProfile.entries.map { it.name }), "gate" to Schema.string("无片边的画幅", StripGate.entries.map { it.name }),
            "negative" to Schema.bool("负片观看"), "gate_shape" to Schema.string("片门 ID"), "date" to jsonText, required = listOf("ids")),
            detail = "按给定顺序打开临时整卷；至少需要两张不同的照片，每行张数不能超过总张数。设置不改动原片。") { c ->
            val frames = selection(c)
            require(frames.size in 2..FilmStrip.MAX_FRAMES) { "整卷需要 2–${FilmStrip.MAX_FRAMES} 张照片。" }
            require(c.string("profile") == null || c.string("gate") == null) { "请选择有片边的规格或无片边画幅。" }
            val gate = c.string("gate")?.let(StripGate::valueOf)
            val roll = FilmStrip(c.string("name")?.take(40)?.ifBlank { null } ?: "观片台胶卷", frames.map { StripFrame(it.id) },
                StripMode.Sleeve, c.long("per_row")?.also { require(it in 1..frames.size.toLong()) { "每行张数不能多于总数。" } }?.toInt() ?: minOf(3, frames.size),
                gate = gate, edge = if (gate != null) StripEdge.Clean else StripEdge.Perforated,
                profile = c.string("profile")?.let(StripProfile::valueOf) ?: StripProfile.Full135.takeIf { gate == null },
                gateShape = c.string("gate_shape") ?: "auto", dateBack = c.string("date")?.let { DateBack.fromJson(c.json("date")) })
            checkNotNull(viewRoll) { "请先打开应用。" }(roll, c.flag("negative") == true)
            out("photos" to frames.size, "per_row" to roll.perRow)
        }
        tool("configure_roll", "切换正负片并调整每行照片数量", Schema.obj("per_row" to Schema.integer("每行张数，不可超过整卷照片总数", 1), "negative" to Schema.bool())) { c ->
            val roll = activeRoll?.invoke() ?: error("当前没有打开的整卷。")
            val count = c.long("per_row")?.also { require(it in 1..roll.frames.size.toLong()) { "每行张数不能多于总数。" } }?.toInt()
            val negative = c.flag("negative")
            checkNotNull(changeRoll)(count, negative); out("per_row" to (count ?: roll.perRow), "negative" to (negative ?: rollNegative?.invoke()))
        }
        tool("close_roll", "退出整卷观片") { out("closed" to (closeRoll?.invoke() == true)) }
        tool("export_roll", "在后台导出当前整卷（正片）", Schema.obj("format" to outputFormat)) { c ->
            val roll = activeRoll?.invoke() ?: error("当前没有打开的整卷。")
            val job = desk.orderStrip(roll, c.output()) ?: error("部分照片已不存在。")
            ToolResult.json(state(job))
        }
    })
    install(plugin("camera", "相机", Capability.CAMERA) {
        addPage(descriptor("camera", "相机", 20, live = true))
        fun rig() = camera?.takeIf { place.value == "camera" && it.status == RigStatus.Running } ?: error("请先打开相机并等取景器就绪。")
        tool("status", "查看相机状态", read = true) {
            val current = camera.takeIf { place.value == "camera" }
            val lenses: List<String> = current?.stops?.map { it.label } ?: emptyList()
            val qualities: List<String> = current?.qualities?.map { CameraRig.qualityName(it) } ?: emptyList()
            out("open" to (current != null), "ready" to (current?.status == RigStatus.Running),
                "last_photo" to current?.lastShot?.id, "mode" to current?.mode?.name, "recording" to current?.recording,
                "lenses" to JSONArray(lenses), "lens" to current?.let { it.stops.indexOf(it.stop) },
                "qualities" to JSONArray(qualities), "quality" to current?.let { CameraRig.qualityName(it.quality) })
        }
        tool("capture", "按下快门并自动保存原片和冲印成片", confirm = true) {
            val r = rig(); require(r.mode == Mode.Photo && !r.shooting && !r.saving) { "相机当前不能拍照。" }
            r.shoot(); ToolResult.text("快门请求已发出；请通过相机状态或冲印队列检查保存结果。")
        }
        tool("settings", "设置相机模式、曝光、对焦、镜头、录像、胶片和片幅", Schema.obj("mode" to Schema.string(enum = listOf("Photo", "Video")),
            "flip" to Schema.bool(), "ev_index" to Schema.integer("相机曝光补偿档位", -30, 30), "iso" to Schema.integer("ISO", 1, 204800),
            "shutter_ns" to Schema.integer("快门时间（纳秒）", 1, 30_000_000_000), "auto_exposure" to Schema.bool(), "grid" to Schema.bool(),
            "raw" to Schema.bool(), "zoom_factor" to Schema.number("在现有焦距上缩放的倍率", .1, 10.0),
            "focus" to Schema.number("对焦距离，单位屈光度", 0.0, 100.0), "auto_focus" to Schema.bool(),
            "white_balance" to Schema.integer("Camera2 白平衡档位", 1, 8), "flash_cycle" to Schema.bool(),
            "lens" to Schema.integer("镜头档位，用 camera__status 查询 lenses 后填序号"), "quality" to Schema.string("录像画质", CameraRig.QUALITIES.map { it.second }),
            "panorama" to Schema.bool("135 画幅下切换到宽幅 XPAN 比例"),
            "focus_at" to Schema.obj("x" to Schema.number("横向位置，取景器左缘为 0、右缘为 1", 0.0, 1.0),
                "y" to Schema.number("纵向位置，取景器上缘为 0、下缘为 1", 0.0, 1.0), required = listOf("x", "y")),
            "fps" to Schema.integer("录像帧率", 24, 120), "patch" to jsonText)) { c ->
            val r = rig(); require(!r.recordingBusy && !r.shooting && !r.saving) { "相机忙。" }
            val updated = c.string("patch")?.let { look(r.look, c) }
            c.string("mode")?.let { r.switchMode(Mode.valueOf(it)) }; updated?.let(r::change)
            if (c.flag("flip") == true && r.canFlip) r.flip()
            c.long("ev_index")?.let { r.changeEv(it.toInt()) }; c.long("iso")?.let { r.changeIso(it.toInt()) }; c.long("shutter_ns")?.let(r::changeShutter)
            if (c.flag("auto_exposure") == true) r.autoExposure()
            c.double("zoom_factor")?.let { r.zoomBy(it.toFloat()) }; c.double("focus")?.let { r.changeFocus(it.toFloat()) }
            var focusedAt: JSONArray? = null
            c.arguments.optJSONObject("focus_at")?.let { point ->
                // a tap in the viewfinder: focus and meter there, where the camera says it could
                val x = point.optDouble("x", Double.NaN); val y = point.optDouble("y", Double.NaN)
                require(x.isFinite() && y.isFinite()) { "focus_at 需要 0 到 1 之间的 x 和 y。" }
                require(r.focusAtFraction(x.toFloat(), y.toFloat())) { "取景器还没有准备好，稍后再点。" }
                focusedAt = JSONArray(listOf(x, y))
            }
            if (c.flag("auto_focus") == true) r.autoFocus()
            c.long("white_balance")?.let { r.changeWhiteBalance(it.toInt()) }; c.long("fps")?.let { r.pickFrameRate(it.toInt()) }
            if (c.flag("flash_cycle") == true) r.cycleFlash()
            c.flag("grid")?.let { if (it != r.grid) r.toggleGrid() }; c.flag("raw")?.let { if (it != r.raw) r.toggleRaw() }
            c.flag("panorama")?.let(r::pick135Gate)
            c.long("lens")?.let { r.stops.getOrNull(it.toInt())?.let(r::pick) ?: error("没有这个镜头档位。") }
            c.string("quality")?.let { name -> r.pickQuality(CameraRig.QUALITIES.firstOrNull { it.second == name }?.first ?: error("没有这个画质。")) }
            out("mode" to r.mode.name, "raw" to r.raw, "grid" to r.grid, "lens" to r.stops.indexOf(r.stop), "quality" to CameraRig.qualityName(r.quality),
                "look" to r.look.toJson(), "focus_at" to focusedAt)
        }
        tool("record", "开始或停止相机录像", Schema.obj("on" to Schema.bool(), required = listOf("on")), confirm = true) { c ->
            val r = rig(); require(r.mode == Mode.Video && !r.saving) { "请先切换到录像模式。" }
            if (r.recording != c.flag("on")) r.toggleRecording()
            ToolResult.text("录像请求已处理，请查询相机状态确认。")
        }
    })
    install(plugin("tether", "联机拍摄", Capability.MONITOR) {
        addPage(descriptor("monitor", "监视器", 10))
        tool("status", "查看联机状态", read = true) { out("status" to monitor.status, "connected" to monitor.connected, "project" to monitor.projectId,
            "recording" to monitor.recording, "last_photo" to monitor.lastShot?.id, "devices" to JSONArray(monitor.devices.map { obj("id" to it.id, "name" to it.name) })) }
        tool("refresh", "刷新联机设备") { monitor.refresh(); ToolResult.text("已刷新联机设备。") }
        tool("connect", "连接联机相机", Schema.obj("device" to Schema.string(), required = listOf("device")), confirm = true) { c ->
            monitor.connect(monitor.devices.firstOrNull { it.id == c.require("device") } ?: error("请先刷新并选择已连接的设备。")); ToolResult.text("已请求连接，请查询状态。")
        }
        tool("disconnect", "断开联机相机") { monitor.disconnect(); ToolResult.text("已断开。") }
        tool("capture", "触发联机相机快门", confirm = true) {
            require(monitor.connected && monitor.canRelease) { "联机相机当前不能拍照。" }; monitor.release(); ToolResult.text("已请求快门，请查询联机状态。")
        }
        tool("settings", "设置联机项目、胶片和原片副本", Schema.obj("project" to id, "film" to Schema.bool(), "burn_in" to Schema.bool(), "public_copy" to Schema.bool(), "patch" to jsonText)) { c ->
            val next = c.string("patch")?.let { look(monitor.look, c) }
            c.long("project")?.let { monitor.selectProject(project(it).id) }; c.flag("film")?.let(monitor::film); c.flag("burn_in")?.let(monitor::burnIn)
            c.flag("public_copy")?.let(monitor::publicCopy); next?.let(monitor::change); out("project" to monitor.projectId, "film" to monitor.filmOn)
        }
        tool("record", "开始或停止联机监看录像", Schema.obj("on" to Schema.bool(), required = listOf("on")), confirm = true) { c ->
            require(monitor.connected) { "尚未连接相机。" }; if (monitor.recording != c.flag("on")) monitor.toggleRecording(); ToolResult.text("已处理录像请求。")
        }
    })
    install(plugin("settings", "应用设置", Capability.SETTINGS) {
        addPage(descriptor("settings", "设置", 90, bottom = true))
        tool("get", "读取应用设置", read = true) { out("launch_page" to LaunchPage.saved(app).name, "export_edge" to appearance.getInt("exportEdge", 0), "highlight_warning" to appearance.getBoolean(HIGHLIGHT_PREF, false), "theme" to com.spektra.latent.ui.ThemeMode.saved(app).name, "reduce_motion" to appearance.getBoolean("reduceMotion", false)) }
        tool("set", "修改启动页、导出长边、高光警告、主题或动效", Schema.obj("launch_page" to Schema.string(enum = LaunchPage.entries.map { it.name }),
            "export_edge" to size, "highlight_warning" to Schema.bool(), "theme" to Schema.string(enum = com.spektra.latent.ui.ThemeMode.entries.map { it.name }), "reduce_motion" to Schema.bool())) { c ->
            c.string("launch_page")?.let {
                val page = LaunchPage.valueOf(it)
                require(page != LaunchPage.Agent || app.dsh.enabled.value) { "请先在设置中开启小菲，再将智能体设为默认进入页。" }
                page.save(app)
            }
            appearance.edit().apply { c.long("export_edge")?.let { putInt("exportEdge", it.toInt()) }; c.flag("highlight_warning")?.let { putBoolean(HIGHLIGHT_PREF, it) } }.apply()
            c.string("theme")?.let { value ->
                val theme = com.spektra.latent.ui.ThemeMode.valueOf(value)
                shell?.changeTheme(theme) ?: appearance.edit().putString("theme", value).apply()
            }
            c.flag("reduce_motion")?.let { value -> shell?.changeReduced(value) ?: appearance.edit().putBoolean("reduceMotion", value).apply() }
            ToolResult.text("已保存设置。")
        }
    })
    install(plugin("updates", "检查更新", Capability.NETWORK) {
        addPage(descriptor("updates", "检查更新", 100, bottom = true))
        tool("status", "查看更新状态", read = true) { val s = app.updates.state.value; out("checking" to s.checking, "available" to (s.release != null), "downloading" to s.downloading, "downloaded" to s.downloaded, "message" to s.message) }
        tool("check", "检查 GitHub 发布版本") { app.updates.check(); ToolResult.text("已开始检查更新。") }
        tool("download", "下载已找到的更新") { require(app.updates.state.value.release != null) { "请先检查更新。" }; app.updates.download(); ToolResult.text("已请求下载更新。") }
        tool("cancel", "取消下载更新") { app.updates.cancelDownload(); ToolResult.text("已取消下载。") }
        tool("show_install", "前往更新页面安装已下载的 APK") { host.open("updates"); ToolResult.text("请在更新页面确认安装。") }
    })
}
