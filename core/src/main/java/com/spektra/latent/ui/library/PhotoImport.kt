package com.spektra.latent.ui.library

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import com.spektra.latent.R
import com.spektra.latent.data.Library
import com.spektra.latent.i18n.tr
import com.spektra.latent.integration.FilinControl
import com.spektra.latent.ui.*
import kotlinx.coroutines.CancellationException

/** Keep in-flight results across activity recreation, separately for the album and sync window. */
internal class PhotoImport : ViewModel() {
    class Result(val target: ImportTarget, val added: List<Long>, val remaining: List<Uri>, val stopped: Boolean) {
        var delivered by mutableStateOf(false)
    }

    var progress by mutableStateOf<Pair<Int, Int>?>(null)
        private set
    var stopping by mutableStateOf(false)
        private set
    var result by mutableStateOf<Result?>(null)
        private set
    var pickerMessage by mutableStateOf<Int?>(null)

    fun clear() {
        if (progress != null) return
        result = null
        pickerMessage = null
    }

    fun stop() { if (progress != null) stopping = true }

    // ImportReport identifies failures by display name, which is not unique. Only a
    // single-URI report can tell us exactly which selections are safe to retry.
    suspend fun copy(library: Library, uris: List<Uri>, target: ImportTarget): Result? {
        if (progress != null || uris.isEmpty()) return null
        clear()
        val queue = uris.distinct()
        val added = mutableListOf<Long>()
        val remaining = mutableListOf<Uri>()
        try {
            for ((index, uri) in queue.withIndex()) {
                if (stopping) {
                    remaining.addAll(queue.drop(index))
                    break
                }
                progress = index to queue.size
                val id = try {
                    library.import(listOf(uri), target.projectId).added.singleOrNull()
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
                if (id == null) remaining += uri else added += id
            }
            return Result(target, added, remaining, stopping).also { result = it }
        } finally {
            progress = null
            stopping = false
        }
    }
}

/** A proof window has its own overlay host. Show feedback on the owning surface. */
@Composable
internal fun ImportStatus(transfer: PhotoImport, importing: Boolean, destination: String? = null,
                          retry: (PhotoImport.Result) -> Unit) {
    val progress = transfer.progress
    val result = transfer.result
    val left = result?.remaining.orEmpty().size
    val notice = transfer.pickerMessage
    val message = when {
        progress != null && transfer.stopping -> tr(R.string.photo_import_stopping)
        progress != null -> tr(R.string.ui_0534) + " · ${progress.first + 1} / ${progress.second}"
        result != null && (left > 0 || result.stopped) -> tr(if (result.stopped) R.string.photo_import_stopped else R.string.photo_import_failed,
            result.added.size, left)
        notice == null && result != null && result.target.from == ImportTarget.Origin.Sync ->
            tr(R.string.photo_sync_added, result.added.size)
        else -> null
    }
    val text = listOfNotNull(notice?.let { tr(it) }, message, destination).joinToString("\n")
    if (text.isEmpty()) return
    FilinControl(tr(R.string.ui_0534), enabled = false, type = "status", state = text) {}
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Txt(text, Type.label, Modifier.weight(1f), color = if (left > 0 || notice != null) Ink.Amber else Ink.Accent, maxLines = 5)
        if (progress != null) Btn(tr(R.string.photo_import_stop), transfer::stop, kind = BtnKind.Line,
            size = BtnSize.Small, enabled = !transfer.stopping)
        else if (result != null && left > 0) Btn(tr(R.string.photo_import_retry), {
            if (transfer.result === result) retry(result)
        }, kind = BtnKind.Line, size = BtnSize.Small, enabled = !importing)
        else IconButton(Glyph.Close, tr(R.string.loupe_close), transfer::clear, enabled = !importing)
    }
}
