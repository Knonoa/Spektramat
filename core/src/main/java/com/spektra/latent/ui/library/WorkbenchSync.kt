package com.spektra.latent.ui.library

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.spektra.latent.R
import com.spektra.latent.data.*
import com.spektra.latent.i18n.tr
import com.spektra.latent.ui.*

/** Keep the editor composed. Neither backing out of a proof nor changing targets writes a look. */
@Composable
internal fun WorkbenchSync(
    library: Library, roll: Roll, reference: Frame, importing: Boolean,
    transfer: PhotoImport, onAdd: () -> Unit, onRetry: (PhotoImport.Result) -> Unit,
    onCancel: () -> Unit, onDone: (List<Long>) -> Unit,
) {
    val available = remember(roll, reference.id) {
        roll.frames.filter { it.id != reference.id && it.pick != Pick.Reject }.sortedByDescending { it.taken }
    }
    val skipped = roll.frames.size - available.size - 1
    val targets = remember(available) { available.associateBy { it.id } }
    var selection by rememberSaveable(reference.id) { mutableStateOf(emptyList<Long>()) }
    val ids = remember(selection, targets) { selection.filter { it in targets } }
    val order = remember(ids) { ids.withIndex().associate { (i, id) -> id to i + 1 } }
    val result = transfer.result
    val merging = result != null && !result.delivered
    val busy = transfer.progress != null || merging
    LaunchedEffect(result, roll, ids) {
        if (result != null && !result.delivered) {
            if (result.target.frameId != reference.id || result.target.projectId != roll.id) {
                transfer.clear()
                return@LaunchedEffect
            }
            // The last publish can arrive one composition after the import result.
            if (library.rolls.value.firstOrNull { it.id == roll.id } != roll) return@LaunchedEffect
            selection = (ids + result.added.filter(targets::containsKey)).distinct()
            result.delivered = true
        } else if (ids != selection) selection = ids
    }
    var confirming by remember(reference.id) { mutableStateOf(false) }
    fun back() {
        if (confirming) confirming = false
        else if (transfer.progress != null) transfer.stop()
        else onCancel()
    }
    ProofWindow(::back, "sync") { surface ->
        com.spektra.latent.integration.BindPhotoSelection("sync", ids, reference.id) { next ->
            require(!busy && !confirming && next.all(targets::containsKey)) { tr(R.string.workflow_verify_targets) }
            selection = next
        }
        Box(surface) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp).heightIn(min = 52.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(Glyph.Back, tr(R.string.flow_back), ::back, enabled = !busy)
                    Txt(tr(R.string.sync_pick_targets), Type.title, Modifier.weight(1f))
                    com.spektra.latent.integration.FilinDock()
                    if (available.isNotEmpty()) {
                        val all = ids.size == available.size
                        Btn(tr(if (all) R.string.ui_0560 else R.string.flow_select_all), {
                            selection = if (all) emptyList() else (ids + targets.keys).distinct()
                        }, size = BtnSize.Small, enabled = !busy)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FileImage(reference.thumb, Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)), photoId = reference.id)
                    Column(Modifier.weight(1f)) {
                        Txt(tr(R.string.flow_source, reference.name), Type.body, color = Ink.Accent)
                        Txt(roll.name, Type.label, color = Ink.Dim)
                    }
                    if (available.isNotEmpty()) IconButton(Glyph.Plus, tr(R.string.project_import), onAdd,
                        enabled = !importing && !busy)
                }
                ImportStatus(transfer, importing || busy, retry = onRetry)
                LazyVerticalGrid(GridCells.Adaptive(106.dp), Modifier.weight(1f).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                            Txt(tr(if (available.isEmpty()) R.string.sync_pick_empty else R.string.sync_pick_hint),
                                Type.label, color = Ink.Dim, maxLines = 4)
                            if (skipped > 0) Txt(tr(R.string.flow_skipped, skipped), Type.label, color = Ink.Dim)
                        }
                    }
                    items(available, key = { it.id }) { f ->
                        val chosen = f.id in order
                        Tile(true, chosen, f.raw, edited = f.edited, orderNumber = order[f.id],
                            onClick = { if (!busy) selection = if (chosen) ids - f.id else ids + f.id }) {
                            Box(Modifier.fillMaxSize().semantics { contentDescription = f.name }) {
                                FileImage(f.thumb, Modifier.fillMaxSize(), photoId = f.id)
                                PhotoBadge(f)
                            }
                        }
                    }
                }
                Row(Modifier.align(Alignment.CenterHorizontally).widthIn(max = LocalScale.current.sheet)
                    .fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Btn(tr(R.string.lab_cancel), onCancel, Modifier.weight(1f), BtnKind.Line, enabled = !busy)
                    if (available.isEmpty()) Btn(tr(R.string.project_import), onAdd,
                        Modifier.weight(1.55f), BtnKind.Key, icon = Glyph.Plus, enabled = !importing && !busy)
                    else Btn(if (ids.isEmpty()) tr(R.string.sync_pick_zero) else tr(R.string.sync_pick_next, ids.size),
                        { confirming = true }, Modifier.weight(1.55f), BtnKind.Key, enabled = !busy && ids.isNotEmpty())
                }
            }
            SyncSheet(confirming, library, listOf(reference) + ids.mapNotNull(targets::get),
                { confirming = false }, fixedReference = true, onDone = onDone)
        }
    }
}
