package com.spektra.latent.ui.library

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.spektra.latent.APP_NAME
import com.spektra.latent.LatentApp
import com.spektra.latent.data.Frame
import com.spektra.latent.data.Library
import com.spektra.latent.data.PrintDesk
import com.spektra.latent.data.PrintFormat
import com.spektra.latent.data.Recipes
import com.spektra.latent.data.Roll
import com.spektra.latent.tether.Monitor
import com.spektra.latent.model.FilmStrip
import com.spektra.latent.model.Look
import com.spektra.latent.ui.Btn
import com.spektra.latent.ui.BtnKind
import com.spektra.latent.ui.BtnSize
import com.spektra.latent.ui.Ctl
import com.spektra.latent.ui.CtlColumn
import com.spektra.latent.ui.FileImage
import com.spektra.latent.ui.GAP
import com.spektra.latent.ui.Gap
import com.spektra.latent.ui.GlassPage
import com.spektra.latent.ui.GlassTone
import com.spektra.latent.ui.Glyph
import com.spektra.latent.ui.GlyphField
import com.spektra.latent.ui.GlyphSubject
import com.spektra.latent.ui.Icon
import com.spektra.latent.ui.IconButton
import com.spektra.latent.ui.Ink
import com.spektra.latent.ui.Lamp
import com.spektra.latent.ui.LocalOverlays
import com.spektra.latent.ui.LocalReducedMotion
import com.spektra.latent.ui.LocalScale
import com.spektra.latent.ui.Motion
import com.spektra.latent.ui.Opt
import com.spektra.latent.ui.PrintFormatPicker
import com.spektra.latent.ui.Seg
import com.spektra.latent.ui.SegStyle
import com.spektra.latent.ui.Sheet
import com.spektra.latent.ui.TextEntry
import com.spektra.latent.ui.TopBar
import com.spektra.latent.ui.Txt
import com.spektra.latent.ui.Type
import com.spektra.latent.ui.bottomInset
import com.spektra.latent.ui.darkroom.Darkroom
import com.spektra.latent.ui.darkroom.recipeLine
import com.spektra.latent.data.ContactSheet
import com.spektra.latent.ui.sharePrints
import com.spektra.latent.ui.glass
import com.spektra.latent.ui.leftInset
import com.spektra.latent.ui.rightInset
import com.spektra.latent.ui.topInset
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val TABS get() = listOf(Opt("0", tr(R.string.ui_0528)), Opt("1", tr(R.string.ui_0529)), Opt("2", tr(R.string.ui_0092)))

/**
 * The lab. Three ways in, one place to work:
 *
 *     工作台  import a photograph and work on it (the darkroom lives here)
 *     项目    photographs gathered by project -> its photographs -> onto the workbench
 *     全部    the phone's album, read directly -> onto the workbench
 *
 * @param frames photographs currently on the workbench, newest first
 * @param bench the photograph on the workbench, if there is one
 * @param fresh that photograph has only just been put there
 * @param onBench puts a photograph on the workbench and brings the workbench forward; true when it has just been imported
 */
@Composable
fun LabScreen(
    library: Library,
    recipes: Recipes,
    prints: PrintDesk,
    monitor: Monitor,
    frames: List<Frame>,
    tab: Int,
    onTab: (Int) -> Unit,
    bench: Frame?,
    fresh: Boolean,
    onArrived: () -> Unit,
    onBench: (Long, Boolean) -> Unit,
    onRemoveBench: (Long) -> Unit,
    project: Long?,
    onProject: (Long?) -> Unit,
    onStrip: (List<Long>, String) -> Unit,
) {
    val app = LocalContext.current.applicationContext as LatentApp
    val importing by library.importing.collectAsStateWithLifecycle()
    var source by remember { mutableStateOf(false) }

    // an import belongs to the app, not to this screen: it goes on if the person walks away
    fun import(uris: List<Uri>, into: Long? = null) {
        if (uris.isNotEmpty()) app.scope.launch {
            val report = library.import(uris, into)
            if (into == null) report.added.firstOrNull()?.let { onBench(it, true) }
        }
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { import(it) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { import(it) }
    fun pickPhotos() = photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    // RAW files rarely carry an image MIME type, so the file picker must not filter on one
    fun pickFiles() = files.launch(arrayOf("*/*"))

    val usableWidth = LocalConfiguration.current.screenWidthDp.dp - leftInset() - rightInset()
    val narrow = usableWidth < 390.dp
    val tabs: @Composable () -> Unit = {
        Seg(TABS, tab.toString(), { onTab(it.toInt()) }, style = if (narrow) SegStyle.TabsNarrow else SegStyle.Tabs, bare = true)
    }
    val reduced = LocalReducedMotion.current
    val view = when (tab) {
        0 -> if (bench == null) "empty" else "darkroom"
        1 -> if (project == null) "projects" else "project"
        else -> "album"
    }
    AnimatedContent(
        view,
        transitionSpec = { fadeIn(tween(if (reduced) 0 else 300, easing = Motion.Ease)) togetherWith fadeOut(tween(if (reduced) 0 else 150)) },
        label = "lab",
    ) { shown ->
        when (shown) {
            "darkroom" -> if (bench != null) Darkroom(
                library, recipes, prints, bench, frames, fresh, onArrived,
                onFrame = { onBench(it, false) }, onImport = { source = true }, onRemove = onRemoveBench, tabs = tabs,
            )
            "empty" -> BenchEmpty(importing != null, ::pickPhotos, ::pickFiles, tabs)
            "projects" -> Projects(library, monitor, onProject, tabs)
            "project" -> ProjectPhotos(library, recipes, prints, project, { onProject(null) }, { onBench(it, false) }, onStrip, tabs)
            else -> AlbumBrowser(library, { onBench(it, true) }, tabs)
        }
    }
    importing?.let { (done, total) -> Importing(done, total) }

    Sheet(source, { source = false }, title = tr(R.string.ui_0530)) {
        Txt(tr(R.string.ui_0531), Type.micro.copy(lineHeight = 17.6.sp), color = Ink.GlassDim, maxLines = 2)
        Gap(height = 8.dp)
        CtlColumn(Modifier.fillMaxWidth()) {
            SheetRow(Glyph.Album, tr(R.string.ui_0532), "JPEG、HEIC／HEIF、PNG、WebP、AVIF") { source = false; pickPhotos() }
            SheetRow(Glyph.File, tr(R.string.ui_0533), "DNG、ARW、CR2 / CR3、NEF、RAF、RW2、ORF …") { source = false; pickFiles() }
        }
    }
}

@Composable
internal fun SheetRow(icon: Glyph?, title: String, detail: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick).padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, tint = Ink.GlassDim)
            Gap(width = 14.dp)
        }
        Column(Modifier.weight(1f)) {
            Txt(title, Type.body, color = Ink.GlassText)
            if (detail.isNotEmpty()) Txt(detail, Type.micro, color = Ink.GlassDim, maxLines = 2)
        }
        Icon(Glyph.Chevron, tint = Ink.Faint, size = 18.dp)
    }
}

/** Something is being read in: said under the top capsules, wherever in the lab the person is. */
@Composable
private fun Importing(done: Int, total: Int) {
    Box(Modifier.fillMaxSize()) {
        Row(
            Modifier.align(Alignment.TopCenter).padding(top = topInset() - 2.dp, start = leftInset(), end = rightInset())
                .clip(CircleShape).background(Ink.Bg2.copy(alpha = .86f)).border(1.dp, Ink.Line, CircleShape)
                .padding(horizontal = 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Lamp()
            Txt(tr(R.string.ui_0534), Type.label, color = Ink.Dim)
            Txt("${done + 1} / $total", Type.num.copy(fontSize = 12.5.sp), color = Ink.Accent)
        }
    }
}

// ------------------------------------------------------------------ 工作台 · waiting for a photograph

@Composable
private fun BenchEmpty(busy: Boolean, onPhotos: () -> Unit, onFiles: () -> Unit, tabs: @Composable () -> Unit) {
    val scale = LocalScale.current
    GlassPage(
        behind = {
            Box(Modifier.fillMaxSize().background(Ink.Bg))
            // an empty strip of film, slowly running past
            GlyphField(GlyphSubject.Film(.3f, .36f), Modifier.fillMaxSize(), cell = 8.dp, noise = .13f)
        },
        chrome = {
            TopBar(tabs = tabs)
            BoxWithConstraints(
                Modifier.fillMaxSize().padding(start = scale.room + leftInset(), end = scale.room + rightInset(), top = topInset(), bottom = scale.page + bottomInset()),
            ) {
                val compact = maxHeight < 360.dp
                Column(
                    Modifier.align(Alignment.BottomStart).verticalScroll(rememberScrollState()).padding(bottom = if (compact) 0.dp else maxHeight * .09f),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
                ) {
                    Txt(tr(R.string.ui_0535), if (compact) Type.h1 else Type.display)
                    Txt(
                        if (busy) tr(R.string.ui_0536) else tr(R.string.ui_0537),
                        Type.body.copy(lineHeight = 24.5.sp), Modifier.widthIn(max = 336.dp), color = Ink.Dim, maxLines = 3,
                    )
                    Row(
                        Modifier.padding(top = 10.dp).glass(50.dp, shadow = false).padding(7.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Btn(tr(R.string.ui_0538), onPhotos, kind = BtnKind.Key, icon = Glyph.Album, enabled = !busy)
                        Btn(tr(R.string.ui_0398), onFiles, icon = Glyph.File, enabled = !busy)
                    }
                }
            }
        },
    )
}

// ------------------------------------------------------------------ 项目

private fun day(time: Long) = SimpleDateFormat("MM.dd", Locale.US).format(Date(time))

@Composable
private fun Projects(library: Library, monitor: Monitor, onOpen: (Long) -> Unit, tabs: @Composable () -> Unit) {
    val rolls by library.rolls.collectAsStateWithLifecycle()
    val app = LocalContext.current.applicationContext as LatentApp
    val scale = LocalScale.current
    val scope = rememberCoroutineScope()
    val overlays = LocalOverlays.current
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var managing by remember { mutableStateOf<Long?>(null) }
    var confirming by remember { mutableStateOf<Long?>(null) }
    var removing by remember { mutableStateOf<Long?>(null) }
    val managed = rolls.firstOrNull { it.id == managing }
    val confirmed = rolls.firstOrNull { it.id == confirming }

    fun remove(roll: Roll, deleteFiles: Boolean) {
        if (removing != null) return
        managing = null
        confirming = null
        removing = roll.id
        // File operations finish even if the person switches pages while deletion is running.
        app.scope.launch {
            try {
                val result = library.removeProject(roll.id, deleteFiles)
                when {
                    result.failedFiles.isNotEmpty() -> overlays?.toast(
                        tr(R.string.ui_0539), tr(R.string.ui_0540, (result.failedFiles.size)),
                    )
                    result.projectRemoved -> overlays?.toast(
                        if (deleteFiles) tr(R.string.ui_0541) else tr(R.string.ui_0542), roll.name,
                    )
                }
            } catch (_: Exception) {
                overlays?.toast(tr(R.string.ui_0543), tr(R.string.ui_0281))
            } finally {
                removing = null
            }
        }
    }
    GlassPage(
        behind = {
            Box(Modifier.fillMaxSize().background(Ink.Bg))
            // a card is neither squeezed nor stretched: the page has as many columns of them as it has room for
            LazyVerticalGrid(
                GridCells.Adaptive(scale.cell), Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = scale.page + leftInset(), end = scale.page + rightInset(), top = topInset(), bottom = scale.foot + bottomInset()),
                horizontalArrangement = Arrangement.spacedBy(scale.card),
                verticalArrangement = Arrangement.spacedBy(scale.card),
            ) {
                items(rolls, key = { it.id }) { roll ->
                    val live = monitor.connected && monitor.projectId == roll.id
                    ProjectCard(roll, live, onOpen = { onOpen(roll.id) }, onHold = {
                        if (removing == null) managing = roll.id
                    })
                }
                item(key = "new", span = { GridItemSpan(maxLineSpan) }) {
                    Row(
                        Modifier.height(48.dp).clickable(remember { MutableInteractionSource() }, indication = null) { creating = true },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Glyph.Plus, tint = Ink.Dim, size = 18.dp)
                        Txt(tr(R.string.ui_0527), Type.body, color = Ink.Dim)
                    }
                }
            }
        },
        chrome = { TopBar(tabs = tabs) },
    )
    NewProject(creating, { creating = false }, name, { name = it }) {
        val label = name.trim()
        scope.launch {
            val id = library.createProject(label)
            name = ""
            creating = false
            overlays?.toast(tr(R.string.ui_0544), label)
            onOpen(id)
        }
    }
    Sheet(managed != null, { managing = null }, title = managed?.name ?: tr(R.string.ui_0529)) {
        Txt(tr(R.string.ui_0545, (managed?.frames?.size ?: 0)), Type.micro, color = Ink.GlassDim)
        Gap(height = 8.dp)
        CtlColumn(Modifier.fillMaxWidth()) {
            SheetRow(Glyph.Close, tr(R.string.ui_0546), tr(R.string.ui_0547)) {
                managed?.let { remove(it, false) }
            }
            SheetRow(Glyph.Trash, tr(R.string.ui_0548), tr(R.string.ui_0549)) {
                confirming = managing
                managing = null
            }
        }
    }
    Sheet(
        confirmed != null, { confirming = null }, title = tr(R.string.ui_0550),
        foot = {
            Btn(tr(R.string.ui_0057), { confirming = null }, Modifier.weight(1f))
            Btn(tr(R.string.ui_0551), { confirmed?.let { remove(it, true) } }, Modifier.weight(1f), BtnKind.Danger)
        },
    ) {
        Txt(confirmed?.name.orEmpty(), Type.h1, color = Ink.GlassText, maxLines = 2)
        Gap(height = 10.dp)
        Txt(
            tr(R.string.ui_0552, (confirmed?.frames?.size ?: 0)),
            Type.body.copy(lineHeight = 24.sp), color = Ink.GlassDim, maxLines = 6,
        )
    }
}

/** A project is a small stack of its first photographs, with the first one on top. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProjectCard(roll: Roll, live: Boolean, onOpen: () -> Unit, onHold: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Ink.Card.copy(alpha = .72f))
            .border(1.dp, Ink.Line, shape)
            .combinedClickable(
                remember { MutableInteractionSource() }, indication = null,
                onClick = onOpen, onLongClick = onHold, onLongClickLabel = tr(R.string.ui_0553),
            )
            .padding(10.dp),
    ) {
        Box {
            ProjectCover(roll.frames.take(5))
            // Live archiving stays visible without squeezing a narrow card's title.
            if (live) Row(
                Modifier.align(Alignment.TopEnd)
                    .clip(CircleShape).background(Ink.Bg2.copy(alpha = .92f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Lamp()
                Txt(tr(R.string.ui_0554), Type.micro, color = Ink.Accent)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Txt(roll.name, Type.body.copy(fontSize = 15.sp, letterSpacing = .02.em), Modifier.weight(1f))
            Icon(Glyph.Chevron, tint = Ink.Faint, size = 16.dp)
        }
        Txt(
            tr(R.string.ui_0526, (roll.frames.size)) + (roll.frames.maxOfOrNull { it.taken }?.let { " · ${day(it)}" } ?: ""),
            Type.numSmall, Modifier.fillMaxWidth().padding(top = 3.dp, bottom = 2.dp),
        )
    }
}

/** Layer the actual thumbnails inside a bounded cover; no photo extends into its neighbour. */
@Composable
private fun ProjectCover(first: List<Frame>) {
    val availableHeight = LocalConfiguration.current.screenHeightDp.dp - topInset() - bottomInset()
    val maxCoverHeight = (availableHeight * .65f).coerceIn(112.dp, 260.dp)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val coverWidth = maxWidth
        val coverHeight = (maxWidth * .86f).coerceIn(112.dp, maxCoverHeight)
        val photoHeight = coverHeight * .76f
        val photoWidth = minOf(maxWidth * .80f, photoHeight * 1.25f)
        val photoShape = RoundedCornerShape(5.dp)
        Box(Modifier.fillMaxWidth().height(coverHeight).clip(RoundedCornerShape(10.dp))) {
            if (first.isEmpty()) {
                Column(
                    Modifier.align(Alignment.Center).size(photoWidth, photoHeight)
                        .clip(photoShape).background(Ink.Bg3).border(1.dp, Ink.Line, photoShape),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                ) {
                    Icon(Glyph.Lab, tint = Ink.Faint, size = 26.dp)
                    Txt(tr(R.string.ui_0555), Type.micro, color = Ink.Faint)
                }
            }
            // Draw the back of the stack first so every supplied thumbnail has a visible edge.
            for (index in first.indices.reversed()) {
                val turn = when (index) { 1 -> 3f; 2 -> -3f; 3 -> 5f; 4 -> -5f; else -> 0f }
                val shift = when (index) { 1 -> .025f; 2 -> -.025f; 3 -> .04f; 4 -> -.04f; else -> 0f }
                Box(
                    Modifier.align(Alignment.Center)
                        .offset(x = coverWidth * shift, y = coverHeight * (.05f - index * .025f))
                        .size(photoWidth, photoHeight)
                        .graphicsLayer { rotationZ = turn }
                        .shadow(3.dp, photoShape)
                        .clip(photoShape).background(Ink.Paper).padding(3.dp),
                ) {
                    FileImage(first[index].thumb, Modifier.fillMaxSize().clip(RoundedCornerShape(2.dp)))
                }
            }
        }
    }
}

@Composable
internal fun NewProject(visible: Boolean, onDismiss: () -> Unit, name: String, onName: (String) -> Unit, onCreate: () -> Unit) {
    Sheet(
        visible, onDismiss, title = tr(R.string.ui_0527),
        foot = { Btn(tr(R.string.ui_0556), onCreate, Modifier.weight(1f), BtnKind.Key, enabled = name.isNotBlank()) },
    ) {
        Txt(tr(R.string.ui_0557), Type.micro.copy(lineHeight = 17.6.sp), color = Ink.GlassDim, maxLines = 2)
        Gap(height = 12.dp)
        TextEntry(name, onName, tr(R.string.ui_0558), { if (name.isNotBlank()) onCreate() })
    }
}

private data class RecipeBatch(val projectId: Long, val ids: List<Long>, val name: String?, val look: Look)

/** Hold a photo or use the top right action to enter selection mode. */

@Composable
private fun ProjectPhotos(
    library: Library, recipes: Recipes, prints: PrintDesk, projectId: Long?,
    onBack: () -> Unit, onOpen: (Long) -> Unit, onStrip: (List<Long>, String) -> Unit, tabs: @Composable () -> Unit,
) {
    val rolls by library.rolls.collectAsStateWithLifecycle()
    val roll = rolls.firstOrNull { it.id == projectId }
    val context = LocalContext.current
    val scale = LocalScale.current
    val scope = rememberCoroutineScope()
    val overlays = LocalOverlays.current
    val saved by recipes.all.collectAsStateWithLifecycle()
    var contact by remember(projectId) { mutableStateOf<ContactSheet.Result?>(null) }
    var contactProgress by remember(projectId) { mutableStateOf<Pair<Int, Int>?>(null) }
    var selecting by remember(projectId) { mutableStateOf(false) }
    var selection by remember(projectId) { mutableStateOf(emptyList<Long>()) }
    var grouping by remember { mutableStateOf(false) }
    var printing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var showRecipes by remember(projectId) { mutableStateOf(false) }
    var selectedRecipeId by remember(projectId) { mutableStateOf<Long?>(null) }
    val selectedRecipe = saved.firstOrNull { it.id == selectedRecipeId }
    fun select(ids: List<Long>) {
        if (ids.isEmpty()) {
            showRecipes = false
            selectedRecipeId = null
        }
        selection = ids
    }
    fun leave() {
        selecting = false
        select(emptyList())
    }
    val selectedById = roll?.frames.orEmpty().associateBy { it.id }
    val selected = selection.mapNotNull(selectedById::get)
    val plateNumbers = selected.mapIndexed { index, frame -> frame.id to index + 1 }.toMap()
    fun chosen() = selected
    var pendingRecipe by remember(projectId) { mutableStateOf<RecipeBatch?>(null) }
    var recipeSource by remember(projectId) { mutableStateOf<Frame?>(null) }
    var recipeName by remember(projectId) { mutableStateOf("") }
    var savingRecipe by remember(projectId) { mutableStateOf(false) }
    var applyingRecipe by remember(projectId) { mutableStateOf(false) }
    fun askApply(name: String?, look: Look) {
        val id = roll?.id ?: return
        if (selected.isEmpty() || applyingRecipe) return
        pendingRecipe = RecipeBatch(id, selected.map { it.id }, name, look)
    }
    BackHandler {
        if (showRecipes) showRecipes = false
        else if (selecting) leave()
        else onBack()
    }

    GlassPage(
        behind = {
            Box(Modifier.fillMaxSize().background(Ink.Bg))
            val frames = roll?.frames.orEmpty().sortedByDescending { it.taken }
            LazyVerticalGrid(
                GridCells.Adaptive(108.dp), Modifier.fillMaxSize().padding(start = leftInset(), end = rightInset()),
                contentPadding = PaddingValues(top = topInset(), bottom = (if (selecting) 96.dp else scale.foot) + bottomInset()),
                horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item(key = "head", span = { GridItemSpan(maxLineSpan) }) {
                    Row(Modifier.padding(start = 6.dp, end = 16.dp, top = 2.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(Glyph.Back, tr(R.string.ui_0559), onBack)
                        Column {
                            Txt(roll?.name ?: tr(R.string.ui_0529), Type.h1)
                            Txt(tr(R.string.ui_0526, (frames.size)), Type.numSmall)
                            if (frames.isNotEmpty() && selecting) {
                                val allVisible = frames.all { it.id in selection }
                                Btn(if (allVisible) tr(R.string.ui_0560) else tr(R.string.ui_0561, (frames.size)), {
                                    val ids = frames.map { it.id }
                                    select(if (allVisible) selection - ids.toSet() else (selection + ids).distinct())
                                }, size = BtnSize.Small)
                            }
                        }
                    }
                }
                if (frames.isEmpty()) item(key = "none", span = { GridItemSpan(maxLineSpan) }) {
                    Txt(
                        tr(R.string.ui_0562), Type.body.copy(lineHeight = 25.sp),
                        Modifier.padding(horizontal = LocalScale.current.page, vertical = 26.dp).widthIn(max = 336.dp), color = Ink.Dim, maxLines = 3,
                    )
                }
                items(frames, key = { it.id }) { f ->
                    Tile(
                        selecting, f.id in selection, f.raw, edited = f.revision > Frame.INITIAL_REVISION, orderNumber = plateNumbers[f.id],
                        onClick = {
                            if (!selecting) onOpen(f.id)
                            else select(if (f.id in selection) selection - f.id else selection + f.id)
                        },
                        onHold = {
                            selecting = true
                            if (f.id !in selection) select(selection + f.id)
                        },
                    ) {
                        FileImage(f.thumb, Modifier.fillMaxSize())
                    }
                }
            }
        },
        chrome = {
            // (an empty project has nothing to select: no button is offered there)
            TopBar(
                tabs = tabs,
                actions = if (roll?.frames.isNullOrEmpty() && !selecting) null else ({
                    if (selected.size >= 2) {
                        IconButton(Glyph.Film, tr(R.string.ui_0563), {
                            val ids = chosen().map { it.id }
                            if (ids.size > FilmStrip.MAX_FRAMES) overlays?.toast(tr(R.string.ui_0564, (FilmStrip.MAX_FRAMES)))
                            else if (ids.size >= 2) onStrip(ids, roll?.name.orEmpty())
                        })
                    }
                    IconButton(if (selecting) Glyph.Close else Glyph.Select, if (selecting) tr(R.string.ui_0522) else tr(R.string.ui_0523), { if (selecting) leave() else selecting = true })
                }),
            )
            SelectionTray(selecting, selection.size) {
                val any = selection.isNotEmpty()
                IconButton(Glyph.Folder, tr(R.string.ui_0524), { grouping = true }, enabled = any)
                IconButton(Glyph.Trash, tr(R.string.ui_0565), { deleting = true }, enabled = any, tint = Ink.Rec)
                Btn(tr(R.string.ui_0381), { contact = null; printing = true }, kind = BtnKind.Key, size = BtnSize.Small, enabled = any)
            }
            if (selected.isNotEmpty() && !showRecipes) {
                IconButton(
                    Glyph.Recipe, tr(R.string.ui_0566), { showRecipes = true },
                    Modifier.align(Alignment.TopEnd).padding(top = topInset() + 4.dp, end = rightInset() + 4.dp)
                        .glass(30.dp, tone = GlassTone.Strong),
                    tint = Ink.Accent, size = 48.dp,
                )
            }
            if (selected.isNotEmpty() && showRecipes) {
                // Consume the outside tap so it closes the bubble without changing the selection underneath.
                Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { showRecipes = false } })
                BoxWithConstraints(
                    Modifier.align(Alignment.TopEnd)
                        .padding(top = topInset() + 4.dp, bottom = bottomInset() + 4.dp, end = GAP + rightInset(), start = GAP + leftInset())
                        .widthIn(max = 250.dp).glass(16.dp, tone = GlassTone.Strong)
                        .pointerInput(Unit) { detectTapGestures {} },
                ) {
                    val listHeight = (maxHeight - 144.dp).coerceIn(48.dp, 240.dp)
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 7.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Txt(tr(R.string.ui_0567, (selected.size)), Type.label, Modifier.weight(1f), color = Ink.GlassText)
                            IconButton(Glyph.Close, tr(R.string.ui_0568), { showRecipes = false })
                        }
                        if (saved.isEmpty()) {
                            Txt(tr(R.string.ui_0569), Type.micro, color = Ink.GlassDim)
                        } else {
                            Column(Modifier.fillMaxWidth()) {
                                for (r in saved) {
                                    val active = r.id == selectedRecipe?.id
                                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp))
                                        .background(if (active) Ink.Accent.copy(alpha = .15f) else Color.Transparent)
                                        .clickable(enabled = !applyingRecipe) { selectedRecipeId = r.id }
                                        .semantics { this.selected = active }
                                        .padding(horizontal = 6.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Icon(if (active) Glyph.Check else Glyph.Recipe, tint = if (active) Ink.Accent else Ink.GlassDim, size = 16.dp)
                                        Column(Modifier.weight(1f)) {
                                            Txt(r.name, Type.body, color = Ink.GlassText, maxLines = 1)
                                            Txt(recipeLine(r.look), Type.micro, color = Ink.GlassDim, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }
                        Btn(tr(R.string.ui_0570), {
                            selectedRecipe?.let { askApply(it.name, it.look) }
                        }, Modifier.fillMaxWidth().padding(top = 6.dp), kind = BtnKind.Key, size = BtnSize.Small,
                            enabled = selectedRecipe != null && !applyingRecipe)
                        Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Btn(tr(R.string.ui_0571), {
                                recipeName = ""
                                recipeSource = selected.first()
                            }, Modifier.weight(1f), size = BtnSize.Small, enabled = !applyingRecipe)
                            Btn(tr(R.string.ui_0572), { askApply(null, Look().asRecipe()) }, Modifier.weight(1f), kind = BtnKind.Line,
                                size = BtnSize.Small, enabled = !applyingRecipe)
                        }
                    }
                }
            }

        },
    )

    // ---- into another project
    Sheet(grouping, { grouping = false }, title = tr(R.string.ui_0524)) {
        CtlColumn(Modifier.fillMaxWidth()) {
            for (r in rolls) if (r.id != projectId) SheetRow(null, r.name, tr(R.string.ui_0526, (r.frames.size))) {
                val ids = selection
                grouping = false
                leave()
                scope.launch { library.moveToProject(ids, r.id) }
                overlays?.toast(tr(R.string.ui_0514), tr(R.string.ui_0515, (r.name), (ids.size)))
            }
            SheetRow(Glyph.Plus, tr(R.string.ui_0527), "") { grouping = false; creating = true }
        }
    }
    NewProject(creating, { creating = false }, name, { name = it }) {
        val label = name.trim()
        val ids = selection
        scope.launch {
            val id = library.createProject(label)
            if (ids.isNotEmpty()) library.moveToProject(ids, id)
            name = ""
            creating = false
            leave()
            overlays?.toast(tr(R.string.ui_0514), tr(R.string.ui_0515, (label), (ids.size)))
        }
    }
    val operation = pendingRecipe
    val reset = operation?.name == null
    Sheet(operation != null, { if (!applyingRecipe) pendingRecipe = null },
        title = if (reset) tr(R.string.ui_0573) else tr(R.string.ui_0574, (operation?.name)),
        foot = {
            Btn(tr(R.string.ui_0057), { pendingRecipe = null }, Modifier.weight(1f), enabled = !applyingRecipe)
            Btn(if (applyingRecipe) tr(R.string.ui_0575) else tr(R.string.ui_0576, (if (reset) tr(R.string.ui_0572) else tr(R.string.ui_0570))), {
                val batch = pendingRecipe ?: return@Btn
                applyingRecipe = true
                scope.launch {
                    try {
                        val count = library.applyRecipe(batch.projectId, batch.ids, batch.look)
                        pendingRecipe = null
                        if (count > 0) overlays?.toast(if (batch.name == null) tr(R.string.ui_0577) else tr(R.string.ui_0578),
                            listOfNotNull(batch.name, tr(R.string.ui_0579, (count))).joinToString(" · "))
                        else overlays?.toast(tr(R.string.ui_0580))
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { overlays?.toast(tr(R.string.ui_0837), e.message ?: tr(R.string.ui_0278)) }
                    finally { applyingRecipe = false }
                }
            }, Modifier.weight(1f), if (reset) BtnKind.Danger else BtnKind.Key, enabled = operation != null && !applyingRecipe)
        },
    ) {
        Txt(tr(R.string.ui_0838, (if (reset) tr(R.string.ui_1080) else tr(R.string.ui_1081)), (operation?.ids?.size ?: 0)), Type.body)
    }
    val source = recipeSource
    val cleanName = recipeName.trim()
    fun saveRecipe() {
        val picture = recipeSource ?: return
        if (cleanName.isEmpty() || savingRecipe) return
        savingRecipe = true
        scope.launch {
            try {
                val newRecipe = recipes.save(cleanName, picture.look, replace = false)
                recipeSource = null
                selectedRecipeId = newRecipe.id
                overlays?.toast(tr(R.string.ui_0839), newRecipe.name)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { overlays?.toast(tr(R.string.ui_0840), e.message ?: tr(R.string.ui_0278)) }
            finally { savingRecipe = false }
        }
    }
    Sheet(source != null, { if (!savingRecipe) recipeSource = null }, title = tr(R.string.ui_0571), foot = {
        Btn(tr(R.string.ui_0057), { recipeSource = null }, Modifier.weight(1f), enabled = !savingRecipe)
        Btn(if (savingRecipe) tr(R.string.ui_0841) else tr(R.string.ui_0842), ::saveRecipe, Modifier.weight(1f), BtnKind.Key,
            enabled = cleanName.isNotEmpty() && !savingRecipe)
    }) {
        Txt(tr(R.string.ui_0843, (source?.name.orEmpty())), Type.body)
        Gap(height = 10.dp)
        TextEntry(recipeName, { if (!savingRecipe) recipeName = it }, tr(R.string.ui_0844), ::saveRecipe)
    }
    // ---- printing everything that is selected, each with its own settings
    var edge by remember { mutableStateOf(0) }
    var format by remember { mutableStateOf(PrintFormat.JPEG) }
    Sheet(
        printing, { printing = false }, title = tr(R.string.ui_0845, (selection.size)),
        foot = {
            Btn(tr(R.string.ui_0846), {
                val frames = chosen()
                printing = false
                leave()
                prints.orderBatch(frames, edge, format, batch = java.util.UUID.randomUUID().toString())
                overlays?.toast(tr(R.string.ui_0847), tr(R.string.ui_0526, (frames.size)))
            }, Modifier.weight(1f), BtnKind.Key)
        },
    ) {
        CtlColumn(Modifier.fillMaxWidth()) {
            Ctl(tr(R.string.ui_0392), value = tr(R.string.ui_0393), note = tr(R.string.ui_0848, (APP_NAME))) {
                Seg(listOf(Opt("2048", "2048"), Opt("3072", "3072"), Opt("4096", "4096"), Opt("0", tr(R.string.ui_0397))), edge.toString(), { edge = it.toInt() }, Modifier.fillMaxWidth(), block = true)
            }
            Ctl(tr(R.string.ui_0398)) { PrintFormatPicker(format) { format = it } }
            Ctl(tr(R.string.ui_0849), note = tr(R.string.ui_0850)) {
                val progress = contactProgress
                Btn(progress?.let { tr(R.string.ui_0851, (it.first), (it.second)) } ?: tr(R.string.ui_0852), {
                    val frames = chosen()
                    val title = roll?.name.orEmpty()
                    contactProgress = 0 to frames.size
                    contact = null
                    scope.launch {
                        try {
                            contact = ContactSheet.export(context, title, frames) { count ->
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { contactProgress = count to frames.size }
                            }
                        } finally { contactProgress = null }
                    }
                }, Modifier.fillMaxWidth(), BtnKind.Line, enabled = selected.isNotEmpty() && progress == null)
                contact?.let { result ->
                    if (result.pages.isNotEmpty()) {
                        val public = result.pages.count { it.inGallery }
                        val private = result.pages.size - public
                        Txt(tr(R.string.ui_0853, (public), (if (private > 0) tr(R.string.ui_1082, (private)) else "")), Type.micro, maxLines = 2)
                        Btn(tr(R.string.ui_0854), {
                            runCatching { sharePrints(context, result.pages.map { it.uri to "image/jpeg" }) }
                                .onFailure { overlays?.toast(tr(R.string.ui_0855), it.message ?: "") }
                        }, Modifier.fillMaxWidth(), BtnKind.Line, icon = Glyph.Share)
                    }
                    result.error?.let { Txt(it, Type.micro, color = Ink.Rec, maxLines = 3) }
                }
            }
        }
    }
    Sheet(
        deleting, { deleting = false }, title = tr(R.string.ui_0856, (selection.size)),
        foot = {
            Btn(tr(R.string.ui_0228), { deleting = false }, Modifier.weight(1f))
            Btn(tr(R.string.ui_0565), {
                val ids = selection
                deleting = false
                leave()
                scope.launch { library.delete(ids) }
            }, Modifier.weight(1f), BtnKind.Danger)
        },
    ) {
        Txt(tr(R.string.ui_0857), Type.body, color = Ink.GlassDim, maxLines = 3)
    }
}

// ------------------------------------------------------------------ shared: the photo grid

/** One photograph in a grid: square, edge to edge. While choosing, a mark in its corner says whether it is chosen. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Tile(selecting: Boolean, on: Boolean, raw: Boolean, onClick: () -> Unit, onHold: (() -> Unit)? = null, edited: Boolean? = null, orderNumber: Int? = null, picture: @Composable () -> Unit) {
    val k by animateFloatAsState(if (on) 1f else 0f, tween(250, easing = Motion.Ease), label = "tile")
    Box(
        Modifier
            .aspectRatio(1f)
            .background(Ink.Bg3)
            .combinedClickable(remember { MutableInteractionSource() }, indication = null, onClick = onClick, onLongClick = onHold)
            .semantics {
                if (selecting) selected = on
                val edit = edited?.let { if (it) tr(R.string.ui_0858) else tr(R.string.ui_0859) }
                if (orderNumber != null) stateDescription = listOfNotNull(tr(R.string.ui_0860, (orderNumber)), edit).joinToString("，")
                else if (edit != null) stateDescription = edit
            },
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                alpha = 1f - .3f * k
                val s = 1f - .07f * k
                scaleX = s
                scaleY = s
            },
        ) { picture() }
        if (raw) Txt(
            "RAW", Type.film.copy(fontSize = 11.sp, letterSpacing = .1.em, shadow = Shadow(Color.Black.copy(alpha = .7f), Offset(0f, 1f), 4f)),
            Modifier.align(Alignment.BottomStart).padding(start = 7.dp, bottom = 5.dp), color = Color.White,
        )
        if (edited == true) Box(
            Modifier.align(Alignment.BottomEnd).padding(5.dp).size(20.dp)
                .clip(CircleShape).background(Color.Black.copy(alpha = .72f)),
            contentAlignment = Alignment.Center,
        ) { Icon(Glyph.Edited, tint = Color.White, size = 14.dp) }
        if (selecting) Box(
            Modifier.align(Alignment.TopEnd).padding(7.dp).size(24.dp).clip(CircleShape)
                .background(if (on) Ink.Amber else Color.Black.copy(alpha = .28f))
                .border(1.5.dp, if (on) Ink.Amber else Color.White.copy(alpha = .9f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (on) {
                if (orderNumber != null) Txt(orderNumber.toString(), Type.numMicro, color = Ink.AmberInk)
                else Icon(Glyph.Check, tint = Ink.AmberInk, size = 14.dp)
            }
        }
    }
}

/** What can be done with the chosen photographs: a capsule that comes up from the bottom while choosing. */
@Composable
internal fun BoxScope.SelectionTray(open: Boolean, count: Int, actions: @Composable RowScope.() -> Unit) {
    val reduced = LocalReducedMotion.current
    val k by animateFloatAsState(if (open) 1f else 0f, tween(if (reduced) 0 else 500, easing = Motion.Ease), label = "tray")
    if (k == 0f) return
    val lift: Dp = 60.dp + 28.dp + GAP + bottomInset()
    Row(
        Modifier
            .align(Alignment.BottomCenter)
            .padding(start = GAP + leftInset(), end = GAP + rightInset(), bottom = GAP + bottomInset())
            .widthIn(max = LocalScale.current.tray)
            .fillMaxWidth()
            .height(60.dp)
            .offset { IntOffset(0, ((1f - k) * lift.toPx()).roundToInt()) }
            .glass(30.dp, GlassTone.Strong)
            .padding(start = 20.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Txt(if (count == 0) tr(R.string.ui_0861) else tr(R.string.ui_0862, (count)), Type.body.copy(fontSize = 13.5.sp), Modifier.weight(1f), color = Ink.GlassText)
        actions()
    }
}

/** A line between groups of photographs: what they share, and how many there are. */
@Composable
internal fun GridLabel(text: String, count: Int, first: Boolean) {
    Row(Modifier.fillMaxWidth().padding(start = LocalScale.current.page, end = LocalScale.current.page, top = if (first) 6.dp else 20.dp, bottom = 9.dp), verticalAlignment = Alignment.Bottom) {
        Txt(text, Type.body.copy(fontSize = 13.5.sp), Modifier.weight(1f), color = Ink.Dim)
        Txt(tr(R.string.ui_0526, (count)), Type.numSmall, color = Ink.Faint)
    }
}
