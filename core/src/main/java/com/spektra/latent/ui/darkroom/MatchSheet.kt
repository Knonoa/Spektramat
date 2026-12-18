package com.spektra.latent.ui.darkroom

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.spektra.latent.R
import com.spektra.latent.data.*
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.FilmStock
import com.spektra.latent.engine.ReferenceAnalysis
import com.spektra.latent.engine.ReferenceMatch
import com.spektra.latent.i18n.tr
import com.spektra.latent.ui.*
import kotlinx.coroutines.*
import kotlin.math.roundToInt

/** No registry entry, recipe edit, project style or URI permission is persisted at preview time. */
@Composable
internal fun MatchSheet(state: DarkroomState, library: Library, rollId: Long, close: () -> Unit,
                        apply: (FilmStock, Float) -> Unit) {
    val context = LocalContext.current.applicationContext
    val overlays = LocalOverlays.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val look = state.look
    val project = library.rolls.value.firstOrNull { it.id == rollId }?.name.orEmpty()
    var styles by remember { mutableStateOf<List<ProjectStyle>?>(null) }
    var loadAttempt by remember { mutableIntStateOf(0) }
    var loadFailed by remember(loadAttempt) { mutableStateOf(false) }
    var styleError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var hasAI by remember { mutableStateOf<Boolean?>(null) }
    val canUseAI = hasAI == true
    LaunchedEffect(rollId, loadAttempt) {
        try { styles = library.projectStyles(rollId) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { loadFailed = true }
    }
    LaunchedEffect(context) { hasAI = MatchPipeline.available(context) }
    fun suggestName(): String {
        val used = (FilmEngine.catalog.luts.map { it.name } + styles.orEmpty().map { it.name }).toSet()
        return generateSequence(1) { it+1 }.map { tr(R.string.match_name, it) }.first { it !in used }
    }
    var name by rememberSaveable { mutableStateOf("") }
    var photos by rememberSaveable { mutableStateOf(arrayListOf<Uri>()) }
    var styleId by rememberSaveable { mutableStateOf<Long?>(null) }
    var showSpectrum by rememberSaveable { mutableStateOf(false) }
    var attempt by rememberSaveable { mutableIntStateOf(0) }
    var ai by rememberSaveable { mutableStateOf(false) }
    var protect by rememberSaveable { mutableStateOf(SkinGuard.Auto) }
    var manual by rememberSaveable { mutableStateOf<Float?>(null) }
    val style = styles?.firstOrNull { it.id == styleId }
    val picking = photos.isEmpty() && styleId == null
    fun choose(item: ProjectStyle? = null, uris: List<Uri> = emptyList()) {
        if (saving) return
        focus.clearFocus()
        styleId = item?.id; photos = ArrayList(uris); showSpectrum = false
        name = if (item == null) suggestName() else {
            val prefix = item.name.take(26)
            val used = FilmEngine.catalog.luts.map { it.name }.toSet()
            generateSequence(1) { it+1 }.map { "$prefix · ${state.frame.number}" + if (it == 1) "" else " ($it)" }
                .first { it !in used }
        }
        ai = item?.embedding != null; manual = null; styleError = null; attempt++
    }
    val pick = rememberStockPicker { picked ->
        if (picked.size > ReferenceAnalysis.MAX_IMAGES) overlays?.toast(tr(R.string.stock_limit))
        else choose(uris = picked)
    }
    var references by remember(attempt, style) { mutableStateOf<ReferencePhotos.MatchReferences?>(null) }
    var progress by remember(attempt) { mutableIntStateOf(1) }
    var readError by remember(attempt) { mutableStateOf<String?>(null) }
    LaunchedEffect(attempt, style, styleId != null && styles == null, styleId != null && loadFailed) {
        if (styleId != null && styles == null && !loadFailed) return@LaunchedEffect
        try {
            if (style != null) references = ReferencePhotos.MatchReferences(style.model, emptyList())
            else if (styleId != null) choose()
            else if (photos.isNotEmpty()) references = ReferencePhotos.forMatch(context.contentResolver, photos) { progress = it }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { readError = tr(R.string.stock_bad_photo, progress) }
    }
    val refs = references
    var storedName by rememberSaveable(attempt) { mutableStateOf<String?>(null) }
    val supportsAI = canUseAI && (style == null || style.embedding != null)
    val useAI = ai && supportsAI
    var left by remember(look) { mutableStateOf<ImageBitmap?>(null) }
    var proofAttempt by remember { mutableIntStateOf(0) }
    var draft by remember(look, refs, useAI, protect, proofAttempt) { mutableStateOf<MatchPipeline.Result?>(null) }
    var error by remember(look, refs, useAI, protect, proofAttempt) { mutableStateOf<Int?>(null) }
    var fallback by remember(attempt) { mutableStateOf(false) }
    var vector by remember(refs) { mutableStateOf(style?.embedding) }
    LaunchedEffect(look, refs, state.ready, useAI, protect, ai && hasAI == null, proofAttempt) {
        if (!state.ready || ai && hasAI == null) return@LaunchedEffect
        try {
            if (left == null) left = state.matchProof(look).asImageBitmap()
            if (refs != null) {
                if (useAI && vector == null) vector = MatchPipeline.encode(context, refs.thumbnails)
                val input = state.matchProof(look, beforeFinish = true)
                draft = try { MatchPipeline.fit(context, input, refs.model, protect, if (useAI) vector else null) }
                        finally { input.recycle() }
                if (draft == null) error = R.string.match_no_gain
            }
        } catch (e: CancellationException) { throw e }
        catch (_: MatchPipeline.Unavailable) { fallback = true; ai = false; manual = null }
        catch (_: Exception) { error = R.string.lab_preview_fail }
    }
    val match = draft?.match
    val amount = manual ?: match?.recommendedStrength ?: 0f
    var right by remember(match) { mutableStateOf<ImageBitmap?>(null) }
    var rendered by remember(match) { mutableFloatStateOf(-1f) }
    var proofError by remember(match, amount) { mutableStateOf<String?>(null) }
    var saveError by remember(match) { mutableStateOf(false) }
    LaunchedEffect(match, amount) {
        if (match == null) return@LaunchedEffect
        try {
            if (right != null) delay(70)
            right = if (amount == 0f) left else state.matchProof(look, match, amount/100f).asImageBitmap()
            rendered = amount
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { proofError = tr(R.string.lab_preview_fail) }
    }
    val issue = readError ?: error?.let { tr(it) } ?: proofError ?: state.failure.takeIf { !state.ready }
    val canSave = !saving && match != null && issue == null && state.ready && right != null && rendered == amount &&
        amount > 0 && name.isNotBlank() && !(ai && hasAI == null)
    fun save() {
        if (match == null || !canSave || saving || state.look != look || amount != (manual ?: match.recommendedStrength)) return
        val title = name.trim()
        focus.clearFocus(); saving = true; saveError = false
        scope.launch {
            try {
                val stock = withContext(Dispatchers.IO) { match.save(title) }
                if (state.look == look && library.frame(state.frame.id)?.rollId == rollId) apply(stock, amount) else {
                    close(); overlays?.toast(tr(R.string.studio_stock_saved), stock.name)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { saveError = true }
            finally { saving = false }
        }
    }
    fun editStyle(delete: ProjectStyle? = null) {
        if (saving || styles == null) return
        val label = name.trim()
        if (delete == null && !ProjectStyles.validName(label)) {
            styleError = tr(R.string.match_bad_name); return
        }
        if (delete == null && styles.orEmpty().any { it.name == label }) {
            styleError = tr(R.string.match_style_exists); return
        }
        focus.clearFocus(); saving = true; styleError = null
        scope.launch {
            try {
                if (delete != null) {
                    library.removeProjectStyle(rollId, delete.id)
                    styles = styles.orEmpty().filterNot { it.id == delete.id }
                } else if (refs != null && library.frame(state.frame.id)?.rollId == rollId) {
                    val created = library.saveProjectStyle(rollId, label, refs.model, if (useAI) vector else null)
                    styles = listOf(created) + styles.orEmpty()
                    storedName = created.name
                    overlays?.toast(tr(R.string.match_style_saved, created.name))
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { styleError = tr(R.string.project_save_failed) }
            finally { saving = false }
        }
    }
    Sheet(true, { if (!saving) close() }, title = tr(R.string.match_title), foot = {
        if (picking) Btn(tr(R.string.match_pick), pick, Modifier.fillMaxWidth(), BtnKind.Key, icon = Glyph.Album,
            enabled = !saving)
        else {
            Btn(tr(R.string.match_change_source), { if (styles.isNullOrEmpty()) pick() else choose() },
                Modifier.weight(1f), BtnKind.Line, enabled = !saving)
            Btn(tr(if (saving) R.string.stock_saving else R.string.stock_save), ::save,
                Modifier.weight(1.4f), BtnKind.Key, enabled = canSave)
        }
    }) {
        val status = when {
            saving -> tr(R.string.stock_saving)
            issue != null -> issue
            saveError -> tr(R.string.stock_write_error)
            styleError != null -> styleError
            picking && styles == null && !loadFailed -> tr(R.string.lab_pending)
            !picking && refs == null && photos.isNotEmpty() -> tr(R.string.stock_analyzing, progress, photos.size)
            !picking && (match == null || right == null || rendered != amount) -> tr(R.string.lab_preview_running)
            else -> null
        }
        if (status != null) StockStatus(tr(R.string.match_title), status)
        val a = left; val b = right
        if (a != null && b != null && !showSpectrum) SplitProof(a, b, tr(R.string.match_before), tr(R.string.match_after), maxHeight = 162.dp)
        else if (refs != null && showSpectrum) SpectrumPlot(refs.model)
        else if (a != null) Image(a, tr(R.string.match_before), Modifier.fillMaxWidth().heightIn(max = 198.dp), contentScale = ContentScale.Fit)
        Gap(height = 10.dp)
        if (picking) {
            Txt(tr(R.string.match_hint), Type.body, maxLines = 5)
            if (!styles.isNullOrEmpty()) {
                CtlGroup(tr(R.string.match_styles_in, project))
                StyleRows(styles.orEmpty(), null, !saving, { choose(it) }, { editStyle(it) })
            }
        } else if (refs != null) {
            StockStatus(tr(R.string.match_title), style?.name ?: tr(R.string.match_style_count, refs.model.count))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (style != null) Txt(tr(R.string.match_styles_in, style.name), Type.body, Modifier.weight(1f))
                else Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    refs.thumbnails.forEachIndexed { i, thumb ->
                        Image(thumb.asImageBitmap(), tr(R.string.match_ref, i+1),
                            Modifier.size(39.dp).clip(RoundedCornerShape(7.dp)), contentScale = ContentScale.Crop)
                    }
                }
                Gap(width = 8.dp)
                Chip(tr(if (showSpectrum) R.string.lab_compare else R.string.stock_spectra), showSpectrum,
                    { showSpectrum = !showSpectrum }, height = 34.dp)
            }
            if (refs.model.count < photos.size) Txt(tr(R.string.match_dedup), Type.micro, maxLines = 2)
            if (match != null) {
                val label = tr(R.string.stock_strength)
                Ctl(label, value = "${amount.roundToInt()}%", valueSet = true, trailing = {
                    Gap(width = 8.dp)
                    Chip(tr(R.string.match_auto, match.recommendedStrength.roundToInt()), manual == null,
                        { manual = null }, height = 30.dp, enabled = !saving)
                }) {
                    Ruler(label, amount, 0f, 100f, 1f, match.recommendedStrength, { manual = it }, {}, sticky = false, enabled = !saving)
                }
            }
            MatchOptions(supportsAI, useAI, protect, draft?.face, !saving,
                { ai = it; manual = null; fallback = false }, { protect = it; manual = null })
            if (fallback || ai && hasAI != null && !supportsAI) {
                StockStatus(tr(R.string.match_neural), tr(R.string.match_fallback))
                Txt(tr(R.string.match_fallback), Type.micro, color = Ink.Amber, maxLines = 3)
            }
            if (match == null && issue == null) Txt(tr(R.string.lab_preview_running), Type.body, color = Ink.Accent)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextEntry(name, { if (!saving) { name = it; styleError = null } }, tr(if (style == null) R.string.match_style_name else R.string.stock_name),
                    { focus.clearFocus() }, Modifier.weight(1f))
                if (style == null) {
                    Gap(width = 8.dp)
                    val stored = name.trim() == storedName
                    Btn(tr(if (stored) R.string.match_style_kept else R.string.match_style_save), { editStyle() },
                        kind = BtnKind.Line, size = BtnSize.Small, enabled = !saving && !stored && styles != null &&
                            name.isNotBlank() && (!useAI || vector != null))
                }
            }
            Gap(height = 8.dp)
            if (style == null) Txt(tr(R.string.match_style_note), Type.micro, maxLines = 3)
            Txt(tr(R.string.match_note), Type.micro, maxLines = 6)
        } else if (issue == null && photos.isNotEmpty()) Txt(tr(R.string.stock_analyzing, progress, photos.size), Type.body, color = Ink.Accent)
        if (issue != null) {
            Txt(issue, Type.label, color = Ink.Rec, maxLines = 5)
            if (readError != null || state.ready && (error == R.string.lab_preview_fail || proofError != null)) {
                Btn(tr(R.string.loupe_retry), { if (readError != null) attempt++ else proofAttempt++ },
                    kind = BtnKind.Line, size = BtnSize.Small, enabled = !saving)
            }
        }
        if (loadFailed) {
            StockStatus(tr(R.string.match_styles), tr(R.string.project_save_failed))
            Txt(tr(R.string.project_save_failed), Type.label, color = Ink.Rec, maxLines = 3)
            Btn("${tr(R.string.match_styles)} · ${tr(R.string.loupe_retry)}", { loadAttempt++ },
                kind = BtnKind.Line, size = BtnSize.Small, enabled = !saving)
        }
        if (saveError) Txt(tr(R.string.stock_write_error), Type.label, color = Ink.Rec, maxLines = 3)
        styleError?.let { Txt(it, Type.label, color = Ink.Rec, maxLines = 3) }
    }
}
