package com.spektra.latent.ui.darkroom

import android.content.ActivityNotFoundException
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.spektra.latent.R
import com.spektra.latent.data.Frame
import com.spektra.latent.data.ReferencePhotos
import com.spektra.latent.engine.Catalog
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.FilmStock
import com.spektra.latent.engine.PairFailure
import com.spektra.latent.engine.PairedFit
import com.spektra.latent.engine.PatchPair
import com.spektra.latent.engine.ReferenceAnalysis
import com.spektra.latent.engine.ReferenceModel
import com.spektra.latent.engine.ReferenceNet
import com.spektra.latent.i18n.tr
import com.spektra.latent.model.Look
import com.spektra.latent.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal class StockToolActions(val fit: () -> Unit, val importLuts: () -> Unit)

internal fun Overlays?.openStockPicker(label: Int, launch: () -> Unit) {
    fun unavailable() = this?.toast("${tr(label)} · ${tr(R.string.ui_0046)}", tr(R.string.ui_0278))
    try { launch() }
    catch (_: ActivityNotFoundException) { unavailable() }
    catch (_: SecurityException) { unavailable() }
}

/** Only a non-empty user selection replaces a draft, even when choosing the same files again. */
@Composable
internal fun rememberStockPicker(images: Boolean = true, picked: (List<Uri>) -> Unit): () -> Unit {
    val overlays = LocalOverlays.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { result ->
        if (result.isEmpty()) overlays?.toast(tr(R.string.ui_0238))
        else picked(result.distinct())
    }
    return {
        overlays.openStockPicker(if (images) R.string.match_pick else R.string.lut_pick) {
            picker.launch(arrayOf(if (images) "image/*" else "*/*"))
        }
    }
}

/** Shared by the workbench, camera and tethered monitor. Nothing is saved
 * until the user has reviewed the draft and explicitly applied it. */
@Composable
internal fun CustomStockTools(selected: FilmStock?, catalog: Catalog, frame: Frame?,
                              hub: Boolean? = null, closeHub: () -> Unit = {}, saveOnly: Boolean = false,
                              onRecipes: (() -> Unit)? = null, onMatch: (() -> Unit)? = null,
                              bench: DarkroomState? = null, apply: (String, Boolean) -> Unit): StockToolActions {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val overlays = LocalOverlays.current
    val latestApply by rememberUpdatedState(apply)
    val bases = remember(catalog) { catalog.films.filter { !it.custom && !it.lut && !it.blackAndWhite && !it.positive && !it.cine } }
    val importLuts = rememberLutImporter(bench, catalog, saveOnly, closeHub, apply)
    var photos by rememberSaveable { mutableStateOf(arrayListOf<Uri>()) }
    var inspecting by rememberSaveable { mutableStateOf<String?>(null) }
    var variantOf by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var base by rememberSaveable { mutableStateOf(Look.DEFAULT_FILM) }
    var strength by rememberSaveable { mutableFloatStateOf(75f) }
    val assets = LocalContext.current.assets
    val baseStock = bases.find { it.id == base }
    val asset = ReferenceNet.assetFor(baseStock)
    val supported = asset != null
    suspend fun network() = withContext(Dispatchers.IO) {
        ReferenceNet.load(baseStock) { assets.open(it) }
    }
    // Only the classic estimate is independent of the negative. Discard a stale
    // learned estimate immediately, not just after the new decode completes.
    var analyzed by remember(photos) { mutableStateOf<ReferencePhotos.Drafts?>(null) }
    var analysisAttempt by remember { mutableIntStateOf(0) }
    var analyzing by remember(photos, asset, analysisAttempt) { mutableStateOf(photos.isNotEmpty()) }
    var learned by rememberSaveable(photos, asset) { mutableStateOf(false) }
    var hybrid by rememberSaveable { mutableStateOf(false) }
    var progress by remember(photos) { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val inspected = inspecting?.let(catalog::film)
    var pairing by rememberSaveable { mutableStateOf(false) }
    var pairs by rememberSaveable { mutableStateOf(arrayListOf(Uri.EMPTY, Uri.EMPTY)) }
    var slot by rememberSaveable { mutableIntStateOf(0) }
    var fit by rememberSaveable { mutableStateOf(false) }
    var fitResult by remember { mutableStateOf<PairedFit.Result?>(null) }
    var samples by remember { mutableStateOf<PairedFit.Samples?>(null) }
    var pairStep by remember { mutableIntStateOf(0) }
    val available = supported && !analyzing && analyzed?.asset == asset && analyzed?.learned != null
    val useNet = learned && available
    val original = variantOf?.let(catalog::film)?.reference ?: analyzed?.let { if (useNet) it.learned else it.classic } ?: fitResult?.model
    // Save just the knobs and 243 bands. A recreated sheet can restore edits after
    // source statistics or paired samples have been regenerated in the background.
    var edits by rememberSaveable(photos, variantOf, fit) { mutableStateOf<FloatArray?>(null) }
    val draft = remember(original, edits) {
        val saved = edits
        if (original == null || saved == null) original else original.adjusted(
            saved.drop(3), saved[0], saved[1], saved[2])
    }
    val visible = photos.isNotEmpty() || inspected != null || draft != null || pairing
    fun selectedBase() = bases.find { it.id == selected?.id || it.id == selected?.base }?.id ?: Look.DEFAULT_FILM
    fun resetFit() {
        fit = false; fitResult = null; samples = null; failure = null; pairStep = 0
    }
    val pairPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) overlays?.toast(tr(R.string.ui_0238))
        else if (pairing && !fit && slot in pairs.indices) {
            pairs = ArrayList(pairs).apply { this[slot] = uri }
            failure = null
        }
    }
    LaunchedEffect(fit, pairing, base, pairs) {
        if (!pairing || !fit) return@LaunchedEffect
        progress = 0
        pairStep = 0
        var matching = true
        try {
            val stock = requireNotNull(baseStock)
            val set = ReferencePhotos.pairs(resolver, pairs, if (hybrid && supported) network() else null) { progress = it }
            matching = false
            val result = withContext(Dispatchers.Default) {
                PairedFit.fit(set, stock) { step -> withContext(Dispatchers.Main) { pairStep = step } }
            }
            if (pairing && fit) { samples = set; fitResult = result }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (problem: PairFailure) {
            if (!pairing || !fit) return@LaunchedEffect
            resetFit()
            failure = if (matching) pairFailureText(problem.reason, progress) else tr(R.string.fit_no_support)
        } catch (_: Exception) {
            if (!pairing || !fit) return@LaunchedEffect
            resetFit()
            failure = if (matching && progress > 0) tr(R.string.fit_read, progress) else tr(R.string.fit_failed)
        }
    }
    fun suggestName(): String {
        var number = catalog.films.count { it.custom } + 1
        var candidate: String
        do { candidate = tr(R.string.stock_suggest, number++) } while (catalog.stocks.any { it.name == candidate })
        return candidate
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val model = inspected?.reference
        if (uri != null && model != null) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        checkNotNull(resolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(model.spectraCsv()) }
                    }
                    overlays?.toast(tr(R.string.stock_exported))
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { failure = tr(R.string.stock_export_error) }
            }
        }
    }
    val pickReferences = rememberStockPicker { picked ->
        if (picked.size > ReferenceAnalysis.MAX_IMAGES) overlays?.toast(tr(R.string.stock_limit))
        else {
            closeHub()
            pairing = false
            pairs = arrayListOf(Uri.EMPTY, Uri.EMPTY)
            resetFit()
            base = selectedBase()
            strength = 75f
            name = suggestName()
            photos = ArrayList(picked)
            analysisAttempt++
        }
    }
    LaunchedEffect(photos, asset, analysisAttempt) {
        if (photos.isEmpty()) return@LaunchedEffect
        progress = 0
        if (analyzed != null && !supported) {
            analyzing = false
            return@LaunchedEffect
        }
        try {
            analyzed = ReferencePhotos.drafts(resolver, photos, network()) { progress = it }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            if (analyzed == null) failure = tr(R.string.stock_bad_photo, progress.coerceAtLeast(1))
            else analyzed = analyzed?.copy(learned = null, asset = null)
        } finally { analyzing = false }
    }
    fun dismiss() {
        if (saving) return
        pairing = false; pairs = arrayListOf(Uri.EMPTY, Uri.EMPTY); resetFit()
        photos = arrayListOf()
        inspecting = null
        variantOf = null
        failure = null
    }
    fun save() {
        val model = draft ?: return
        val label = name.trim()
        val parent = base
        if (saving || label.isEmpty() || parent != baseStock?.id) return
        val ancestor = variantOf
        val amount = strength / 100f
        failure = null
        saving = true
        scope.launch {
            val stock = try {
                withContext(Dispatchers.IO) {
                    FilmEngine.createReference(label, parent, model, amount, ancestor)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                failure = tr(R.string.stock_write_error)
                return@launch
            } finally { saving = false }
            dismiss()
            if (!saveOnly) latestApply(stock.id, false)
            overlays?.toast(tr(when {
                saveOnly -> R.string.studio_stock_saved
                catalog.film(stock.id) == null -> R.string.stock_applied
                else -> R.string.stock_duplicate
            }), stock.name)
        }
    }
    fun startPair() {
        closeHub()
        base = selectedBase(); name = tr(R.string.lab_pair_label, catalog.films.count { it.reference?.paired == true } + 1)
        strength = 100f; pairing = true; resetFit()
    }
    if (hub != null) Sheet(hub, closeHub, title = tr(if (onMatch == null) R.string.studio_fit_title else R.string.match_tools)) {
        if (onMatch != null) {
            Txt(tr(R.string.match_hint), Type.label, color = Ink.GlassDim, maxLines = 4)
            Gap(height = 8.dp)
            Btn(tr(R.string.match_title), { closeHub(); onMatch() }, Modifier.fillMaxWidth(), BtnKind.Key, icon = Glyph.Auto)
            Gap(height = 18.dp)
        }
        Txt(tr(R.string.studio_reference_hint), Type.label, color = Ink.GlassDim, maxLines = 4)
        Gap(height = 8.dp)
        Btn(tr(R.string.stock_create), pickReferences, Modifier.fillMaxWidth(),
            if (onMatch == null) BtnKind.Key else BtnKind.Line, icon = Glyph.Film)
        Gap(height = 18.dp)
        Txt(tr(R.string.studio_pair_hint), Type.label, color = Ink.GlassDim, maxLines = 4)
        Gap(height = 8.dp)
        Btn(tr(R.string.lab_pair), ::startPair, Modifier.fillMaxWidth(), BtnKind.Line, icon = Glyph.Compare)
        Gap(height = 18.dp)
        Txt(tr(R.string.stock_lut_hint), Type.label, color = Ink.GlassDim, maxLines = 4)
        Gap(height = 8.dp)
        Btn(tr(R.string.stock_import), importLuts, Modifier.fillMaxWidth(), BtnKind.Line, icon = Glyph.File)
    } else Column(Modifier.plain.fillMaxWidth().padding(bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn(tr(R.string.stock_import), importLuts, Modifier.weight(1f),
                kind = BtnKind.Line, size = BtnSize.Small)
            // On the bench, Fit already has both reference paths. Keep recipes in view even with a long list.
            if (onRecipes != null) Btn(tr(R.string.flow_recipe), onRecipes, Modifier.weight(1f), BtnKind.Line, BtnSize.Small, Glyph.Recipe)
            else Btn(tr(R.string.stock_create), pickReferences, Modifier.weight(1f), BtnKind.Line, BtnSize.Small)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onRecipes != null) Btn(tr(R.string.stock_create), pickReferences, Modifier.weight(1f), BtnKind.Line, BtnSize.Small)
            else Btn(tr(R.string.lab_pair), ::startPair, Modifier.weight(1f), BtnKind.Line, BtnSize.Small)
            StockLibrary(selected, catalog, { apply(it, false) }, { inspecting = it }, ::startPair, importLuts, Modifier.weight(1f))
        }
        if (selected?.reference != null) {
            SettingRow(selected.name, "${catalog.film(selected.base.orEmpty())?.name}  ·  ${(selected.strength*100).roundToInt()}%") {
                Chip(tr(R.string.stock_spectra), false, { inspecting = selected.id })
            }
        } else if (selected?.custom == true) {
            Txt("${selected.name}  ·  ${selected.lutInfo?.label}  ·  ${selected.lutProfile.label}", Type.micro, maxLines = 2)
        }
    }
    val title = inspected?.name ?: tr(when {
        pairing -> R.string.lab_pair
        variantOf != null -> R.string.stock_variant
        else -> R.string.stock_create
    })
    Sheet(visible, ::dismiss, title = title, foot = {
        if (pairing && draft == null) {
            Btn(tr(if (fit) R.string.lab_cancel else R.string.lab_pair_fit), {
                if (fit) resetFit() else { failure = null; strength = 100f; fit = true }
            }, Modifier.fillMaxWidth(), BtnKind.Key, enabled = fit || pairs.none { it == Uri.EMPTY })
        } else if (inspected != null) {
            Btn(tr(R.string.stock_export), {
                export.launch("Spektramat-${inspected.id.takeLast(10)}.csv")
            }, Modifier.weight(1f), kind = BtnKind.Line, size = BtnSize.Small)
            Btn(tr(R.string.stock_variant), {
                variantOf = inspected.id
                base = inspected.base ?: Look.DEFAULT_FILM
                strength = inspected.strength * 100f
                name = suggestName()
                inspecting = null
                failure = null
            }, Modifier.weight(1f), kind = BtnKind.Key, size = BtnSize.Small)
        } else if (photos.isNotEmpty() && draft == null && failure != null) {
            Btn(tr(R.string.cube_choose), pickReferences, Modifier.weight(1f), BtnKind.Line)
            Btn(tr(R.string.loupe_retry), { failure = null; analysisAttempt++ }, Modifier.weight(1f), BtnKind.Key)
        } else {
            Btn(tr(when { saving -> R.string.stock_saving; saveOnly -> R.string.ui_0044; else -> R.string.stock_save }),
                ::save, Modifier.weight(1.5f), kind = BtnKind.Key,
                enabled = !saving && name.isNotBlank() && draft != null && baseStock != null)
        }
    }) {
        val model = inspected?.reference ?: draft
        failure?.let { StockStatus(title, it) }
        if (pairing && draft == null) {
            Txt(tr(R.string.lab_pair_info), Type.label, color = Ink.GlassDim, maxLines = 5)
            if (!fit) {
                failure?.let { problem ->
                    Gap(height = 10.dp)
                    Txt(problem, Type.label, color = Ink.Rec, maxLines = 5)
                    Gap(height = 6.dp)
                    Btn(tr(R.string.fit_targets_only), {
                        val targets = pairs.filterIndexed { index, _ -> index % 2 == 1 }.distinct()
                        resetFit(); pairing = false; pairs = arrayListOf(Uri.EMPTY, Uri.EMPTY)
                        name = suggestName(); strength = 75f; learned = false; photos = ArrayList(targets)
                    }, Modifier.fillMaxWidth(), BtnKind.Line, BtnSize.Small)
                }
                FitBaseChips(bases, base) { base = it }
                SettingRow(tr(R.string.studio_hybrid), tr(if (supported) R.string.studio_hybrid_info else R.string.studio_portra)) {
                    Toggle(hybrid && supported, { hybrid = it }, tr(R.string.studio_hybrid), enabled = supported)
                }
                PairSlots(pairs, {
                    slot = it
                    overlays.openStockPicker(if (slot % 2 == 0) R.string.lab_pair_src else R.string.lab_pair_dst) { pairPicker.launch(arrayOf("image/*")) }
                }, { pairs = it; failure = null })
                if (pairs.all { it == Uri.EMPTY }) {
                    Txt(tr(R.string.studio_reference_hint), Type.label, color = Ink.GlassDim, maxLines = 4)
                    Gap(height = 8.dp)
                    Btn(tr(R.string.stock_create), pickReferences, Modifier.fillMaxWidth(), BtnKind.Line, BtnSize.Small)
                }
            } else {
                Gap(height = 12.dp)
                val status = when {
                    pairStep == 0 -> tr(R.string.fit_check, progress.coerceAtLeast(1), pairs.size/2)
                    pairStep <= 30 -> tr(R.string.fit_standard, pairStep)
                    else -> tr(R.string.fit_neural, pairStep-30)
                }
                StockStatus(title, status)
                Txt(status, Type.body, color = Ink.Accent, maxLines = 2)
                Gap(height = 12.dp)
            }
        } else if (!pairing) {
            Txt(tr(R.string.stock_reference_hint), Type.label,
                color = Ink.GlassDim, maxLines = 6)
        }
        if (model != null) {
            if (photos.isNotEmpty()) {
                SettingRow(tr(R.string.studio_net), tr(when {
                    !supported -> R.string.studio_portra
                    analyzing -> R.string.lab_pending
                    !available -> R.string.studio_no_net
                    edits != null -> R.string.studio_reset
                    else -> R.string.studio_net_info
                })) {
                    Toggle(useNet, { learned = it }, tr(R.string.studio_net), enabled = available && edits == null && !saving)
                }
            }
            if (pairing) {
                val result = fitResult
                val data = samples
                if (result != null && data != null && baseStock != null)
                    PairFitReport(result, data, baseStock, model, strength/100f, hybrid && supported)
            }
            Gap(height = 12.dp)
            val material = catalog.film(inspected?.base ?: base)
            if (material != null) key(inspected?.id, variantOf, pairing) {
                ModelReview(frame, material, original ?: model, model, inspected?.strength ?: (strength/100f),
                    if (inspected != null) null else ({ change ->
                        edits = if (change === original) null else
                            floatArrayOf(change.contrast, change.chroma, change.biasEv) + change.spectra.toFloatArray()
                    }))
            }
        } else if (photos.isNotEmpty() && failure == null) {
            Gap(height = 12.dp)
            val status = tr(R.string.stock_analyzing, progress.coerceAtLeast(1), photos.size)
            StockStatus(title, status)
            Txt(status, Type.label, color = Ink.Accent)
        }
        if (inspected == null && model != null) {
            Gap(height = 14.dp)
            val focus = LocalFocusManager.current
            TextEntry(name, { if (!saving) name = it }, tr(R.string.stock_name), { focus.clearFocus() })
            if (pairing) {
                SettingRow(tr(R.string.stock_base), catalog.film(base)?.name.orEmpty()) {
                    Chip(tr(R.string.lab_pair_again), false, { resetFit() }, enabled = !saving)
                }
            } else {
                FitBaseChips(bases, base) { next ->
                    if (!saving && (!useNet || edits == null)) { base = next; learned = false }
                    else if (!saving) overlays?.toast(tr(R.string.studio_reset))
                }
            }
            val intensity = tr(R.string.stock_strength)
            Ctl(intensity, value = "${strength.roundToInt()}%", valueSet = true) {
                Ruler(intensity, strength, 5f, 100f, 5f, if (pairing) 100f else 75f, { strength = it }, {}, sticky = false, enabled = !saving)
            }
        }
        if (!pairing || draft != null) failure?.let {
            Gap(height = 12.dp); Txt(it, Type.label, color = Ink.Rec, maxLines = 5)
        }
    }
    return StockToolActions(::startPair, importLuts)
}

/** Stable within each tier, including the remaining negatives in catalogue order. */
internal fun orderedFitBases(bases: List<FilmStock>, current: String) = bases.sortedBy {
    when {
        it.id == current -> 0
        ReferenceNet.supports(it) -> 1
        else -> 2
    }
}

@Composable
private fun FitBaseChips(bases: List<FilmStock>, selected: String, pick: (String) -> Unit) {
    // Pin the opening stock for this visit. Reordering under a tap would move
    // the active chip off screen even if Chips retained its scroll offset.
    val opening = rememberSaveable { selected }
    val choices = remember(bases, opening) {
        orderedFitBases(bases, opening).map { Opt(it.id, shortName(it.name)) }
    }
    Ctl(tr(R.string.stock_base), value = choices.find { it.id == selected }?.label, valueSet = true) {
        Chips(choices, selected, { if (it != selected) pick(it) })
    }
}

/** Explicit slots avoid relying on a provider-specific multiselect order. */
@Composable
private fun PairSlots(pairs: ArrayList<Uri>, choose: (Int) -> Unit, update: (ArrayList<Uri>) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    for (i in pairs.indices step 2) key(i, pairs[i], pairs[i+1]) {
        val number = i/2 + 1
        Hairline()
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Txt(tr(R.string.lab_pair_label, number), Type.label)
            if (pairs.size > 2) Chip("${tr(R.string.lab_remove)} · $number", false, {
                update(ArrayList(pairs).apply { removeAt(i); removeAt(i) })
            }, height = 30.dp)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (slot in i..i+1) {
                val uri = pairs[slot]
                val role = tr(if (slot == i) R.string.lab_pair_src else R.string.lab_pair_dst)
                val label = if (pairs.size > 2) "$number · $role" else role
                val file by produceState<String?>(null, uri) {
                    value = null
                    if (uri != Uri.EMPTY) value = withContext(Dispatchers.IO) {
                        try { resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                            if (it.moveToFirst()) it.getString(0) else null
                        } } catch (_: Exception) { null }
                    }
                }
                Column(Modifier.weight(1f)) {
                    Btn((if (uri == Uri.EMPTY) "+  " else "✓  ")+label, { choose(slot) }, Modifier.fillMaxWidth(),
                        BtnKind.Line, BtnSize.Small)
                    Gap(height = 4.dp)
                    Txt(if (uri == Uri.EMPTY) tr(R.string.lab_file_pick) else file ?: tr(R.string.lab_file_selected),
                        Type.micro, color = if (uri == Uri.EMPTY) Ink.GlassDim else Ink.Accent, maxLines = 2)
                }
            }
        }
        Gap(height = 10.dp)
    }
    if (pairs.size < PatchPair.MAX_PAIRS*2) Btn(tr(R.string.lab_pair_add), {
        update(ArrayList(pairs).apply { add(Uri.EMPTY); add(Uri.EMPTY) })
    }, Modifier.fillMaxWidth(), BtnKind.Line, BtnSize.Small, icon = Glyph.Plus)
}
