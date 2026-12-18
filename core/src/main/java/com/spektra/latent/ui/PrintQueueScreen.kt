package com.spektra.latent.ui

import com.spektra.latent.integration.FilinControl
import com.spektra.latent.i18n.localizedLabel

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.spektra.latent.data.PrintFormat
import com.spektra.latent.data.PrintDesk
import com.spektra.latent.data.PrintJob
import com.spektra.latent.data.Roll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Share only the published files; transient grants also work for app-owned fallbacks. */
internal fun sharePrints(context: Context, files: List<Pair<Uri, String>>) {
    if (files.isEmpty()) return
    val mime = files.map { it.second }.distinct().singleOrNull() ?: "image/*"
    val send = if (files.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, files[0].first)
    else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(files.map { it.first }))
    send.type = mime
    send.clipData = ClipData.newUri(context.contentResolver, "Spektramat", files[0].first).apply {
        files.drop(1).forEach { addItem(ClipData.Item(it.first)) }
    }
    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, null))
}

private val stages get() = listOf("读取原片", "曝光", "显影", "印相", "扫描", "保存").map(::localizedLabel)

/** Keep batches intact across state transitions and retries. Single orders never share a null group. */
internal fun queueGroups(jobs: List<PrintJob>): List<List<PrintJob>> {
    val batches = jobs.filter { it.batch != null }.groupBy { it.batch }
    val (active, finished) = jobs.partition { it.active }
    val seen = HashSet<String>()
    return (active + finished.asReversed()).mapNotNull { job ->
        val batch = job.batch ?: return@mapNotNull listOf(job)
        if (seen.add(batch)) batches.getValue(batch) else null
    }
}

@Composable
internal fun PrintQueueScreen(desk: PrintDesk, rolls: List<Roll>, onBack: () -> Unit) {
    val context = LocalContext.current
    val scale = LocalScale.current
    val overlays = LocalOverlays.current
    var confirmClear by remember { mutableStateOf(false) }
    var cancel by remember { mutableStateOf<PrintJob?>(null) }
    var viewing by remember { mutableStateOf<PrintJob?>(null) }
    val jobs = desk.jobs
    val groups = queueGroups(jobs)
    val projects = remember(rolls) { rolls.associate { it.id to it.name } }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    val sub = tr(R.string.ui_0218, jobs.count { it.active }, jobs.count { it.state is PrintJob.State.Done })
    fun share(orders: List<PrintJob>) {
        val files = orders.mapNotNull { job ->
            (job.state as? PrintJob.State.Done)?.printed?.let { it.uri to job.format.mime }
        }
        runCatching { sharePrints(context, files) }.onFailure {
            overlays?.toast(tr(if (files.size > 1) R.string.ui_0220 else R.string.ui_0221), it.message ?: "")
        }
    }
    // Visiting the queue counts as having seen its completed batches. Do not replay badges on return.
    val finishedGroups = groups.filter { group -> group.first().batch != null && group.none { it.active } }
    LaunchedEffect(finishedGroups) {
        finishedGroups.forEach { group -> group.forEach { it.badgeHidden = true } }
    }
    GlassPage(
        behind = {
            Box(Modifier.fillMaxSize().background(Ink.Bg))
            ColumnPage {
                // one row of a queue is read down its length: on a wide page the column stands in the middle, no wider than a row is read
                LazyColumn(
                    middleColumn(),
                    contentPadding = PaddingValues(start = scale.page, end = scale.page, top = topInset() + 8.dp, bottom = scale.foot + bottomInset()),
                    verticalArrangement = Arrangement.spacedBy(scale.row),
                ) {
                    if (jobs.isEmpty()) item { Txt(tr(R.string.ui_0219), Type.body, color = Ink.Dim) }
                    for (group in groups) {
                        val batch = group.first().batch
                        if (batch != null && group.size > 1) {
                            item(key = "batch:$batch") {
                                val project = group.first().frame.rollId
                                BatchSummary(desk, group, projects[project]?.takeIf { group.all { it.frame.rollId == project } },
                                    expanded == batch, { expanded = if (expanded == batch) null else batch },
                                    { viewing = it }, { share(group) })
                            }
                            if (expanded != batch) continue
                        }
                        items(group, key = { it.id }) { job ->
                            QueueRow(job, desk, { cancel = job }, { viewing = job }, { share(listOf(job)) })
                        }
                    }
                }
            }
        },
        chrome = { TopBar(title = tr(R.string.ui_0222), sub = sub, actions = {
            IconButton(Glyph.Back, tr(R.string.flow_back), onBack)
            if (groups.any { group -> group.none { it.active } }) IconButton(Glyph.Trash, tr(R.string.ui_0223), { confirmClear = true })
        }) },
    )
    val opened = viewing
    val saved = (opened?.state as? PrintJob.State.Done)?.printed
    val height = (LocalConfiguration.current.screenHeightDp * .52f).dp.coerceIn(100.dp, 480.dp)
    Sheet(opened != null, { viewing = null }, title = when {
        saved != null -> tr(R.string.ui_0224)
        opened?.strip != null -> tr(R.string.ui_0225)
        else -> tr(R.string.ui_0226)
    }) {
        if (opened != null) {
            val ordered = remember(opened.id) {
                val group = groups.firstOrNull { opened in it }.orEmpty()
                if (group.size > 1) group else groups.flatten().ifEmpty { listOf(opened) }
            }
            val pager = rememberPagerState(initialPage = ordered.indexOfFirst { it.id == opened.id }.coerceAtLeast(0), pageCount = { ordered.size })
            LaunchedEffect(opened.id) { val at = ordered.indexOfFirst { it.id == opened.id }; if (at >= 0) pager.scrollToPage(at) }
            ordered.getOrNull(pager.currentPage)?.let { current ->
                Txt("${pager.currentPage + 1} / ${ordered.size} · ${current.title}", Type.body, maxLines = 2)
                (current.state as? PrintJob.State.Done)?.printed?.location?.let {
                    Txt(it, Type.micro, color = Ink.GlassDim, maxLines = 4)
                }
            }
            Gap(height = 8.dp)
            HorizontalPager(pager, Modifier.fillMaxWidth().height(height), key = { ordered[it].id }) { page ->
                QueuePicture(desk, ordered[page], 1280, Modifier.fillMaxWidth().height(height), large = true)
            }
        }
    }
    Sheet(confirmClear, { confirmClear = false }, title = tr(R.string.ui_0227), foot = {
        Btn(tr(R.string.ui_0228), { confirmClear = false }, Modifier.weight(1f))
        Btn(tr(R.string.ui_0229), { desk.clearFinished(); confirmClear = false }, Modifier.weight(1f), BtnKind.Danger)
    }) { Txt(tr(R.string.ui_0230), Type.body) }
    Sheet(cancel != null, { cancel = null }, title = tr(R.string.ui_0231), foot = {
        Btn(tr(R.string.ui_0232), { cancel = null }, Modifier.weight(1f))
        Btn(tr(R.string.ui_0233), { cancel?.let(desk::stop); cancel = null }, Modifier.weight(1f), BtnKind.Danger)
    }) { Txt(cancel?.title.orEmpty(), Type.body) }
}

@Composable
private fun BatchSummary(desk: PrintDesk, group: List<PrintJob>, project: String?, expanded: Boolean,
                         toggle: () -> Unit, view: (PrintJob) -> Unit, share: () -> Unit) {
    val active = group.any { it.active }
    val saved = group.count { it.state is PrintJob.State.Done }
    val failed = group.count { it.state is PrintJob.State.Failed }
    val cancelled = group.count { it.state is PrintJob.State.Cancelled }
    val summary = listOfNotNull(
        tr(if (active) R.string.flow_progress else R.string.flow_complete, saved, group.size),
        tr(R.string.flow_batch_failed, failed).takeIf { failed > 0 },
        tr(R.string.flow_batch_cancelled, cancelled).takeIf { cancelled > 0 },
    ).joinToString(" · ")
    Column(Modifier.fillMaxWidth().glass(20.dp, shadow = false).padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth().clickable(onClick = toggle), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Txt(project ?: tr(R.string.flow_batch_title, group.size), Type.title, color = Ink.GlassText)
                Txt(summary, Type.label, color = if (failed > 0) Ink.Rec else Ink.Accent, maxLines = 2)
            }
            IconButton(if (expanded) Glyph.Down else Glyph.Chevron,
                tr(if (expanded) R.string.ui_0216 else R.string.ui_0420), toggle)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            for (job in group.take(5)) {
                FilinControl(job.title, state = job.id, target = job.id) { view(job) }
                QueuePicture(desk, job, 240, Modifier.weight(1f).height(78.dp).clip(RoundedCornerShape(8.dp))
                    .clickable { view(job) })
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn(tr(if (expanded) R.string.ui_0216 else R.string.ui_0420), toggle,
                Modifier.weight(1f), BtnKind.Line, BtnSize.Small)
            if (!active && saved > 0) Btn(tr(R.string.flow_share, saved), share,
                Modifier.weight(1.5f), BtnKind.Key, BtnSize.Small, Glyph.Share)
        }
    }
}

@Composable
private fun QueueRow(job: PrintJob, desk: PrintDesk, cancel: () -> Unit, view: () -> Unit, share: () -> Unit) {
    val state = job.state
    val done = (state as? PrintJob.State.Done)?.printed
    val progress = when (state) {
        PrintJob.State.Waiting -> tr(R.string.ui_0234)
        PrintJob.State.Working -> job.strip?.let {
            if (job.stage == it.frames.size) tr(R.string.ui_0235)
            else tr(R.string.ui_0236, (job.stage + 1), (it.frames.size))
        } ?: "${job.stage + 1}/${stages.size} · ${stages[job.stage.coerceIn(stages.indices)]}"
        PrintJob.State.Stopping -> tr(R.string.ui_0237)
        PrintJob.State.Cancelled -> tr(R.string.ui_0238)
        is PrintJob.State.Failed -> tr(R.string.ui_0239, (state.reason))
        is PrintJob.State.Done -> tr(R.string.ui_0240, (state.printed.width), (state.printed.height))
    }
    Column(Modifier.fillMaxWidth().glass(16.dp, shadow = false).padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilinControl(job.title, state = progress, target = job.id) { view() }
            QueuePicture(desk, job, 176, Modifier.size(64.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = view))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Txt(job.title, Type.label, color = Ink.GlassText, maxLines = 2)
                Txt("${job.format.label} · $progress", Type.body, color = if (state is PrintJob.State.Failed) Ink.Rec else Ink.GlassDim, maxLines = 4)
                done?.let {
                    Txt(tr(if (it.inGallery) R.string.ui_0241 else R.string.ui_0242), Type.micro, color = Ink.GlassDim)
                    it.highlightReport?.let { report -> Txt(report.label(job.format), Type.micro, color = Ink.GlassDim, maxLines = 2) }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Btn(if (done != null) tr(R.string.ui_0224) else if (job.strip != null) tr(R.string.ui_0225) else tr(R.string.ui_0226),
                view, Modifier.weight(1f, fill = false), kind = BtnKind.Line, size = BtnSize.Small, icon = Glyph.Album)
            if (job.active) {
                if (state != PrintJob.State.Stopping) Btn(tr(R.string.ui_0057), cancel, kind = BtnKind.Line, size = BtnSize.Small)
            } else {
                if (done != null) Btn(tr(R.string.ui_0214), share, size = BtnSize.Small, icon = Glyph.Share)
                if (desk.canRetry(job)) Btn(tr(R.string.ui_0033), { desk.retry(job) }, kind = BtnKind.Key, size = BtnSize.Small)
                IconButton(Glyph.Close, tr(R.string.ui_0243), { desk.dismiss(job) })
            }
        }
    }
}

/** Rows use small images. Only the opened viewer asks for a bigger decode of the saved image. */
@Composable
private fun QueuePicture(desk: PrintDesk, job: PrintJob, edge: Int, modifier: Modifier, large: Boolean = false) {
    val context = LocalContext.current
    val saved = (job.state as? PrintJob.State.Done)?.printed
    val source = if (saved == null) desk.sourceThumbnail(job) else null
    val photo by produceState<QueueImage>(QueueImage.Loading, job.id, saved, source, edge) {
        value = QueueImage.Loading
        value = withContext(Dispatchers.IO) {
            try {
                val bitmap = when {
                    saved == null -> source?.let { BitmapFactory.decodeFile(it.path) }
                    job.format == PrintFormat.DNG -> {
                        // Check the original output still exists before displaying its companion.
                        if (large && !canOpenQueueOutput(context, saved.uri)) return@withContext QueueImage.Unavailable
                        val preview = desk.outputPreview(job)
                        if (preview.isFile) decodeQueueImage(context, Uri.fromFile(preview), edge) else saved.preview
                    }
                    else -> decodeQueueImage(context, saved.uri, edge)
                }
                if (bitmap != null) QueueImage.Ready(bitmap.asImageBitmap())
                else if (saved != null && job.format == PrintFormat.DNG) QueueImage.NoDngPreview else QueueImage.Unavailable
            } catch (_: java.io.IOException) { QueueImage.Unavailable }
            catch (_: SecurityException) { QueueImage.Unavailable }
            catch (_: IllegalArgumentException) { QueueImage.Unavailable }
            catch (_: OutOfMemoryError) { QueueImage.Unavailable }
        }
    }
    val shown = photo
    if (shown is QueueImage.Ready) {
        val label = if (saved != null) tr(R.string.ui_0198) else if (job.strip != null) tr(R.string.ui_0245) else tr(R.string.ui_0246)
        Image(shown.bitmap, label, modifier, contentScale = if (large) ContentScale.Fit else ContentScale.Crop)
    } else Box(modifier.background(Ink.Bg3), contentAlignment = Alignment.Center) {
        if (!large) Icon(Glyph.Album, tint = Ink.Dim, size = 21.dp)
        else Txt(when {
            shown is QueueImage.Loading -> tr(R.string.ui_0247)
            saved == null -> tr(R.string.ui_0248)
            shown == QueueImage.NoDngPreview -> tr(R.string.ui_0249)
            else -> tr(R.string.ui_0250)
        }, Type.body, Modifier.padding(14.dp), color = Ink.Dim)
    }
}

private sealed interface QueueImage {
    data object Loading : QueueImage
    data class Ready(val bitmap: ImageBitmap) : QueueImage
    data object Unavailable : QueueImage
    data object NoDngPreview : QueueImage
}

private fun canOpenQueueOutput(context: Context, uri: Uri): Boolean =
    runCatching { context.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false }.getOrDefault(false)

private fun decodeQueueImage(context: Context, uri: Uri, edge: Int): android.graphics.Bitmap? {
    val resolver = context.contentResolver
    if (Build.VERSION.SDK_INT >= 28) return ImageDecoder.decodeBitmap(if (uri.scheme == "file") ImageDecoder.createSource(java.io.File(requireNotNull(uri.path)))
        else ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val size = info.size
        val longest = maxOf(size.width, size.height)
        if (longest > edge) decoder.setTargetSize((size.width.toLong() * edge / longest).toInt().coerceAtLeast(1),
            (size.height.toLong() * edge / longest).toInt().coerceAtLeast(1))
    }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    while (longest / sample > edge * 2) sample *= 2
    return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
}
