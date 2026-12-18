package com.spektra.latent.ui.library

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.spektra.latent.R
import com.spektra.latent.data.*
import com.spektra.latent.engine.ReferenceAnalysis
import com.spektra.latent.i18n.tr
import com.spektra.latent.integration.FilinControl
import com.spektra.latent.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Create a project style without leaving a batch or applying any edit to a reference. */
@Composable
internal fun CreateProjectStyle(library: Library, projectId: Long, names: Set<String>, supportsAI: Boolean,
                                back: () -> Unit, created: (ProjectStyle) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var title by rememberSaveable { mutableStateOf(generateSequence(1) { it + 1 }
        .map { tr(R.string.match_name, it) }.first { it !in names }) }
    var inputs by rememberSaveable { mutableStateOf(arrayListOf<Uri>()) }
    var previous by rememberSaveable { mutableStateOf(arrayListOf<Uri>()) }
    var attempt by remember { mutableIntStateOf(0) }
    var ai by rememberSaveable { mutableStateOf(false) }
    var progress by remember(attempt) { mutableIntStateOf(1) }
    var samples by remember(attempt) { mutableStateOf<ReferencePhotos.MatchReferences?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var pickerMessage by remember { mutableStateOf<String?>(null) }
    fun analyze(next: List<Uri>) {
        inputs = ArrayList(next)
        pickerMessage = null
        error = null
        attempt++
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { result ->
        val next = result.distinct()
        when {
            next.isEmpty() -> pickerMessage = tr(R.string.photo_picker_cancelled)
            next.size > ReferenceAnalysis.MAX_IMAGES -> pickerMessage = tr(R.string.stock_limit)
            else -> analyze(next)
        }
    }
    fun pick() {
        if (saving) return
        try { picker.launch(arrayOf("image/*")) }
        catch (_: RuntimeException) { pickerMessage = tr(R.string.photo_picker_unavailable) }
    }
    LaunchedEffect(attempt) {
        if (inputs.isNotEmpty()) try {
            samples = ReferencePhotos.forMatch(context.contentResolver, inputs) { progress = it }
            previous = inputs
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = tr(R.string.stock_bad_photo, progress) }
    }
    val refs = samples
    val label = title.trim()
    val nameIssue = when {
        label.isBlank() -> tr(R.string.workflow_save_name)
        !ProjectStyles.validName(label) -> tr(R.string.match_bad_name)
        label in names -> tr(R.string.match_style_exists)
        else -> null
    }
    fun save() {
        if (saving || nameIssue != null || refs == null) return
        saving = true; error = null; pickerMessage = null
        scope.launch {
            try {
                val vector = if (ai && supportsAI) MatchPipeline.encode(context, refs.thumbnails) else null
                created(library.saveProjectStyle(projectId, label, refs.model, vector))
            } catch (e: CancellationException) { throw e }
            catch (_: MatchPipeline.Unavailable) { ai = false; error = tr(R.string.match_batch_ai_error) }
            catch (_: Exception) { error = tr(R.string.project_save_failed) }
            finally { saving = false }
        }
    }
    Sheet(true, { if (!saving) back() }, title = tr(R.string.workflow_open_style), foot = {
        Btn(tr(R.string.photo_style_return), back, Modifier.weight(1.1f), BtnKind.Line, enabled = !saving)
        if (refs == null) Btn(tr(R.string.match_pick), ::pick,
            Modifier.weight(1.6f), BtnKind.Key, enabled = inputs.isEmpty() || error != null)
        else Btn(tr(if (saving) R.string.stock_saving else R.string.workflow_style_save), ::save,
            Modifier.weight(1.6f), BtnKind.Key, enabled = !saving && nameIssue == null)
    }) {
        val status = when {
            saving -> tr(R.string.stock_saving)
            pickerMessage != null -> pickerMessage
            error != null -> error
            refs != null -> nameIssue ?: tr(R.string.match_style_count, refs.model.count)
            inputs.isNotEmpty() -> tr(R.string.stock_analyzing, progress, inputs.size)
            else -> tr(R.string.match_pick)
        }
        FilinControl(tr(R.string.workflow_open_style), enabled = false, type = "status", state = status) {}
        Txt(tr(R.string.match_style_note), Type.label, maxLines = 4)
        if (refs == null) {
            if (inputs.isNotEmpty() && error == null)
                Txt(tr(R.string.stock_analyzing, progress, inputs.size), Type.body, color = Ink.Accent)
            if (error != null && previous.isNotEmpty() && previous != inputs)
                Btn(tr(R.string.photo_style_previous), { analyze(previous) },
                    Modifier.fillMaxWidth().padding(top = 8.dp), BtnKind.Line, BtnSize.Small)
        } else {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                refs.thumbnails.forEachIndexed { i, thumb ->
                    Image(thumb.asImageBitmap(), tr(R.string.match_ref, i + 1), Modifier.size(54.dp), contentScale = ContentScale.Crop)
                }
            }
            if (refs.model.count < inputs.size) Txt(tr(R.string.match_dedup), Type.micro, maxLines = 3)
            TextEntry(title, { if (!saving) title = it }, tr(R.string.match_style_name), ::save)
            if (nameIssue != null) Txt(nameIssue, Type.label, color = Ink.Rec, maxLines = 3)
            if (supportsAI) Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(tr(R.string.workflow_style_ai), Type.label, Modifier.weight(1f), maxLines = 2)
                Toggle(ai, { ai = it }, tr(R.string.workflow_style_ai), enabled = !saving)
            }
            Btn(tr(R.string.match_change_source), ::pick,
                Modifier.padding(top = 8.dp), BtnKind.Line, BtnSize.Small, enabled = !saving)
        }
        pickerMessage?.let { Txt(it, Type.label, color = Ink.Amber, maxLines = 3) }
        error?.let { Txt(it, Type.label, color = Ink.Rec, maxLines = 4) }
    }
}
