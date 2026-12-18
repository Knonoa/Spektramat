package com.spektra.latent.integration

import android.net.Uri
import android.os.SystemClock
import com.spektra.latent.R
import com.spektra.latent.data.*
import com.spektra.latent.i18n.tr
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.ReferenceAnalysis
import com.spektra.latent.engine.ReferenceModel
import com.spektra.latent.model.DateBack
import com.spektra.latent.model.Format
import com.spektra.latent.model.Look
import com.spektra.latent.model.Shooting
import com.spektra.latent.model.StampContent
import com.spektra.latent.model.stampContent
import com.spektra.latent.model.withStamp
import com.spektra.latent.plugin.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.util.UUID

/** High-level actions reuse the catalogue, render and undo paths used by the phone UI. */
internal suspend fun Integrations.installStudio() {
    val lib = ready.library
    val id = Schema.integer("照片 ID", 1)
    val project = Schema.integer("项目 ID", 1)
    val version = Schema.integer("版本 ID", 1)
    val ids = Schema.ids("所选照片 ID，按操作顺序")
    fun frame(id: Long) = checkNotNull(lib.frame(id)) { "照片不存在或已移出片库。" }
    fun ToolCall.targets(): List<Frame> {
        val items = array("ids")
        require(items.length() in 1..100) { "请明确指定 1 到 100 张照片。" }
        return (0 until items.length()).map { items.getLong(it) }.distinct().map(::frame).also { list ->
            require(list.all { it.rollId == list.first().rollId }) { "需要同一项目中的照片。" }
        }
    }
    fun home() {
        requireBaseWindow()
        val active = windows?.top
        check(active?.name == "activity" && active.sheet == null) { "请先完成当前面板或用 app__back 返回。" }
    }
    fun editor(f: Frame) = darkroom?.takeIf { place.value == "library" && darkroomFrame == f.id }
    suspend fun save(f: Frame, look: Look) {
        val active = editor(f)
        if (active == null) lib.saveLook(f.id, look) else active.applyToolLook(look)
    }
    suspend fun settle() {
        if (place.value == "library") check(darkroom?.prepareSync() != false) { "工作台修改尚未保存，请稍后重试。" }
    }
    class PendingSync(val token: String, val plan: SyncPlan) {
        val session = filin.session.value
        val issued = SystemClock.elapsedRealtime()
    }
    var pending: PendingSync? = null
    install(plugin("studio", "项目、版本和同步", Capability.LIBRARY_READ, Capability.LIBRARY_WRITE, Capability.PRINTS) {
        tool("browse", "切换工作台项目、浏览项目或相册", Schema.obj(
            "tab" to Schema.string("页面", listOf("workbench","projects","album")), "project" to project,
            "filter" to Schema.string("项目筛选", PhotoFilter.entries.map { it.name }), required = listOf("tab")),
            external = false) { c ->
            home()
            val tab = c.require("tab")
            val target = c.long("project")
            checkNotNull(browse)(tab, target, c.string("filter")?.let(PhotoFilter::valueOf) ?: PhotoFilter.All)
            ToolResult.json(obj("tab" to tab, "project" to target))
        }
        tool("panel", "打开工作台的追色、光谱拟合与 LUT 导入、版本、选片、配方或冲印", Schema.obj(
            "panel" to Schema.string("工作台面板", listOf("match","fit","import_lut","versions","mark","recipe","print")),
            required = listOf("panel")), external = false,
            detail = "先打开工作台照片。fit 直接进入配对拟合，match 打开追色，import_lut 调起系统文件选择器。系统选择由用户完成，返回后用 app__controls 检查结果。") { c ->
            home()
            check(place.value == "library" && darkroom != null) { "请先用 library__open_photo 打开照片。" }
            checkNotNull(editPanel)(c.require("panel"))
            ToolResult.json(obj("opening" to c.require("panel"), "awaiting_user" to (c.require("panel") == "import_lut"),
                "next" to "app__controls"))
        }
        tool("project", "修改项目名称、备注或默认胶片", Schema.obj("project" to project,
            "name" to Schema.string("项目名称"), "notes" to Schema.string("备注"), "film" to Schema.string("默认胶片 ID；空字符串恢复应用默认"),
            required = listOf("project")), external = false) { c ->
            val r = checkNotNull(lib.rolls.value.find { it.id == c.requireLong("project") })
            val film = if (c.arguments.has("film")) c.string("film")?.ifBlank { null } else r.defaultFilm
            if (film != null && film != r.defaultFilm) require(FilmEngine.catalog.film(film) != null) { "未知胶片。" }
            val name = c.string("name")?.trim() ?: r.name
            val notes = c.string("notes") ?: r.notes
            require(name.length in 1..100 && notes.length <= 500)
            lib.updateProject(r.id, name, notes, film)
            ToolResult.json(obj("project" to r.id, "name" to name, "default_film" to film))
        }
        tool("mark", "给项目照片加星或标为精选、废片、未标记", Schema.obj("ids" to ids,
            "pick" to Schema.string("标记", Pick.entries.map { it.name }), "rating" to Schema.integer("星级，0 清除", 0, 5),
            required = listOf("ids")), external = false) { c ->
            val targets = c.targets()
            val pick = c.string("pick")?.let(Pick::valueOf)
            val rating = c.long("rating")?.toInt()
            require(pick != null || rating != null)
            val count = lib.mark(targets.first().rollId, targets.map { it.id }, pick, rating)
            ToolResult.json(obj("marked" to count))
        }
        tool("date_back", "设置日期后背的内容、透明度与手动日期", Schema.obj("id" to id,
            "enabled" to Schema.bool("开启印字"), "content" to Schema.string("日期、参数、日期和参数", StampContent.entries.map { it.name }),
            "opacity" to Schema.number("印字不透明度 0–100，0 隐藏，100 最清晰", 0.0, 100.0),
            "date" to Schema.string("yyyy-MM-dd，空字符串恢复拍摄日期"), required = listOf("id")),
            external = false) { c ->
            val f = frame(c.requireLong("id"))
            val current = visuals.look(f)
            val enabled = c.bool("enabled") ?: true
            require(!enabled || Format.of(current.format).hasDateBack) { "当前宽幅画幅不支持日期后背。" }
            val content = c.string("content")?.let(StampContent::valueOf) ?: current.stampContent
            val manual = c.string("date") ?: current.date.manual
            require(manual.isEmpty() || DateBack.parseDate(manual) != null) { "请提供有效的 yyyy-MM-dd 日期。" }
            val stamp = current.withStamp(enabled, content)
            val next = stamp.copy(date = stamp.date.copy(manual = manual,
                opacity = c.double("opacity")?.toFloat() ?: stamp.date.opacity))
            save(f, next)
            val shot = withContext(Dispatchers.IO) { Shooting.of(f) }
            val imprint = next.rebate(shot)
            ToolResult.json(obj("id" to f.id, "content" to next.stampContent.name, "opacity" to next.date.opacity,
                "has_parameters" to shot.dataText.isNotEmpty(), "visible" to imprint.date,
                "date" to next.date.toJson(), "look_token" to visualLookToken(next)))
        }
        tool("versions", "列出照片保存的版本", Schema.obj("id" to id, required = listOf("id")), read = true, external = false) { c ->
            ToolResult.json(JSONArray(lib.versions(frame(c.requireLong("id")).id).map {
                obj("version" to it.id, "name" to it.name, "film" to it.look.film, "look_token" to visualLookToken(it.look))
            }))
        }
        tool("save_version", "将照片的当前调整保存为新版本", Schema.obj("id" to id, "name" to Schema.string("版本名，最多 40 字"),
            required = listOf("id","name")), external = false) { c ->
            val f = frame(c.requireLong("id"))
            ToolResult.json(obj("version" to lib.saveVersion(f.id, c.require("name"), visuals.look(f))))
        }
        tool("restore_version", "恢复指定调色版本", Schema.obj("id" to id, "version" to version,
            required = listOf("id","version")), external = false, confirm = true) { c ->
            val f = frame(c.requireLong("id"))
            val versions = lib.versions(f.id)
            val target = checkNotNull(versions.find { it.id == c.requireLong("version") }) { "未找到该照片的版本。" }
            val current = visuals.look(f)
            val backup = if (versions.none { it.look == current }) {
                val names = versions.mapTo(mutableSetOf()) { it.name }
                val proposed = generateSequence(1) { it + 1 }.map { tr(R.string.studio_number, it) }.first { it !in names }
                lib.saveVersion(f.id, proposed, current)
            } else null
            check(visuals.look(frame(f.id)) == current) { "照片已变化，请重新选择版本。" }
            if (current != target.look) save(f, target.look)
            ToolResult.json(obj("restored" to target.id, "backup_version" to backup, "look_token" to visualLookToken(target.look)))
        }
        tool("delete_version", "删除指定版本", Schema.obj("id" to id, "version" to version,
            required = listOf("id","version")), external = false, confirm = true) { c ->
            ToolResult.json(obj("deleted" to lib.removeVersion(frame(c.requireLong("id")).id, c.requireLong("version"))))
        }
        tool("styles", "查询项目中已保存的追色风格", Schema.obj("project" to project, required = listOf("project")),
            read = true, external = false) { c ->
            ToolResult.json(JSONArray(lib.projectStyles(c.requireLong("project")).map {
                obj("id" to it.id, "name" to it.name, "neural" to (it.embedding != null))
            }))
        }
        tool("style_from_photos", "用片库原片建立项目追色风格", Schema.obj(
            "project" to project, "name" to Schema.string("新风格名，1 到 40 字"),
            "ids" to Schema.ids("用作参考的片库原片 ID，最多 12 张，按图像去重"),
            "neural" to Schema.bool("使用设备内的神经网络特征，默认关闭"),
            required = listOf("project","name","ids")), external = false,
            detail = "仅分析用户指定的片库原片，不应用当前调色。保存可复用的项目风格，不修改照片。光谱为 RGB 反推的估计。") { c ->
            val roll = c.requireLong("project")
            require(lib.rolls.value.any { it.id == roll }) { "项目已移除。" }
            val label = c.require("name").trim()
            require(ProjectStyles.validName(label)) { tr(R.string.match_bad_name) }
            val input = c.array("ids")
            require(input.length() in 1..ReferenceAnalysis.MAX_IMAGES) { "请指定 1 到 12 张参考照片。" }
            val photos = (0 until input.length()).map { input.getLong(it) }.distinct().map(::frame)
            val ai = c.bool("neural") == true
            if (ai) check(MatchPipeline.available(app)) { tr(R.string.match_batch_ai_error) }
            val refs = withContext(Dispatchers.Default) {
                ReferencePhotos.forMatch(app.contentResolver, photos.map { Uri.fromFile(it.file) }) {}
            }
            try {
                val vector = if (ai) MatchPipeline.encode(app, refs.thumbnails) else null
                check(photos.all { lib.frame(it.id)?.file == it.file }) { tr(R.string.flow_stale) }
                val style = lib.saveProjectStyle(roll, label, refs.model, vector)
                ToolResult.json(obj("style" to style.id, "name" to style.name, "project" to roll, "neural" to (vector != null),
                    "references" to refs.model.count, "next" to "studio__panel match"))
            } finally { refs.thumbnails.forEach { it.recycle() } }
        }
        tool("style_spectrum", "读取项目追色风格的估计光谱", Schema.obj(
            "project" to project, "style" to Schema.integer("已保存的风格 ID", 1),
            required = listOf("project","style")), read = true, external = false,
            detail = "从 RGB 特征估计的阴影、中间调、高光相对曲线，三组各 81 点，不能当作实测光谱。") { c ->
            val style = checkNotNull(lib.projectStyles(c.requireLong("project")).find { it.id == c.requireLong("style") }) {
                "此项目中没有该风格。"
            }
            val model = style.model
            val curves = model.spectra.chunked(ReferenceModel.BANDS)
            ToolResult.json(obj("style" to style.id, "estimated" to true, "references" to model.count,
                "start_nm" to ReferenceModel.START_NM, "step_nm" to ReferenceModel.STEP_NM,
                "contrast" to model.contrast, "chroma" to model.chroma, "bias_ev" to model.biasEv,
                "shadows" to JSONArray(curves[0]), "midtones" to JSONArray(curves[1]), "highlights" to JSONArray(curves[2])))
        }
        tool("sync_plan", "检查同步范围，不写入照片", Schema.obj("source" to id, "ids" to ids,
            "parts" to Schema.array(Schema.string("同步组", SyncPart.entries.map { it.name }), "默认 Film、Tone、Finish。片边和日期为 Border"),
            "include_edited" to Schema.bool("用户明确同意覆盖已修图时才为 true"),
            "smart" to Schema.bool("智能匹配曝光和白平衡"), "texture_only" to Schema.bool("仅同步 LUT 质感"),
            required = listOf("source","ids")), external = false) { c ->
            pending = null
            settle()
            val source = frame(c.requireLong("source"))
            val targets = c.targets().filterNot { it.id == source.id }
            require(targets.isNotEmpty() && targets.all { it.rollId == source.rollId }) { "请指定同一项目的其它目标照片。" }
            val parts = if (c.arguments.has("parts")) c.array("parts").let { a ->
                (0 until a.length()).map { SyncPart.valueOf(a.getString(it)) }.toSet()
            } else SyncPart.defaults
            val smart = c.bool("smart") == true
            val texture = c.bool("texture_only") == true
            require(!smart || !texture)
            val includeEdited = c.bool("include_edited") == true
            require(!texture || source.look.film.startsWith("lut:")) { "仅同步质感需要 LUT 参考照片。" }
            val readings = if (smart) meterPhotos(listOf(source) + targets) {} else null
            if (readings != null) check(source.id in readings) { "参考照片测光失败，请重新选择照片或关闭智能匹配。" }
            val plan = SyncPlan(source, targets, parts, includeEdited, readings, texture)
            val token = if (plan.changes.isNotEmpty()) UUID.randomUUID().toString() else null
            if (token != null) pending = PendingSync(token, plan)
            ToolResult.json(obj("plan" to token, "source" to source.id, "changed_ids" to JSONArray(plan.changes.map { it.first.id }),
                "skipped_edited" to if (includeEdited) 0 else plan.protected, "rejected" to plan.rejected,
                "meter_failed" to JSONArray(targets.filter { readings != null && it.id !in readings }.map { it.id }),
                "eligible" to plan.eligibleCount, "other_differences" to JSONArray(plan.otherDifferences.map { it.name })))
        }
        tool("sync_apply", "确认并写入上一份同步计划", Schema.obj("plan" to Schema.string("上次 sync_plan 返回的计划 ID"),
            "ids" to ids, "source" to id, required = listOf("plan","ids","source")), external = false, confirm = true,
            detail = "必须传入计划中的 source 和完全相同的 changed_ids 作为 ids。需要手机确认，照片变化需重做计划。") { c ->
            val plan = checkNotNull(pending?.takeIf {
                it.token == c.require("plan") && it.session == filin.session.value &&
                    SystemClock.elapsedRealtime() - it.issued in 0..600_000L
            }?.plan) { "同步计划已失效，请重新生成。" }
            pending = null
            settle()
            val changed = plan.changes.map { it.first.id }
            check(c.requireLong("source") == plan.source.id && c.targets().map { it.id } == changed) { "同步目标与计划不一致。" }
            val count = lib.sync(plan)
            check(count > 0) { "照片发生了变化，请重新生成同步计划。" }
            ToolResult.json(obj("synced" to count, "review_id" to changed.first(), "undo_project" to plan.source.rollId))
        }
        tool("undo_sync", "撤销最近一次项目同步或批量追色", Schema.obj("project" to project, required = listOf("project")),
            external = false, confirm = true) { c ->
            settle()
            val batch = checkNotNull(lib.lastSync.value?.takeIf { it.projectId == c.requireLong("project") }) { "该项目没有可撤销的批量操作。" }
            val count = lib.undoSync(batch)
            ToolResult.json(obj("restored" to count, "skipped" to batch.originals.size - count))
        }
        tool("contact_sheet", "导出选定照片的接触印样", Schema.obj("ids" to ids,
            "include_rejected" to Schema.bool("包含废片，默认跳过"), required = listOf("ids")), external = false) { c ->
            settle()
            val targets = c.targets().filter { it.pick != Pick.Reject || c.bool("include_rejected") == true }
            require(targets.isNotEmpty()) { "目标全是废片。" }
            val roll = lib.rolls.value.first { it.id == targets.first().rollId }
            val result = ContactSheet.export(app, roll.name, targets) {}
            ToolResult.json(obj("saved_pages" to result.pages.size, "in_gallery" to result.pages.count { it.inGallery },
                "error" to result.error))
        }
    })
}
