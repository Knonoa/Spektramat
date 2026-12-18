package com.spektra.latent.ui.library

import com.spektra.latent.integration.FilinControl
import android.net.Uri
import com.spektra.latent.integration.FilinBackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.spektra.latent.APP_NAME
import com.spektra.latent.LatentApp
import com.spektra.latent.R
import com.spektra.latent.data.ContactSheet
import com.spektra.latent.data.Frame
import com.spektra.latent.data.PhotoFilter
import com.spektra.latent.data.Pick
import com.spektra.latent.data.Library
import com.spektra.latent.data.PrintDesk
import com.spektra.latent.data.PrintFormat
import com.spektra.latent.data.Recipes
import com.spektra.latent.data.Roll
import com.spektra.latent.i18n.tr
import com.spektra.latent.model.FilmStrip
import com.spektra.latent.model.Look
import com.spektra.latent.tether.Monitor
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
import com.spektra.latent.ui.PrintOverlay
import com.spektra.latent.ui.Seg
import com.spektra.latent.ui.SegStyle
import com.spektra.latent.ui.Sheet
import com.spektra.latent.ui.TextEntry
import com.spektra.latent.ui.TopBar
import com.spektra.latent.ui.Txt
import com.spektra.latent.ui.Type
import com.spektra.latent.ui.bottomInset
import com.spektra.latent.ui.darkroom.Darkroom
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.ui.darkroom.CustomStockTools
import com.spektra.latent.ui.darkroom.recipeLine
import com.spektra.latent.ui.glass
import com.spektra.latent.ui.leftInset
import com.spektra.latent.ui.rightInset
import com.spektra.latent.ui.sharePrints
import com.spektra.latent.ui.topInset
import kotlin.math.roundToInt
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The destination is fixed when a picker opens, not when the OS returns its result. */
internal data class ImportTarget(
    val projectId: Long?, val from: Origin, val frameId: Long? = null,
) : java.io.Serializable {
    enum class Origin { Workbench, Gallery, Project, Sync }

    fun shouldOpen(tab: Int, workProject: Long?, galleryProject: Long?, frame: Long?, added: List<Long>): Boolean =
        when (from) {
            Origin.Workbench -> tab == 0 && projectId == workProject &&
                (frame == frameId || (frameId == null && frame in added))
            Origin.Gallery -> tab == 2 && projectId == galleryProject
            Origin.Project, Origin.Sync -> false
        }
}

private val TABS get() = listOf(Opt("0", tr(R.string.ui_0528)), Opt("1", tr(R.string.ui_0529)), Opt("2", tr(R.string.ui_0687)))

/**
 * The lab. Three ways in, one place to work:
 *
 *     工作台  import a photograph and work on it (the darkroom lives here)
 *     项目    photographs gathered by project -> its photographs -> onto the workbench
 *     相册    the phone's album, read directly -> onto the workbench
 *
 * @param frames photographs currently on the workbench, newest first
 * @param bench the photograph on the workbench, if there is one
 * @param fresh that photograph has only just been put there
 * @param onBench puts a photograph on the workbench and brings the workbench forward; true when it has just been imported
 */
@Composable
internal fun LabScreen(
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
    onBench: (Long, Boolean, Long?) -> Unit,
    rolls: List<Roll>,
    workProject: Roll?,
    onSwitchProject: (Long?) -> Unit,
    onRestoreProject: (Roll) -> Unit,
    onRemoveBench: (Long) -> Unit,
    project: Long?,
    onProject: (Long?) -> Unit,
    grid: LazyGridState,
    filter: PhotoFilter,
    onFilter: (PhotoFilter) -> Unit,
    onQueue: () -> Unit,
    onStrip: (List<Long>, String) -> Unit,
) {
    val app = LocalContext.current.applicationContext as LatentApp
    val albumImport = viewModel<PhotoImport>(key = "album-import")
    val syncImport = viewModel<PhotoImport>(key = "sync-import")
    val reading by library.importing.collectAsStateWithLifecycle()
    val importing = albumImport.progress ?: syncImport.progress ?: reading
    val overlays = LocalOverlays.current
    val scope = rememberCoroutineScope()
    // A missing request is NOT an all-projects request. Both picker callbacks
    // consume the same saved snapshot, including after Activity recreation.
    var pending by rememberSaveable { mutableStateOf<ImportTarget?>(null) }
    var source by rememberSaveable { mutableStateOf(false) }
    var switching by rememberSaveable { mutableStateOf(false) }
    var creating by rememberSaveable { mutableStateOf(false) }
    val currentTab by rememberUpdatedState(tab)
    val currentProject by rememberUpdatedState(workProject?.id)
    val galleryProject by rememberUpdatedState(project)
    val currentFrame by rememberUpdatedState(bench?.id)
    val currentFilter by rememberUpdatedState(filter)
    val projectsGrid = rememberLazyGridState()
    var syncSource by rememberSaveable { mutableStateOf<Long?>(null) }
    val workTarget = ImportTarget(workProject?.id, ImportTarget.Origin.Workbench, bench?.id)
    val albumTarget = ImportTarget(project, ImportTarget.Origin.Gallery)
    fun bring(uris: List<Uri>, target: ImportTarget, transfer: PhotoImport? = null) {
        if (uris.isEmpty()) return
        app.scope.launch {
            val added = if (transfer == null) library.import(uris, target.projectId).added else {
                val result = transfer.copy(library, uris, target) ?: return@launch
                // Stay on the reference or the incomplete album selection, including partial successes.
                if (target.from == ImportTarget.Origin.Sync || result.remaining.isNotEmpty() || result.stopped) return@launch
                result.added
            }
            val first = added.firstOrNull() ?: return@launch
            // Finish the copy in the background, but don't interrupt a different edit.
            if (scope.isActive && target.shouldOpen(currentTab, currentProject, galleryProject, currentFrame, added)) {
                onBench(first, true, target.projectId)
            } else {
                val rollId = target.projectId ?: library.frame(first)?.rollId
                val destination = library.rolls.value.firstOrNull { it.id == rollId }
                if (scope.isActive && currentTab == 1 && target.from == ImportTarget.Origin.Project &&
                    galleryProject == rollId && destination != null &&
                    destination.frames.none { it.id in added && currentFilter.accepts(it) }) {
                    onFilter(PhotoFilter.All)
                }
                if (destination != null && scope.isActive) {
                    val detail = tr(R.string.ui_0515, destination.name, added.size)
                    if (currentTab == 1 && galleryProject == destination.id) {
                        overlays?.toast(tr(R.string.ui_0514), detail, tr(R.string.ui_0528)) { if (scope.isActive) onBench(first, true, destination.id) }
                    } else overlays?.toast(tr(R.string.ui_0514), detail, tr(R.string.workflow_project)) {
                        if (scope.isActive && library.rolls.value.any { it.id == destination.id }) {
                            onTab(1)
                            onProject(destination.id)
                            onFilter(PhotoFilter.All)
                        }
                    }
                }
            }
        }
    }
    fun receive(uris: List<Uri>, unavailable: Boolean = false) {
        val target = pending ?: return
        pending = null
        val transfer = when (target.from) {
            ImportTarget.Origin.Sync -> syncImport
            ImportTarget.Origin.Gallery -> albumImport
            else -> null
        }
        if (uris.isEmpty()) {
            if (transfer != null) transfer.pickerMessage =
                if (unavailable) R.string.photo_picker_unavailable else R.string.photo_picker_cancelled
            else if (unavailable) overlays?.toast(tr(R.string.photo_picker_unavailable))
            return
        }
        bring(uris, target, transfer)
    }
    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(100)) { receive(it) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { receive(it) }
    fun pickPhotos() {
        try { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        catch (_: RuntimeException) { receive(emptyList(), unavailable = true) }
    }
    fun pickFiles() {
        try { files.launch(arrayOf("*/*")) }
        catch (_: RuntimeException) { receive(emptyList(), unavailable = true) }
    }

    val tabs: @Composable () -> Unit = {
        // Use the space *left by the actions*, not the screen width. Long translations
        // and large text must not push the last tab outside the capsule.
        BoxWithConstraints {
            val labels = TABS
            val measurer = rememberTextMeasurer()
            val density = LocalDensity.current
            fun fits(style: SegStyle): Boolean {
                val textStyle = Type.label.copy(fontSize = style.font.sp)
                val textWidth = with(density) { labels.sumOf { measurer.measure(it.label, textStyle).size.width }.toDp() }
                return maxWidth >= textWidth + style.pad * (2 * labels.size)
            }
            val labelStyle = when {
                fits(SegStyle.Tabs) -> SegStyle.Tabs
                fits(SegStyle.TabsNarrow) -> SegStyle.TabsNarrow
                fits(SegStyle.TabsCompact) -> SegStyle.TabsCompact
                else -> null
            }
            // Share the remaining width evenly for icons. With fixed padding
            // a long translation of the action bar could squash the last icon.
            val style = labelStyle ?: SegStyle.TabsCompact
            val options = if (labelStyle != null) labels else {
                val icons = listOf(Glyph.Darkroom, Glyph.Folder, Glyph.Album)
                labels.mapIndexed { index, opt -> Opt(opt.id, opt.label, icons[index], text = false) }
            }
            Seg(options, tab.toString(), { onTab(it.toInt()) }, style = style, bare = true, block = labelStyle == null)
        }
    }
    // Only the active view may own gestures and picker callbacks. Keeping an
    // outgoing editor composed also delays disposal (and the final save).
    when (tab) {
        0 -> if (bench != null) Darkroom(
            library, recipes, prints, bench, frames, fresh, onArrived,
            onFrame = { onBench(it, false, workProject?.id) },
            onImport = { if (importing == null) { pending = workTarget; source = true } },
            projectName = workProject?.name, onSwitchProject = { switching = true },
            onRemove = onRemoveBench, tabs = tabs,
            onSync = { syncImport.clear(); syncSource = bench.id },
        ) else BenchEmpty(importing != null, workProject, { switching = true }, onRestoreProject,
            { pending = workTarget; pickPhotos() },
            { pending = workTarget; pickFiles() }, tabs)
        1 -> if (project == null) {
            Projects(library, monitor, projectsGrid, onProject, tabs)
            PrintOverlay(prints, batchBottom = GAP, onQueue = onQueue)
        } else ProjectPhotos(
            library, recipes, prints, project, grid, filter, onFilter,
            onQueue,
            onBack = { onProject(null) }, onOpen = { onBench(it, false, project) }, onDestination = onProject,
            onImport = { pending = ImportTarget(project, ImportTarget.Origin.Project); source = true }, onStrip = onStrip, tabs = tabs,
        )
        else -> AlbumBrowser(
            library, project, onClearProject = { onProject(null) }, importing = importing != null, transfer = albumImport,
            onPick = { pending = albumTarget; pickPhotos() },
            onImport = { uris, target -> bring(uris, target, albumImport) }, tabs = tabs,
        )
    }
    val syncRoll = if (tab == 0 && bench != null && bench.id == syncSource)
        rolls.firstOrNull { it.id == bench.rollId } else null
    if (syncRoll != null && bench != null) {
        WorkbenchSync(library, syncRoll, bench, importing != null, syncImport, onAdd = {
            pending = ImportTarget(syncRoll.id, ImportTarget.Origin.Sync, bench.id)
            pickPhotos()
        }, onRetry = { bring(it.remaining, it.target, syncImport) },
            onCancel = { syncImport.clear(); syncSource = null }) { changed ->
            syncImport.clear()
            syncSource = null
            onBench(changed.first(), false, workProject?.id)
            overlays?.toast(tr(R.string.flow_synced, changed.size), tr(R.string.sync_opened),
                tr(R.string.workflow_project)) {
                if (scope.isActive && library.rolls.value.any { it.id == syncRoll.id }) {
                    onTab(1)
                    onProject(syncRoll.id)
                    onFilter(PhotoFilter.All)
                    scope.launch { grid.scrollToItem(0) }
                }
            }
        }
    } else if (syncSource != null) LaunchedEffect(syncSource) { syncSource = null }
    ProjectSwitcher(switching, { switching = false }, rolls, workProject, frames.size,
        onSelect = { switching = false; onSwitchProject(it) },
        onCreate = { switching = false; creating = true },
        onRestore = { switching = false; onRestoreProject(it) },
    )
    ProjectEditor(creating, { creating = false }) { name, notes, film ->
        onSwitchProject(library.createProject(name, notes, film))
    }
    if (syncRoll == null && !(tab == 2 && albumImport.progress != null)) {
        importing?.let { (done, total) -> Importing(done, total) }
    }

    val target = pending?.projectId
    val destination = rolls.firstOrNull { it.id == target }
    Sheet(source && pending != null, { source = false; pending = null }, title = if (destination == null) tr(R.string.ui_0530) else tr(R.string.project_into, destination.name)) {
        Txt(tr(if (target == null) R.string.project_daily else R.string.ui_0531), Type.micro.copy(lineHeight = 17.6.sp), color = Ink.GlassDim, maxLines = 3)
        if (destination?.defaultFilm != null) Txt(
            tr(R.string.flow_material, defaultFilmLabel(destination.defaultFilm)), Type.label,
            Modifier.padding(top = 6.dp), color = Ink.Accent, maxLines = 2,
        )
        Gap(height = 8.dp)
        CtlColumn(Modifier.fillMaxWidth()) {
            SheetRow(Glyph.Album, tr(R.string.ui_0532), "JPEG、HEIC／HEIF、PNG、WebP、AVIF") { source = false; pickPhotos() }
            SheetRow(Glyph.File, tr(R.string.ui_0533), "DNG、ARW、CR2 / CR3、NEF、RAF、RW2、ORF …") { source = false; pickFiles() }
        }
    }
}

@Composable
internal fun SheetRow(icon: Glyph?, title: String, detail: String, onClick: () -> Unit) {
    FilinControl(title, target = detail) { onClick() }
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
private fun BenchEmpty(busy: Boolean, project: Roll?, onSwitch: () -> Unit, onRestore: (Roll) -> Unit, onPhotos: () -> Unit, onFiles: () -> Unit, tabs: @Composable () -> Unit) {
    val scale = LocalScale.current
    var fitting by rememberSaveable { mutableStateOf(false) }
    val catalog by FilmEngine.catalogFlow.collectAsStateWithLifecycle()
    CustomStockTools(null, catalog, null, fitting, { fitting = false }, saveOnly = true) { _, _ -> }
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
                    Btn(project?.name ?: tr(R.string.project_all), onSwitch, size = BtnSize.Small, icon = Glyph.Down)
                    val hidden = project != null && project.frames.isNotEmpty()
                    Txt(tr(if (project == null) R.string.ui_0535 else R.string.ui_0555), if (compact) Type.h1 else Type.display)
                    Txt(
                        tr(when {
                            busy -> R.string.ui_0536
                            hidden -> R.string.project_hidden
                            project != null -> R.string.project_empty
                            else -> R.string.project_daily
                        }),
                        Type.body.copy(lineHeight = 24.5.sp), Modifier.widthIn(max = 336.dp), color = Ink.Dim, maxLines = 3,
                    )
                    if (hidden) Btn(tr(R.string.project_restore, project.frames.size), { onRestore(project) }, icon = Glyph.Undo)
                    Row(
                        Modifier.padding(top = 10.dp).glass(50.dp, shadow = false).padding(7.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Btn(tr(R.string.ui_0538), onPhotos, kind = BtnKind.Key, icon = Glyph.Album, enabled = !busy)
                        Btn(tr(R.string.ui_0398), onFiles, icon = Glyph.File, enabled = !busy)
                    }
                    Btn(tr(R.string.studio_fit_title), { fitting = true }, kind = BtnKind.Line, icon = Glyph.Spectrum, enabled = !busy)
                }
            }
        },
    )
}

// ------------------------------------------------------------------ 项目

private fun day(time: Long) = SimpleDateFormat("MM.dd", Locale.US).format(Date(time))

private data class ProjectRemovalRequest(val id: Long, val deleteFiles: Boolean)

@Composable
private fun Projects(library: Library, monitor: Monitor, grid: LazyGridState, onOpen: (Long) -> Unit, tabs: @Composable () -> Unit) {
    val rolls by library.rolls.collectAsStateWithLifecycle()
    val app = LocalContext.current.applicationContext as LatentApp
    val scale = LocalScale.current
    val overlays = LocalOverlays.current
    var creating by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
    val editing = rolls.firstOrNull { it.id == editingId }
    var managing by remember { mutableStateOf<Long?>(null) }
    var confirming by remember { mutableStateOf<ProjectRemovalRequest?>(null) }
    var removing by remember { mutableStateOf<Long?>(null) }
    val managed = rolls.firstOrNull { it.id == managing }
    val request = confirming
    val confirmed = rolls.firstOrNull { it.id == request?.id }
    val fromDisk = request?.deleteFiles == true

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
                GridCells.Adaptive(scale.cell), Modifier.fillMaxSize(), state = grid,
                contentPadding = PaddingValues(start = scale.page + leftInset(), end = scale.page + rightInset(), top = topInset(), bottom = 68.dp + bottomInset()),
                horizontalArrangement = Arrangement.spacedBy(scale.card),
                verticalArrangement = Arrangement.spacedBy(scale.card),
            ) {
                item(key = "new", span = { GridItemSpan(maxLineSpan) }) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Txt(tr(R.string.ui_0529), Type.h1, Modifier.weight(1f))
                        Btn(tr(R.string.ui_0527), { creating = true }, kind = BtnKind.Key, size = BtnSize.Small, icon = Glyph.Plus)
                    }
                }
                items(rolls, key = { it.id }) { roll ->
                    val live = monitor.connected && monitor.projectId == roll.id
                    ProjectCard(roll, live, onOpen = { onOpen(roll.id) }, onHold = {
                        if (removing == null) managing = roll.id
                    })
                }
            }
        },
        chrome = { TopBar(tabs = tabs) },
    )
    ProjectEditor(creating, { creating = false }) { label, notes, film ->
        val id = library.createProject(label, notes, film)
        onOpen(id)
    }
    ProjectEditor(editing != null, { editingId = null }, editing) { label, notes, film ->
        library.updateProject(requireNotNull(editing).id, label, notes, film)
    }
    Sheet(managed != null, { managing = null }, title = managed?.name ?: tr(R.string.ui_0529)) {
        Txt(tr(R.string.ui_0545, (managed?.frames?.size ?: 0)), Type.micro, color = Ink.GlassDim)
        Gap(height = 8.dp)
        CtlColumn(Modifier.fillMaxWidth()) {
            SheetRow(Glyph.NewChat, tr(R.string.project_edit), managed?.notes.orEmpty()) {
                editingId = managed?.id
                managing = null
            }
            SheetRow(Glyph.Close, tr(R.string.ui_0546), tr(R.string.ui_0547)) {
                confirming = managed?.let { ProjectRemovalRequest(it.id, deleteFiles = false) }
                managing = null
            }
            SheetRow(Glyph.Trash, tr(R.string.ui_0548), tr(R.string.ui_0549)) {
                confirming = managed?.let { ProjectRemovalRequest(it.id, deleteFiles = true) }
                managing = null
            }
        }
    }
    Sheet(
        confirmed != null, { confirming = null }, title = tr(if (fromDisk) R.string.ui_0550 else R.string.ui_0546),
        foot = {
            Btn(tr(R.string.ui_0057), { confirming = null }, Modifier.weight(1f))
            Btn(tr(R.string.ui_0551), {
                if (confirmed != null && request != null && confirming == request) remove(confirmed, request.deleteFiles)
            }, Modifier.weight(1f), BtnKind.Danger)
        },
    ) {
        Txt(confirmed?.name.orEmpty(), Type.h1, color = Ink.GlassText, maxLines = 2)
        Gap(height = 10.dp)
        Txt(
            tr(if (fromDisk) R.string.ui_0552 else R.string.match_remove_project, confirmed?.frames?.size ?: 0),
            Type.body.copy(lineHeight = 24.sp), color = Ink.GlassDim, maxLines = 9,
        )
        Gap(height = 8.dp)
        Txt(tr(R.string.match_remove_styles), Type.label, color = Ink.Rec, maxLines = 5)
    }
}

/** A project is a small stack of its first photographs, with the first one on top. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProjectCard(roll: Roll, live: Boolean, onOpen: () -> Unit, onHold: () -> Unit) {
    FilinControl(roll.name, target = roll.id) { onOpen() }
    FilinControl("${tr(R.string.project_manage)} · ${roll.name}", target = roll.id) { onHold() }
    val shape = RoundedCornerShape(18.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Ink.Card.copy(alpha = .72f))
            .border(1.dp, Ink.Line, shape)
            .combinedClickable(
                remember { MutableInteractionSource() }, indication = null,
                onClick = onOpen, onLongClick = onHold, onLongClickLabel = tr(R.string.project_manage),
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
            IconButton(Glyph.More, tr(R.string.project_manage), onHold, size = 34.dp)
        }
        if (roll.notes.isNotBlank()) Txt(roll.notes, Type.micro, color = Ink.Dim)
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

private data class RecipeBatch(val projectId: Long, val ids: List<Long>, val name: String?, val look: Look)

/** Select explicitly from the project header or hold any photo. */

@Composable
private fun ProjectPhotos(
    library: Library, recipes: Recipes, prints: PrintDesk, projectId: Long, grid: LazyGridState,
    filter: PhotoFilter, onFilter: (PhotoFilter) -> Unit, onQueue: () -> Unit,
    onBack: () -> Unit, onOpen: (Long) -> Unit, onDestination: (Long) -> Unit,
    onImport: () -> Unit, onStrip: (List<Long>, String) -> Unit, tabs: @Composable () -> Unit,
) {
    val rolls by library.rolls.collectAsStateWithLifecycle()
    val roll = rolls.firstOrNull { it.id == projectId }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val overlays = LocalOverlays.current
    val saved by recipes.all.collectAsStateWithLifecycle()
    var contact by remember(projectId) { mutableStateOf<ContactSheet.Result?>(null) }
    var contactProgress by remember(projectId) { mutableStateOf<Pair<Int, Int>?>(null) }
    val all = remember(roll) { roll?.frames.orEmpty().sortedByDescending { it.taken } }
    val frames = remember(all, filter) { all.filter(filter::accepts) }
    var review by remember(projectId) { mutableStateOf<List<Long>?>(null) }
    var lastReviewed by rememberSaveable(projectId) { mutableStateOf<Long?>(null) }
    var selecting by rememberSaveable(projectId) { mutableStateOf(false) }
    var selection by rememberSaveable(projectId) { mutableStateOf(emptyList<Long>()) }
    var marking by remember(projectId) { mutableStateOf(false) }
    var matchingStyles by rememberSaveable(projectId) { mutableStateOf<List<Long>?>(null) }
    var syncing by remember(projectId) { mutableStateOf(false) }
    var proof by remember(projectId) { mutableStateOf<BatchProof?>(null) }
    var more by remember(projectId) { mutableStateOf(false) }
    val lastSync by library.lastSync.collectAsStateWithLifecycle()
    val undo = lastSync?.takeIf { it.projectId == projectId }
    var undoing by remember(projectId) { mutableStateOf(false) }
    var grouping by remember(projectId) { mutableStateOf(false) }
    var moving by remember(projectId) { mutableStateOf(false) }
    var removing by remember(projectId) { mutableStateOf(false) }
    var printIds by remember(projectId) { mutableStateOf(emptyList<Long>()) }
    fun requestPrint(photos: List<Frame>) {
        if (photos.isEmpty() || contactProgress != null) return
        contact = null
        printIds = photos.map { it.id }
    }
    var deleting by remember(projectId) { mutableStateOf(false) }
    var creating by remember(projectId) { mutableStateOf(false) }
    var editing by rememberSaveable(projectId) { mutableStateOf(false) }
    var openFilm by rememberSaveable(projectId) { mutableStateOf(false) }
    val importing by library.importing.collectAsStateWithLifecycle()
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
    // Selection and numbering always refer to the current visible project, never to hidden matches.
    val visibleById = remember(frames) { frames.associateBy { it.id } }
    val selected = remember(selection, visibleById) { selection.mapNotNull(visibleById::get) }
    val ids = remember(selected) { selected.map { it.id } }
    if (review == null) com.spektra.latent.integration.BindPhotoSelection("project", ids) { next ->
        require(next.all(visibleById::containsKey)) { tr(R.string.workflow_verify_targets) }
        selecting = next.isNotEmpty()
        select(next)
    }
    val plateNumbers = remember(ids) { ids.mapIndexed { index, id -> id to index + 1 }.toMap() }
    val printable = printIds.mapNotNull(visibleById::get)
    val allVisible = frames.isNotEmpty() && ids.size == frames.size
    fun toggleAll() = select(if (allVisible) emptyList() else (ids + frames.map { it.id }).distinct())
    LaunchedEffect(ids) {
        if (selection != ids) select(ids)
        if (ids.isEmpty()) { marking = false; syncing = false; more = false; deleting = false; grouping = false }
    }
    var pendingRecipe by remember(projectId) { mutableStateOf<RecipeBatch?>(null) }
    var recipeSource by remember(projectId) { mutableStateOf<Frame?>(null) }
    var recipeName by remember(projectId) { mutableStateOf("") }
    var savingRecipe by remember(projectId) { mutableStateOf(false) }
    var applyingRecipe by remember(projectId) { mutableStateOf(false) }
    fun askApply(name: String?, look: Look) {
        val id = roll?.id ?: return
        if (selected.isEmpty() || applyingRecipe) return
        showRecipes = false
        pendingRecipe = RecipeBatch(id, ids, name, look)
    }
    val session = review
    if (session != null) {
        val current = remember(session, all) {
            val byId = all.associateBy { it.id }
            session.mapNotNull(byId::get)
        }
        if (current.isNotEmpty()) {
            ReviewScreen(library, current, lastReviewed ?: current.first().id, { id ->
                lastReviewed = id; review = null
            }, { id -> lastReviewed = id; review = null; onOpen(id) })
            return
        }
        LaunchedEffect(session) { review = null }
    }
    FilinBackHandler {
        if (showRecipes) showRecipes = false
        else if (selecting) leave()
        else onBack()
    }

    GlassPage(
        behind = {
            Box(Modifier.fillMaxSize().background(Ink.Bg))
            LazyVerticalGrid(
                GridCells.Adaptive(108.dp), Modifier.fillMaxSize().padding(start = leftInset(), end = rightInset()), state = grid,
                contentPadding = PaddingValues(top = topInset(), bottom = (if (selecting) 144.dp else 68.dp) + bottomInset()),
                horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item(key = "head", span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                        Row(Modifier.padding(start = 5.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(Glyph.Back, tr(R.string.ui_0559), { if (selecting) leave() else onBack() })
                            Txt(roll?.name ?: tr(R.string.ui_0529), Type.h1, Modifier.weight(1f), maxLines = 2)
                            if (!selecting && roll != null) IconButton(Glyph.NewChat, tr(R.string.project_edit), { editing = true })
                        }
                        if (!selecting && roll != null) {
                            Column(Modifier.padding(horizontal = 20.dp)) {
                                if (roll.notes.isNotBlank()) Txt(roll.notes, Type.body, color = Ink.Dim, maxLines = 3)
                                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilinControl(tr(R.string.flow_material, defaultFilmLabel(roll.defaultFilm)), target = roll.id) { openFilm = true; editing = true }
                                    Row(Modifier.weight(1f).clickable { openFilm = true; editing = true }
                                        .heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Icon(Glyph.Film, tint = Ink.Accent, size = 18.dp)
                                        Txt(tr(R.string.flow_material, defaultFilmLabel(roll.defaultFilm)), Type.label,
                                            Modifier.weight(1f, fill = false), color = Ink.Dim, maxLines = 2)
                                        Icon(Glyph.Chevron, tint = Ink.Dim, size = 14.dp)
                                    }
                                    Btn(tr(R.string.project_import), onImport, kind = BtnKind.Key, size = BtnSize.Small,
                                        icon = Glyph.Plus, enabled = importing == null)
                                }
                                if (frames.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(bottom = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Btn(tr(R.string.studio_review), { review = frames.map { it.id } }, Modifier.weight(1.45f),
                                        BtnKind.Line, BtnSize.Small, icon = Glyph.Loupe)
                                    Btn(tr(R.string.studio_select), { selecting = true }, Modifier.weight(1f), BtnKind.Line, BtnSize.Small)
                                    Btn(tr(R.string.ui_0381), { requestPrint(frames) }, Modifier.weight(1f), BtnKind.Line, BtnSize.Small,
                                        enabled = contactProgress == null)
                                }
                                if (undo != null) Row(Modifier.fillMaxWidth().padding(bottom = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                        Txt(tr(if (undo.matched) R.string.match_batch_done else R.string.flow_synced, undo.originals.size), Type.label, color = Ink.Accent)
                                        Txt(tr(R.string.flow_undo_notice), Type.micro, maxLines = 2)
                                    }
                                    Btn(tr(if (undo.matched) R.string.match_batch_undo else R.string.flow_undo), {
                                        if (!undoing) {
                                            undoing = true
                                            scope.launch {
                                                try {
                                                    val count = library.undoSync(undo)
                                                    overlays?.toast(tr(R.string.flow_restored, count),
                                                        tr(R.string.flow_unchanged, undo.originals.size - count).takeIf { count < undo.originals.size })
                                                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                                                catch (_: Exception) { overlays?.toast(tr(R.string.project_save_failed)) }
                                                finally { undoing = false }
                                            }
                                        }
                                    }, kind = BtnKind.Line, size = BtnSize.Small, icon = Glyph.Undo, enabled = !undoing)
                                }
                            }
                            if (all.isNotEmpty()) PhotoFilters(all, filter) { next ->
                                if (next != filter) { select(emptyList()); onFilter(next) }
                            }
                        } else if (selecting) {
                            Txt(when (ids.size) {
                                0 -> tr(R.string.ui_0861)
                                1 -> tr(R.string.flow_tip, selected.first().name)
                                else -> tr(R.string.match_sync_source, selected.first().name)
                            },
                                Type.label, Modifier.padding(horizontal = 20.dp, vertical = 5.dp), color = Ink.Dim, maxLines = 2)
                            if (ids.isNotEmpty()) Btn(tr(R.string.match_batch), { matchingStyles = ids },
                                Modifier.fillMaxWidth().padding(horizontal = 20.dp), BtnKind.Line, BtnSize.Small, Glyph.Auto)
                        }
                    }
                }
                if (frames.isEmpty()) item(key = "none", span = { GridItemSpan(maxLineSpan) }) {
                    Txt(tr(if (all.isEmpty()) R.string.project_empty else R.string.flow_empty), Type.body.copy(lineHeight = 25.sp),
                        Modifier.padding(horizontal = LocalScale.current.page, vertical = 26.dp).widthIn(max = 336.dp), color = Ink.Dim, maxLines = 3)
                }
                items(frames, key = { it.id }) { f ->
                    Tile(
                        selecting, f.id in plateNumbers, f.raw, edited = f.edited, orderNumber = plateNumbers[f.id],
                        onClick = {
                            if (!selecting) onOpen(f.id)
                            else select(if (f.id in plateNumbers) ids - f.id else ids + f.id)
                        },
                        onHold = {
                            selecting = true
                            if (f.id !in plateNumbers) select(ids + f.id)
                        },
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            FileImage(f.thumb, Modifier.fillMaxSize(), photoId = f.id)
                            PhotoBadge(f)
                        }
                    }
                }
            }
        },
        chrome = {
            if (selecting) {
                TopBar(title = tr(R.string.ui_0862, ids.size), sub = filter.label(), actions = {
                    Btn(tr(if (allVisible) R.string.ui_0560 else R.string.flow_select_all), ::toggleAll,
                        size = BtnSize.Small, enabled = frames.isNotEmpty())
                    IconButton(Glyph.Close, tr(R.string.ui_0522), ::leave)
                })
                BatchBar(ids.size, onMark = { marking = true }, onSync = { syncing = true },
                    onRecipes = { showRecipes = true }, onProof = { proof = BatchProof.selection(projectId, selected) },
                    onMore = { more = true }, onPrint = { requestPrint(selected) })
            } else TopBar(tabs = tabs, actions = if (frames.isEmpty() || grid.firstVisibleItemIndex == 0) null else ({
                IconButton(Glyph.Loupe, tr(R.string.studio_review), { review = frames.map { it.id } })
                IconButton(Glyph.Select, tr(R.string.ui_0523), { selecting = true })
                IconButton(Glyph.Download, tr(R.string.flow_print_visible), { requestPrint(frames) }, enabled = contactProgress == null)
            }))
        },
    )

    PrintOverlay(prints, batchBottom = if (selecting) 88.dp else GAP, onQueue = onQueue)
    proof?.let { BatchProofDialog(it) { proof = null } }
    MarkSheet(marking, library, projectId, selected, { marking = false }) { marking = false; leave() }
    SyncSheet(syncing, library, selected, { syncing = false }) { changed ->
        overlays?.toast(tr(R.string.flow_synced, changed.size), action = tr(R.string.workflow_review)) {
            if (scope.isActive) onOpen(changed.first())
        }
        syncing = false
        leave()
        scope.launch { grid.scrollToItem(0) }
    }
    matchingStyles?.let { targetIds ->
        val targets = remember(targetIds) { targetIds.mapNotNull(visibleById::get) }
        if (targets.isEmpty()) LaunchedEffect(targetIds) { matchingStyles = null }
        else StyleBatchSheet(library, projectId, targets, { matchingStyles = null }) { changed ->
            overlays?.toast(tr(R.string.match_batch_done, changed.size), action = tr(R.string.workflow_review)) {
                if (scope.isActive) onOpen(changed.first())
            }
            matchingStyles = null; leave()
            scope.launch { grid.scrollToItem(0) }
        }
    }
    Sheet(more, { more = false }, title = tr(R.string.ui_0862, ids.size)) {
        SheetRow(Glyph.Folder, tr(R.string.studio_move), "") { more = false; grouping = true }
        if (ids.size >= 2) SheetRow(Glyph.Film, tr(R.string.ui_0563), "") {
            if (ids.size > FilmStrip.MAX_FRAMES) overlays?.toast(tr(R.string.ui_0564, FilmStrip.MAX_FRAMES))
            else { more = false; onStrip(ids, roll?.name.orEmpty()) }
        }
        SheetRow(Glyph.Trash, tr(R.string.ui_0565), tr(R.string.flow_delete_tip)) { more = false; deleting = true }
    }
    Sheet(showRecipes, { showRecipes = false }, title = tr(R.string.ui_0567, selected.size), foot = {
        if (saved.isEmpty()) {
            Btn(tr(R.string.ui_0571), {
                showRecipes = false; recipeName = ""; recipeSource = selected.firstOrNull()
            }, Modifier.weight(1f), BtnKind.Key, icon = Glyph.Plus, enabled = selected.isNotEmpty())
        } else Btn(tr(if (selectedRecipe == null) R.string.workflow_recipe_choose else R.string.ui_0570),
            { selectedRecipe?.let { askApply(it.name, it.look) } }, Modifier.weight(1f),
            kind = BtnKind.Key, enabled = selectedRecipe != null && selected.isNotEmpty() && !applyingRecipe)
    }) {
        SheetRow(Glyph.Auto, tr(R.string.match_batch), tr(R.string.match_style_note)) {
            showRecipes = false; matchingStyles = ids
        }
        if (saved.isEmpty()) Txt(tr(R.string.ui_0569), Type.label, color = Ink.GlassDim)
        else for (r in saved) {
            FilinControl(r.name, !applyingRecipe, "choice", r.id == selectedRecipeId, target = r.id) { selectedRecipeId = r.id }
            val active = r.id == selectedRecipe?.id
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .background(if (active) Ink.AccentSoft else Color.Transparent)
                .clickable { selectedRecipeId = r.id }.semantics { this.selected = active }.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(if (active) Glyph.Check else Glyph.Recipe, tint = if (active) Ink.Accent else Ink.GlassDim)
                Column(Modifier.weight(1f)) {
                    Txt(r.name, Type.body, color = Ink.GlassText)
                    Txt(recipeLine(r.look), Type.micro, color = Ink.GlassDim)
                }
            }
        }
        if (saved.isNotEmpty()) SheetRow(Glyph.Plus, tr(R.string.ui_0571), selected.firstOrNull()?.name.orEmpty()) {
            showRecipes = false
            recipeName = ""
            recipeSource = selected.firstOrNull()
        }
        SheetRow(Glyph.Undo, tr(R.string.ui_0572), "") { askApply(null, Look().asRecipe()) }
    }

    // ---- into another project
    fun moved(id: Long, name: String, count: Int) {
        grouping = false
        leave()
        overlays?.toast(tr(R.string.ui_0514), tr(R.string.ui_0515, name, count), tr(R.string.workflow_project)) {
            if (scope.isActive && library.rolls.value.any { it.id == id }) onDestination(id)
        }
    }
    Sheet(grouping, { if (!moving) grouping = false }, title = tr(R.string.studio_move_to, ids.size)) {
        if (moving) Txt(tr(R.string.workflow_moving), Type.body, color = Ink.Accent)
        else CtlColumn(Modifier.fillMaxWidth()) {
            for (r in rolls) if (r.id != projectId) SheetRow(null, r.name, tr(R.string.ui_0526, r.frames.size)) {
                if (!moving && ids.isNotEmpty()) {
                    moving = true
                    val batch = ids
                    scope.launch {
                        try {
                            val count = library.moveToProject(batch, r.id, projectId)
                            moved(r.id, r.name, count)
                        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { overlays?.toast(tr(R.string.project_move_failed), tr(R.string.ui_0281)) }
                        finally { moving = false }
                    }
                }
            }
            SheetRow(Glyph.Plus, tr(R.string.ui_0527), "") { grouping = false; creating = true }
        }
    }
    ProjectEditor(editing && roll != null, { editing = false; openFilm = false }, roll, openFilm) { label, notes, film ->
        library.updateProject(projectId, label, notes, film)
    }
    ProjectEditor(creating, { creating = false }, submitLabel = tr(R.string.workflow_create_move, ids.size)) { label, notes, film ->
        val batch = ids
        val id = library.moveToNewProject(batch, projectId, label, notes, film)
        moved(id, label, batch.size)
    }
    val operation = pendingRecipe
    val reset = operation?.name == null
    fun backToRecipes() {
        if (!applyingRecipe) {
            pendingRecipe = null
            showRecipes = ids.isNotEmpty()
        }
    }
    Sheet(operation != null, ::backToRecipes,
        title = if (reset) tr(R.string.ui_0573) else tr(R.string.ui_0574, (operation?.name)),
        foot = {
            Btn(tr(R.string.flow_back), ::backToRecipes, Modifier.weight(1f), enabled = !applyingRecipe)
            Btn(if (applyingRecipe) tr(R.string.ui_0575) else tr(R.string.ui_0576, (if (reset) tr(R.string.ui_0572) else tr(R.string.ui_0570))), {
                val batch = pendingRecipe ?: return@Btn
                applyingRecipe = true
                scope.launch {
                    try {
                        val changed = library.applyRecipe(batch.projectId, batch.ids, batch.look)
                        pendingRecipe = null
                        if (changed.isNotEmpty()) {
                            leave()
                            overlays?.toast(tr(if (batch.name == null) R.string.ui_0577 else R.string.ui_0578),
                                listOfNotNull(batch.name, tr(R.string.ui_0579, changed.size)).joinToString(" · "),
                                tr(R.string.workflow_review)) {
                                if (scope.isActive) onOpen(changed.first())
                            }
                        } else {
                            showRecipes = ids.isNotEmpty()
                            overlays?.toast(tr(if (ids.isEmpty()) R.string.ui_0580 else R.string.workflow_recipe_same))
                        }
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
                showRecipes = true
                overlays?.toast(tr(R.string.ui_0839), newRecipe.name)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { overlays?.toast(tr(R.string.ui_0840), e.message ?: tr(R.string.ui_0278)) }
            finally { savingRecipe = false }
        }
    }
    fun cancelSave() {
        if (!savingRecipe) {
            recipeSource = null
            showRecipes = ids.isNotEmpty()
        }
    }
    Sheet(source != null, ::cancelSave, title = tr(R.string.ui_0571), foot = {
        Btn(tr(R.string.flow_back), ::cancelSave, Modifier.weight(1f), enabled = !savingRecipe)
        Btn(if (savingRecipe) tr(R.string.ui_0841) else tr(R.string.ui_0842), ::saveRecipe, Modifier.weight(1f), BtnKind.Key,
            enabled = cleanName.isNotEmpty() && !savingRecipe)
    }) {
        Txt(tr(R.string.ui_0843, (source?.name.orEmpty())), Type.body)
        Gap(height = 10.dp)
        TextEntry(recipeName, { if (!savingRecipe) recipeName = it }, tr(R.string.ui_0844), ::saveRecipe)
    }
    // Snapshot IDs when opening. Never silently widen a print to newly imported photos.
    var edge by rememberSaveable { mutableStateOf(0) }
    var format by rememberSaveable { mutableStateOf(PrintFormat.JPEG) }
    var includeRejected by remember(printIds) { mutableStateOf(false) }
    var stopContact by remember(projectId) { mutableStateOf(false) }
    var contactRun by remember(projectId) { mutableStateOf(false) }
    fun closePrint() {
        if (contactProgress != null) return
        contactRun = false
        contact = null
        printIds = emptyList()
    }
    LaunchedEffect(printIds, printable.size, contactRun) {
        if (!contactRun && printIds.size != printable.size) {
            closePrint()
            overlays?.toast(tr(R.string.workflow_verify_targets))
        }
    }
    val rejected = printable.count { it.pick == Pick.Reject }
    val output = if (includeRejected) printable else printable.filterNot { it.pick == Pick.Reject }
    Sheet(
        printIds.isNotEmpty(), ::closePrint,
        title = if (contactRun) tr(R.string.ui_0849) else tr(R.string.ui_0845, output.size),
        foot = {
            if (contactProgress != null) Btn(tr(R.string.workflow_contact_stop), { stopContact = true },
                Modifier.weight(1f), BtnKind.Line, enabled = !stopContact)
            else if (contactRun) {
                Btn(tr(R.string.flow_back), { contactRun = false }, Modifier.weight(1f), BtnKind.Line)
                Btn(tr(R.string.workflow_contact_done), { closePrint(); leave() }, Modifier.weight(1f), BtnKind.Key)
            } else Btn(tr(R.string.ui_0846), {
                if (printIds.isEmpty() || output.isEmpty()) return@Btn
                printIds = emptyList()
                leave()
                prints.orderBatch(output, edge, format)
            }, Modifier.weight(1f), BtnKind.Key, enabled = output.isNotEmpty() && contactProgress == null)
        },
    ) {
        Txt(roll?.name.orEmpty() + " · " + (if (selecting) tr(R.string.ui_0862, printable.size) else filter.label()),
            Type.body, color = Ink.Accent)
        if (contactRun) {
            contactProgress?.let { Txt(tr(R.string.ui_0851, it.first, it.second), Type.body, Modifier.padding(vertical = 12.dp)) }
            contact?.let { result ->
                if (result.pages.isNotEmpty()) {
                    val public = result.pages.count { it.inGallery }
                    val private = result.pages.size - public
                    Txt(tr(R.string.ui_0853, public, if (private > 0) tr(R.string.ui_1082, private) else ""),
                        Type.body, Modifier.padding(vertical = 12.dp), maxLines = 3)
                    Btn(tr(R.string.ui_0854), {
                        runCatching { sharePrints(context, result.pages.map { it.uri to "image/jpeg" }) }
                            .onFailure { overlays?.toast(tr(R.string.ui_0855), it.message ?: "") }
                    }, Modifier.fillMaxWidth(), BtnKind.Line, icon = Glyph.Share)
                }
                result.error?.let { Txt(it, Type.label, Modifier.padding(top = 8.dp), color = Ink.Rec, maxLines = 4) }
            }
            return@Sheet
        }
        if (output.isEmpty() && rejected > 0)
            Txt(tr(R.string.workflow_print_rejected), Type.label, color = Ink.GlassDim, maxLines = 4)
        if (rejected > 0) Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            val label = tr(R.string.flow_include_rejected, rejected)
            Txt(label, Type.label, Modifier.weight(1f))
            com.spektra.latent.ui.Toggle(includeRejected, { includeRejected = it; contact = null }, label, enabled = contactProgress == null)
        }
        CtlColumn(Modifier.fillMaxWidth()) {
            Ctl(tr(R.string.ui_0392), value = tr(R.string.ui_0393), note = tr(R.string.ui_0848, (APP_NAME))) {
                Seg(listOf(Opt("2048", "2048"), Opt("3072", "3072"), Opt("4096", "4096"), Opt("0", tr(R.string.ui_0397))), edge.toString(), { edge = it.toInt() }, Modifier.fillMaxWidth(), style = SegStyle.Workbench, block = true)
            }
            Ctl(tr(R.string.ui_0398)) { PrintFormatPicker(format) { format = it } }
            Ctl(tr(R.string.ui_0849), note = tr(R.string.ui_0850)) {
                val progress = contactProgress
                Btn(progress?.let { tr(R.string.ui_0851, (it.first), (it.second)) } ?: tr(R.string.ui_0852), {
                    val frames = output
                    val title = roll?.name.orEmpty()
                    if (contactProgress != null || frames.isEmpty()) return@Btn
                    stopContact = false
                    contactRun = true
                    contactProgress = 0 to frames.size
                    contact = null
                    scope.launch {
                        try {
                            contact = ContactSheet.export(context, title, frames, stopped = { stopContact }) { count ->
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { contactProgress = count to frames.size }
                            }
                        } finally { contactProgress = null }
                    }
                }, Modifier.fillMaxWidth(), BtnKind.Line, enabled = output.isNotEmpty() && progress == null)
            }
        }
    }
    Sheet(
        deleting, { if (!removing) deleting = false }, title = tr(R.string.ui_0856, ids.size),
        foot = {
            Btn(tr(R.string.ui_0228), { deleting = false }, Modifier.weight(1f), enabled = !removing)
            Btn(tr(if (removing) R.string.workflow_busy_delete else R.string.ui_0565), {
                if (removing) return@Btn
                val batch = ids
                removing = true
                scope.launch {
                    try {
                        val result = library.removePhotos(batch, projectId)
                        deleting = false
                        if (result.failed.isEmpty()) leave() else select(result.failed)
                        val notes = listOfNotNull(
                            tr(R.string.workflow_delete_failed, result.failed.size).takeIf { result.failed.isNotEmpty() },
                            tr(R.string.workflow_missing, result.unavailable).takeIf { result.unavailable > 0 })
                        overlays?.toast(tr(R.string.workflow_delete_done, result.removed), notes.joinToString(" "))
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { overlays?.toast(tr(R.string.project_save_failed)) }
                    finally { removing = false }
                }
            }, Modifier.weight(1f), BtnKind.Danger, enabled = ids.isNotEmpty() && !removing)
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
