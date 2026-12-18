package com.spektra.latent.ui.newsroom

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.spektra.latent.APP_NAME
import com.spektra.latent.LatentApp
import com.spektra.latent.integration.NewsroomSession
import com.spektra.latent.integration.describe
import com.spektra.latent.integration.newsPreview
import com.spektra.latent.integration.obj
import com.spektra.latent.integration.updated
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.spektra.latent.R
import com.spektra.latent.data.Frame
import com.spektra.latent.data.Library
import com.spektra.latent.data.SavedPrint
import com.spektra.latent.i18n.tr
import com.spektra.latent.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Panel(val label: Int) { Show(R.string.news_show), Photo(R.string.ui_0310), Copy(R.string.news_copy) }

/** The newsroom owns a draft only, never a change to the library or a pending pick. */
@Composable
internal fun NewsroomDialog(initial: Frame?, library: Library, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val scope = rememberCoroutineScope()
    var frameId by rememberSaveable { mutableStateOf(initial?.id) }
    val rolls by library.rolls.collectAsStateWithLifecycle()
    val roll = remember(rolls, frameId) {
        rolls.firstOrNull { r -> r.frames.any { it.id == frameId } }?.frames.orEmpty()
    }
    val frame = roll.find { it.id == frameId }
    var picked by rememberSaveable { mutableStateOf<Uri?>(null) }
    var bulletin by rememberSaveable { mutableStateOf(Bulletin()) }
    var panel by rememberSaveable { mutableStateOf(Panel.Show) }
    var busy by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<SavedPrint?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val station = bulletin.template
    var thumbnails by remember(station.region) { mutableStateOf(emptyMap<Template, NewsArt>()) }
    var art by remember(station) { mutableStateOf<NewsArt?>(null) }
    var artError by remember(station, retry) { mutableStateOf<String?>(null) }
    LaunchedEffect(station, retry) {
        try {
            if (art == null) art = withContext(Dispatchers.IO) { NewsArt(app, station) }
            if (thumbnails.isEmpty()) thumbnails = withContext(Dispatchers.IO) {
                station.region.shows.associateWith { NewsArt(app, it, thumbnail = true) }
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: OutOfMemoryError) { artError = tr(R.string.batch_proof_memory) }
        catch (_: Exception) { artError = tr(R.string.batch_proof_render_error) }
    }
    val hasPhoto = frame != null || picked != null
    val file = frame?.file?.takeIf { picked == null }
    var photo by remember(file, picked, retry) { mutableStateOf<Bitmap?>(null) }
    var photoError by remember(file, picked, retry) { mutableStateOf<String?>(null) }
    LaunchedEffect(file, picked, retry) {
        if (!hasPhoto) return@LaunchedEffect
        try { photo = newsPhoto(app, file, picked) }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: OutOfMemoryError) { photoError = tr(R.string.batch_proof_memory) }
        catch (_: PreviewOnlyPhoto) { photoError = tr(R.string.ui_0897) }
        catch (_: Exception) { photoError = tr(R.string.ui_0900) }
    }
    val problem = artError ?: photoError
    fun clearResult() { saved = null; message = null }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && !busy) { clearResult(); picked = uri; retry++ }
    }
    fun pick() {
        if (busy) return
        try { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        catch (_: Exception) { message = tr(R.string.ui_0900) }
    }
    fun close() { if (!busy) onDismiss() }
    val layers = art
    val source = photo
    // Tool calls can follow each other before Compose has drawn the next frame.
    // Bind the pixels and the export token to the very same immutable draft.
    val renderedId = frameId
    val renderedPick = picked
    val renderedRetry = retry
    val renderedDraft = bulletin
    val token = remember(file, renderedId, renderedPick, renderedDraft, renderedRetry) {
        java.util.UUID.randomUUID().toString()
    }
    fun currentDraft() = renderedId == frameId && renderedPick == picked && renderedRetry == retry &&
        renderedDraft == bulletin && (picked != null || frame == null || library.frame(frame.id)?.file == file)
    suspend fun save(): SavedPrint {
        check(currentDraft() && !busy && source != null && layers != null) { tr(R.string.news_failed) }
        busy = true
        clearResult()
        try {
            return exportBulletin(app, layers, source, renderedDraft).also { if (currentDraft()) saved = it }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: OutOfMemoryError) { message = tr(R.string.batch_proof_memory) }
        catch (_: Exception) { message = tr(R.string.news_failed) }
        finally { busy = false }
        error(message.orEmpty())
    }
    fun export() {
        if (!busy && source != null && layers != null) scope.launch {
            try { save() } catch (_: IllegalStateException) { /* already shown inline */ }
        }
    }
    fun share(result: SavedPrint) = sharePrints(context, listOf(result.uri to "image/jpeg"))
    val integration = (app as? LatentApp)?.integrations
    val binding = rememberUpdatedState(NewsroomSession(
        state = {
            val fresh = currentDraft()
            obj("open" to true, "draft" to token.takeIf { fresh }, "panel" to panel.name, "content" to bulletin.describe(),
                "photo" to frameId?.takeIf { picked == null && library.frame(it) != null }, "album_photo" to (picked != null),
                "busy" to busy, "ready" to (fresh && !busy && source != null && layers != null && problem == null),
                "saved" to (saved != null), "in_gallery" to saved?.inGallery, "error" to (problem ?: message))
        },
        edit = { args ->
            check(!busy) { tr(R.string.stock_saving) }
            // Resolve every field before touching the draft. Invalid host/pose combinations
            // must not leave behind a partially switched programme or a different photo.
            val next = bulletin.updated(args)
            val nextPanel = if (args.has("panel")) Panel.valueOf(args.getString("panel")) else panel
            val nextFrame = if (args.has("photo")) checkNotNull(library.frame(args.getLong("photo"))) {
                tr(R.string.flow_stale)
            } else null
            if (next != bulletin || nextFrame != null && (picked != null || nextFrame.id != frameId)) clearResult()
            if (nextFrame != null) { picked = null; frameId = nextFrame.id }
            panel = nextPanel
            bulletin = next
        },
        pick = { check(!busy); pick() },
        preview = {
            check(currentDraft() && !busy && source != null && layers != null && problem == null) { problem ?: tr(R.string.ui_0001) }
            newsPreview(layers, source, renderedDraft).also { check(currentDraft()) { tr(R.string.flow_stale) } }
        },
        export = { check(currentDraft()) { tr(R.string.flow_stale) }; saved ?: save() },
        share = { share(checkNotNull(saved) { tr(R.string.news_failed) }) },
        close = { check(!busy) { tr(R.string.stock_saving) }; close() },
    ))
    DisposableEffect(integration) {
        val session = NewsroomSession({ binding.value.state() }, { binding.value.edit(it) }, { binding.value.pick() },
            { binding.value.preview() }, { binding.value.export() }, { binding.value.share() }, { binding.value.close() })
        integration?.newsroom = session
        onDispose { if (integration?.newsroom === session) integration.newsroom = null }
    }
    ProofWindow(::close, "newsroom") { surface ->
        val focus = LocalFocusManager.current
        Column(surface) {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 14.dp).heightIn(min = 58.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(Glyph.Back, tr(R.string.flow_back), ::close, enabled = !busy)
                Column(Modifier.weight(1f)) {
                    Txt(tr(R.string.news_name), Type.title)
                    Txt("JPEG  /  1920 × 1080", Type.numMicro)
                }
                com.spektra.latent.integration.FilinDock(58.dp)
                Btn(tr(if (busy) R.string.stock_saving else R.string.ui_0708), { focus.clearFocus(); export() },
                    kind = BtnKind.Key, size = BtnSize.Small, icon = Glyph.Download,
                    enabled = !busy && source != null && layers != null)
            }
            saved?.let { result ->
                Row(Modifier.background(Ink.AccentSoft).padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    val location = if (result.inGallery) tr(R.string.ui_0209, APP_NAME) else tr(R.string.ui_0210)
                    Txt(location, Type.label, Modifier.weight(1f), maxLines = 3)
                    Btn(tr(R.string.ui_0214), {
                        try { share(result) }
                        catch (_: Exception) { message = tr(R.string.ui_0221) }
                    }, size = BtnSize.Small, icon = Glyph.Share)
                }
            }
            message?.let { Txt(it, Type.label, Modifier.padding(horizontal = 16.dp), color = Ink.Rec, maxLines = 2) }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val wide = maxWidth >= 620.dp && maxWidth > maxHeight
                val previewHeight = minOf(maxWidth * 9f / 16f, maxHeight * .43f)
                @Composable fun Preview(modifier: Modifier) {
                    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
                        val preview = layers ?: thumbnails[bulletin.template]?.takeIf {
                            bulletin.hostIndex == 0 && bulletin.poseIndex == 0
                        }
                        if (preview != null && problem == null && (!hasPhoto || source != null)) {
                            val view = Modifier.aspectRatio(16f / 9)
                            BroadcastImage(preview, source, bulletin, if (hasPhoto) view else view.clickable { pick() })
                        } else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Txt(problem ?: tr(R.string.ui_0001), Type.label, color = Ink.OnPhoto, maxLines = 2)
                            if (problem != null) Btn(tr(R.string.ui_0033), { retry++ },
                                kind = BtnKind.Key, size = BtnSize.Small)
                        }
                    }
                }
                @Composable fun Editor(modifier: Modifier) {
                    Column(modifier.padding(horizontal = 14.dp)) {
                        Seg(Panel.entries.map { Opt(it.name, tr(it.label)) }, panel.name,
                            { if (!busy) { focus.clearFocus(); panel = Panel.valueOf(it) } },
                            Modifier.fillMaxWidth().padding(vertical = 10.dp), style = SegStyle.Workbench, block = true)
                        key(panel) {
                            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 18.dp)) {
                                val change: (Bulletin) -> Unit = { if (!busy && it != bulletin) { clearResult(); bulletin = it } }
                                when (panel) {
                                    Panel.Show -> {
                                        if (!hasPhoto) Btn(tr(R.string.news_album), ::pick, Modifier.fillMaxWidth(),
                                            BtnKind.Line, icon = Glyph.Album)
                                        ShowControls(thumbnails, layers, source, bulletin, change)
                                    }
                                    Panel.Photo -> PhotoControls(roll, frame, picked, bulletin, change, onFrame = {
                                        if (!busy) { clearResult(); picked = null; frameId = it.id }
                                    }, onPick = ::pick)
                                    Panel.Copy -> CopyControls(bulletin, change)
                                }
                            }
                        }
                    }
                }
                if (wide) Row(Modifier.fillMaxSize()) {
                    Preview(Modifier.weight(1.2f).fillMaxHeight())
                    Editor(Modifier.weight(1f).fillMaxHeight())
                } else Column(Modifier.fillMaxSize()) {
                    Preview(Modifier.fillMaxWidth().height(previewHeight))
                    Editor(Modifier.fillMaxWidth().weight(1f))
                }
            }
        }
    }
}

@Composable
private fun BroadcastImage(art: NewsArt, photo: Bitmap?, bulletin: Bulletin, modifier: Modifier) {
    Canvas(modifier) {
        drawIntoCanvas { drawBulletin(it.nativeCanvas, size.width, size.height, art, photo, bulletin) }
    }
}

@Composable
private fun OptionTile(label: String, active: Boolean, select: () -> Unit, modifier: Modifier,
                       caption: Boolean = false, portrait: Boolean = false, content: @Composable () -> Unit) {
    com.spektra.latent.integration.FilinControl(label, type = "choice", state = active) { select() }
    val shape = RoundedCornerShape(10.dp)
    Column(modifier.clip(shape).semantics(mergeDescendants = true) { contentDescription = label; selected = active }
        .clickable(role = Role.Button, onClick = select),
        horizontalAlignment = Alignment.CenterHorizontally) {
        val image = when {
            portrait -> Modifier.fillMaxWidth().height(56.dp)
            caption -> Modifier.fillMaxWidth().aspectRatio(16f / 9)
            else -> Modifier.fillMaxSize()
        }
        Box(image.clip(shape).background(Ink.CardHi)
            .border(if (active) 2.dp else 1.dp, if (active) Ink.Accent else Ink.Line2, shape)) {
            content()
            if (active) Box(Modifier.align(Alignment.TopEnd).background(Ink.Accent, RoundedCornerShape(bottomStart = 8.dp))
                .padding(3.dp)) { Icon(Glyph.Check, tint = if (Ink.light) Color.White else Ink.AmberInk, size = 12.dp) }
        }
        if (caption) Txt(label, Type.micro, Modifier.padding(top = 4.dp).clearAndSetSemantics {},
            color = if (active) Ink.Accent else Ink.Dim)
    }
}

@Composable
private fun ShowControls(thumbnails: Map<Template, NewsArt>, art: NewsArt?, photo: Bitmap?, draft: Bulletin,
                         change: (Bulletin) -> Unit) {
    val station = draft.template
    Seg(Region.entries.map { Opt(it.name, tr(it.label)) }, station.region.name,
        { change(draft.switchTo(Region.valueOf(it).shows.first())) },
        Modifier.fillMaxWidth(), style = SegStyle.StockFilter, block = true)
    Ctl(tr(R.string.news_template), value = tr(station.label), valueStyle = Type.label, valueSet = true) {
        // Keep two- and three-station regions at the same height so the pose grid stays put.
        val shows = station.region.shows
        Row(Modifier.fillMaxWidth(shows.size / 3f).align(Alignment.CenterHorizontally),
            horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            shows.forEach { t ->
                val next = draft.switchTo(t)
                OptionTile(tr(t.label), t == station, { change(next) }, Modifier.weight(1f), caption = true) {
                    val tile = if (t == station) art else thumbnails[t]
                    if (tile != null) BroadcastImage(tile, photo, next, Modifier.fillMaxSize())
                }
            }
        }
    }
    if (art == null) return
    Ctl(tr(R.string.news_host), value = draft.host.name, valueStyle = Type.label, valueSet = true) {
        Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            station.cast.forEachIndexed { index, host ->
                OptionTile(host.name, draft.hostIndex == index, { change(draft.selectHost(index)) },
                    Modifier.weight(1f), caption = true, portrait = true) {
                    Portrait(art.people[index][0], station.fullLength)
                }
            }
        }
    }
    Ctl(tr(R.string.news_pose), value = tr(draft.host.poses[draft.poseIndex]), valueStyle = Type.label, valueSet = true) {
        draft.host.poses.indices.chunked(3).forEachIndexed { row, indices ->
            if (row > 0) Gap(height = 8.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                indices.forEach { index ->
                    OptionTile(tr(draft.host.poses[index]), draft.poseIndex == index, { change(draft.copy(poseIndex = index)) },
                        Modifier.weight(1f), caption = true, portrait = true) {
                        Portrait(art.people[draft.hostIndex][index], station.fullLength)
                    }
                }
            }
        }
    }
}

/** A waist-up crop keeps expressions legible, including on the full-length programmes. */
@Composable
private fun Portrait(person: Bitmap, fullLength: Boolean) {
    val paint = remember { android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG) }
    Canvas(Modifier.fillMaxSize().padding(top = 4.dp)) {
        val scale = minOf(size.width / person.width, size.height * (if (fullLength) 2.2f else 1.13f) / person.height)
        val x = (size.width - person.width * scale) / 2
        drawIntoCanvas {
            it.nativeCanvas.drawBitmap(person, null, android.graphics.RectF(x, 0f, size.width - x, person.height * scale), paint)
        }
    }
}

@Composable
private fun PhotoControls(roll: List<Frame>, frame: Frame?, picked: Uri?, draft: Bulletin, change: (Bulletin) -> Unit,
                          onFrame: (Frame) -> Unit, onPick: () -> Unit) {
    if (frame != null) Ctl(tr(R.string.news_roll)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
            state = rememberLazyListState(roll.indexOfFirst { it.id == frame.id }.coerceAtLeast(0))) {
            items(roll, key = { it.id }) { item ->
                OptionTile(item.name, picked == null && frame.id == item.id, { onFrame(item) }, Modifier.size(72.dp)) {
                    FileImage(item.thumb, Modifier.fillMaxSize(), photoId = item.id)
                }
            }
        }
    }
    Btn(tr(R.string.news_album), onPick, Modifier.fillMaxWidth(), BtnKind.Line, icon = Glyph.Album)
    Ctl(tr(R.string.news_size), note = tr(R.string.news_note)) {
        Seg(listOf(Opt("fill", tr(R.string.news_fill)), Opt("fit", tr(R.string.news_fit))),
            if (draft.fit) "fit" else "fill", { change(draft.copy(fit = it == "fit")) },
            Modifier.fillMaxWidth(), style = SegStyle.Workbench, block = true)
    }
}

@Composable
private fun CopyControls(draft: Bulletin, change: (Bulletin) -> Unit) {
    val focus = LocalFocusManager.current
    var beforeShuffle by rememberSaveable(draft.template) { mutableStateOf<Bulletin?>(null) }
    @Composable fun Field(label: Int, value: String, limit: Int, update: (String) -> Bulletin) {
        Ctl(tr(label), value = "${value.length}/$limit") {
            TextEntry(value, {
                if (label == R.string.news_headline || label == R.string.news_detail) beforeShuffle = null
                change(update(it))
            }, tr(if (label == R.string.news_credit) R.string.news_optional else label),
                { focus.clearFocus() }, limit = limit)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Btn(tr(R.string.news_shuffle), {
            focus.clearFocus()
            if (beforeShuffle == null) beforeShuffle = draft
            change(draft.shuffle())
        }, Modifier.weight(1f), BtnKind.Key, size = BtnSize.Small, icon = Glyph.Sync)
        beforeShuffle?.let { previous ->
            Btn(tr(R.string.news_undo), {
                focus.clearFocus()
                change(draft.restoreHeadlines(previous))
                beforeShuffle = null
            }, Modifier.weight(1f), BtnKind.Line, size = BtnSize.Small, icon = Glyph.Undo)
        }
    }
    Field(R.string.news_headline, draft.title, 54) { draft.copy(headline = it) }
    Field(R.string.news_detail, draft.caption, 80) { draft.copy(detail = it) }
    Field(R.string.news_tag, draft.kicker, 24) { draft.copy(tag = it) }
    Field(R.string.news_credit, draft.credit, 32) { draft.copy(credit = it) }
    Btn(tr(R.string.news_reset), {
        focus.clearFocus()
        beforeShuffle = null
        change(draft.resetCopy())
    }, Modifier.fillMaxWidth(), BtnKind.Line, size = BtnSize.Small, icon = Glyph.Undo)
}
