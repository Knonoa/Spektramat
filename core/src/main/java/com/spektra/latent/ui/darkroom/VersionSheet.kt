package com.spektra.latent.ui.darkroom

import com.spektra.latent.integration.FilinControl
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.spektra.latent.R
import com.spektra.latent.data.Frame
import com.spektra.latent.data.Library
import com.spektra.latent.i18n.tr
import com.spektra.latent.model.Look
import com.spektra.latent.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun VersionSheet(library: Library, frame: Frame, current: Look, close: () -> Unit,
                          apply: suspend (Look) -> Unit, print: (Library.Version) -> Unit,
                          inspect: (String, Look) -> Unit) {
    val scope = rememberCoroutineScope()
    val overlays = LocalOverlays.current
    val focus = LocalFocusManager.current
    var versions by remember { mutableStateOf<List<Library.Version>?>(null) }
    var selected by rememberSaveable { mutableStateOf<Long?>(null) }
    var removing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    val candidate = versions?.find { it.id == selected }
    fun task(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try { block() } catch (e: CancellationException) { throw e }
            catch (_: Exception) { overlays?.toast(tr(R.string.project_save_failed)) }
            finally { busy = false }
        }
    }
    // A list read is cancellable. Only block dismissal while a user write is pending.
    var failedRead by remember(frame.id) { mutableStateOf(false) }
    var reload by remember(frame.id) { mutableIntStateOf(0) }
    LaunchedEffect(frame.id, reload) {
        failedRead = false
        try { versions = library.versions(frame.id) }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failedRead = true }
    }
    fun back() {
        if (busy) return
        if (removing) removing = false else if (candidate != null) selected = null else close()
    }
    val proposed = remember(versions) {
        val names = versions.orEmpty().map { it.name }.toSet()
        generateSequence(1) { it+1 }.map { tr(R.string.studio_number, it) }.first { it !in names }
    }
    Sheet(true, ::back, title = candidate?.name ?: tr(R.string.studio_versions), foot = {
        if (candidate == null) {
            Btn(tr(R.string.studio_save), {
                focus.clearFocus()
                task {
                    library.saveVersion(frame.id, name.trim().ifEmpty { proposed }, current)
                    name = ""; versions = library.versions(frame.id)
                }
            }, Modifier.weight(1f), BtnKind.Key, enabled = versions != null && !busy)
        } else {
            Btn(tr(R.string.flow_back), ::back, Modifier.weight(1f), BtnKind.Line, BtnSize.Small, enabled = !busy)
            if (removing) Btn(tr(R.string.studio_remove), {
                task {
                    library.removeVersion(frame.id,candidate.id)
                    removing = false; selected = null; versions = library.versions(frame.id)
                }
            }, Modifier.weight(1.6f), BtnKind.Danger, BtnSize.Small, enabled = !busy)
            else {
                Btn(tr(R.string.ui_0381), { print(candidate) }, Modifier.weight(1f), BtnKind.Line, BtnSize.Small, enabled = !busy)
                Btn(tr(R.string.studio_apply), {
                    task {
                        // Never lose the unsaved variant when switching, even after closing the editor.
                        if (versions.orEmpty().none { it.look == current }) library.saveVersion(frame.id, proposed, current)
                        apply(candidate.look); close()
                    }
                }, Modifier.weight(1.25f), BtnKind.Key, BtnSize.Small, enabled = !busy && current != candidate.look)
            }
        }
    }) {
        if (candidate == null) {
            if (failedRead) Btn(tr(R.string.ui_0033), { reload++ }, kind = BtnKind.Line, size = BtnSize.Small)
            else if (versions == null) Txt(tr(R.string.lab_pending), Type.micro, color = Ink.GlassDim)
            Txt(tr(R.string.studio_version_hint), Type.label, color = Ink.GlassDim, maxLines = 3)
            Gap(height = 10.dp)
            TextEntry(name, { name = it }, proposed, { focus.clearFocus() })
            Gap(height = 12.dp)
            versions.orEmpty().forEach { version ->
                FilinControl(version.name, !busy, "choice", state = version.look == current, target = version.id) { selected = version.id }
                SettingRow(version.name, recipeLine(version.look), Modifier.pressable(!busy) { selected = version.id }) {
                    if (version.look == current) Icon(Glyph.Check, tint = Ink.Accent)
                    Chip(tr(R.string.lab_compare), false, { selected = version.id }, enabled = !busy)
                }
            }
        } else if (removing) {
            Txt(tr(R.string.studio_confirm), Type.body, maxLines = 3)
        } else {
            val proofs = remember(frame.id, current, candidate.id) { mutableStateMapOf<Look, ImageBitmap>() }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                @Composable fun RowScope.Proof(label: String, look: Look) {
                    var failed by remember(look) { mutableStateOf(false) }
                    var attempt by remember(look) { mutableIntStateOf(0) }
                    LaunchedEffect(proofs, look, attempt) {
                        failed = false
                        try { proofs[look] = library.proof(frame, look).asImageBitmap() }
                        catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true }
                    }
                    Column(Modifier.weight(1f)) {
                        Txt(label, Type.label, color = Ink.Accent)
                        Box(Modifier.fillMaxWidth().height(186.dp), contentAlignment = Alignment.Center) {
                            val bitmap = proofs[look]
                            if (bitmap != null) Image(bitmap, label, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                            else if (failed) Btn(tr(R.string.ui_0033), { attempt++ }, size = BtnSize.Small)
                            else Txt(tr(R.string.lab_pending), Type.micro, maxLines = 2)
                        }
                        Txt(recipeLine(look), Type.micro, maxLines = 2)
                        Gap(height = 6.dp)
                        Chip(tr(R.string.loupe_show), false, { inspect(label, look) }, enabled = !busy)
                    }
                }
                Proof(tr(R.string.studio_current), current)
                Proof(candidate.name, candidate.look)
            }
            val left = proofs[current]
            val right = proofs[candidate.look]
            if (left != null && right != null) {
                com.spektra.latent.integration.BindFilinProof(left, right, tr(R.string.studio_current), candidate.name)
            }
            Gap(height = 12.dp)
            Txt(tr(R.string.studio_apply_info), Type.label, color = Ink.GlassDim, maxLines = 4)
            Gap(height = 10.dp)
            Chip(tr(R.string.studio_remove), false, { removing = true }, enabled = !busy)
        }
    }
}
