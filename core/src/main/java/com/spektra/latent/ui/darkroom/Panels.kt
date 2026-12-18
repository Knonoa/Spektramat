package com.spektra.latent.ui.darkroom

import com.spektra.latent.i18n.localizedLabel

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.app.DatePickerDialog
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spektra.latent.data.Frame
import com.spektra.latent.data.Recipe
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.LutTexture
import com.spektra.latent.model.Control
import com.spektra.latent.model.Controls
import com.spektra.latent.model.DateBack
import com.spektra.latent.model.StampContent
import com.spektra.latent.model.hasEdgeData
import com.spektra.latent.model.stampContent
import com.spektra.latent.model.withStamp
import com.spektra.latent.ui.StampChoices
import com.spektra.latent.model.EdgeChoices
import com.spektra.latent.model.Edge
import com.spektra.latent.model.Finishing
import com.spektra.latent.model.Format
import com.spektra.latent.model.Look
import com.spektra.latent.model.Shooting
import com.spektra.latent.model.WhitePoint
import com.spektra.latent.ui.Btn
import com.spektra.latent.ui.BtnSize
import com.spektra.latent.ui.BtnKind
import com.spektra.latent.ui.Chip
import com.spektra.latent.ui.Chips
import com.spektra.latent.ui.Ctl
import com.spektra.latent.ui.Gap
import com.spektra.latent.ui.Glyph
import com.spektra.latent.ui.IconButton
import com.spektra.latent.ui.LocalOverlays
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.spektra.latent.ui.Ink
import com.spektra.latent.ui.Opt
import com.spektra.latent.ui.Ruler
import com.spektra.latent.ui.SCAN
import com.spektra.latent.ui.Seg
import com.spektra.latent.ui.SegStyle
import com.spektra.latent.ui.Stock
import com.spektra.latent.ui.StockRail
import com.spektra.latent.ui.Toggle
import com.spektra.latent.ui.Txt
import com.spektra.latent.ui.Type
import com.spektra.latent.ui.filmStocks
import com.spektra.latent.ui.opts
import com.spektra.latent.ui.plain
import com.spektra.latent.ui.shortName
import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * The settings of a look, as rows of controls: a name, its value, and under
 * them the thing that sets it. Each function here is one step of the
 * darkroom; it writes rows into the column that calls it.
 */

/** Something whose look can be worked on: the darkroom's photograph, or the film loaded in the camera. */
interface LookHost {
    val look: Look
    /** Every step of a ruler. */
    fun change(next: Look)
    /** The hand has let go: what is there now counts. */
    fun commit()
}

private fun LookHost.set(next: Look) {
    change(next)
    commit()
}

/** The side padding of the tray the rows sit in: rows that scroll sideways run out through it. */
internal val TRAY_PAD = 18.dp

private fun signed(v: Float): String {
    val n = v.roundToInt()
    return if (n > 0) "+$n" else "$n"
}

private fun whole(v: Float) = "${v.roundToInt()}"

/** One number: a row with its ruler. */
@Composable
private fun Scale(
    host: LookHost, label: String, value: Float, min: Float, max: Float, step: Float, default: Float,
    format: (Float) -> String, muted: Boolean = false, note: String? = null, write: (Look, Float) -> Look,
) {
    Ctl(label, value = format(value), valueSet = value != default, muted = muted, note = note) {
        Ruler(label, value, min, max, step, default, { host.change(write(host.look, it)) }, host::commit)
    }
}

@Composable
private fun Scale(host: LookHost, c: Control, label: String = c.label) =
    Scale(host, label, c.get(host.look), c.min, c.max, c.step, c.default, c.format, write = c.set)

@Composable
private fun Switch(label: String, on: Boolean, onChange: (Boolean) -> Unit, note: String? = null, enabled: Boolean = true) {
    Ctl(label, note = note, trailing = { Toggle(on && enabled, onChange, label, enabled = enabled) })
}

@Composable
private fun Note(text: String) {
    Txt(text, Type.micro.copy(lineHeight = 17.6.sp), Modifier.plain.padding(vertical = 10.dp), color = Ink.GlassDim, maxLines = 6)
}

/** How a LUT differs from a spectral stock. */
@Composable
internal fun LutStockNote() = Note(
    tr(R.string.ui_0417) +
        tr(R.string.ui_0418),
)

private enum class LutTexturePreset(val label: Int, val texture: LutTexture) {
    Fine(R.string.lut_texture_fine, LutTexture(enabled = true, grain = 20f, halation = 20f, paper = 8f)),
    Classic(R.string.lut_texture_classic, LutTexture.Default.copy(enabled = true)),
    Cinema(R.string.lut_texture_cinema, LutTexture(enabled = true, grain = 70f, halation = 95f, paper = 32f)),
}

private fun lutPercent(v: Float) = "${v.roundToInt()}%"

/** The workbench jumps here. A preset is one edit, including switching texture on. */
@Composable
internal fun LutPanel(host: LookHost, bleed: Dp = TRAY_PAD) {
    val look = host.look
    val texture = look.lutTexture
    val title = tr(R.string.lut_texture_title)
    val hint = when {
        texture.enabled && look.lutGrain -> R.string.lut_texture_on_grain
        texture.enabled -> R.string.lut_texture_on
        look.lutGrain -> R.string.lut_texture_off_grain
        else -> R.string.lut_texture_off
    }
    Ctl(title, note = tr(hint), trailing = {
        Toggle(texture.enabled, { enabled ->
            val current = host.look
            host.set(current.copy(lutTexture = current.lutTexture.copy(enabled = enabled)))
        }, title, Modifier.semantics {
            toggleableState = if (texture.enabled) ToggleableState.On else ToggleableState.Off
        })
    }) {
        val options = LutTexturePreset.entries.map { Opt(it.name, tr(it.label)) }
        val selected = LutTexturePreset.entries.firstOrNull { it.texture == texture }?.name
        val applyPreset: (String) -> Unit = { id ->
            val preset = LutTexturePreset.valueOf(id).texture
            if (host.look.lutTexture != preset) host.set(host.look.copy(lutTexture = preset))
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            if (maxWidth < 20.dp + 162.dp * LocalDensity.current.fontScale) {
                Chips(options, selected, applyPreset, wrap = true)
            } else Seg(options, selected, applyPreset, Modifier.fillMaxWidth(), SegStyle.Workbench, block = true)
        }
    }
    if (texture.enabled) {
        val defaults = LutTexture.Default
        Scale(host, tr(R.string.ui_0165), texture.grain, 0f, 200f, 1f, defaults.grain, ::lutPercent) { l, v ->
            l.copy(lutTexture = l.lutTexture.copy(grain = v))
        }
        Scale(host, tr(R.string.ui_0164), texture.halation, 0f, 200f, 1f, defaults.halation, ::lutPercent) { l, v ->
            l.copy(lutTexture = l.lutTexture.copy(halation = v))
        }
        Scale(host, tr(R.string.lut_texture_paper), texture.paper, 0f, 100f, 1f, defaults.paper, ::lutPercent,
            note = tr(R.string.lut_texture_paper_hint)) { l, v -> l.copy(lutTexture = l.lutTexture.copy(paper = v)) }
    }
    Scale(host, tr(R.string.lut_texture_strength), look.lutIntensity, 0f, 200f, 1f, 100f, ::lutPercent) { l, v ->
        l.copy(lutIntensity = v)
    }
    if (!texture.enabled && look.lutGrain) {
        Scale(host, tr(R.string.lut_texture_builtin_grain), look.grain, 0f, 200f, 1f, 100f, ::lutPercent) { l, v ->
            l.copy(grain = v)
        }
    }
    FilmFormatControl(host, bleed)
}

// ------------------------------------------------------------------ 调节

@Composable
internal fun DetailGroup(title: String, changed: Boolean = false, initiallyOpen: Boolean = false, content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(initiallyOpen) }
    Ctl(title, trailing = {
        Btn(if (expanded) tr(R.string.ui_0216) else tr(R.string.ui_0420), { expanded = !expanded }, size = BtnSize.Small, kind = BtnKind.Line)
    }, note = if (changed) tr(R.string.ui_0421) else null)
    if (expanded) content()
}

@Composable
internal fun TonePanel(host: DarkroomState, previewPrint: Boolean, compact: Boolean, narrow: Boolean, onPreviewPrint: (Boolean) -> Unit) {
    var tool by rememberSaveable { mutableStateOf("exposure") }
    val basic = listOf("exposure", "contrast", "highlights", "shadows", "temperature", "tint", "saturation")
    val tone = basic.map { id -> Controls.scene.first { it.id == id } }
    val more = Controls.scene.filter { it.id !in basic }
    val control = tone.firstOrNull { it.id == tool } ?: tone.first()
    val style = if (narrow) SegStyle.ToneNarrow else SegStyle.StockFilter
    // A viewing preference only: both views edit the same look and undo stack.
    Column(Modifier.fillMaxWidth().padding(vertical = if (compact) 3.dp else 6.dp)) {
        Seg(listOf(Opt("source", tr(R.string.proof_source)), Opt("print", tr(R.string.proof_print))),
            if (previewPrint) "print" else "source", { onPreviewPrint(it == "print") },
            Modifier.fillMaxWidth().padding(bottom = 6.dp), style, block = true)
        Seg(tone.take(4).map { Opt(it.id, it.label) }, tool, { tool = it },
            Modifier.fillMaxWidth(), style, block = true, bare = true)
        Seg(tone.drop(4).map { Opt(it.id, if (it.id == "tint") tr(R.string.ui_0424) else it.label) }, tool, { tool = it },
            Modifier.fillMaxWidth(), style, block = true, bare = true)
    }
    val label = if (control.id == "tint") tr(R.string.ui_0424) else control.label
    if (compact) {
        val value = control.get(host.look)
        // The selected segment already names this ruler. Keep its entire
        // scale and a stable-width readout visible on small phone screens.
        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Ruler(label, value, control.min, control.max, control.step, control.default,
                { host.change(control.set(host.look, it)) }, host::commit, Modifier.weight(1f))
            Box(Modifier.widthIn(min = 48.dp), contentAlignment = Alignment.CenterEnd) {
                Txt(control.format(value), Type.num, color = if (value == control.default) Ink.GlassDim else Ink.Accent)
            }
        }
    } else Scale(host, control, label)
    val look = host.look
    DetailGroup(tr(R.string.ui_0425), more.any { it.get(look) != it.default } || look.vignette != 0f) {
        for (c in more) Scale(host, c)
        Scale(host, tr(R.string.ui_0426), look.vignette, -100f, 100f, 1f, 0f, ::signed) { l, v -> l.copy(vignette = v) }
    }
    DetailGroup(tr(R.string.ui_0427), Finishing.curveChanged(look)) { CurveCtl(host) }
    DetailGroup(tr(R.string.ui_0428), Finishing.mixerChanged(look)) { MixerCtl(host) }
    DetailGroup(tr(R.string.ui_0429), Finishing.gradingChanged(look) || look.gradingBalance != 0f || look.gradingBlending != 50f) { GradingCtl(host) }
}

// ------------------------------------------------------------------ 胶片

/**
 * @param frame the photograph every stock is shown on; null where there is none (the camera)
 * @param onKeep asks for the current look to be kept as a recipe; null where recipes are only used
 * @param onLutTexture scrolls the workbench to the LUT controls without editing the look
 */
@Composable
internal fun FilmPanel(
    host: LookHost, frame: Frame?, recipes: List<Recipe>, onKeep: (() -> Unit)?,
    bleed: Dp = TRAY_PAD, workbench: Boolean = false, onLutTexture: (() -> Unit)? = null,
) {
    val look = host.look
    val catalog by FilmEngine.catalogFlow.collectAsStateWithLifecycle()
    val selected = catalog.film(look.film)
    val scope = rememberCoroutineScope()
    val overlays = LocalOverlays.current
    var starring by remember { mutableStateOf(false) }
    val label = if (selected?.custom == true) selected.name else shortName(selected?.name ?: look.film)
    val context = LocalContext.current
    val preferences = remember(context) { context.getSharedPreferences("appearance", 0) }
    var previews by remember { mutableStateOf(preferences.getBoolean("filmPickerPreview", true)) }
    val jump = if (workbench && look.lut) onLutTexture else null
    val showPreviews = workbench && frame != null
    val stockName: @Composable RowScope.() -> Unit = {
        Txt(label, Type.film.copy(fontSize = 12.5.sp), Modifier.weight(1f).padding(horizontal = 10.dp), color = Ink.Accent)
        if (selected != null) IconButton(
            if (selected.favorite) Glyph.Starred else Glyph.Star,
            tr(if (selected.favorite) R.string.lab_favorited else R.string.lab_favorite),
            onClick = {
                if (!starring) scope.launch {
                    starring = true
                    try {
                        withContext(Dispatchers.IO) { FilmEngine.editStock(selected.id, favorite = !selected.favorite) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        overlays?.toast(tr(R.string.stock_write_error))
                    } finally { starring = false }
                }
            },
            on = selected.favorite, enabled = !starring, size = 34.dp,
        )
    }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // Long stock names can move down; the jump and preview switch stay on the first row.
            val split = jump != null && showPreviews && maxWidth < 140.dp + 184.dp * LocalDensity.current.fontScale
            Column {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (jump != null) {
                        Btn(tr(R.string.lut_texture_short), jump, size = BtnSize.Small,
                            kind = if (look.lutTexture.enabled) BtnKind.Key else BtnKind.Glass)
                    } else Txt(tr(R.string.ui_0430), Type.body)
                    if (!split) stockName()
                    if (showPreviews) {
                        val caption = if (split) Modifier.weight(1f) else Modifier
                        Txt(tr(R.string.ui_0260), Type.label, caption.padding(end = 8.dp),
                            color = Ink.GlassDim, align = TextAlign.End, maxLines = if (split) 2 else 1)
                        Toggle(previews, {
                            previews = it
                            preferences.edit().putBoolean("filmPickerPreview", it).apply()
                        }, tr(R.string.ui_0261))
                    }
                }
                if (split) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, content = stockName)
            }
        }
        Gap(height = 6.dp)
        StockRail(remember(catalog) { filmStocks(catalog) }, look.film, { host.set(host.look.withFilm(it)) },
            frame = frame, look = look, bleed = bleed, cartridgeArt = workbench && !previews)
    }
    CustomStockTools(selected, catalog, frame, onRecipes = onKeep, bench = host as? DarkroomState) { id, imported ->
        host.set(if (imported) host.look.withReviewedLut(id) else host.look.withFilm(id))
    }
    // Only the workbench moves the format control into the texture section.
    if (!workbench || !look.lut) FilmFormatControl(host, bleed)
    if (recipes.isNotEmpty()) {
        Ctl(tr(R.string.ui_0400)) {
            Chips(
                recipes.map { Opt(it.id.toString(), it.name, Glyph.Recipe) }, null,
                { id -> recipes.firstOrNull { it.id.toString() == id }?.let { host.set(host.look.withRecipe(it.look)) } },
                bleed = bleed,
            )
        }
    }
}

@Composable
internal fun FilmFormatControl(host: LookHost, bleed: Dp = TRAY_PAD) {
    val look = host.look
    // A LUT format sizes its border, gate, date back, and optional grain.
    val note = if (look.lut) tr(R.string.ui_0433)
    else tr(R.string.ui_0434)
    Ctl(tr(R.string.ui_0435), value = if (Format.of(look.format) == Format.XPAN) "65 × 24 mm" else tr(R.string.ui_0436, (Format.of(look.format).longMm.roundToInt())),
        note = note) {
        Chips(EdgeChoices.formats.opts(), look.format, { host.set(host.look.withFormat(Format.of(it))) }, bleed = bleed)
    }
}

// ------------------------------------------------------------------ 放大机

@Composable
internal fun PrintPanel(host: LookHost, frame: Frame?) {
    val look = host.look
    if (look.lut) { LutStockNote(); return }
    if (FilmEngine.catalog.film(look.film)?.positive == true) {
        Note(tr(R.string.ui_0437))
        WhitePointControl(host)
        return
    }
    Switch(tr(R.string.ui_0438), look.scan, { host.set(host.look.copy(scan = it)) }, tr(R.string.ui_0439))
    if (look.scan) return
    Ctl(tr(R.string.ui_0440), value = shortName(FilmEngine.catalog.paper(look.paper)?.name ?: ""), valueSet = true, valueStyle = Type.film.copy(fontSize = 12.5.sp)) {
        StockRail(
            FilmEngine.catalog.papers.map { Stock(it.id, it.name, if (it.blackAndWhite) tr(R.string.ui_0441) else if (it.cine) tr(R.string.ui_0442) else tr(R.string.ui_0443)) },
            look.paper, { host.set(host.look.copy(scan = false, paper = it)) }, frame = frame, look = look, bleed = TRAY_PAD,
        )
    }
    WhitePointControl(host)
    DetailGroup(tr(R.string.ui_0444), Controls.print.any { it.get(look) != it.default }) {
        for (c in Controls.print) Scale(host, c, if (c.id == "glare") tr(R.string.ui_0445) else c.label)
    }
}

/**
 * The material's measured white or the full output white. This does not meter
 * the scene; existing custom scanner targets remain until a mode is chosen.
 * Paper prints and slide scans support this calibration; direct negative
 * scans do not have a reference white and do not show this control.
 */
@Composable
private fun WhitePointControl(host: LookHost) {
    Ctl(tr(R.string.ui_0446)) {
        Seg(
            WhitePoint.entries.map { Opt(it.id, it.label) }, host.look.whitePoint?.id,
            { id -> host.set(host.look.copy(whitePoint = WhitePoint.entries.first { it.id == id })) },
            Modifier.fillMaxWidth(), block = true,
        )
    }
    Note(if (host.look.whitePoint == null)
        tr(R.string.ui_0447)
    else if (host.look.whitePoint == WhitePoint.Expanded)
        tr(R.string.ui_0448)
    else tr(R.string.ui_0449))
}

// ------------------------------------------------------------------ 质感

@Composable
internal fun TexturePanel(host: LookHost) {
    if (host.look.lut) { LutStockNote(); return }
    for (id in listOf("grain", "halation")) Controls.film.firstOrNull { it.id == id }?.let {
        Scale(host, it, if (id == "halation") tr(R.string.ui_0450) else it.label)
    }
    Controls.film.firstOrNull { it.id == "interLayer" }?.let { c ->
        DetailGroup(tr(R.string.ui_0451), c.get(host.look) != c.default) { Scale(host, c) }
    }
}

// ------------------------------------------------------------------ 片边

/** The film outside the frame and its date back. [shooting] is null before there is a photograph. */
@Composable
internal fun EdgePanel(host: LookHost, shooting: Shooting?, bleed: Dp = TRAY_PAD, onFormat: (() -> Unit)? = null) {
    val look = host.look
    val format = Format.of(look.format)
    val edge = look.edge
    val open = edge.on && edge.open
    val back = look.date
    val shot = shooting?.let { src -> DateBack.parseDate(back.manual)?.let { src.withDate(it[0], it[1], it[2]) } ?: src }
    fun write(change: (DateBack) -> DateBack) = host.set(host.look.copy(date = change(host.look.date)))

    Switch(tr(R.string.ui_0368), edge.on, { host.set(host.look.copy(edge = host.look.edge.copy(on = it))) })
    if (edge.on) {
        Ctl(tr(R.string.ui_0452, (format.label)), trailing = {
            if (onFormat != null) Btn(tr(R.string.ui_0453), onFormat, size = BtnSize.Small, kind = BtnKind.Line)
        })
        if (!open) Ctl(tr(R.string.ui_0454)) {
            Seg(EdgeChoices.views.opts(), edge.view, { host.set(host.look.copy(edge = host.look.edge.copy(view = it))) }, Modifier.fillMaxWidth(), SegStyle.Small, block = true)
        }
        DetailGroup(tr(R.string.ui_0455), edge.copy(on = false, view = Edge().view, data = false) != Edge()) {
            Ctl(tr(R.string.ui_0456), note = tr(R.string.ui_0457)) {
                Chips(EdgeChoices.gates.opts(), edge.gate, { host.set(host.look.copy(edge = host.look.edge.copy(gate = it))) }, bleed = bleed)
            }
            if (!format.roll) Ctl(tr(R.string.ui_0458)) {
                Seg(EdgeChoices.holes.opts(), edge.holes, { host.set(host.look.copy(edge = host.look.edge.copy(holes = it))) }, Modifier.fillMaxWidth(), SegStyle.Small, block = true)
            }
            Scale(host, tr(R.string.ui_0459), edge.frameNumber.toFloat(), 0f, 99f, 1f, 0f, { if (it < .5f) tr(R.string.ui_0010) else whole(it) }) { l, v ->
                l.copy(edge = l.edge.copy(frameNumber = v.roundToInt()))
            }
            Scale(host, tr(R.string.ui_0460), edge.fog, 0f, 400f, 5f, 100f, ::whole) { l, v -> l.copy(edge = l.edge.copy(fog = v)) }
            Scale(host, tr(R.string.ui_0461), edge.leaks, 0f, 400f, 5f, 0f, ::whole) { l, v -> l.copy(edge = l.edge.copy(leaks = v)) }
            Ctl(tr(R.string.ui_0462), value = "#${edge.body}", valueSet = edge.body != 1, note = tr(R.string.ui_0463)) {
                Btn(tr(R.string.ui_0464), { host.set(host.look.copy(edge = host.look.edge.copy(body = (1..9999).random()))) }, size = BtnSize.Small)
            }
        }
    }

    val active = back.on || look.hasEdgeData
    Switch(tr(R.string.ui_0189), active && format.hasDateBack, { host.set(host.look.withStamp(it)) },
        note = if (format.hasDateBack) null else tr(R.string.ui_0465, format.label), enabled = format.hasDateBack)
    if (!format.hasDateBack) {
        if (onFormat != null && !edge.on) Btn(tr(R.string.stamp_format), onFormat, size = BtnSize.Small)
        return
    }
    if (!active) return
    val content = look.stampContent
    val data = content == StampContent.Parameters
    val params = if (look.hasEdgeData && !back.withData && back.face != "data") shot?.edgeText else shot?.dataText
    val note = when {
        content == StampContent.Date -> null
        params == null -> tr(R.string.stamp_params_note)
        params.isEmpty() -> tr(if (data) R.string.stamp_missing else R.string.stamp_missing_both)
        else -> params
    }
    StampChoices(content, note) { host.set(host.look.withStamp(true, it)) }
    if (!data && shot?.dateText(back.order)?.isEmpty() == true) {
        Ctl(tr(R.string.stamp_missing_clock)) {
            Btn(tr(R.string.stamp_short_date), { write { it.copy(order = "ymd") } }, size = BtnSize.Small)
        }
    }
    val inMargin = edge.on && !open
    if (inMargin && (format.roll || content != StampContent.Date)) {
        Txt(tr(if (format.roll) R.string.stamp_margin else R.string.stamp_gap), Type.label, color = Ink.GlassDim, maxLines = 3)
    }
    Scale(host, tr(R.string.stamp_opacity), back.opacity, 0f, 100f, 1f, 100f,
        { "${whole(it)}%" }, note = tr(R.string.stamp_opacity_note)) { l, v -> l.copy(date = l.date.copy(opacity = v)) }
    if (!data) Ctl(tr(R.string.ui_0470), value = (shot ?: Shooting.today()).dateText(back.order).ifEmpty { tr(R.string.ui_0471) }) {
        Seg(EdgeChoices.faces.filter { it.wire != "data" }.opts(), back.face, { v -> write { it.copy(face = v) } }, Modifier.fillMaxWidth(), SegStyle.Small, block = true)
    }
    if (!data) Ctl(tr(R.string.ui_0472), value = shot?.let { "${it.year}.${it.month}.${it.day}" } ?: tr(R.string.ui_0473), valueSet = back.manual.isNotEmpty()) {
        val context = LocalContext.current
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn(tr(R.string.ui_0474), {
                val today = shot ?: Shooting.today()
                DatePickerDialog(context, { _, year, month, day ->
                    write { it.copy(manual = String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, day)) }
                }, today.year, today.month - 1, today.day).show()
            }, size = BtnSize.Small)
            if (back.manual.isNotEmpty()) Btn(tr(R.string.ui_0475), { write { it.copy(manual = "") } }, size = BtnSize.Small)
        }
    }
    Scale(host, tr(R.string.stamp_size), back.size, 40f, 300f, 5f, 100f, { "${whole(it)}%" }) { l, v -> l.copy(date = l.date.copy(size = v)) }
    Scale(host, tr(R.string.stamp_brightness), back.brightness, -2f, 8f, .1f, 3.5f, { String.format(Locale.US, "%.1f EV", it) }) { l, v -> l.copy(date = l.date.copy(brightness = v)) }
    Scale(host, tr(R.string.stamp_leaks), back.leaks, 0f, 100f, 1f, 0f, { "${whole(it)}%" }) { l, v -> l.copy(date = l.date.copy(leaks = v)) }
    Scale(host, tr(R.string.stamp_glow), back.glow, 0f, 100f, 1f, 0f, { "${whole(it)}%" }) { l, v -> l.copy(date = l.date.copy(glow = v)) }
    if (data && inMargin) return
    DetailGroup(tr(R.string.ui_0480), back.order != "ymd" || back.placement != "frame" || back.corner != "br") {
        if (!data) Ctl(tr(R.string.ui_0481)) {
            Chips(EdgeChoices.orders.opts(), back.order, { v -> write { it.copy(order = v) } }, bleed = bleed, wrap = true)
        }
        if (!format.roll && inMargin) Ctl(tr(R.string.ui_0482)) {
            Seg(EdgeChoices.placements.opts(), back.placement, { v -> write { it.copy(placement = v) } }, Modifier.fillMaxWidth(), SegStyle.Small, block = true)
        }
        if (!inMargin || (!format.roll && back.placement == "frame")) Ctl(tr(R.string.ui_0483)) {
            Seg(EdgeChoices.corners.opts(), back.corner, { v -> write { it.copy(corner = v) } }, Modifier.fillMaxWidth(), SegStyle.Small, block = true)
        }
    }
}

// ------------------------------------------------------------------ 整饰

private fun List<Float>.with(index: Int, value: Float): List<Float> = toMutableList().also { it[index] = value }

private val CURVES get() = listOf(Opt("0", localizedLabel("亮度")), Opt("1", localizedLabel("红")), Opt("2", localizedLabel("绿")), Opt("3", localizedLabel("蓝")))
private val CURVE_INKS = listOf(Color.Unspecified, Color(0xFFE5605F), Color(0xFF58C06B), Color(0xFF5B8DEF))

@Composable
private fun CurveCtl(host: DarkroomState) {
    var channel by rememberSaveable { mutableIntStateOf(0) }
    val look = host.look
    val sourceReady = host.original
    val grade = look.grade(0f).toList()
    val bins by produceState<Array<IntArray>?>(null, host, sourceReady, look.aspect, look.lensShading, grade) {
        value = null
        if (sourceReady == null) return@produceState
        value = try { host.curveHistogram(look) } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { null }
    }
    fun points(l: Look) = when (channel) { 0 -> l.curve; 1 -> l.curveR; 2 -> l.curveG; else -> l.curveB }
    fun with(l: Look, p: List<Float>) = when (channel) {
        0 -> l.copy(curve = p)
        1 -> l.copy(curveR = p)
        2 -> l.copy(curveG = p)
        else -> l.copy(curveB = p)
    }
    val current = points(host.look)
    Ctl(
        tr(R.string.ui_0427),
        note = tr(R.string.ui_0827),
        trailing = { if (current != Finishing.IDENTITY) Chip(tr(R.string.ui_0828), false, { host.set(with(host.look, Finishing.IDENTITY)) }, height = 32.dp) },
    ) {
        Seg(CURVES, channel.toString(), { channel = it.toInt() }, Modifier.fillMaxWidth(), SegStyle.Small, block = true)
        Gap(height = 6.dp)
        Box(
            Modifier.align(Alignment.CenterHorizontally).widthIn(max = 250.dp).fillMaxWidth().aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp)).background(Ink.Well).padding(12.dp),
        ) {
            CurveEditor(
                current, bins?.get(channel), if (channel == 0) Ink.Accent else CURVE_INKS[channel],
                { host.change(with(host.look, it)) }, host::commit, Modifier.fillMaxSize(),
            )
        }
    }
}

private const val MAX_POINTS = 12
/** Two points are never closer than this along the tone axis. */
private const val POINT_GAP = .03f

/**
 * A tone curve to draw on: dark tones at the left, light at the right, how
 * light each comes out going up. Touch the curve to put a point on it and
 * drag; a point dragged well off the top or bottom is taken away. The two end
 * points stay at the edges and only move up and down.
 */
@Composable
private fun CurveEditor(points: List<Float>, histogram: IntArray?, ink: Color, onChange: (List<Float>) -> Unit, onSettled: () -> Unit, modifier: Modifier = Modifier) {
    val haptic = LocalHapticFeedback.current
    val now by rememberUpdatedState(points)
    val change by rememberUpdatedState(onChange)
    val settled by rememberUpdatedState(onSettled)
    val grid = Ink.Tick
    val dot = Ink.Card
    Canvas(
        modifier
            .semantics { contentDescription = tr(R.string.ui_0829, (points.size / 2)) }
            .pointerInput(Unit) {
                val reach = 26.dp.toPx()
                val gone = 44.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val w = size.width.toFloat()
                    val h = size.height.toFloat()
                    var pts = now
                    // the point under the finger, or a new one put on the curve there
                    var index = -1
                    var best = reach
                    for (i in 0 until pts.size / 2) {
                        val d = hypot(pts[i * 2] * w - down.position.x, (1f - pts[i * 2 + 1]) * h - down.position.y)
                        if (d < best) {
                            best = d
                            index = i
                        }
                    }
                    if (index < 0) {
                        if (pts.size / 2 >= MAX_POINTS) return@awaitEachGesture
                        val x = (down.position.x / w).coerceIn(.02f, .98f)
                        val after = (0 until pts.size / 2).indexOfFirst { pts[it * 2] > x }
                        if (after <= 0) return@awaitEachGesture
                        if (x - pts[(after - 1) * 2] < POINT_GAP || pts[after * 2] - x < POINT_GAP) return@awaitEachGesture
                        val samples = Finishing.sample(pts, 256)
                        val y = samples[(x * 255f).roundToInt()]
                        pts = pts.toMutableList().also {
                            it.add(after * 2, y)
                            it.add(after * 2, x)
                        }
                        index = after
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        change(pts)
                    }
                    down.consume()
                    val last = pts.size / 2 - 1
                    var px = pts[index * 2] * w
                    var py = (1f - pts[index * 2 + 1]) * h
                    var removed = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val move = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!move.pressed) break
                        val delta = move.positionChange()
                        move.consume()
                        px += delta.x
                        py += delta.y
                        val inner = index in 1 until last
                        // an inner point pulled well clear of the frame comes off; brought back, it is there again
                        val off = inner && (py < -gone || py > h + gone)
                        if (off != removed) {
                            removed = off
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        val next = pts.toMutableList()
                        if (inner) next[index * 2] = (px / w).coerceIn(pts[(index - 1) * 2] + POINT_GAP, pts[(index + 1) * 2] - POINT_GAP)
                        next[index * 2 + 1] = (1f - py / h).coerceIn(0f, 1f)
                        pts = next
                        change(if (removed) next.filterIndexed { i, _ -> i / 2 != index } else next)
                    }
                    settled()
                }
            },
    ) {
        val w = size.width
        val h = size.height
        val hair = .7.dp.toPx()
        if (histogram != null) {
            val peak = histogram.maxOrNull()?.coerceAtLeast(1) ?: 1
            val trace = Path().apply {
                moveTo(0f, h)
                histogram.forEachIndexed { i, n ->
                    lineTo(w * i / histogram.lastIndex, h * (1f - .82f * kotlin.math.sqrt(n.toFloat() / peak)))
                }
                lineTo(w, h); close()
            }
            drawPath(trace, ink.copy(alpha = .24f))
        }
        for (k in 1..3) {
            drawLine(grid, Offset(w * k / 4f, 0f), Offset(w * k / 4f, h), hair)
            drawLine(grid, Offset(0f, h * k / 4f), Offset(w, h * k / 4f), hair)
        }
        drawLine(grid, Offset(0f, h), Offset(w, 0f), hair, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx())))
        val samples = Finishing.sample(points, 128)
        val path = Path()
        for (i in samples.indices) {
            val x = i / (samples.size - 1f) * w
            val y = (1f - samples[i]) * h
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, ink, style = Stroke(1.7.dp.toPx()))
        for (i in 0 until points.size / 2) {
            val at = Offset(points[i * 2] * w, (1f - points[i * 2 + 1]) * h)
            drawCircle(dot, 6.dp.toPx(), at)
            drawCircle(ink, 6.dp.toPx(), at, style = Stroke(1.6.dp.toPx()))
        }
    }
}

private val MIXER_PARTS get() = listOf("色相", "饱和度", "明度").map(::localizedLabel)

@Composable
private fun MixerCtl(host: LookHost) {
    var hue by remember { mutableIntStateOf(0) }
    val mixer = host.look.mixer
    Ctl(
        tr(R.string.ui_0428),
        trailing = { if (Finishing.mixerChanged(host.look)) Chip(tr(R.string.ui_0572), false, { host.set(host.look.copy(mixer = Finishing.NO_MIXER)) }, height = 32.dp) },
    ) {
        Chips(
            Finishing.HUE_NAMES.mapIndexed { i, name -> Finishing.HUE_COLOURS[i].let { c -> Opt(i.toString(), name, swatch = Color(c[0], c[1], c[2])) } },
            hue.toString(), { hue = it.toInt() }, bleed = TRAY_PAD,
        )
        MIXER_PARTS.forEachIndexed { part, name ->
            val index = hue * 3 + part
            val v = mixer[index]
            Gap(height = 8.dp)
            Row(Modifier.fillMaxWidth().padding(bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(name, Type.body, Modifier.weight(1f), color = Ink.GlassDim)
                Txt(signed(v), Type.num.copy(fontSize = 13.5.sp), color = if (v != 0f) Ink.Accent else Ink.GlassDim)
            }
            Ruler(
                tr(R.string.ui_0832, (Finishing.HUE_NAMES[hue]), (name)), v, -100f, 100f, 1f, 0f,
                { host.change(host.look.copy(mixer = host.look.mixer.with(index, it))) }, host::commit,
            )
        }
    }
}

@Composable
private fun GradingCtl(host: LookHost) {
    val look = host.look
    val g = look.grading
    val changed = Finishing.gradingChanged(look) || look.gradingBalance != 0f || look.gradingBlending != 50f
    Ctl(
        tr(R.string.ui_0429),
        trailing = {
            if (changed) Chip(tr(R.string.ui_0572), false, { host.set(host.look.copy(grading = Finishing.NO_GRADING, gradingBalance = 0f, gradingBlending = 50f)) }, height = 32.dp)
        },
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            for (range in 0 until 3) {
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TintWheel(
                        g[range * 3], g[range * 3 + 1], Finishing.RANGE_NAMES[range],
                        { h, s -> host.change(host.look.copy(grading = host.look.grading.with(range * 3, h).with(range * 3 + 1, s))) },
                        host::commit, Modifier.widthIn(max = 100.dp).fillMaxWidth().aspectRatio(1f),
                    )
                    Txt(Finishing.RANGE_NAMES[range], Type.micro, color = if (g[range * 3 + 1] > 0f) Ink.GlassText else Ink.GlassDim)
                }
            }
        }
    }
    for (range in 0 until 3) {
        val index = range * 3 + 2
        Scale(host, tr(R.string.ui_0833, (Finishing.RANGE_NAMES[range])), g[index], -100f, 100f, 1f, 0f, ::signed, muted = true) { l, v -> l.copy(grading = l.grading.with(index, v)) }
    }
    Scale(host, tr(R.string.ui_0834), look.gradingBalance, -100f, 100f, 1f, 0f, ::signed, muted = true) { l, v -> l.copy(gradingBalance = v) }
    Scale(host, tr(R.string.ui_0835), look.gradingBlending, 0f, 100f, 1f, 50f, ::whole, muted = true) { l, v -> l.copy(gradingBlending = v) }
}

/** Hue 0 (red) points right and the hues run clockwise, as Compose sweeps a gradient. */
private val RIM = listOf(
    Color(0xFFD9534A), Color(0xFFE3C54A), Color(0xFF6FA860), Color(0xFF4FA7A8), Color(0xFF4A78C2), Color(0xFFC2569A), Color(0xFFD9534A),
)

/**
 * A tint, picked the way colour is: which way from the centre is the hue, how
 * far out is how strong. The centre is no tint at all; a double tap goes back
 * there.
 */
@Composable
private fun TintWheel(
    hue: Float, saturation: Float, name: String,
    onChange: (Float, Float) -> Unit, onSettled: () -> Unit, modifier: Modifier = Modifier,
) {
    val change by rememberUpdatedState(onChange)
    val settled by rememberUpdatedState(onSettled)
    val card = Ink.Card
    val mark = Ink.TickMajor
    val accent = Ink.Accent
    Canvas(
        modifier
            .semantics { contentDescription = tr(R.string.ui_0836, (name)) }
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    change(0f, 0f)
                    settled()
                })
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val centre = Offset(size.width / 2f, size.height / 2f)
                    val reach = min(size.width, size.height) / 2f * .84f
                    var moved = false
                    val start = down.position
                    while (true) {
                        val event = awaitPointerEvent()
                        val move = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!move.pressed) break
                        // a tap is left to the double-tap detector; a drag sets the tint
                        if (!moved && (move.position - start).getDistance() < viewConfiguration.touchSlop) continue
                        moved = true
                        move.consume()
                        val v = move.position - centre
                        val strength = (v.getDistance() / reach).coerceIn(0f, 1f) * 100f
                        val angle = ((atan2(v.y, v.x) * 180f / PI.toFloat()) + 360f) % 360f
                        if (strength < 4f) change(angle, 0f) else change(angle, strength)
                    }
                    if (moved) settled()
                }
            },
    ) {
        val centre = Offset(size.width / 2f, size.height / 2f)
        val outer = min(size.width, size.height) / 2f
        // the hues round the rim, where they are on the wheel
        drawCircle(Brush.sweepGradient(RIM, centre), outer, centre)
        drawCircle(card.copy(alpha = .9f), outer - 3.dp.toPx(), centre)
        drawCircle(mark, 1.5.dp.toPx(), centre)
        val angle = hue * PI.toFloat() / 180f
        val r = outer * .84f * saturation / 100f
        val at = Offset(centre.x + cos(angle) * r, centre.y + sin(angle) * r)
        drawCircle(Color.Black.copy(alpha = .25f), 9.dp.toPx(), at + Offset(0f, 2.dp.toPx()))
        drawCircle(card, 8.dp.toPx(), at)
        if (saturation > 0f) Finishing.hueColour(hue).let { c -> drawCircle(Color(c[0], c[1], c[2]), 4.5.dp.toPx(), at) }
        drawCircle(accent, 8.dp.toPx(), at, style = Stroke(1.6.dp.toPx()))
    }
}
