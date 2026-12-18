package com.spektra.latent.ui.library

import com.spektra.latent.integration.FilinControl
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.spektra.latent.R
import com.spektra.latent.data.*
import com.spektra.latent.i18n.tr
import com.spektra.latent.ui.*
import com.spektra.latent.ui.darkroom.recipeLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal fun PhotoFilter.label() = tr(when (this) {
    PhotoFilter.All -> R.string.flow_all
    PhotoFilter.Picks -> R.string.flow_picks
    PhotoFilter.Rated -> R.string.flow_rated
    PhotoFilter.Edited -> R.string.ui_0858
    PhotoFilter.Untouched -> R.string.ui_0859
    PhotoFilter.Rejected -> R.string.flow_rejected
})

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PhotoFilters(frames: List<Frame>, filter: PhotoFilter, change: (PhotoFilter) -> Unit) {
    val counts = remember(frames) { PhotoFilter.entries.associateWith { f -> frames.count(f::accepts) } }
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (item in PhotoFilter.entries) {
            val active = item == filter
            Row(Modifier.height(40.dp).clip(CircleShape)
                .background(if (active) Ink.AccentSoft else Color.Transparent)
                .clickable { change(item) }.semantics { selected = active }.padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(item.label(), Type.label, color = if (active) Ink.Accent else Ink.Dim)
                Txt(counts.getValue(item).toString(), Type.numSmall, color = if (active) Ink.Accent else Ink.Dim)
            }
        }
    }
}

@Composable
internal fun PhotoBadge(frame: Frame, compact: Boolean = false) {
    if (frame.pick == Pick.None && frame.rating == 0) return
    val rejected = frame.pick == Pick.Reject
    val mark = when (frame.pick) {
        Pick.Keep -> tr(R.string.flow_picks)
        Pick.Reject -> tr(R.string.flow_rejected)
        Pick.None -> ""
    }
    Row(Modifier.padding(if (compact) 1.dp else 6.dp).clip(CircleShape).background(Color.Black.copy(alpha = .76f))
        .semantics { contentDescription = listOfNotNull(mark.ifEmpty { null },
            tr(R.string.flow_stars, frame.rating).takeIf { frame.rating > 0 }).joinToString(" · ") }
        .padding(horizontal = if (compact) 3.dp else 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        if (frame.pick != Pick.None) Icon(if (rejected) Glyph.Close else Glyph.Flag,
            tint = if (rejected) Color(0xFFFF8989) else Ink.Amber, size = if (compact) 10.dp else 14.dp)
        if (frame.rating > 0 && (!compact || frame.pick == Pick.None)) {
            Icon(Glyph.Starred, tint = Ink.Amber, size = if (compact) 10.dp else 13.dp)
            Txt(frame.rating.toString(), Type.numMicro, color = Color.White)
        }
    }
}

@Composable
internal fun MarkSheet(visible: Boolean, library: Library, projectId: Long, frames: List<Frame>,
                       onDismiss: () -> Unit, onSaved: () -> Unit = onDismiss) {
    val scope = rememberCoroutineScope()
    val overlays = LocalOverlays.current
    // null leaves mixed values unchanged. None and zero explicitly clear them.
    var pick by remember(visible) { mutableStateOf<Pick?>(null) }
    var rating by remember(visible) { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    Sheet(visible, { if (!busy) onDismiss() }, title = tr(R.string.flow_mark_count, frames.size), foot = {
        Btn(tr(R.string.ui_0044), {
            if (busy) return@Btn
            val ids = frames.map { it.id }
            busy = true
            scope.launch {
                try {
                    val count = library.mark(projectId, ids, pick, rating)
                    if (count > 0) onSaved() else overlays?.toast(tr(R.string.flow_stale))
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { overlays?.toast(tr(R.string.project_save_failed)) }
                finally { busy = false }
            }
        }, Modifier.weight(1f), BtnKind.Key, enabled = !busy && frames.isNotEmpty() && (pick != null || rating != null))
    }) {
        val flag = pick ?: frames.map { it.pick }.distinct().singleOrNull()
        val stars = rating ?: frames.map { it.rating }.distinct().singleOrNull()
        Seg(listOf(Opt(Pick.None.name, tr(R.string.flow_neutral)), Opt(Pick.Keep.name, tr(R.string.flow_picks)),
            Opt(Pick.Reject.name, tr(R.string.flow_rejected))), flag?.name,
            { if (!busy) pick = Pick.valueOf(it) }, Modifier.fillMaxWidth(), style = SegStyle.Workbench, block = true)
        Gap(height = 12.dp)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            for (n in 1..5) {
                val on = n <= (stars ?: 0)
                IconButton(if (on) Glyph.Starred else Glyph.Star, tr(R.string.flow_stars, n), { rating = n },
                    Modifier.weight(1f), tint = if (on) Ink.Accent else Ink.GlassDim, enabled = !busy)
            }
            IconButton(Glyph.Close, tr(R.string.flow_unrate), { rating = 0 }, enabled = !busy)
        }
        Txt(tr(R.string.flow_mark_note), Type.label, Modifier.padding(top = 10.dp), color = Ink.GlassDim, maxLines = 4)
    }
}

@Composable
internal fun BoxScope.BatchBar(count: Int, onMark: () -> Unit, onSync: () -> Unit, onRecipes: () -> Unit,
                               onProof: () -> Unit, onMore: () -> Unit, onPrint: () -> Unit) {
    Row(Modifier.align(Alignment.BottomCenter)
        .padding(start = GAP + leftInset(), end = GAP + rightInset(), bottom = GAP + bottomInset())
        .widthIn(max = LocalScale.current.tray).fillMaxWidth().glass(28.dp, GlassTone.Strong).padding(6.dp)) {
        @Composable fun Action(icon: Glyph, label: Int, click: () -> Unit, enabled: Boolean = count > 0, key: Boolean = false) {
            FilinControl(tr(label), enabled, target = count) { click() }
            val ink = when { !enabled -> Ink.Faint; key -> Ink.AmberInk; else -> Ink.GlassText }
            Column(Modifier.weight(1f).clip(RoundedCornerShape(22.dp))
                .background(if (key && enabled) Ink.Amber else Color.Transparent).clickable(enabled = enabled, onClick = click)
                .heightIn(min = 54.dp).padding(vertical = 5.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
                Icon(icon, tint = ink, size = 19.dp)
                Txt(tr(label), Type.micro, color = ink)
            }
        }
        Action(Glyph.Flag, R.string.flow_mark, onMark)
        Action(Glyph.Compare, R.string.batch_proof_short, onProof)
        Action(Glyph.Sync, R.string.flow_sync, onSync, enabled = count >= 2)
        Action(Glyph.Recipe, R.string.flow_recipe, onRecipes)
        Action(Glyph.More, R.string.flow_more, onMore)
        Action(Glyph.Download, R.string.ui_0381, onPrint, key = true)
    }
}

private fun SyncPart.label() = tr(when (this) {
    SyncPart.Film -> R.string.flow_sync_film
    SyncPart.Tone -> R.string.flow_sync_tone
    SyncPart.Finish -> R.string.flow_sync_finish
    SyncPart.Exposure -> R.string.flow_sync_ev
    SyncPart.Balance -> R.string.flow_sync_wb
    SyncPart.Border -> R.string.flow_sync_edge
    SyncPart.Optics -> R.string.flow_sync_optics
})

@Composable
private fun ChoiceRow(label: String, on: Boolean, enabled: Boolean, toggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(enabled = enabled, onClick = toggle)
        .semantics { selected = on }, verticalAlignment = Alignment.CenterVertically) {
        Txt(label, Type.body, Modifier.weight(1f).padding(end = 6.dp), color = Ink.GlassText, maxLines = 2)
        Toggle(on, { toggle() }, label, enabled = enabled)
    }
}

@Composable
internal fun SyncSheet(visible: Boolean, library: Library, selected: List<Frame>, onDismiss: () -> Unit,
                       fixedReference: Boolean = false, onDone: (List<Long>) -> Unit) {
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    // Don't silently refresh the comparison while the user is deciding what to overwrite.
    // Library.sync validates these exact revisions again under the catalogue lock.
    val snapshot = remember(visible) { if (visible) selected.toList() else emptyList() }
    var sourceId by remember(visible) { mutableStateOf(snapshot.firstOrNull()?.id) }
    var parts by remember(visible) { mutableStateOf(SyncPart.defaults) }
    var textureOnly by remember(visible) { mutableStateOf(false) }
    var includeEdited by remember(visible, sourceId, textureOnly) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val source = snapshot.firstOrNull { it.id == sourceId }
    var smart by remember(visible) { mutableStateOf(false) }
    var readings by remember(visible, smart) { mutableStateOf<Map<Long,SceneMeter>?>(null) }
    var measured by remember(visible, smart) { mutableIntStateOf(0) }
    val metering = smart && readings == null
    LaunchedEffect(visible, smart) {
        if (visible && smart) readings = meterPhotos(snapshot) { measured = it }
    }
    val plan = remember(snapshot, sourceId, parts, includeEdited, smart, readings, textureOnly) {
        if (source == null) null else SyncPlan(source, snapshot, parts, includeEdited, readings, textureOnly)
    }
    val count = plan?.changes?.size ?: 0
    var preview by remember(visible) { mutableStateOf<BatchProof?>(null) }
    preview?.let { BatchProofDialog(it) { preview = null } }
    Sheet(visible, { if (!busy) onDismiss() }, title = tr(R.string.flow_sync_title), foot = {
        Btn(tr(R.string.sync_pick_back), onDismiss, Modifier.weight(1f), BtnKind.Line, enabled = !busy)
        val action = when {
            busy -> tr(R.string.stock_saving)
            metering -> tr(R.string.studio_meter, measured, snapshot.size)
            count == 0 -> tr(R.string.sync_no_targets)
            else -> tr(R.string.sync_confirm, count)
        }
        Btn(action, {
            if (busy || metering || plan == null) return@Btn
            busy = true
            scope.launch {
                try {
                    val changed = library.sync(plan)
                    if (changed > 0) onDone(plan.changes.map { it.first.id }) else {
                        onDismiss()
                        overlays?.toast(tr(R.string.flow_stale))
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { overlays?.toast(tr(R.string.project_save_failed)) }
                finally { busy = false }
            }
        }, Modifier.weight(1.5f), BtnKind.Key, enabled = count > 0 && !busy && !metering)
    }) {
        if (source == null || plan == null) return@Sheet
        Txt(tr(R.string.flow_source, source.name), Type.body, color = Ink.GlassText)
        Txt(recipeLine(source.look), Type.label, color = Ink.Accent)
        if (!fixedReference) LazyRow(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(snapshot, key = { it.id }) { frame ->
                val active = source.id == frame.id
                FilinControl(frame.name, !busy, "choice", active, target = frame.id) { sourceId = frame.id }
                Box(Modifier.size(55.dp).clip(RoundedCornerShape(9.dp))
                    .clickable(enabled = !busy) { sourceId = frame.id }
                    .semantics { contentDescription = frame.name; this.selected = active }) {
                    FileImage(frame.thumb, Modifier.fillMaxSize(), photoId = frame.id)
                    if (!active) PhotoBadge(frame, compact = true)
                    if (active) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .45f)), contentAlignment = Alignment.Center) {
                        Icon(Glyph.Check, tint = Ink.Amber, size = 26.dp)
                    }
                }
            }
        }
        // The count covers checked groups only. Other differences still need explicit consent.
        val missing = if (metering) emptySet() else plan.otherDifferences
        if (!metering && (count == 0 || missing.isNotEmpty())) {
            val hint = when {
                missing.isNotEmpty() -> {
                    val groups = missing.sortedBy { it != SyncPart.Border }.joinToString(" · ") { it.label() }
                    tr(R.string.photo_sync_unchecked, groups)
                }
                plan.eligibleCount == 0 && plan.protected > 0 -> tr(R.string.sync_protected_hint)
                textureOnly -> tr(R.string.sync_texture_hint)
                plan.eligibleCount == 0 -> tr(R.string.sync_rejected_hint)
                parts.isEmpty() && !smart -> tr(R.string.sync_choose_parts)
                !includeEdited && plan.protected > 0 -> tr(R.string.sync_protected_hint)
                else -> tr(R.string.sync_equal_hint)
            }
            FilinControl(tr(R.string.flow_sync_title), enabled = false, type = "status", state = hint) {}
            Txt(hint, Type.label, Modifier.padding(vertical = 8.dp), color = Ink.Amber, maxLines = 10)
            if (missing.isNotEmpty()) Btn(tr(R.string.sync_include_parts), { parts = parts + missing },
                Modifier.fillMaxWidth(), BtnKind.Line, BtnSize.Small, enabled = !busy)
        }
        if (plan.protected > 0) {
            ChoiceRow(tr(R.string.flow_include_edited, plan.protected), includeEdited, !busy) {
                includeEdited = !includeEdited
            }
        }
        if (plan.rejected > 0) Txt(tr(R.string.flow_skipped, plan.rejected), Type.label, color = Ink.GlassDim)
        if (textureOnly || (source.look.lut && snapshot.any { it.id != source.id && it.look.lut && it.pick != Pick.Reject })) {
            ChoiceRow(tr(R.string.lut_sync_only), textureOnly, !busy) {
                smart = false
                textureOnly = !textureOnly
            }
            if (textureOnly) Txt(tr(if (source.look.lut) R.string.lut_sync_note else R.string.lut_sync_choose),
                Type.label, Modifier.padding(bottom = 8.dp), color = Ink.GlassDim, maxLines = 4)
        }
        if (count > 0) Btn(tr(R.string.batch_proof_sync), {
            if (!busy && !metering) preview = BatchProof.sync(plan)
        }, Modifier.fillMaxWidth(), BtnKind.Line, BtnSize.Small, icon = Glyph.Compare,
            enabled = count > 0 && !busy && !metering)
        if (textureOnly) return@Sheet
        Gap(height = 4.dp)
        ChoiceRow(tr(R.string.studio_smart), smart, !busy) { smart = !smart }
        if (smart) {
            val values = readings
            val label = when {
                values == null -> tr(R.string.studio_meter, measured, snapshot.size)
                source.id !in values -> tr(R.string.studio_meter_fail)
                else -> {
                    val targets = snapshot.filter { it.id != source.id && it.pick != Pick.Reject && (includeEdited || !it.edited) }
                    val usable = targets.mapNotNull { values[it.id] }
                    val ref = values.getValue(source.id)
                    val wb = usable.count { it.warm != null && it.magenta != null && ref.warm != null && ref.magenta != null }
                    tr(R.string.studio_meter_report, usable.size, wb, targets.size)
                }
            }
            Txt(label, Type.label, color = Ink.Accent, maxLines = 4)
        } else Txt(tr(R.string.studio_smart_info), Type.micro, color = Ink.GlassDim, maxLines = 3)
        SyncPart.entries.forEach { part ->
            if (smart && (part == SyncPart.Exposure || part == SyncPart.Balance)) return@forEach
            ChoiceRow(part.label(), part in parts, !busy) { parts = if (part in parts) parts - part else parts + part }
        }
        Txt(tr(if (fixedReference) R.string.sync_locked_note else R.string.flow_sync_note), Type.micro, Modifier.padding(top = 8.dp), color = Ink.GlassDim, maxLines = 4)
    }
}
