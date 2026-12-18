package com.spektra.latent.ui.library

import com.spektra.latent.integration.FilinControl
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.spektra.latent.R
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.i18n.tr
import com.spektra.latent.model.Look
import com.spektra.latent.ui.*
import kotlinx.coroutines.ensureActive
import java.util.Locale

/** A separate window keeps both the project selection and the sync sheet underneath intact. */
@Composable
internal fun BatchProofDialog(proof: BatchProof, onDismiss: () -> Unit) {
    var page by remember(proof) { mutableIntStateOf(0) }
    var reference by remember(proof) { mutableStateOf<ProofResult.Ready<ProofPlates>?>(null) }
    var after by remember(proof) { mutableStateOf(true) }
    var detail by remember(proof, page) { mutableStateOf<ProofPhoto?>(null) }
    fun back() { if (detail != null) detail = null else onDismiss() }
    ProofWindow(::back, "batch_proof") { surface ->
        com.spektra.latent.integration.BindPhotoSelection("proof", proof.photos.map { it.frame.id }, proof.photos.first().frame.id)
        Column(surface.padding(horizontal = 10.dp)) {
            // New group = new results and effect. A late completion cannot populate another page.
            key(proof, page) {
                val photos = remember { proof.group(page) }
                val ref = photos.first()
                val results = remember {
                    mutableStateMapOf<Long, ProofResult<ProofPlates>>().apply {
                        reference?.let { put(ref.frame.id, it) }
                    }
                }
                val grid = rememberLazyGridState()
                val current = detail
                val source = results[ref.frame.id] as? ProofResult.Ready
                fun move(next: Int) {
                    reference = source
                    page = next.coerceIn(0, proof.groups - 1)
                }
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (proof.sync && current == null)
                        Btn(tr(R.string.sync_pick_confirm), ::back, Modifier.padding(end = 8.dp), BtnKind.Line, BtnSize.Small)
                    else IconButton(Glyph.Back, tr(R.string.flow_back), ::back)
                    Column(Modifier.weight(1f)) {
                        Txt(current?.frame?.name ?: tr(if (proof.sync) R.string.batch_proof_sync else R.string.batch_proof_title), Type.title)
                        Txt(tr(R.string.batch_proof_group, page + 1, proof.groups, proof.photos.size), Type.micro)
                    }
                    com.spektra.latent.integration.FilinDock()
                    if (current == null && proof.groups > 1) {
                        IconButton(Glyph.Back, tr(R.string.batch_proof_prev), { move(page - 1) }, enabled = page > 0)
                        IconButton(Glyph.Chevron, tr(R.string.batch_proof_next), { move(page + 1) }, enabled = page + 1 < proof.groups)
                    }
                }
                var running by remember { mutableStateOf(true) }
                val context = LocalContext.current.applicationContext
                val lifecycle = LocalLifecycleOwner.current.lifecycle
                LaunchedEffect(lifecycle, running) {
                    if (running) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        renderProofGroup(context, photos, results)
                        ensureActive()
                        running = false
                    }
                }
                val pending = photos.firstOrNull { it.frame.id !in results }
                val failures = results.filterValues { it is ProofResult.Failure }
                fun retry(ids: Set<Long>) {
                    if (running) return
                    ids.forEach { results.remove(it) }
                    running = true
                }
                ProofProgress(results.size, photos.size, failures.size, running, pending?.frame?.name,
                    failures.containsValue(ProofResult.Failure.Memory), onCancel = { running = false },
                    onResume = { running = true }, onRetry = { retry(failures.keys) })

                val beforeLabel = tr(if (proof.sync) R.string.studio_current else R.string.ui_0409)
                val afterLabel = tr(if (proof.sync) R.string.batch_proof_synced else R.string.studio_current)
                if (current != null) {
                    val pair = (results[current.frame.id] as ProofResult.Ready).value
                    ProofCompare(current, pair, if (current != ref) source?.value else null, ref, beforeLabel, afterLabel, after)
                } else {
                    Seg(listOf(Opt("before", beforeLabel), Opt("after", afterLabel)), if (after) "after" else "before",
                        { after = it == "after" }, Modifier.fillMaxWidth().padding(vertical = 6.dp), SegStyle.Workbench, block = true)
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        val columns = minOf(photos.size, when {
                            photos.size == 1 || maxWidth < 240.dp -> 1
                            maxWidth >= 660.dp -> 4
                            maxWidth >= 480.dp -> 3
                            else -> 2
                        })
                        // A square cell can be taller than the entire grid in landscape or split screen.
                        val cell = (maxWidth - 8.dp * (columns - 1)) / columns
                        val imageHeight = minOf(cell, (maxHeight - 58.dp).coerceAtLeast(88.dp))
                        LazyVerticalGrid(GridCells.Fixed(columns), state = grid,
                            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 12.dp)) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Txt(tr(R.string.batch_proof_note), Type.micro, maxLines = 5)
                            }
                            items(photos, key = { it.frame.id }) { photo ->
                                val id = photo.frame.id
                                ProofTile(photo, results[id], imageHeight, photo == ref && photos.size > 1, after,
                                    running, pending == photo, onCompare = { detail = photo }, onRetry = { retry(setOf(id)) })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProofProgress(
    done: Int, total: Int, failed: Int, running: Boolean, file: String?, memory: Boolean,
    onCancel: () -> Unit, onResume: () -> Unit, onRetry: () -> Unit,
) {
    val progress = done.toFloat() / total
    Row(Modifier.fillMaxWidth().heightIn(min = 42.dp), verticalAlignment = Alignment.CenterVertically) {
        val state = when {
            done == total -> tr(R.string.batch_proof_done, done - failed)
            running -> tr(R.string.batch_proof_progress, done, total)
            else -> tr(if (memory) R.string.batch_proof_memory else R.string.ui_0238) + " · $done/$total"
        }
        val error = if (failed == 0) "" else " · " + tr(R.string.flow_batch_failed, failed)
        Column(Modifier.weight(1f).padding(end = 4.dp)) {
            Txt(state + error, Type.label, color = if (failed > 0) Ink.Accent else Ink.Text, maxLines = 2)
            if (running && file != null) Txt(file, Type.micro)
        }
        when {
            running && done < total -> Btn(tr(R.string.ui_0057), onCancel, kind = BtnKind.Line, size = BtnSize.Small)
            failed > 0 && (done == total || memory) -> Btn(tr(R.string.ui_0033), onRetry, kind = BtnKind.Line, size = BtnSize.Small)
            done < total -> Btn(tr(R.string.batch_proof_resume), onResume, kind = BtnKind.Line, size = BtnSize.Small)
        }
    }
    Box(Modifier.fillMaxWidth().height(3.dp).background(Ink.Line).progressSemantics(progress)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(Ink.Accent))
    }
}

private fun Look.proofLabel(): String {
    val stock = shortName(FilmEngine.catalog.film(film)?.name ?: film)
    return String.format(Locale.ROOT, "%+.2f EV · %s", exposure, stock)
}

@Composable
private fun ProofTile(
    photo: ProofPhoto, result: ProofResult<ProofPlates>?, height: Dp, reference: Boolean, after: Boolean,
    running: Boolean, next: Boolean, onCompare: () -> Unit, onRetry: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    val ready = (result as? ProofResult.Ready)?.value
    if (ready != null) FilinControl("${tr(R.string.lab_compare)} · ${photo.frame.id}", target = photo.frame.id) { onCompare() }
    else if (!running && result is ProofResult.Failure) {
        FilinControl("${tr(R.string.ui_0033)} · ${photo.frame.id}", target = photo.frame.id) { onRetry() }
    }
    val action = when {
        ready != null -> Modifier.clickable(onClickLabel = tr(R.string.lab_compare), onClick = onCompare)
        !running && result is ProofResult.Failure -> Modifier.clickable(onClickLabel = tr(R.string.ui_0033), onClick = onRetry)
        else -> Modifier
    }
    Column(Modifier.clip(shape).background(Ink.Card).then(if (reference) Modifier.border(1.dp, Ink.Accent, shape) else Modifier).then(action)) {
        Box(Modifier.fillMaxWidth().height(height).background(if (ready != null) Color.Black else Ink.Well), contentAlignment = Alignment.Center) {
            if (ready != null) {
                Image(if (after) ready.after else ready.before, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                if (ready.embedded) Txt(tr(R.string.batch_proof_embedded), Type.micro,
                    Modifier.align(Alignment.BottomCenter).background(Color.Black.copy(alpha = .8f)).padding(3.dp), color = Ink.OnPhoto)
            } else {
                val message = when (result) {
                    ProofResult.Failure.Source -> R.string.batch_proof_source_error
                    ProofResult.Failure.Render -> R.string.batch_proof_render_error
                    ProofResult.Failure.Memory -> R.string.batch_proof_memory
                    else -> if (!running) R.string.batch_proof_paused else if (next) R.string.proof_running else R.string.batch_proof_waiting
                }
                Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Txt(tr(message), Type.label, color = if (result != null || running && next) Ink.Accent else Ink.Dim,
                        maxLines = 2, align = TextAlign.Center)
                    if (result != null && !running) Txt(tr(R.string.ui_0033), Type.label)
                }
            }
            if (reference) Txt(tr(R.string.batch_proof_reference), Type.micro,
                Modifier.align(Alignment.TopStart).background(Ink.Amber).padding(horizontal = 6.dp, vertical = 2.dp), color = Ink.AmberInk)
            Box(Modifier.align(Alignment.TopEnd)) { PhotoBadge(photo.frame, compact = true) }
        }
        Column(Modifier.padding(horizontal = 7.dp, vertical = 5.dp)) {
            Txt("${photo.frame.number} · ${photo.frame.name}", Type.label)
            val look = if (after) photo.after else photo.before
            Txt(look?.proofLabel() ?: tr(R.string.ui_0409), Type.micro)
        }
    }
}

@Composable
private fun ColumnScope.ProofCompare(
    photo: ProofPhoto, plates: ProofPlates, reference: ProofPlates?, ref: ProofPhoto, beforeLabel: String, afterLabel: String, after: Boolean,
) {
    var match by remember(photo) { mutableStateOf(reference != null) }
    if (reference != null) {
        Seg(listOf(Opt("pair", tr(R.string.batch_proof_pair)), Opt("match", tr(R.string.batch_proof_match))),
            if (match) "match" else "pair", { match = it == "match" },
            Modifier.fillMaxWidth().padding(vertical = 6.dp), SegStyle.Workbench, block = true)
    }
    val pinned = reference?.takeIf { match }
    val unchanged = photo.before == photo.after
    // Reference comparison follows the grid switch; the before/after pair always shows both grades.
    val left = if (pinned != null) tr(R.string.flow_source, ref.frame.name) else beforeLabel
    val right = when {
        unchanged -> tr(R.string.batch_proof_reference)
        pinned != null && !after -> beforeLabel
        else -> afterLabel
    }
    val leftImage = if (pinned == null) plates.before else if (after) pinned.after else pinned.before
    val rightImage = if (pinned != null && !after) plates.before else plates.after
    if (!unchanged) com.spektra.latent.integration.BindFilinProof(leftImage, rightImage, left, right)
    @Composable fun Plate(image: ImageBitmap, label: String, modifier: Modifier) {
        Column(modifier) {
            Txt(label, Type.label, Modifier.padding(vertical = 4.dp), color = Ink.Accent)
            Image(image, label, Modifier.weight(1f).fillMaxWidth().background(Color.Black), contentScale = ContentScale.Fit)
        }
    }
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(bottom = 8.dp)) {
        if (unchanged) Plate(plates.after, right, Modifier.fillMaxSize())
        else if (maxWidth > maxHeight) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Plate(leftImage, left, Modifier.weight(1f).fillMaxHeight())
            Plate(rightImage, right, Modifier.weight(1f).fillMaxHeight())
        } else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Plate(leftImage, left, Modifier.weight(1f).fillMaxWidth())
            Plate(rightImage, right, Modifier.weight(1f).fillMaxWidth())
        }
    }
}
