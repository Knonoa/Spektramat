package com.spektra.latent.ui.library

import com.spektra.latent.integration.FilinControl
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.R
import com.spektra.latent.data.Roll
import com.spektra.latent.i18n.tr
import com.spektra.latent.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun defaultFilmLabel(id: String?): String {
    val catalog by FilmEngine.catalogFlow.collectAsStateWithLifecycle()
    if (id == null) return tr(R.string.flow_auto)
    val stock = catalog.film(id)?.takeUnless { it.archived } ?: return tr(R.string.flow_missing)
    return (if (stock.lut) "LUT · " else "") + if (stock.custom) stock.name else shortName(stock.name)
}

/** The same name and notes editor is used for new, existing and tethered projects. */
@Composable
internal fun ProjectEditor(
    visible: Boolean, onDismiss: () -> Unit, project: Roll? = null, openFilm: Boolean = false,
    submitLabel: String? = null, onSave: suspend (String, String, String?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val overlays = LocalOverlays.current
    var name by rememberSaveable(visible, project?.id) { mutableStateOf(project?.name.orEmpty()) }
    var notes by rememberSaveable(visible, project?.id) { mutableStateOf(project?.notes.orEmpty()) }
    var defaultFilm by rememberSaveable(visible, project?.id) { mutableStateOf(project?.defaultFilm) }
    var expanded by rememberSaveable(visible, project?.id) { mutableStateOf(openFilm) }
    var busy by remember { mutableStateOf(false) }
    fun save() {
        if (busy || name.isBlank()) return
        busy = true
        scope.launch {
            try {
                onSave(name.trim(), notes.trim(), defaultFilm)
                onDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                overlays?.toast(tr(R.string.project_save_failed), tr(R.string.ui_0281))
            } finally {
                busy = false
            }
        }
    }
    Sheet(visible, { if (!busy) onDismiss() }, title = tr(if (project == null) R.string.ui_0527 else R.string.project_edit),
        foot = {
            Btn(submitLabel ?: tr(if (project == null) R.string.ui_0556 else R.string.ui_0044), ::save,
                Modifier.weight(1f), BtnKind.Key, enabled = !busy && name.isNotBlank())
        },
    ) {
        Txt(tr(R.string.ui_0558), Type.micro, color = Ink.GlassDim)
        Gap(height = 6.dp)
        TextEntry(name, { if (!busy) name = it }, tr(R.string.ui_0558), ::save, limit = 100)
        Gap(height = 16.dp)
        Txt(tr(R.string.project_notes), Type.micro, color = Ink.GlassDim)
        Gap(height = 6.dp)
        TextEntry(notes, { if (!busy) notes = it }, tr(R.string.project_notes_hint), {}, limit = 500, lines = 3)
        Gap(height = 12.dp)
        val catalog by FilmEngine.catalogFlow.collectAsStateWithLifecycle()
        SheetRow(Glyph.Film, tr(R.string.flow_default), defaultFilmLabel(defaultFilm)) { expanded = !expanded }
        if (expanded) {
            StockRail(remember(catalog) { filmStocks(catalog) }, defaultFilm.orEmpty(),
                { if (!busy) defaultFilm = it }, cartridgeArt = true)
            Gap(height = 8.dp)
            Btn(tr(R.string.flow_clear_default), { defaultFilm = null }, Modifier.fillMaxWidth(),
                size = BtnSize.Small, enabled = !busy && defaultFilm != null)
            Gap(height = 8.dp)
        }
        Txt(tr(R.string.flow_future), Type.micro, color = Ink.GlassDim, maxLines = 3)
    }
}

@Composable
internal fun ProjectSwitcher(
    visible: Boolean, onDismiss: () -> Unit, rolls: List<Roll>, current: Roll?, visibleCount: Int,
    onSelect: (Long?) -> Unit, onCreate: () -> Unit, onRestore: (Roll) -> Unit,
) {
    var search by rememberSaveable(visible) { mutableStateOf("") }
    val hidden = current != null && current.frames.size > visibleCount
    Sheet(visible, onDismiss, title = tr(R.string.project_switch), foot = {
        Btn(tr(R.string.ui_0527), onCreate, Modifier.weight(1f), BtnKind.Key, icon = Glyph.Plus)
    }) {
        if (rolls.size > 7) {
            TextEntry(search, { search = it }, tr(R.string.project_find), {}, limit = 100)
            Gap(height = 6.dp)
        }
        val term = if (rolls.size > 7) search.trim() else ""
        val matches = if (term.isEmpty()) rolls else rolls.filter {
            it.name.contains(term, ignoreCase = true) || it.notes.contains(term, ignoreCase = true)
        }
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
            if (term.isEmpty()) item(key = "all") {
                ProjectOption(null, current == null, rolls.sumOf { it.frames.size }) { onSelect(null) }
            }
            if (hidden && term.isEmpty()) item(key = "restore") {
                SheetRow(Glyph.Undo, tr(R.string.project_restore, current.frames.size), current.name) { onRestore(current) }
            }
            if (matches.isEmpty() && term.isNotEmpty()) item {
                Txt(tr(R.string.project_no_match), Type.body, Modifier.padding(vertical = 16.dp), color = Ink.GlassDim)
            }
            items(matches, key = { it.id }) { roll ->
                ProjectOption(roll, roll.id == current?.id, roll.frames.size) { onSelect(roll.id) }
            }
        }
    }
}

@Composable
private fun ProjectOption(roll: Roll?, active: Boolean, count: Int, onSelect: () -> Unit) {
    FilinControl(roll?.name ?: tr(R.string.project_all), type = "choice", state = active, target = roll?.id) { onSelect() }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .then(if (active) Modifier.background(Ink.Accent.copy(alpha = .12f)) else Modifier)
            .clickable(onClick = onSelect).semantics { selected = active }.padding(10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)).background(Ink.Well), contentAlignment = Alignment.Center) {
            val cover = roll?.frames?.firstOrNull()
            if (cover != null) FileImage(cover.thumb, Modifier.fillMaxSize())
            else Icon(if (roll == null) Glyph.Album else Glyph.Folder, tint = Ink.GlassDim, size = 20.dp)
        }
        Column(Modifier.weight(1f)) {
            Txt(roll?.name ?: tr(R.string.project_all), Type.body, color = Ink.GlassText)
            val total = tr(R.string.ui_0526, count)
            val notes = roll?.notes.orEmpty()
            Txt(if (notes.isBlank()) total else tr(R.string.project_preview, total, notes), Type.micro, color = Ink.GlassDim)
        }
        if (active) Icon(Glyph.Check, tint = Ink.Accent, size = 18.dp)
    }
}
