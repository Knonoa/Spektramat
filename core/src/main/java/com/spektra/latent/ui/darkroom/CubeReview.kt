package com.spektra.latent.ui.darkroom

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.spektra.latent.R
import com.spektra.latent.data.LutBatch
import com.spektra.latent.engine.*
import com.spektra.latent.i18n.tr
import com.spektra.latent.integration.FilinControl
import com.spektra.latent.model.Look
import com.spektra.latent.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal class CubeReview(item: LutBatch.Item, catalog: Catalog) {
    val file = item.draft
    val source = item.label
    val caution = item.caution
    val encodingWarning = item.encodingWarning
    val defaultName = source.substringAfterLast('/').substringBeforeLast('.').trim().take(40).ifBlank { "LUT" }
    var name by mutableStateOf(defaultName)
    var profile by mutableStateOf(LutProfile.Default)
    val id by derivedStateOf { file.id(profile) }
    var included by mutableStateOf(recommended(catalog))
    val mark get() = when { included -> "✓ "; caution -> "! "; else -> "" }
    fun label(catalog: Catalog) = catalog.film(id)?.name ?: name.ifBlank { defaultName }
    fun recommended(catalog: Catalog) = !caution && catalog.film(id) == null
}

/** The sheet lives in another composition. Its slots must observe these properties directly.
 * Keep only one full proof, keyed by both its source and its transform. */
internal class CubeReviewState {
    var rows by mutableStateOf<List<CubeReview>>(emptyList())
    var review by mutableStateOf<CubeReview?>(null)
    var issues by mutableStateOf<List<LutBatch.Issue>>(emptyList())
    var ignored by mutableIntStateOf(0)
    var progress by mutableStateOf("")
    var loading by mutableStateOf(true)
    var saving by mutableStateOf(false)
    var message by mutableStateOf<String?>(null)
    var applyCurrent by mutableStateOf(false)
    var proof by mutableStateOf<Proof?>(null)
    var failed by mutableStateOf(false)
    var proofAttempt by mutableIntStateOf(0)
    // Cancellation cannot interrupt a native render already in flight. Rapid swipes
    // must not leave an unbounded queue of 16 MiB parses competing for memory.
    val fullProofs = Semaphore(1)
    val thumbnails = Semaphore(2)
    data class Proof(val bench: DarkroomState, val look: Look, val id: String, val before: ImageBitmap, val after: ImageBitmap)

    var query by mutableStateOf("")
        private set
    fun loaded(batch: LutBatch, documents: Int, catalog: Catalog) {
        rows = batch.items.map { CubeReview(it, catalog) }
        review = rows.firstOrNull { it.included } ?: rows.firstOrNull()
        issues = batch.issues.toList()
        ignored = batch.ignored
        // ZIPs and multi-document picks are library imports even if only one table survives.
        val single = rows.singleOrNull()
        if (single != null && documents == 1 && !batch.archiveSelected && !single.caution &&
            catalog.film(single.id)?.archived != true) {
            single.included = true
            applyCurrent = true
        }
        loading = false
    }

    // Searching locates a look but never changes the user's batch selection.
    fun matching(catalog: Catalog): List<CubeReview> {
        val term = query.trim()
        return if (term.isEmpty()) rows else rows.filter {
            it.source.contains(term, true) || it.label(catalog).contains(term, true)
        }
    }
    fun search(text: String, catalog: Catalog) {
        query = text
        val matches = matching(catalog)
        if (review !in matches) {
            review = matches.firstOrNull()
            applyCurrent = false
        }
    }

    fun visibleProof(bench: DarkroomState?) = proof?.takeIf {
        it.bench === bench && it.bench.ready && it.look == it.bench.look && review?.id == it.id
    }
    fun ready(bench: DarkroomState?) = review?.file?.takeIf { bench == null || visibleProof(bench) != null }
    fun include(item: CubeReview, value: Boolean) {
        item.included = value
        if (!value && review === item) applyCurrent = false
    }
    fun select(item: CubeReview) {
        if (item === review || saving) return
        review = item
        applyCurrent = false
    }
}

@Composable
internal fun rememberCubeReview(uris: List<Uri>, version: Int, bench: DarkroomState?, catalog: Catalog): CubeReviewState {
    val context = LocalContext.current
    val state = remember(uris, version) { CubeReviewState() }
    val latestCatalog by rememberUpdatedState(catalog)
    LaunchedEffect(state) {
        val batch = LutBatch()
        try {
            batch.read(context, uris) { count, label -> state.progress = "$count · $label" }
            state.loaded(batch, uris.size, latestCatalog)
            awaitCancellation()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { batch.close() }
        }
    }
    val current = state.review
    val look = if (current != null) bench?.look else null
    val profile = current?.profile
    LaunchedEffect(current, bench, look, bench?.ready, profile, state.proofAttempt) {
        state.proof = null
        state.failed = false
        if (current == null || bench == null || !bench.ready || look == null || profile == null) return@LaunchedEffect
        try {
            val pair = state.fullProofs.withPermit { bench.cubeProof(look, current.file, profile) }
            state.proof = CubeReviewState.Proof(bench, look, current.file.id(profile), pair.first.asImageBitmap(), pair.second.asImageBitmap())
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { state.failed = true }
    }
    return state
}

@Composable
internal fun rememberLutImporter(bench: DarkroomState?, catalog: Catalog, saveOnly: Boolean,
                                closeHub: () -> Unit, apply: (String, Boolean) -> Unit): () -> Unit {
    var uris by rememberSaveable { mutableStateOf(arrayListOf<Uri>()) }
    var version by remember { mutableIntStateOf(0) }
    val choose = rememberStockPicker(images = false) { result ->
        closeHub()
        uris = ArrayList(result.take(LutBatch.LIMIT + 1))
        version++
    }
    if (uris.isNotEmpty()) key(version) {
        val doc = rememberCubeReview(uris, version, bench, catalog)
        LutReviewSheet(doc, bench, catalog, saveOnly, apply, choose) { uris = arrayListOf() }
    }
    return choose
}

@Composable
private fun LutReviewSheet(doc: CubeReviewState, bench: DarkroomState?, catalog: Catalog, saveOnly: Boolean,
                           apply: (String, Boolean) -> Unit, choose: () -> Unit, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val overlays = LocalOverlays.current
    val latestApply by rememberUpdatedState(apply)
    val latestBench by rememberUpdatedState(bench)
    val latestSaveOnly by rememberUpdatedState(saveOnly)
    fun save() {
        if (doc.saving) return
        val rows = doc.rows.filter { it.included }
        if (rows.isEmpty()) return
        val target = doc.review?.takeIf { doc.applyCurrent && !saveOnly && it.included }
        if (target != null && doc.ready(bench) == null) return
        val proof = doc.proof
        val requests = rows.map { FilmEngine.LutRequest(it.file, it.label(catalog), it.profile) }
        doc.progress = ""
        doc.saving = true
        doc.message = null
        scope.launch {
            try {
                val results = withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    FilmEngine.saveLuts(requests) { index ->
                        job.ensureActive()
                        doc.progress = "${index + 1} / ${requests.size} · ${requests[index].name}"
                    }
                }
                val failed = rows.filterIndexed { i, _ -> results[i] == null }
                if (failed.isNotEmpty()) {
                    rows.forEach { it.included = it in failed }
                    doc.search("", catalog)
                    doc.review = failed.first()
                    doc.applyCurrent = false
                    doc.message = tr(R.string.lut_partial, rows.size - failed.size, failed.size)
                    return@launch
                }
                val stock = target?.let { results[rows.indexOf(it)] }
                val canApply = stock != null && !latestSaveOnly && latestBench === bench &&
                    (bench == null || (proof != null && doc.visibleProof(bench) === proof && proof.id == stock.id))
                close()
                if (canApply) {
                    latestApply(stock.id, true)
                    overlays?.toast(tr(R.string.lut_applied, rows.size), stock.name)
                } else overlays?.toast(tr(R.string.lut_saved, rows.size))
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { doc.message = tr(R.string.stock_write_error) }
            finally { doc.saving = false }
        }
    }
    Sheet(true, { if (!doc.saving) close() }, title = tr(R.string.lut_title), foot = {
        val picked = doc.rows.filter { it.included }
        val use = !saveOnly && doc.applyCurrent && doc.review?.included == true
        Btn(tr(R.string.cube_choose), choose, Modifier.weight(1f), BtnKind.Line, enabled = !doc.saving)
        if (doc.rows.isNotEmpty()) {
            val action = when {
                doc.saving -> tr(R.string.stock_saving)
                picked.isEmpty() -> tr(R.string.lut_pick_first)
                use && picked.size == 1 && catalog.film(picked.single().id)?.archived == false -> tr(R.string.lab_apply)
                use && picked.size == 1 -> tr(R.string.stock_save)
                use -> tr(R.string.lut_save_use, picked.size)
                else -> tr(R.string.lut_save, picked.size)
            }
            Btn(action, ::save, Modifier.weight(1.65f), BtnKind.Key, enabled = !doc.saving &&
                picked.isNotEmpty() && (!use || doc.ready(bench) != null))
        }
    }) {
        if (doc.loading || doc.saving) {
            val status = tr(if (doc.loading) R.string.lut_scanning else R.string.stock_saving)
            StockStatus(status, if (doc.saving) doc.progress.substringBefore(" · ") else doc.progress)
            Txt(status, Type.label, color = Ink.Accent)
            Txt(doc.progress, Type.micro, maxLines = 2)
        } else {
            val current = doc.review
            doc.message?.let {
                StockStatus(tr(R.string.lut_title), it)
                Txt(it, Type.label, color = Ink.Rec, maxLines = 4)
            }
            if (doc.rows.isEmpty()) Txt(tr(R.string.stock_lut_hint), Type.body, maxLines = 4)
            LutIssues(doc)
            if (doc.rows.size > 1) LutStrip(doc, bench, catalog)
            if (current != null) {
                LutComparison(doc, bench)
                key(current) { LutSettings(doc, current, catalog, saveOnly) }
            }
        }
    }
}

@Composable
internal fun LutSearch(text: String, hint: String, change: (String) -> Unit) {
    val focus = LocalFocusManager.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        TextEntry(text, change, hint, { focus.clearFocus() }, Modifier.weight(1f))
        if (text.isNotEmpty()) IconButton(Glyph.Close, tr(R.string.lut_clear_search), {
            change(""); focus.clearFocus()
        })
    }
}

@Composable
private fun LutStrip(doc: CubeReviewState, bench: DarkroomState?, catalog: Catalog) {
    val focus = LocalFocusManager.current
    val items = doc.rows
    val listState = rememberLazyListState(items.indexOf(doc.review).coerceAtLeast(0))
    val visible = doc.matching(catalog)
    if (items.size > 8) {
        LutSearch(doc.query, tr(R.string.lut_find)) { doc.search(it, catalog) }
        Gap(height = 6.dp)
        if (doc.query.isNotBlank()) Txt(tr(R.string.lut_matches, visible.size), Type.micro, maxLines = 2)
    }
    LaunchedEffect(doc.query) {
        if (visible.isNotEmpty()) listState.scrollToItem(visible.indexOf(doc.review).coerceAtLeast(0))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Txt(tr(R.string.lut_count, items.count { it.included }, items.size), Type.label, Modifier.weight(1f), maxLines = 2)
        Chip(tr(R.string.lut_safe), false, {
            items.forEach { it.included = it.recommended(catalog) }
            doc.applyCurrent = false
        }, height = 32.dp)
        Chip(tr(R.string.lut_none), false, {
            items.forEach { it.included = false }; doc.applyCurrent = false
        }, height = 32.dp)
    }
    Gap(height = 8.dp)
    if (visible.isEmpty()) {
        StockStatus(tr(R.string.lut_find), tr(R.string.lut_no_match))
        Txt(tr(R.string.lut_no_match), Type.label)
    }
    fun select(item: CubeReview) {
        focus.clearFocus()
        doc.select(item)
    }
    // LazyRow only composes nearby thumbnails. Expose all filtered choices without rendering them.
    val scope = rememberCoroutineScope()
    visible.forEachIndexed { index, item ->
        key(item) {
            FilinControl("${index + 1} · ${item.mark}${item.source}", !doc.saving, "choice", doc.review === item,
                target = item) {
                select(item)
                scope.launch { listState.scrollToItem(index) }
            }
        }
    }
    LazyRow(state = listState, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(visible, key = { it.file.id() }) { item ->
            val active = doc.review === item
            val profile = item.profile
            val look = bench?.look
            val ready = bench?.ready == true
            var image by remember(bench, look, profile, ready) { mutableStateOf<ImageBitmap?>(null) }
            LaunchedEffect(bench, look, profile, ready) {
                if (bench != null && look != null && ready) try {
                    image = doc.thumbnails.withPermit { bench.cubeThumbnail(look, item.file, profile).asImageBitmap() }
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { /* The full preview reports failures independently. */ }
            }
            val shape = RoundedCornerShape(10.dp)
            Column(Modifier.width(100.dp).clip(shape).background(Ink.Well)
                .border(1.dp, if (active) Ink.Accent else Ink.Line2, shape)
                .semantics { selected = active }
                .pressable { select(item) }.padding(5.dp)) {
                if (bench != null) Box(Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(6.dp))) {
                    image?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                }
                Txt(item.mark + item.label(catalog), Type.micro, color = if (item.included || item.caution) Ink.Accent else Ink.GlassDim)
            }
        }
    }
    Gap(height = 8.dp)
}

@Composable
private fun LutComparison(doc: CubeReviewState, bench: DarkroomState?) {
    if (bench == null) return
    // Do not collapse the proof while the new profile renders. Otherwise the sheet
    // clamps its scroll offset and the next tap can land on a different encoding.
    var height by remember(bench) { mutableIntStateOf(0) }
    val pair = doc.visibleProof(bench)
    if (pair != null) {
        Column(Modifier.fillMaxWidth().onSizeChanged { height = it.height }) {
            SplitProof(pair.before, pair.after, tr(R.string.match_before), tr(R.string.cube_after),
                maxHeight = if (doc.rows.size > 1) 172.dp else 214.dp)
        }
    } else Box(Modifier.fillMaxWidth().heightIn(min = with(LocalDensity.current) { height.toDp() }),
        contentAlignment = Alignment.Center) {
        val failed = doc.failed || (!bench.ready && bench.failure != null)
        val status = tr(if (failed) R.string.lab_preview_fail else R.string.lab_preview_running)
        StockStatus(tr(R.string.cube_after), status)
        if (doc.failed && bench.ready) Btn(tr(R.string.proof_retry), { doc.proofAttempt++ }, kind = BtnKind.Line, size = BtnSize.Small)
        else Txt(status, Type.label, color = if (failed) Ink.Rec else Ink.Accent)
    }
}

@Composable
private fun LutSettings(doc: CubeReviewState, current: CubeReview, catalog: Catalog, saveOnly: Boolean) {
    val focus = LocalFocusManager.current
    val existing = catalog.film(current.id)
    val label = when {
        existing == null -> current.file.info.label
        existing.archived -> tr(R.string.lut_restore, existing.name)
        else -> tr(R.string.lut_existing, existing.name)
    }
    StockStatus(current.source, buildList {
        add(label)
        add(current.profile.label)
        if (current.file.info.hald != 0) add(tr(R.string.lut_png_warning))
        if (current.encodingWarning) add(tr(R.string.cube_encoding))
    }.joinToString(" · "))
    SettingRow(current.source, label) {
        Chip(tr(if (current.included) R.string.lut_included else R.string.lut_include), current.included,
            { doc.include(current, !current.included) }, icon = if (current.included) Glyph.Check else null)
    }
    if (current.file.info.hald != 0) Txt(tr(R.string.lut_png_warning), Type.label, color = Ink.Accent, maxLines = 4)
    if (current.encodingWarning) Txt(tr(R.string.cube_encoding), Type.label, color = Ink.Accent, maxLines = 4)
    if (!saveOnly) SettingRow(tr(R.string.lut_use), tr(R.string.lut_use_note),
        Modifier.pressable(current.included) { doc.applyCurrent = !doc.applyCurrent }) {
        Toggle(doc.applyCurrent && current.included, { doc.applyCurrent = it }, tr(R.string.lut_use), enabled = current.included)
    }
    var edit by remember { mutableStateOf(false) }
    val profile = current.profile
    SettingRow(tr(R.string.lut_encoding), profile.label, Modifier.pressable { edit = !edit }) {
        Chip(tr(R.string.lut_adjust), edit, { edit = !edit })
    }
    if (edit) {
        fun set(value: LutProfile) {
            if (profile == value) return
            current.profile = value
            if (catalog.film(current.id) != null) {
                current.included = false
                doc.applyCurrent = false
            }
        }
        CtlGroup(tr(R.string.lut_input))
        Chips(LutEncoding.entries.map { Opt(it.name, "${it.label} →") }, profile.input.name,
            { set(profile.copy(input = LutEncoding.valueOf(it))) }, wrap = true, height = 32.dp)
        Gap(height = 12.dp)
        CtlGroup(tr(R.string.lut_output))
        Chips(LutEncoding.entries.filter { it.display }.map { Opt(it.name, "→ ${it.label}") }, profile.output.name,
            { set(profile.copy(output = LutEncoding.valueOf(it))) }, wrap = true, height = 32.dp)
        Gap(height = 8.dp)
        Txt(tr(R.string.lut_profile_note), Type.micro, color = Ink.GlassDim, maxLines = 6)
    }
    if (existing == null) {
        CtlGroup(tr(R.string.stock_name))
        TextEntry(current.name, { current.name = it }, current.defaultName, { focus.clearFocus() })
    }
}

@Composable
private fun LutIssues(doc: CubeReviewState) {
    if (doc.issues.isEmpty() && doc.ignored == 0) return
    var expanded by remember { mutableStateOf(doc.rows.isEmpty()) }
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        val summary = tr(R.string.lut_issues, doc.issues.size, doc.ignored)
        StockStatus(tr(R.string.lut_title), summary)
        Txt(summary, Type.micro, modifier = Modifier.weight(1f), maxLines = 2)
        if (doc.issues.isNotEmpty()) Chip(tr(R.string.lut_details), expanded, { expanded = !expanded }, height = 30.dp)
    }
    if (expanded) doc.issues.forEach { issue ->
        Txt(issue.label, Type.label, maxLines = 2)
        val reason = when (issue.reason) {
            LutBatch.Reason.Duplicate -> R.string.lut_duplicate
            LutBatch.Reason.Empty -> R.string.lut_empty
            LutBatch.Reason.Limit -> R.string.lut_limit
            LutBatch.Reason.Zip -> R.string.lut_zip
            LutBatch.Reason.File -> R.string.stock_bad_lut
            LutBatch.Reason.Invalid -> when (issue.problem) {
                CubeDraft.Problem.Archive -> R.string.cube_archive
                CubeDraft.Problem.TooLarge -> R.string.cube_too_large
                CubeDraft.Problem.Shaper -> R.string.cube_shaper
                CubeDraft.Problem.Hald -> R.string.lut_png
                CubeDraft.Problem.ThreeDL -> R.string.lut_3dl
                else -> R.string.cube_format
            }
        }
        StockStatus(issue.label, tr(reason))
        Txt(tr(reason), Type.micro, color = if (issue.reason == LutBatch.Reason.Duplicate) Ink.GlassDim else Ink.Accent, maxLines = 6)
        Gap(height = 8.dp)
    }
}
