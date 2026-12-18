package com.spektra.latent.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.spektra.latent.R
import com.spektra.latent.data.*
import com.spektra.latent.i18n.tr
import com.spektra.latent.integration.FilinControl
import com.spektra.latent.ui.*
import com.spektra.latent.ui.darkroom.MatchOptions
import com.spektra.latent.ui.darkroom.SplitProof
import com.spektra.latent.ui.darkroom.StyleRows
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The first photo is also a destination, unlike ordinary sync. Nothing is
 * registered or edited before approval of the final per-photo proofs. */
@Composable
internal fun StyleBatchSheet(library: Library, projectId: Long, selected: List<Frame>,
                             dismiss: () -> Unit, done: (List<Long>) -> Unit) {
    val scope = rememberCoroutineScope()
    val overlays = LocalOverlays.current
    val app = LocalContext.current.applicationContext
    val snapshot = remember(projectId) { StyleSelection(projectId, selected) }
    var styles by remember(projectId) { mutableStateOf<List<ProjectStyle>?>(null) }
    var choiceId by rememberSaveable(projectId) { mutableStateOf<Long?>(null) }
    var includeEdited by rememberSaveable(projectId) { mutableStateOf(false) }
    var protect by rememberSaveable(projectId) { mutableStateOf(SkinGuard.Auto) }
    var ai by rememberSaveable(projectId) { mutableStateOf(false) }
    var supportsAI by remember { mutableStateOf(false) }
    var batch by remember { mutableStateOf<StyleBatch?>(null) }
    var page by remember { mutableIntStateOf(0) }
    var excluded by remember { mutableStateOf(emptySet<Long>()) }
    var progress by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    var creating by rememberSaveable(projectId) { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val total = snapshot.targets(includeEdited).size
    val style = styles?.firstOrNull { it.id == choiceId }
    val result = batch
    val busy = progress != 0
    fun choose(item: ProjectStyle) {
        choiceId = item.id
        ai = supportsAI && item.embedding != null
        failure = null
    }
    LaunchedEffect(projectId, attempt) {
        failure = null
        try {
            val list = library.projectStyles(projectId)
            supportsAI = try { MatchPipeline.available(app) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { false }
            // Publish only once the AI capability is known. Never replace a restored
            // choice with a different style just because the list order changed.
            if (choiceId == null) list.firstOrNull()?.let(::choose)
            else if (list.none { it.id == choiceId }) failure = tr(R.string.photo_style_missing)
            if (!supportsAI) ai = false
            styles = list
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failure = tr(R.string.photo_style_load_failed) }
    }
    fun analyze() {
        if (style == null || progress != 0 || saving || total !in 1..StyleSelection.LIMIT) return
        progress = 1; failure = null; page = 0; excluded = emptySet()
        scope.launch {
            try { batch = snapshot.analyze(app, style, includeEdited, protect, ai) { progress = it } }
            catch (e: CancellationException) { throw e }
            catch (_: MatchPipeline.Unavailable) { ai = false; failure = tr(R.string.match_batch_ai_error) }
            catch (_: Exception) { failure = tr(R.string.lab_preview_fail) }
            finally { progress = 0 }
        }
    }
    fun approve() {
        if (result == null || saving || result.plates.size <= excluded.size) return
        val skipped = excluded
        saving = true; failure = null
        scope.launch {
            try {
                val count = result.apply(library, skipped)
                if (count > 0) done(result.plates.map { it.frame.id }.filterNot(skipped::contains))
                else { overlays?.toast(tr(R.string.flow_stale)); dismiss() }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failure = tr(R.string.project_save_failed) }
            finally { saving = false }
        }
    }
    if (creating && styles != null) {
        CreateProjectStyle(library, projectId, styles.orEmpty().mapTo(hashSetOf()) { it.name }, supportsAI,
            back = { creating = false }) { new ->
            styles = listOf(new) + styles.orEmpty()
            choose(new)
            creating = false
            overlays?.toast(tr(R.string.workflow_style_ready))
        }
        return
    }
    Sheet(true, { if (!saving) dismiss() }, title = tr(R.string.match_batch), foot = {
        when {
            busy -> Btn(tr(R.string.match_batch_stop), dismiss, Modifier.fillMaxWidth(), BtnKind.Line)
            result != null -> {
                Btn(tr(R.string.match_batch_retry), { batch = null; failure = null }, Modifier.weight(1f), BtnKind.Line, enabled = !saving)
                val count = result.plates.size - excluded.size
                if (result.plates.isNotEmpty() && count == 0)
                    Btn(tr(R.string.workflow_style_restore), { excluded = emptySet() }, Modifier.weight(1.4f), BtnKind.Key)
                else if (result.plates.isNotEmpty()) Btn(if (saving) tr(R.string.stock_saving) else tr(R.string.match_apply_count, count),
                    ::approve, Modifier.weight(1.4f), BtnKind.Key, enabled = !saving && count > 0)
            }
            snapshot.rejected == selected.size || total > StyleSelection.LIMIT ->
                Btn(tr(R.string.workflow_style_choose), dismiss, Modifier.fillMaxWidth(), BtnKind.Line)
            style != null && total == 0 -> Btn(tr(R.string.flow_include_edited, snapshot.edited), { includeEdited = true },
                Modifier.fillMaxWidth(), BtnKind.Line)
            style != null -> Btn(tr(R.string.match_analyze, total),
                ::analyze, Modifier.fillMaxWidth(), BtnKind.Key, enabled = total in 1..StyleSelection.LIMIT)
            styles != null -> Btn(tr(R.string.workflow_open_style), { creating = true }, Modifier.fillMaxWidth(), BtnKind.Key)
            failure != null -> Btn(tr(R.string.workflow_style_retry), { attempt++ }, Modifier.fillMaxWidth(), BtnKind.Line)
            else -> Btn(tr(R.string.flow_back), dismiss, Modifier.fillMaxWidth(), BtnKind.Line)
        }
    }) {
        val plate = result?.plates?.getOrNull(page)
        val status = when {
            saving -> tr(R.string.stock_saving)
            busy -> tr(R.string.match_batch_progress, progress, total)
            failure != null -> failure
            result != null && plate != null -> listOf(result.style.name, plate.frame.name,
                tr(R.string.match_batch_preview, page + 1, result.plates.size, plate.match.recommendedStrength.roundToInt()),
                tr(R.string.match_batch_skips, result.skipped, result.failed)).joinToString(" · ")
            result != null -> tr(R.string.match_batch_skips, result.skipped, result.failed)
            snapshot.rejected == selected.size -> tr(R.string.sync_rejected_hint)
            total > StyleSelection.LIMIT -> tr(R.string.workflow_style_limit, StyleSelection.LIMIT)
            style != null -> tr(R.string.photo_style_selected, style.name)
            styles != null -> tr(R.string.workflow_style_none)
            else -> tr(R.string.lab_preview_running)
        }
        FilinControl(tr(R.string.match_batch), enabled = false, type = "status", state = status) {}
        if (busy) Txt(tr(R.string.match_batch_progress, progress, total), Type.body, color = Ink.Accent)
        else if (result != null) {
            if (plate != null) {
                val id = plate.frame.id
                val use = id !in excluded
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Txt("${result.style.name}  ·  ${plate.frame.name}", Type.label, Modifier.weight(1f), maxLines = 2)
                    Gap(width = 8.dp)
                    key(id) {
                        Chip(tr(if (use) R.string.match_batch_keep else R.string.match_batch_skip), use,
                            { excluded = if (use) excluded + id else excluded - id }, icon = if (use) Glyph.Check else null, enabled = !saving)
                    }
                }
                Gap(height = 8.dp)
                key(plate.frame.id) {
                    SplitProof(plate.before.asImageBitmap(), plate.after.asImageBitmap(), tr(R.string.match_before), tr(R.string.match_after))
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    IconButton(Glyph.Back, tr(R.string.studio_prev), { if (page > 0) page-- }, enabled = page > 0 && !saving)
                    Txt(tr(R.string.match_batch_preview, page+1, result.plates.size, plate.match.recommendedStrength.roundToInt()), Type.label)
                    IconButton(Glyph.Chevron, tr(R.string.studio_next), { if (page < result.plates.lastIndex) page++ },
                        enabled = page < result.plates.lastIndex && !saving)
                }
            }
            if (result.skipped + result.failed > 0) Txt(tr(R.string.match_batch_skips, result.skipped, result.failed),
                Type.label, color = if (result.failed > 0) Ink.Rec else Ink.GlassDim, maxLines = 4)
            if (plate != null && excluded.size == result.plates.size)
                Txt(tr(R.string.workflow_style_excluded), Type.label, color = Ink.Amber, maxLines = 4)
            else if (plate != null) Txt(tr(R.string.match_batch_note), Type.micro, maxLines = 4)
            else Txt(tr(R.string.flow_no_changes), Type.label, maxLines = 3)
        } else if (snapshot.rejected == selected.size) {
            Txt(tr(R.string.sync_rejected_hint), Type.label, maxLines = 3)
        } else if (total > StyleSelection.LIMIT && style == null) {
            Txt(tr(R.string.workflow_style_limit, StyleSelection.LIMIT), Type.label, maxLines = 3)
        } else if (!styles.isNullOrEmpty()) {
            if (style != null) Txt(tr(R.string.photo_style_selected, style.name), Type.body,
                Modifier.padding(bottom = 6.dp), color = Ink.Accent, maxLines = 2)
            Txt(tr(R.string.match_batch_info, selected.size), Type.label, maxLines = 5)
            if (snapshot.rejected > 0) Txt(tr(R.string.flow_skipped, snapshot.rejected), Type.micro)
            if (snapshot.edited > 0) {
                val label = tr(R.string.flow_include_edited, snapshot.edited)
                SettingRow(label, "", Modifier.clickable { includeEdited = !includeEdited }) {
                    Toggle(includeEdited, { includeEdited = it }, label)
                }
            }
            if (total > StyleSelection.LIMIT) Txt(tr(R.string.match_batch_limit, StyleSelection.LIMIT), Type.label, color = Ink.Rec, maxLines = 3)
            MatchOptions(supportsAI && style?.embedding != null, ai, protect, null, true, { ai = it }, { protect = it })
            if (style?.embedding != null && !supportsAI) Txt(tr(R.string.match_fallback), Type.micro, color = Ink.Amber, maxLines = 3)
            CtlGroup(tr(R.string.match_styles))
            StyleRows(styles.orEmpty(), style?.id, true, ::choose)
            if (style != null) Btn(tr(R.string.workflow_open_style), { creating = true },
                Modifier.fillMaxWidth().padding(top = 8.dp), BtnKind.Line, BtnSize.Small)
        } else if (styles != null) Txt(tr(R.string.workflow_style_none), Type.body, maxLines = 6)
        else if (failure == null) Txt(tr(R.string.lab_preview_running), Type.label)
        failure?.let { Txt(it, Type.label, color = Ink.Rec, maxLines = 4) }
    }
}
