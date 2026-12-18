package com.spektra.latent.ui.darkroom

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.spektra.latent.LatentApp
import com.spektra.latent.R
import com.spektra.latent.Startup
import com.spektra.latent.engine.*
import com.spektra.latent.i18n.tr
import com.spektra.latent.integration.FilinControl
import com.spektra.latent.integration.LocalFilinActions
import com.spektra.latent.ui.*
import kotlinx.coroutines.*
import kotlin.math.roundToInt

/** One manager for camera, tether and workbench. Managing a stock never selects it implicitly. */
@Composable
internal fun StockLibrary(
    selected: FilmStock?, catalog: Catalog, apply: (String) -> Unit,
    inspect: (String) -> Unit, pair: () -> Unit, importLuts: () -> Unit, modifier: Modifier,
) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    val latest by rememberUpdatedState(apply)
    var open by rememberSaveable { mutableStateOf(false) }
    var stockId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var trash by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("all") }
    var name by rememberSaveable { mutableStateOf("") }
    var size by rememberSaveable { mutableIntStateOf(33) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<StockLab.Error?>(null) }
    val stock = stockId?.let(catalog::film)
    val mine = remember(catalog) { catalog.stocks.filter { it.custom }.sortedByDescending { it.favorite } }
    fun show(item: FilmStock? = null) {
        stockId = item?.id
        open = true; confirm = false; error = null; report = null
        name = item?.name.orEmpty()
    }
    fun close() { if (!busy) { open = false; confirm = false } }
    fun task(message: Int, block: suspend () -> Unit) {
        if (busy) return
        busy = true; error = null; report = null
        scope.launch {
            try { block() }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { error = tr(message) }
            finally { busy = false }
        }
    }
    fun edit(item: FilmStock, rename: String? = null, star: Boolean? = null, archive: Boolean? = null) {
        task(R.string.stock_write_error) {
            val changed = withContext(Dispatchers.IO) { FilmEngine.editStock(item.id, rename, star, archive) }
            if (archive != null) {
                if (archive) overlays?.toast(tr(R.string.lab_archived), changed.name)
                trash = false; show()
            } else if (rename != null) name = changed.name
        }
    }
    val restore = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri == null) overlays?.toast(tr(R.string.ui_0238))
        else task(R.string.lab_import_bad) {
            val imported = withContext(Dispatchers.IO) {
                requireNotNull(resolver.openInputStream(uri)).buffered().use(FilmEngine::importStock)
            }
            open = false
            latest(imported.id)
            overlays?.toast(tr(if (catalog.film(imported.id) == null) R.string.stock_applied else R.string.stock_duplicate), imported.name)
        }
    }
    fun importStock() = overlays.openStockPicker(R.string.lab_import) { restore.launch(arrayOf("*/*")) }
    val backup = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri ->
        if (uri != null && stock != null) task(R.string.lab_export_fail) {
            withContext(Dispatchers.IO) {
                requireNotNull(resolver.openOutputStream(uri, "wt")).buffered().use { FilmEngine.exportStock(stock.id, it) }
            }
            overlays?.toast(tr(R.string.lab_export_ok), stock.name)
        }
    }
    val cube = rememberLauncherForActivityResult(CreateDocument("application/octet-stream")) { uri: Uri? ->
        if (uri != null && stock != null) task(R.string.lab_export_fail) {
            report = withContext(Dispatchers.IO) {
                requireNotNull(resolver.openOutputStream(uri, "wt")).buffered().use {
                    StockLab.exportCube(stock, size, context.cacheDir, it)
                }
            }
        }
    }
    Btn(tr(R.string.lab_lab), { trash = false; query = ""; category = "all"; show() }, modifier, kind = BtnKind.Line, size = BtnSize.Small)
    val title = when {
        confirm -> tr(R.string.lab_archive)
        stock != null -> stock.name
        else -> tr(R.string.lab_lab)
    }
    Sheet(open, { if (!busy) { if (confirm) confirm = false else if (stock != null) show() else close() } },
        title = title, foot = {
            when {
                busy -> Txt(tr(R.string.lab_pending), Type.body, color = Ink.Accent)
                confirm && stock != null -> {
                    Btn(tr(R.string.lab_cancel), { confirm = false }, Modifier.weight(1f), BtnKind.Line)
                    Btn(tr(R.string.lab_confirm), { edit(stock, archive = true) }, Modifier.weight(1f), BtnKind.Danger)
                }
                stock != null -> {
                    Btn(tr(R.string.lab_back), { show() }, Modifier.weight(1f), BtnKind.Line)
                    if (stock.archived) Btn(tr(R.string.lab_restore), { edit(stock, archive = false) }, Modifier.weight(1f), BtnKind.Key)
                    else Btn(tr(R.string.lab_apply), { close(); latest(stock.id) }, Modifier.weight(1f), BtnKind.Key)
                }
                else -> Btn(tr(R.string.lab_pair), { close(); pair() }, Modifier.fillMaxWidth(), BtnKind.Key)
            }
        }) {
        if (busy) StockStatus(title, tr(R.string.lab_pending))
        if (stock == null) {
            CtlGroup(tr(R.string.lab_new))
            SettingRow(tr(R.string.lut_title), tr(R.string.stock_lut_hint), Modifier.pressable(!busy) { close(); importLuts() }) {
                Chip(tr(R.string.lut_pick), false, { close(); importLuts() }, enabled = !busy)
            }
            SettingRow(tr(R.string.lab_import), tr(R.string.lab_import_note),
                Modifier.pressable(enabled = !busy) { importStock() }) {
                Chip(".spekfilm", false, ::importStock, enabled = !busy)
            }
            if (selected != null && !selected.archived) {
                SettingRow(selected.name, tr(R.string.lab_current), Modifier.pressable(!busy) { show(selected) }) {
                    Chip(tr(if (selected.custom) R.string.lab_manage else R.string.lab_cube), false, { show(selected) }, enabled = !busy)
                }
            }
            if (mine.isNotEmpty()) {
                Hairline()
                val active = mine.count { !it.archived }
                Gap(height = 12.dp)
                Seg(listOf(Opt("mine", "${tr(R.string.stock_mine)}  $active"),
                    Opt("trash", "${tr(R.string.lab_trash)}  ${mine.size-active}")), if (trash) "trash" else "mine",
                    { trash = it == "trash" }, Modifier.fillMaxWidth(), block = true)
                Gap(height = 10.dp)
                LutSearch(query, tr(R.string.lut_search)) { query = it }
                Gap(height = 8.dp)
                Chips(listOf(Opt("all", tr(R.string.lut_all)), Opt("lut", "LUT"), Opt("film", tr(R.string.lut_film)),
                    Opt("star", tr(R.string.lab_favorite))), category, { category = it }, wrap = true, height = 32.dp)
                val filtered = mine.filter {
                    it.archived == trash && it.name.contains(query.trim(), ignoreCase = true) && when (category) {
                        "lut" -> it.lut
                        "film" -> !it.lut
                        "star" -> it.favorite
                        else -> true
                    }
                }
                var count by remember(query, category, trash) { mutableIntStateOf(16) }
                if (filtered.isEmpty()) Txt(tr(R.string.lut_no_match), Type.label, Modifier.padding(vertical = 10.dp))
                for (item in filtered.take(count)) {
                    ManageStockRow(item, stockDetail(item, catalog), !busy) { show(item) }
                }
                if (filtered.size > count) Btn(tr(R.string.lut_more, filtered.size - count), { count += 16 },
                    Modifier.fillMaxWidth(), BtnKind.Line, BtnSize.Small)
            }
        } else if (confirm) {
            val app = context.applicationContext as? LatentApp
            val ready = app?.startup?.value as? Startup.Ready
            val photos = ready?.library?.rolls?.value?.sumOf { roll -> roll.frames.count { it.look.film == stock.id } } ?: 0
            val recipes = ready?.recipes?.all?.value?.count { it.look.film == stock.id } ?: 0
            Txt(stock.name, Type.body, color = Ink.Accent, maxLines = 2)
            Gap(height = 8.dp)
            Txt(tr(R.string.lab_archive_note, photos, recipes), Type.body, maxLines = 9)
        } else {
            val focus = LocalFocusManager.current
            val suffix = if (stock.custom) stock.id.takeLast(10) else stock.id.substringAfter(':')
            if (stock.custom) {
                Txt(stockDetail(stock, catalog), Type.label, color = Ink.Accent, maxLines = 3)
                Gap(height = 10.dp)
                TextEntry(name, { name = it }, tr(R.string.stock_name), { focus.clearFocus() })
                Gap(height = 8.dp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip(tr(if (stock.favorite) R.string.lab_favorited else R.string.lab_favorite), stock.favorite,
                        { edit(stock, star = !stock.favorite) }, enabled = !busy)
                    Btn(tr(R.string.lab_rename), { edit(stock, rename = name) }, Modifier.weight(1f), BtnKind.Line,
                        BtnSize.Small, enabled = !busy && name.isNotBlank() && name.trim() != stock.name)
                }
                Gap(height = 6.dp)
                Txt(tr(R.string.lab_manage_note), Type.micro, maxLines = 3)
                Gap(height = 12.dp)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (stock.reference != null) Btn(tr(R.string.stock_spectra), { close(); inspect(stock.id) },
                        Modifier.weight(1f), BtnKind.Line, BtnSize.Small, enabled = !busy)
                    Btn(tr(R.string.lab_backup), { backup.launch("Spektramat-$suffix.spekfilm") },
                        Modifier.weight(1f), BtnKind.Line, BtnSize.Small, enabled = !busy)
                }
                Gap(height = 14.dp); Hairline()
            }
            Ctl(tr(R.string.lab_cube), note = tr(R.string.lab_cube_info)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (n in listOf(33,65)) {
                        Btn(if (n == 33) "33³  ·  0.9 MiB" else "65³  ·  7.1 MiB", {
                            size = n; report = null; cube.launch("Spektramat-$suffix-$n.cube")
                        }, Modifier.weight(1f), BtnKind.Line, BtnSize.Small, enabled = !busy)
                    }
                }
                report?.let {
                    Gap(height = 10.dp)
                    Txt(tr(R.string.lab_cube_ok, size), Type.label, color = Ink.Accent, maxLines = 2)
                    Txt(tr(R.string.lab_cube_report, it.mean, it.p95, it.worst), Type.micro, maxLines = 3)
                }
            }
            val parent = stock.parentId?.let(catalog::film)
            val children = mine.filter { it.parentId == stock.id }
            if (parent != null || children.isNotEmpty()) {
                Hairline(); CtlGroup(tr(R.string.lab_version))
                for (item in listOfNotNull(parent) + children) {
                    ManageStockRow(item, tr(if (item.id == parent?.id) R.string.lab_parent else R.string.lab_child),
                        !busy) { show(item) }
                }
            }
            if (stock.custom && !stock.archived) {
                Gap(height = 12.dp)
                Btn(tr(R.string.lab_archive), { confirm = true; error = null }, Modifier.fillMaxWidth(), BtnKind.Danger,
                    BtnSize.Small, enabled = !busy)
            }
        }
        error?.let {
            StockStatus(title, it)
            Gap(height = 8.dp); Txt(it, Type.label, color = Ink.Rec, maxLines = 4)
        }
    }
}

@Composable
private fun ManageStockRow(item: FilmStock, detail: String, enabled: Boolean, open: () -> Unit) {
    val title = (if (item.favorite) "★  " else "") + item.name
    val manage = tr(R.string.lab_manage)
    // The row and its chip do the same thing. Expose one named target per stock.
    FilinControl("$manage · $title", enabled, state = detail, target = item.id) { open() }
    SettingRow(title, detail, Modifier.pressable(enabled) { open() }) {
        CompositionLocalProvider(LocalFilinActions provides null) {
            Chip(manage, false, open, enabled = enabled)
        }
    }
}

private fun stockDetail(stock: FilmStock, catalog: Catalog): String =
    if (stock.lut) "${stock.lutInfo?.label ?: "3D LUT"}  ·  ${stock.lutProfile.label}  ·  ${stock.id.takeLast(8)}"
    else "${shortName(catalog.film(stock.base.orEmpty())?.name.orEmpty())}  ·  ${(stock.strength*100).roundToInt()}%  ·  ${stock.id.takeLast(8)}"
