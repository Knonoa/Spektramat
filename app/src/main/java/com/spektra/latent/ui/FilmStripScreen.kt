package com.spektra.latent.ui

import android.graphics.ColorMatrixColorFilter

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.spektra.latent.Journal
import com.spektra.latent.data.Frame
import com.spektra.latent.data.PrintFormat
import com.spektra.latent.data.Recipes
import com.spektra.latent.data.StripArt
import com.spektra.latent.data.StripImprint
import com.spektra.latent.data.StripPrinter
import com.spektra.latent.model.DateBack
import com.spektra.latent.model.EdgeChoices
import com.spektra.latent.model.Shooting
import com.spektra.latent.model.FilmStrip
import com.spektra.latent.model.Look
import com.spektra.latent.ui.library.SheetRow
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.model.StripStock
import com.spektra.latent.model.StripProfile
import com.spektra.latent.model.StripFrame
import com.spektra.latent.model.StripGate
import com.spektra.latent.model.StripLayout
import com.spektra.latent.model.StripMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs

internal data class StripProof(val revision: Int, val recipe: Look?, val viewerGeometry: Boolean, val profile: StripProfile?, val image: android.graphics.Bitmap?)

@Composable
internal fun StripSetupSheet(
    draft: FilmStrip?, onDismiss: () -> Unit, onChange: (FilmStrip) -> Unit,
    confirmLabel: String = "放到观片台", onOpen: () -> Unit,
) {
    Sheet(draft != null, onDismiss, title = "整卷观片设置", foot = {
        Btn("取消", onDismiss, Modifier.weight(1f))
        Btn(confirmLabel, onOpen, Modifier.weight(1f), BtnKind.Key)
    }) {
        if (draft != null) {
            Txt("先选片基，再统一画幅。设置仅用于本次观片和整卷导出，不改动原文件、原调色和裁切设置。", Type.body, maxLines = 5)
            Gap(height = 10.dp)
            StripAppearance(draft, onChange)
        }
    }
}

@Composable
private fun StripAppearance(strip: FilmStrip, onChange: (FilmStrip) -> Unit) {
    Ctl("统一片边", value = strip.stock.label) {
        Chips(StripStock.entries.map { Opt(it.name, it.label) }, strip.stock.name,
            { onChange(strip.withStock(StripStock.valueOf(it))) }, wrap = true)
    }
    val stock = strip.stock
    Ctl("统一画幅", value = strip.gateLabel) {
        if (stock == StripStock.Borderless) {
            Chips(StripGate.entries.map { Opt(it.name, it.label) }, (strip.gate ?: StripGate.Classic).name,
                { onChange(strip.withStock(stock).copy(gate = StripGate.valueOf(it))) }, wrap = true)
        } else {
            Chips(stock.formats.map { Opt(it.name, it.label) }, (strip.profile ?: stock.formats.first()).name,
                { onChange(strip.withProfile(StripProfile.valueOf(it))) }, wrap = true)
        }
    }
    if (stock != StripStock.Borderless) {
        Ctl("统一片门", value = EdgeChoices.label(EdgeChoices.rollGates, strip.gateShape),
            note = "片门只改变边角形状，齿孔由片基决定。") {
            Chips(EdgeChoices.rollGates.map { Opt(it.wire, it.label) }, strip.gateShape,
                { onChange(strip.copy(gateShape = it)) }, wrap = true)
        }
        if (strip.profile?.format?.hasDateBack != false) {
            val back = strip.dateBack
            Ctl("日期后背", note = "日期印在每格的下侧片边，使用各张照片的拍摄日期。") {
                val choice = if (back == null) "keep" else if (back.on) "on" else "off"
                Chips(listOf(Opt("keep", "沿用各格"), Opt("off", "关闭"), Opt("on", "统一开启")), choice,
                    { onChange(strip.copy(dateBack = when (it) {
                        "keep" -> null
                        "off" -> (back ?: DateBack()).copy(on = false)
                        else -> (back ?: DateBack()).copy(on = true)
                    })) }, wrap = true)
            }
            if (back?.on == true) {
                Ctl("印字样式") {
                    Chips(EdgeChoices.faces.filter { it.wire != "data" }.map { Opt(it.wire, it.label) }, back.face,
                        { onChange(strip.copy(dateBack = back.copy(face = it))) }, wrap = true)
                }
                Ctl("日期格式") {
                    Chips(EdgeChoices.orders.map { Opt(it.wire, it.label) }, back.order,
                        { onChange(strip.copy(dateBack = back.copy(order = it))) }, wrap = true)
                }
            }
        } else {
            Ctl("日期后背", note = "当前宽幅片门不启用日期后背。")
        }
    }
}

/** Viewing-only transmittance impression derived from the already rendered positive proxy. */
private fun negativeView(mono: Boolean): ColorMatrixColorFilter = ColorMatrixColorFilter(
    if (mono) floatArrayOf(-.299f, -.587f, -.114f, 0f, 251f, -.299f, -.587f, -.114f, 0f, 251f,
        -.299f, -.587f, -.114f, 0f, 251f, 0f, 0f, 0f, 1f, 0f)
    else floatArrayOf(-.91f, 0f, 0f, 0f, 249f, 0f, -.64f, 0f, 0f, 181f,
        0f, 0f, -.43f, 0f, 128f, 0f, 0f, 0f, 1f, 0f),
)

internal class StripPreview(
    val layout: StripLayout,
    val pending: Int,
    val unavailable: Int,
    val missing: Boolean,
    val ready: Int,
    private val strip: FilmStrip,
    private val proofs: Map<Long, StripProof>,
    private val masks: Map<Long, ColorMatrixColorFilter?>,
    private val imprints: Map<Long, StripImprint?>,
) {
    fun image(id: Long) = proofs[id]?.image
    fun filter(id: Long) = masks[id]

    fun drawOnTable(canvas: android.graphics.Canvas, negative: Boolean) {
        StripArt.draw(canvas, layout, strip, negative, filter = { if (negative) masks[it] else null },
            imprint = { imprints[it] }, onLightTable = true) { i ->
            val cell = strip.frames[i]
            image(cell.id)?.let { cell to it }
        }
    }
}

@Composable
internal fun rememberStripPreview(strip: FilmStrip, frames: Map<Long, Frame>, session: Int): StripPreview {
    val context = LocalContext.current
    val ids = remember(strip.frames) { strip.frames.map { it.id } }
    val relevant = remember(ids, frames) { ids.mapNotNull(frames::get) }
    val proofs = remember(session) { mutableStateMapOf<Long, StripProof>() }
    val recipe = strip.recipe
    val dateFrames = remember(relevant, recipe, strip.dateBack, strip.profile, strip.viewingEdge) {
        relevant.filter { StripPrinter.hasImprint(it, strip) }
    }
    var shooting by remember(dateFrames) { mutableStateOf(emptyMap<Long, Shooting>()) }
    LaunchedEffect(dateFrames) {
        shooting = withContext(Dispatchers.IO) { dateFrames.associate { it.id to Shooting.of(it) } }
    }
    val imprints = remember(dateFrames, shooting, strip.dateBack, recipe, strip.profile, strip.viewingEdge) {
        dateFrames.associate { f -> f.id to StripPrinter.imprint(f, strip, shooting[f.id]) }
    }
    val missing = relevant.size != strip.frames.size
    val layout = remember(strip.mode, strip.perRow, strip.frames.size, strip.gate, strip.viewingEdge, strip.profile) {
        StripLayout(strip, 12)
    }
    val masks = remember(relevant, recipe) {
        val colour = negativeView(false)
        val mono = negativeView(true)
        val catalog = FilmEngine.catalog
        relevant.associate { f ->
            val stock = catalog.film(recipe?.film ?: f.look.film)
            f.id to when { stock?.positive == true -> null; stock?.blackAndWhite == true -> mono; else -> colour }
        }
    }
    val pending = relevant.count { proofs[it.id]?.let { p -> p.revision == it.revision && p.recipe == recipe && p.viewerGeometry == strip.usesViewerGeometry && p.profile == strip.profile } != true }
    val unavailable = relevant.count { proofs[it.id]?.let { p -> p.revision == it.revision && p.recipe == recipe && p.viewerGeometry == strip.usesViewerGeometry && p.profile == strip.profile && p.image == null } == true }

    LaunchedEffect(session, relevant, recipe, strip.usesViewerGeometry, strip.profile) {
        proofs.keys.toSet().filter { id -> relevant.none { it.id == id } }.forEach { proofs.remove(it) }
        for (frame in relevant) {
            if (proofs[frame.id]?.let { it.revision == frame.revision && it.recipe == recipe && it.viewerGeometry == strip.usesViewerGeometry && it.profile == strip.profile } == true) continue
            val image = try { StripPrinter.proxy(context, frame, strip) }
            catch (e: CancellationException) { throw e }
            catch (e: OutOfMemoryError) { null }
            catch (e: Exception) { Journal.w("FilmStrip", "proxy unavailable: ${frame.id}", e); null }
            proofs[frame.id] = StripProof(frame.revision, recipe, strip.usesViewerGeometry, strip.profile, image)
        }
    }

    return StripPreview(layout, pending, unavailable, missing, relevant.size - pending, strip, proofs, masks, imprints)
}

@Composable
internal fun StripControls(
    strip: FilmStrip, frames: Map<Long, Frame>, recipes: Recipes, preview: StripPreview, negative: Boolean,
    editing: Boolean, exporting: Boolean, onDismissEdit: () -> Unit, onDismissExport: () -> Unit,
    onChange: (FilmStrip) -> Unit, onExport: (PrintFormat) -> Unit,
) {
    val saved by recipes.all.collectAsStateWithLifecycle()
    val recipe = strip.recipe
    var appearance by remember { mutableStateOf<FilmStrip?>(null) }
    var cropId by remember { mutableStateOf<Long?>(null) }
    var order by remember { mutableStateOf(false) }
    var chooseRecipe by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var format by remember { mutableStateOf(PrintFormat.JPEG) }
    val layout = preview.layout

    fun move(id: Long, direction: Int) {
        val i = strip.frames.indexOfFirst { it.id == id }
        val j = i + direction
        if (i !in strip.frames.indices || j !in strip.frames.indices) return
        onChange(strip.copy(frames = strip.frames.toMutableList().apply { add(j, removeAt(i)) }))
    }
    val moveCurrent by rememberUpdatedState<(Long, Int) -> Unit>(::move)

    Sheet(editing, onDismissEdit, title = "整卷设置", foot = {
        Btn("返回观片台", onDismissEdit, Modifier.weight(1f), BtnKind.Key)
    }) {
        Ctl("卷名", value = strip.name) {
            Btn("修改卷名", { name = strip.name; onDismissEdit(); naming = true }, size = BtnSize.Small)
        }
        Ctl("排布") {
            Chips(StripMode.entries.map { Opt(it.name, it.label) }, strip.mode.name,
                { onChange(strip.copy(mode = StripMode.valueOf(it))) }, wrap = true)
        }
        Ctl("画幅与片边", value = "${strip.gateLabel} · ${strip.stock.label}") {
            Btn("修改观片设置", { onDismissEdit(); appearance = strip }, size = BtnSize.Small, icon = Glyph.Settings)
        }
        Ctl("整卷定调", value = if (recipe == null) "保留各格调色" else saved.firstOrNull { it.look == recipe }?.name ?: "共用配方") {
            Btn("选择配方", { onDismissEdit(); chooseRecipe = true }, size = BtnSize.Small, icon = Glyph.Recipe)
        }
        Ctl("片序与裁切", note = "可逐格调整，保留项目原来的裁切与片序。") {
            Btn("整理 ${strip.frames.size} 格", { onDismissEdit(); order = true }, size = BtnSize.Small, icon = Glyph.Film)
        }
    }

    StripSetupSheet(appearance, { appearance = null }, { appearance = it }, confirmLabel = "应用") {
        appearance?.let { onChange(it) }
        appearance = null
    }
    Sheet(naming, { naming = false }, title = "卷名", foot = {
        Btn("确定", { onChange(strip.copy(name = name.trim())); naming = false }, Modifier.weight(1f), BtnKind.Key, enabled = name.isNotBlank())
    }) {
        TextEntry(name, { name = it }, "输入卷名", { if (name.isNotBlank()) { onChange(strip.copy(name = name.trim())); naming = false } })
    }
    Sheet(chooseRecipe, { chooseRecipe = false }, title = "整卷定调") {
        Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
            SheetRow(null, "保留各格调色", "每张照片沿用工作台的设置") {
                onChange(strip.copy(recipe = null)); chooseRecipe = false
            }
            frames[strip.frames.first().id]?.let { first ->
                SheetRow(Glyph.Film, "采用首格配方", "整卷沿用第 1 格的胶片与相纸风格") {
                    onChange(strip.copy(recipe = first.look.asRecipe())); chooseRecipe = false
                }
            }
            for (r in saved) SheetRow(Glyph.Recipe, r.name, "统一风格；保留各格曝光和白平衡") {
                onChange(strip.copy(recipe = r.look)); chooseRecipe = false
            }
        }
    }
    Sheet(order, { order = false }, title = "片序与裁切") {
        Txt("拖动左侧把手或用箭头换序。点照片调整裁切。", Type.micro, color = Ink.GlassDim)
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            itemsIndexed(strip.frames, key = { _, cell -> cell.id }) { i, cell ->
                Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.size(width = 47.dp, height = 52.dp)
                        .semantics { contentDescription = "拖动第 ${i + 1} 格" }.pointerInput(cell.id) {
                            var distance = 0f
                            detectVerticalDragGestures(onDragStart = { distance = 0f }) { change, delta ->
                                change.consume()
                                distance += delta
                                val step = 48.dp.toPx()
                                if (abs(distance) >= step) {
                                    val direction = if (distance < 0) -1 else 1
                                    moveCurrent(cell.id, direction)
                                    distance -= step * direction
                                }
                            }
                        }, contentAlignment = Alignment.Center) {
                        Txt("☰ ${i + 1}", Type.numSmall, color = Ink.Accent)
                    }
                    Box(Modifier.size(45.dp).clip(RoundedCornerShape(5.dp)).background(Ink.Well)
                        .clickable { if (frames[cell.id] != null) { order = false; cropId = cell.id } }) {
                        frames[cell.id]?.let { FileImage(it.thumb, Modifier.fillMaxSize()) }
                    }
                    Txt(frames[cell.id]?.name ?: "原片已移除", Type.micro, Modifier.weight(1f)
                        .clickable { if (frames[cell.id] != null) { order = false; cropId = cell.id } }, maxLines = 1)
                    IconButton(Glyph.Chevron, "上移第 ${i + 1} 格", { move(cell.id, -1) }, modifier = Modifier.rotate(-90f), enabled = i > 0)
                    IconButton(Glyph.Chevron, "下移第 ${i + 1} 格", { move(cell.id, 1) }, modifier = Modifier.rotate(90f), enabled = i < strip.frames.lastIndex)
                    IconButton(Glyph.Close, "移出第 ${i + 1} 格", {
                        onChange(strip.copy(frames = strip.frames.filterNot { it.id == cell.id }))
                    }, enabled = strip.frames.size > 2)
                }
            }
        }
    }
    val cell = strip.frames.firstOrNull { it.id == cropId }
    if (cell != null) {
        fun crop(next: StripFrame) = onChange(strip.copy(frames = strip.frames.map { if (it.id == next.id) next else it }))
        Sheet(true, { cropId = null }, title = "第 ${strip.frames.indexOf(cell) + 1} 格 · 裁切", foot = {
            Btn("重置", { crop(StripFrame(cell.id)) }, Modifier.weight(1f))
            Btn("完成", { cropId = null }, Modifier.weight(1f), BtnKind.Key)
        }) {
            val image = preview.image(cell.id)
            val gate = layout.cells[strip.frames.indexOf(cell)]
            val ratio = gate.w.toFloat() / gate.h
            if (image != null) Canvas(Modifier.align(Alignment.CenterHorizontally).height(128.dp)
                .aspectRatio(ratio)) {
                val src = cell.crop(image.width, image.height, ratio.toDouble())
                drawIntoCanvas {
                    it.nativeCanvas.drawBitmap(image, android.graphics.Rect(src.x, src.y, src.right, src.bottom),
                        android.graphics.RectF(0f, 0f, size.width, size.height), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG).apply { if (negative) colorFilter = preview.filter(cell.id) })
                }
            }
            Ruler("缩放", cell.zoom, 1f, 3f, .05f, 1f, { crop(cell.copy(zoom = it)) }, {})
            Ruler("水平位置", cell.x, -1f, 1f, .05f, 0f, { crop(cell.copy(x = it)) }, {})
            Ruler("垂直位置", cell.y, -1f, 1f, .05f, 0f, { crop(cell.copy(y = it)) }, {})
        }
    }
    val output = remember(layout) { StripLayout.output(strip) }
    Sheet(exporting, onDismissExport, title = "导出 ${strip.mode.label}", foot = {
        Btn("加入冲印队列", { onDismissExport(); onExport(format) }, Modifier.weight(1f), BtnKind.Key, enabled = !preview.missing)
    }) {
        Txt("${strip.frames.size} 格 · ${output.width} × ${output.height} px。逐张读取原片渲染，以当前画幅和片边保存一张正片。负片模式只用于观片。", Type.body)
        Gap(height = 10.dp)
        Chips(listOf(Opt("JPEG", "JPEG"), Opt("PNG", "PNG · 16 位")), format.name, { format = PrintFormat.valueOf(it) })
    }
}
