package com.spektra.latent.ui.library

import com.spektra.latent.integration.FilinControl
import com.spektra.latent.integration.FilinBackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.spektra.latent.R
import com.spektra.latent.data.Frame
import com.spektra.latent.data.Library
import com.spektra.latent.data.Pick
import com.spektra.latent.i18n.tr
import com.spektra.latent.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Review a frozen set of IDs with live metadata. Rejecting a pick must not drop the next photo under the finger. */
@Composable
internal fun ReviewScreen(library: Library, frames: List<Frame>, start: Long, close: (Long) -> Unit, edit: (Long) -> Unit) {
    val pager = rememberPagerState(initialPage = frames.indexOfFirst { it.id == start }.coerceAtLeast(0)) { frames.size }
    val current = frames.getOrNull(pager.currentPage) ?: frames.last()
    val scope = rememberCoroutineScope()
    val overlays = LocalOverlays.current
    var pinned by remember { mutableStateOf<Long?>(null) }
    val fixed = frames.find { it.id == pinned }
    var busy by remember { mutableStateOf(false) }
    fun mark(flag: Pick? = null, rating: Int? = null) {
        if (busy || pager.isScrollInProgress) return
        busy = true
        scope.launch {
            try {
                if (library.mark(current.rollId, listOf(current.id), flag, rating) == 0) overlays?.toast(tr(R.string.flow_stale))
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { overlays?.toast(tr(R.string.project_save_failed)) }
            finally { busy = false }
        }
    }
    com.spektra.latent.integration.BindPhotoSelection("review", listOf(current.id), fixed?.id)
    fun back() { if (fixed != null) pinned = null else close(current.id) }
    FilinBackHandler(onBack = ::back)
    Column(Modifier.fillMaxSize().background(Ink.Bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(Glyph.Back, tr(R.string.flow_back), ::back)
            Column(Modifier.weight(1f)) {
                Txt(current.name, Type.label)
                Txt("${pager.currentPage+1} / ${frames.size}", Type.numMicro, color = Ink.Dim)
            }
            if (frames.size > 1) Chip(tr(if (fixed == null) R.string.lab_compare else R.string.studio_end), fixed != null, {
                if (fixed != null) pinned = null else {
                    pinned = current.id
                    val next = if (pager.currentPage == frames.lastIndex) pager.currentPage-1 else pager.currentPage+1
                    scope.launch { pager.animateScrollToPage(next) }
                }
            })
            Gap(width = 6.dp)
            Btn(tr(R.string.studio_edit), { edit(current.id) }, kind = BtnKind.Key, size = BtnSize.Small, enabled = !busy)
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().background(Color.Black)) {
            val horizontal = maxWidth > maxHeight
            @Composable fun Reel(modifier: Modifier) {
                HorizontalPager(pager, modifier, key = { frames[it].id }) { page ->
                    ReviewImage(library, frames[page], Modifier.fillMaxSize(), fixed != null, page == pager.settledPage)
                }
            }
            when {
                fixed == null -> Reel(Modifier.fillMaxSize())
                horizontal -> Row(Modifier.fillMaxSize()) {
                    ReviewImage(library, fixed, Modifier.weight(1f).fillMaxHeight(), true, true)
                    Reel(Modifier.weight(1f).fillMaxHeight())
                }
                else -> Column(Modifier.fillMaxSize()) {
                    ReviewImage(library, fixed, Modifier.weight(1f).fillMaxWidth(), true, true)
                    Reel(Modifier.weight(1f).fillMaxWidth())
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(Glyph.Back, tr(R.string.studio_prev), { scope.launch { pager.animateScrollToPage(pager.currentPage-1) } },
                enabled = pager.canScrollBackward && !pager.isScrollInProgress)
            for (n in 1..5) {
                val on = current.rating >= n
                IconButton(if (on) Glyph.Starred else Glyph.Star, if (current.rating == n) tr(R.string.flow_unrate) else tr(R.string.flow_stars, n),
                    { mark(rating = if (current.rating == n) 0 else n) }, Modifier.weight(1f),
                    tint = if (on) Ink.Accent else Ink.Dim, enabled = !busy)
            }
            IconButton(Glyph.Chevron, tr(R.string.studio_next), { scope.launch { pager.animateScrollToPage(pager.currentPage+1) } },
                enabled = pager.canScrollForward && !pager.isScrollInProgress)
        }
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            @Composable fun Flag(label: Int, flag: Pick, color: Color) {
                val active = current.pick == flag
                FilinControl(tr(label), !busy, "choice", active, target = current.id) { mark(flag) }
                Box(Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(16.dp))
                    .background(if (active) color.copy(alpha = .16f) else Ink.Well)
                    .clickable(enabled = !busy) { mark(flag) }.semantics { selected = active }, contentAlignment = Alignment.Center) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (active) Icon(Glyph.Check, tint = color, size = 16.dp)
                        Txt(tr(label), Type.body, color = if (active) color else Ink.Dim)
                    }
                }
            }
            Flag(R.string.flow_picks, Pick.Keep, Ink.Accent)
            Flag(R.string.flow_neutral, Pick.None, Ink.Text)
            Flag(R.string.flow_rejected, Pick.Reject, Ink.Rec)
        }
    }
}

@Composable
private fun ReviewImage(library: Library, frame: Frame, modifier: Modifier, label: Boolean, load: Boolean) {
    var proxy by remember(frame.id,frame.revision) { mutableStateOf(frame.thumb) }
    var focus by remember(frame.id, load) { mutableStateOf<TransformOrigin?>(null) }
    LaunchedEffect(frame.id,frame.revision,load) {
        if (load) library.proxy(frame, 1600)?.let { proxy = it }
    }
    Box(modifier.clipToBounds().pointerInput(frame.id, load) {
        detectTapGestures(onDoubleTap = { tap ->
            focus = if (focus != null) null else TransformOrigin(
                (tap.x / size.width).coerceIn(0f, 1f), (tap.y / size.height).coerceIn(0f, 1f))
        })
    }) {
        FileImage(proxy, Modifier.fillMaxSize().graphicsLayer {
            transformOrigin = focus ?: TransformOrigin.Center
            scaleX = if (focus == null) 1f else 2f
            scaleY = scaleX
        }, ContentScale.Fit, frame.id)
        if (label) Txt(frame.name, Type.micro, Modifier.align(Alignment.BottomStart).padding(end = 54.dp)
            .background(Color.Black.copy(alpha = .65f)).padding(6.dp), color = Color.White)
        IconButton(if (focus == null) Glyph.Loupe else Glyph.Fit,
            tr(if (focus == null) R.string.ui_0737 else R.string.studio_fit_screen),
            { focus = if (focus == null) TransformOrigin.Center else null },
            Modifier.align(Alignment.BottomEnd).padding(6.dp).background(Color.Black.copy(alpha = .55f), CircleShape),
            tint = Color.White)
    }
}
