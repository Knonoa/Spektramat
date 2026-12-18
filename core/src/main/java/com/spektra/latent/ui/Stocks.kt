package com.spektra.latent.ui

import com.spektra.latent.integration.FilinControl
import com.spektra.latent.i18n.localizedLabel

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.spektra.latent.data.Frame
import com.spektra.latent.data.CreativeSource
import com.spektra.latent.data.PhotoProxyStore
import com.spektra.latent.data.PhotoLutCache
import com.spektra.latent.gl.PhotoPreviewRenderer
import com.spektra.latent.engine.Catalog
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.LutTexture
import com.spektra.latent.engine.PhotoPreviewLut
import com.spektra.latent.model.Look
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

/** A film stock, a LUT look or a paper as the pickers show it. */
class Stock(val id: String, val name: String, val kind: String, val lut: Boolean = false)

/** What a look that is a colour table is called in the pickers. */
const val LUT_KIND = "LUT"

/** Every film the engine has, in its own order, then the LUT looks. */
fun filmStocks(): List<Stock> = filmStocks(FilmEngine.catalog)

internal fun filmStocks(catalog: Catalog): List<Stock> = catalog.stocks.filterNot { it.archived }.map {
    Stock(it.id, it.name, if (it.lut) LUT_KIND else filmKind(it.positive, it.blackAndWhite, it.cine), it.lut)
}

private const val FAVORITE = "@favorite"
private const val CUSTOM = "@custom"
private val KINDS get() = listOf(Opt("", localizedLabel("全部")), Opt("彩色负片", localizedLabel("彩色负")), Opt("反转片", localizedLabel("反转片")), Opt("电影负片", localizedLabel("电影负")), Opt("黑白负片", localizedLabel("黑白负")), Opt(LUT_KIND, LUT_KIND))

/**
 * Film stocks or papers to choose from. With a [frame] and its [look] every
 * one is shown as that photograph wearing it, using a cached colour cube
 * on the shared source proxy. The film picker can replace those samples with
 * lightweight, stock-specific cartridge artwork. This is only a browser
 * preference: choosing a stock still changes the photograph's look.
 *
 * @param bleed the side padding of what holds this: the row scrolls out to the edges through it
 */
@Composable
fun StockRail(
    items: List<Stock>,
    selected: String,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
    frame: Frame? = null,
    look: Look? = null,
    bleed: Dp = 0.dp,
    cartridgeArt: Boolean = false,
) {
    val catalog = FilmEngine.catalog
    val films = items.isNotEmpty() && items.all { catalog.film(it.id) != null }
    val custom = if (films) items.filter { catalog.film(it.id)?.custom == true }
        .sortedByDescending { catalog.film(it.id)?.favorite == true } else emptyList()
    val favorites = if (films) items.filter { catalog.film(it.id)?.favorite == true } else emptyList()
    val kinds = buildList {
        if (favorites.isNotEmpty()) add(Opt(FAVORITE, tr(R.string.lab_favorite)))
        if (custom.isNotEmpty()) add(Opt(CUSTOM, tr(R.string.stock_mine)))
        addAll(KINDS)
    }
    var kind by remember { mutableStateOf(if (custom.any { it.id == selected }) CUSTOM else "") }
    val visible = when {
        kind == FAVORITE -> favorites.ifEmpty { items }
        kind == CUSTOM && custom.isNotEmpty() -> custom
        kind == CUSTOM -> items
        films && kind.isNotEmpty() -> items.filter { it.kind == kind }
        else -> items
    }
    val context = LocalContext.current
    val pictured = frame != null && look != null && !cartridgeArt
    // No renderer, proxy acquisition, cube generation or sample jobs in artwork mode.
    val renderer = remember(context, pictured) { if (pictured) PhotoPreviewRenderer(context) else null }
    DisposableEffect(renderer) { onDispose { renderer?.release() } }
    Column(modifier) {
        if (films) {
            val fontScale = LocalDensity.current.fontScale
            val itemWidth = if (kinds.maxOf { it.label.length } <= 3) 46.dp else 82.dp
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth >= 8.dp + itemWidth * kinds.size * fontScale.coerceAtLeast(1f)) {
                    Seg(kinds, kind, { kind = it }, Modifier.fillMaxWidth(), style = SegStyle.StockFilter, block = true)
                } else {
                    // Let short labels share the row with longer ones before scrolling.
                    // This keeps both Favorites and LUT reachable on a typical phone.
                    Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                        Seg(kinds, kind, { kind = it }, style = SegStyle.StockFilter, minItem = 40.dp)
                    }
                }
            }
            Gap(height = 8.dp)
        }
        // open on the chosen one
        val start = visible.indexOfFirst { it.id == selected }.coerceAtLeast(0)
        val list = rememberLazyListState(initialFirstVisibleItemIndex = start)
        LaunchedEffect(selected, items.size, favorites.isEmpty()) {
            if ((kind == CUSTOM && custom.isEmpty()) || (kind == FAVORITE && favorites.isEmpty())) kind = ""
            else if (visible.none { it.id == selected } && items.any { it.id == selected }) {
                kind = if (custom.any { it.id == selected }) CUSTOM else ""
            }
        }
        LaunchedEffect(kind, selected, items) {
            val index = visible.indexOfFirst { it.id == selected }
            if (index < 0 || list.layoutInfo.visibleItemsInfo.none { it.index == index }) list.scrollToItem(index.coerceAtLeast(0))
        }
        // A LazyRow only composes visible tiles. Advertise the entire filtered list
        // to the assistant, including a newly imported stock beyond the viewport.
        if (com.spektra.latent.integration.LocalFilinActions.current != null) {
            for (stock in visible) androidx.compose.runtime.key(stock.id) {
                FilinControl(stock.name, type = "choice", state = stock.id == selected, target = stock.id) { onPick(stock.id) }
            }
        }
        val accent = Ink.Accent
        LazyRow(
            Modifier.layoutBleed(bleed).fillMaxWidth(),
            state = list,
            contentPadding = PaddingValues(horizontal = bleed),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(visible, key = { it.id }) { s ->
                val tile = if (films) 84.dp else 92.dp
                val on = s.id == selected
                Column(
                    Modifier
                        .width(tile)
                        .clickable(remember { MutableInteractionSource() }, indication = null, role = Role.RadioButton) { onPick(s.id) }
                        .semantics { this.selected = on }
                        .drawBehind {
                            if (on) drawRect(accent, Offset(0f, size.height - 2.dp.toPx()), Size(size.width, 2.dp.toPx()))
                        }
                        .padding(bottom = 5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // a LUT look is marked in the corner of its tile, with a sample or without one
                    if (pictured) Box(Modifier.size(tile)) {
                        StockSample(s, films, frame!!, look!!, renderer!!, Modifier.matchParentSize())
                        if (s.lut) LutMark(Modifier.align(Alignment.BottomEnd))
                    } else if (films && cartridgeArt && !s.lut) FilmCartridge(s, Modifier.size(tile))
                    else if (s.lut) Box(Modifier.size(tile).lutTile()) { LutMark(Modifier.align(Alignment.BottomEnd)) }
                    val own = catalog.film(s.id)?.custom == true
                    Txt(
                        (if (films && catalog.film(s.id)?.favorite == true) "★ " else "") + (if (own) s.name else shortName(s.name)),
                        Type.film.copy(fontSize = 11.sp, letterSpacing = .04.em, lineHeight = 14.3.sp),
                        Modifier.heightIn(min = 28.6.dp), color = if (on) Ink.GlassText else Ink.GlassDim, maxLines = 2,
                    )
                    Txt(if (own) tr(if (s.lut) R.string.stock_my_lut else R.string.stock_my_film) else localizedLabel(s.kind),
                        Type.micro.copy(lineHeight = 14.sp), color = if (own) Ink.Accent else Ink.Faint)
                }
            }
        }
    }
}

/** "lut" in the corner of a tile: this look is a colour table, not a film the engine simulates. */
@Composable
internal fun LutMark(modifier: Modifier = Modifier) {
    Txt(
        "lut", Type.micro.copy(fontSize = 11.sp, lineHeight = 13.sp, letterSpacing = .06.em, fontWeight = FontWeight.SemiBold),
        modifier.padding(4.dp).background(Color.Black.copy(alpha = .58f), RoundedCornerShape(4.dp))
            .padding(horizontal = 5.dp, vertical = 1.5.dp),
        color = Ink.OnPhoto,
    )
}

/** The tile of a LUT look when there is no photograph to show it on: a colour table's own grid. */
private fun Modifier.lutTile(): Modifier = background(Ink.Well).drawBehind {
    val cell = size.minDimension / 5f
    val gap = cell / 3f
    for (row in 0..2) for (column in 0..2) {
        drawRoundRect(
            Color.hsv(hue = (row * 3 + column) * 40f, saturation = .42f, value = 1f - row * .14f),
            topLeft = Offset(gap + column * (cell + gap), gap + row * (cell + gap)),
            size = Size(cell, cell), cornerRadius = CornerRadius(cell * .22f),
        )
    }
}

private val sampleQueue = Semaphore(1)

/** Visible swatches share the floating source proxy and cached pointwise photo cubes. */
@Composable
private fun StockSample(stock: Stock, film: Boolean, frame: Frame, look: Look, renderer: PhotoPreviewRenderer, modifier: Modifier) {
    val context = LocalContext.current
    // These tiny swatches preview the colour transform, not spatial effects.
    val base = look.copy(edge = look.edge.copy(on = false), date = look.date.copy(on = false), lutTexture = LutTexture.Default)
    val candidate = if (film) base.withFilm(stock.id) else base.copy(
        paper = if (stock.id == SCAN) look.paper else stock.id, scan = stock.id == SCAN,
    )
    val key = "${PhotoPreviewLut.SHAPER_ID}-${frame.id}-${frame.file.length()}-${frame.file.lastModified()}-${candidate.hashCode()}-${FilmEngine.renderCacheKey}"
    var image by remember(key) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(key) {
        var pending: android.graphics.Bitmap? = null
        try {
        val result = withContext(Dispatchers.IO) {
            sampleQueue.withPermit {
                val dir = File(context.cacheDir, "stock-samples").apply { mkdirs() }
                dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(200)?.forEach { it.delete() }
                val file = File(dir, "$key.jpg")
                val cached = (if (file.isFile) BitmapFactory.decodeFile(file.path) else null).also { pending = it }
                if (cached != null) cached.asImageBitmap()
                else try {
                    val cube = PhotoLutCache.get(context, candidate.photoOrder(0L), PhotoLutCache.SAMPLE_SIZE, interactive = false)
                    PhotoProxyStore.get(context).acquire(frame, candidate.aspect, candidate.lensShading, 128).use { source ->
                        currentCoroutineContext().ensureActive()
                        val sourceKey = "${frame.file.path}:${frame.file.length()}:${frame.file.lastModified()}:${candidate.aspect}:${candidate.lensShading}:${candidate.creative}:128"
                        val creative = if (candidate.creative.active) CreativeSource(context).apply(source, candidate, 128) else null
                        val bitmap = try {
                            renderer.render(creative ?: source, sourceKey, candidate, cube, false, 128)
                        } finally { creative?.close() }
                        pending = bitmap
                        currentCoroutineContext().ensureActive()
                        try {
                            file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 95, it) }
                        } catch (_: java.io.IOException) { /* a display cache is disposable */ }
                        bitmap.asImageBitmap()
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
            }
        }
        currentCoroutineContext().ensureActive()
        image = result
        pending = null
        } finally { pending?.recycle() }
    }
    image?.let { Image(it, null, modifier, contentScale = ContentScale.Crop) } ?: Box(modifier.background(Ink.Well))
}

/** In a list of papers: no paper at all, the film looked at directly. */
const val SCAN = "@scan"

fun filmKind(positive: Boolean, bw: Boolean, cine: Boolean) = when {
    bw -> "黑白负片"
    positive -> "反转片"
    cine -> "电影负片"
    else -> "彩色负片"
}

/** "Kodak Portra 400" -> "PORTRA 400": the maker is dropped, the way a film's edge print names it ("Kodak Professional" too). */
fun shortName(name: String): String {
    val words = name.trim().split(' ').filter { it.isNotEmpty() }
    val makers = setOf("kodak", "fujifilm", "fuji", "ilford")
    var kept = if (words.size > 1 && words[0].lowercase() in makers) words.drop(1) else words
    if (kept.size > 1 && kept[0].equals("Professional", ignoreCase = true)) kept = kept.drop(1)
    return kept.joinToString(" ").uppercase()
}
