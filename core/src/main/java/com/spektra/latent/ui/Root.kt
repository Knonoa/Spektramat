package com.spektra.latent.ui

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import com.spektra.latent.integration.LocalBuiltInPage
import com.spektra.latent.integration.ApprovalDialog
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.spektra.latent.LatentApp
import com.spektra.latent.Startup
import com.spektra.latent.data.BenchStore
import com.spektra.latent.data.Library
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.model.FilmStrip
import com.spektra.latent.model.StripFrame
import com.spektra.latent.model.StripProfile
import com.spektra.latent.model.StripMode
import com.spektra.latent.model.Look
import com.spektra.latent.ui.camera.CameraScreen
import com.spektra.latent.ui.library.LabScreen
import com.spektra.latent.ui.monitor.MonitorScreen
import com.spektra.latent.ui.settings.LaunchPage
import com.spektra.latent.ui.settings.SettingsScreen
import com.spektra.latent.ui.settings.UpdateReminder
import com.spektra.latent.ui.settings.UpdateScreen
import com.spektra.latent.ui.table.RollViewState
import com.spektra.latent.ui.table.TableScreen
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Where the person is: the places of the sidebar, top to bottom, and the
 * settings under them. The lab is home. The darkroom is not a place of its
 * own: it is what the lab's workbench shows once there is a photograph on it.
 */
sealed interface Screen {
    data object Monitor : Screen
    data object Camera : Screen
    data object Library : Screen
    data object Table : Screen
    data object PrintQueue : Screen
    data object Settings : Screen
    data object Updates : Screen
    data class Extension(val id: String) : Screen
}

@Composable
fun Root(app: LatentApp, incoming: List<Uri>, onIncomingTaken: () -> Unit) {
    val ownerContext = LocalContext.current
    val localized = com.spektra.latent.i18n.Languages.context(ownerContext)
    // Keep the Activity in the wrapper chain for result launchers, permissions,
    // camera surfaces and dialogs while resolving text with localized resources.
    val displayContext = remember(ownerContext, localized) {
        object : android.content.ContextWrapper(ownerContext) {
            override fun getResources(): android.content.res.Resources = localized.resources
            override fun getAssets(): android.content.res.AssetManager = localized.assets
        }
    }
    CompositionLocalProvider(
        LocalContext provides displayContext,
        androidx.compose.ui.platform.LocalConfiguration provides localized.resources.configuration,
    ) { LocalizedRoot(app, incoming, onIncomingTaken) }
}

@Composable
private fun LocalizedRoot(app: LatentApp, incoming: List<Uri>, onIncomingTaken: () -> Unit) {
    val context = LocalContext.current
    val startup by app.startup.collectAsStateWithLifecycle()
    // the splash stands until the film data is in and for a moment after; a tap sends it away once there is something under it
    var held by remember { mutableStateOf(true) }
    var replay by remember { mutableIntStateOf(0) }
    LaunchedEffect(replay) {
        held = true
        splashHold(context)
        if (replay > 0) delay(400)
        held = false
    }
    var dismissed by remember(replay) { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(Ink.Bg)) {
        when (val s = startup) {
            Startup.Loading -> Unit
            is Startup.Failed -> Column(
                Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Txt(tr(R.string.ui_0251), Type.title)
                Gap(height = 8.dp)
                Txt(s.reason, Type.body, color = Ink.Dim, maxLines = 6)
            }
            is Startup.Ready -> Places(app, s, incoming, onIncomingTaken) { replay++ }
        }
        Splash(visible = startup is Startup.Loading || (held && !dismissed)) { if (startup !is Startup.Loading) dismissed = true }
    }
}

private fun Screen.id(): String = when (this) {
    Screen.Monitor -> "monitor"; Screen.Camera -> "camera"; Screen.Library -> "library"
    Screen.Table -> "table"; Screen.PrintQueue -> "prints"; Screen.Settings -> "settings"
    Screen.Updates -> "updates"; is Screen.Extension -> id
}
private fun screenFor(id: String): Screen = when (id) {
    "monitor" -> Screen.Monitor; "camera" -> Screen.Camera; "library" -> Screen.Library
    "table" -> Screen.Table; "prints" -> Screen.PrintQueue; "settings" -> Screen.Settings
    "updates" -> Screen.Updates; else -> Screen.Extension(id)
}

@Composable
private fun Places(app: LatentApp, s: Startup.Ready, incoming: List<Uri>, onIncomingTaken: () -> Unit, onSplash: () -> Unit) {
    val integrations = checkNotNull(app.integrations)
    val activityContext = LocalContext.current
    val plugins by integrations.plugins.collectAsStateWithLifecycle()
    val pages = remember(plugins) { plugins.flatMap { it.pages }.sortedWith(compareBy({ it.bottom }, { it.order })) }
    val launchers = remember { mutableStateOf(false) }
    val prefs = remember { app.getSharedPreferences("bench", Context.MODE_PRIVATE) }
    val benchStore = remember { BenchStore(prefs) }
    val removedFromBench by benchStore.removed.collectAsStateWithLifecycle()
    val rolls by s.library.rolls.collectAsStateWithLifecycle()
    val frames = remember(rolls) { rolls.flatMap { it.frames }.sortedByDescending { it.taken } }
    val benchFrames = remember(frames, removedFromBench) { frames.filterNot { it.id in removedFromBench } }

    var screen by remember {
        mutableStateOf<Screen>(when (LaunchPage.saved(app)) {
            LaunchPage.Camera -> Screen.Camera
            LaunchPage.Agent -> if (app.dsh.enabled.value) Screen.Extension("xiaofei") else Screen.Library
            LaunchPage.Workbench -> Screen.Library
        })
    }
    var tab by remember { mutableIntStateOf(0) }
    var project by remember { mutableStateOf<Long?>(null) }
    // the photograph on the workbench: the one last worked on, or else the newest
    var benchId by remember { mutableStateOf(prefs.getLong("frame", -1L)) }
    val bench = benchFrames.firstOrNull { it.id == benchId } ?: benchFrames.firstOrNull()
    // a photograph that has just been put there develops into view
    var arrived by remember { mutableStateOf<Long?>(null) }
    // where the photograph on the bench was picked up, when that was not the lab: leaving goes back there
    var cameFrom by remember { mutableStateOf<Screen?>(null) }

    var stripSetup by remember { mutableStateOf<FilmStrip?>(null) }
    var setupFrom by remember { mutableStateOf<Screen>(Screen.Table) }
    var strip by remember { mutableStateOf<FilmStrip?>(null) }
    val tableState = rememberSaveableStateHolder()
    var stripSession by remember { mutableIntStateOf(0) }
    var initialNegative by remember { mutableStateOf(false) }
    val rollState = remember(stripSession) { RollViewState().apply { negative = initialNegative } }
    var stripFrom by remember { mutableStateOf<Screen>(Screen.Library) }
    var stripQueue by remember { mutableStateOf(false) }
    fun prepareStrip(ids: List<Long>, name: String, from: Screen) {
        val selected = ids.distinct().filter { s.library.frame(it) != null }
        if (selected.size !in 2..FilmStrip.MAX_FRAMES) return
        setupFrom = from
        stripSetup = FilmStrip(name.take(40).ifBlank { tr(R.string.ui_0252) }, selected.map(::StripFrame),
            mode = StripMode.Sleeve, perRow = minOf(3, selected.size), profile = StripProfile.Full135)
    }
    fun closeStrip() {
        strip = null
        screen = stripFrom
    }

    // A project can disappear while another page is open. Persist the same
    // surviving photograph the bench displays, and leave a removed project.
    LaunchedEffect(rolls, removedFromBench) {
        if (project != null && rolls.none { it.id == project }) project = null
        val active = bench?.id ?: -1L
        if (benchId != active) {
            benchId = active
            prefs.edit().putLong("frame", active).apply()
            arrived = null
            cameFrom = null
        }
    }

    fun toBench(id: Long, from: Screen? = null, fresh: Boolean = false) {
        if (s.library.frame(id) == null) return
        benchStore.restore(id)
        benchId = id
        prefs.edit().putLong("frame", id).apply()
        if (fresh) arrived = id
        cameFrom = from
        tab = 0
        screen = Screen.Library
    }

    fun removeFromBench(id: Long) {
        val next = benchStore.remove(id, benchFrames.map { it.id })
        if (bench?.id == id) {
            benchId = next ?: -1L
            prefs.edit().putLong("frame", benchId).apply()
            arrived = null
            cameFrom = null
        }
    }

    // pictures handed over by another app go onto the bench, wherever the person is
    LaunchedEffect(incoming) {
        if (incoming.isNotEmpty()) {
            val uris = incoming
            onIncomingTaken()
            app.scope.launch { s.library.import(uris).added.firstOrNull()?.let { toBench(it, fresh = true) } }
        }
    }

    fun back(): Boolean {
        if (screen == Screen.Library && cameFrom == null) return false
        val back = cameFrom
        cameFrom = null
        screen = when {
            screen == Screen.Table && strip != null -> { strip = null; stripFrom }
            screen == Screen.PrintQueue && stripQueue -> { stripQueue = false; Screen.Table }
            screen == Screen.Library && back != null -> back
            else -> Screen.Library
        }
        return true
    }

    BackHandler(enabled = screen != Screen.Library || cameFrom != null) { back() }
    fun openPage(next: Screen) {
        cameFrom = null
        stripQueue = false
        stripSetup = null
        if (next != Screen.Table) strip = null
        screen = next
    }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) {
            val tableImport = launchers.value
            app.scope.launch {
                val added = s.library.import(uris).added
                if (tableImport && added.size >= 2) prepareStrip(added, tr(R.string.ui_0253), Screen.Table)
                else added.firstOrNull()?.let { toBench(it, fresh = true) }
            }
        }
    }
    var layerFrame by remember { mutableStateOf<Long?>(null) }
    val layerPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        val id = layerFrame
        layerFrame = null
        if (id != null && uris.isNotEmpty()) app.scope.launch {
            val existing = s.library.frame(id) ?: return@launch
            val max = com.spektra.latent.model.CreativeLook.MAX_LAYERS
            try {
                val report = com.spektra.latent.data.CreativeSource(app).import(uris, max - existing.look.creative.layers.size)
                val latest = s.library.frame(id) ?: return@launch
                if (report.layers.isNotEmpty()) {
                    val look = latest.look
                    s.library.saveLook(id, look.copy(creative = look.creative.copy(layers = (look.creative.layers + report.layers).take(max))))
                }
                integrations.toast(tr(R.string.ui_0254), tr(R.string.ui_0255, (report.layers.size), (report.failures.size), (report.overflow)))
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { integrations.toast(tr(R.string.ui_0805), tr(R.string.ui_0806)) }
        }
    }
    SideEffect {
        integrations.sharePrints = { files -> sharePrints(activityContext, files) }
        integrations.pickLayers = { id -> layerFrame = id; layerPicker.launch("image/*") }
        integrations.place.value = screen.id()
        integrations.openPage = { openPage(screenFor(it)); integrations.place.value = it }
        integrations.goBack = { back().also { integrations.place.value = screen.id() } }
        integrations.workbench = { toBench(it); integrations.place.value = screen.id() }
        integrations.removeBench = ::removeFromBench
        integrations.benchPhotos = { benchFrames.map { it.id } }
        integrations.currentPhoto = { bench?.id }
        integrations.activeRoll = { strip }
        integrations.rollNegative = { if (strip == null) false else rollState.negative }
        integrations.closeRoll = { if (strip == null) false else { closeStrip(); true } }
        integrations.changeRoll = { columns, negative ->
            if (columns != null) strip = strip?.copy(perRow = columns)
            if (negative != null) rollState.negative = negative
        }
        integrations.viewRoll = { next, negative ->
            stripFrom = if (screen == Screen.Table && strip != null) stripFrom else screen
            stripQueue = false
            stripSetup = null
            strip = next
            initialNegative = negative
            stripSession++
            screen = Screen.Table
            integrations.place.value = "table"
        }
        integrations.requestPhotos = { table -> launchers.value = table; importPicker.launch("image/*") }
    }
    DisposableEffect(integrations) {
        onDispose {
            integrations.place.value = null; integrations.openPage = null; integrations.goBack = null
            integrations.workbench = null; integrations.removeBench = null; integrations.activeRoll = null; integrations.rollNegative = null
            integrations.benchPhotos = null; integrations.currentPhoto = null
            integrations.closeRoll = null; integrations.viewRoll = null; integrations.changeRoll = null
            integrations.requestPhotos = null; integrations.pickLayers = null; integrations.sharePrints = null; integrations.notify = null; integrations.shell = null
        }
    }

    // ---- the sidebar's lines, each with what is going on there
    val cameraFilm = remember(screen) {
        val look = Look.fromJson(app.getSharedPreferences("camera", Context.MODE_PRIVATE).getString("look", null))
        shortName(FilmEngine.catalog.film(look.film)?.name ?: "")
    }
    val onTable by produceState(0, screen) { value = s.table.load().placements.size }
    val update by app.updates.state.collectAsStateWithLifecycle()
    val known = listOf(
        Place(Screen.Monitor, Glyph.Monitor, tr(R.string.ui_0597), s.monitor.model.takeIf { s.monitor.connected && it.isNotEmpty() }),
        Place(Screen.Camera, Glyph.Camera, tr(R.string.ui_0293), cameraFilm.ifEmpty { null }),
        Place(Screen.Library, Glyph.Lab, tr(R.string.ui_0807), if (frames.isEmpty()) null else tr(R.string.ui_0526, (frames.size))),
        Place(Screen.Table, Glyph.Table, tr(R.string.ui_0700), if (onTable == 0) null else tr(R.string.ui_0526, (onTable))),
        Place(Screen.PrintQueue, Glyph.File, tr(R.string.ui_0222), s.prints.jobs.count { it.active }.takeIf { it > 0 }?.let { tr(R.string.ui_0808, (it)) }),
        Place(Screen.Settings, Glyph.Settings, tr(R.string.ui_0658)),
        Place(Screen.Updates, Glyph.Download, tr(R.string.ui_0675), update.release?.let { tr(R.string.ui_0809) }),
    )

    val places = pages.map { page -> known.firstOrNull { it.screen.id() == page.id } ?: Place(Screen.Extension(page.id), if (page.id == "xiaofei") Glyph.Chat else Glyph.Lab, if (page.id == "xiaofei") tr(R.string.ui_0014) else page.title) }
    AppShell(
        places = places,
        current = screen,
        live = pages.firstOrNull { it.id == screen.id() }?.live == true,
        onPlace = ::openPage,
        onSplash = onSplash,
    ) {
        AnimatedContent(
            targetState = screen,
            transitionSpec = {
                val duration = if (animationsOff(app)) 0 else 320
                fadeIn(tween(duration, easing = Motion.Ease)) togetherWith fadeOut(tween(duration / 2))
            },
            label = "place",
        ) { current ->
            val builtIn: @Composable (String) -> Unit = { id ->
            when (screenFor(id)) {
                Screen.Library -> LabScreen(
                    library = s.library,
                    recipes = s.recipes,
                    prints = s.prints,
                    monitor = s.monitor,
                    frames = benchFrames,
                    tab = tab,
                    onTab = { cameFrom = null; project = null; tab = it },
                    bench = bench,
                    fresh = arrived != null && arrived == bench?.id,
                    onArrived = { arrived = null },
                    onBench = { id, fresh -> toBench(id, fresh = fresh) },
                    onRemoveBench = ::removeFromBench,
                    project = project,
                    onProject = { project = it },
                    onStrip = { ids, name -> prepareStrip(ids, name, Screen.Library) },
                )
                Screen.Monitor -> MonitorScreen(
                    monitor = s.monitor,
                    recipes = s.recipes,
                    onProject = { project = it; tab = 1; screen = Screen.Library },
                    onOpen = { toBench(it, from = Screen.Monitor) },
                )
                Screen.Table -> tableState.SaveableStateProvider("light-table") {
                    val overlays = LocalOverlays.current
                    TableScreen(
                        library = s.library,
                        store = s.table,
                        recipes = s.recipes,
                        onOpen = { toBench(it, from = Screen.Table) },
                        onStrip = { ids -> prepareStrip(ids, tr(R.string.ui_0253), Screen.Table) },
                        strip = strip,
                        stripSession = stripSession,
                        rollState = rollState,
                        onStripChange = { strip = it },
                        onStripClose = ::closeStrip,
                        onStripExport = { format ->
                            strip?.let { draft ->
                                if (s.prints.orderStrip(draft, format) != null) {
                                    stripQueue = true
                                    screen = Screen.PrintQueue
                                } else overlays?.toast(tr(R.string.ui_0810), tr(R.string.ui_0811))
                            }
                        },
                    )
                }
                Screen.Camera -> CameraScreen(
                    library = s.library,
                    prints = s.prints,
                    recipes = s.recipes,
                    onOpen = { toBench(it, from = Screen.Camera) },
                )
                Screen.PrintQueue -> PrintQueueScreen(s.prints)
                Screen.Settings -> {
                    val agentEnabled by app.dsh.enabled.collectAsStateWithLifecycle()
                    SettingsScreen(s.monitor, agentEnabled, app.dsh.bundled, { integrations.setAgentEnabled(true) }) {
                    plugins.flatMap { it.sections }.sortedBy { it.order }.forEach { it.content() }
                    }
                }
                Screen.Updates -> UpdateScreen(app.updates)
                is Screen.Extension -> Unit
            }
            }
            CompositionLocalProvider(LocalBuiltInPage provides builtIn) {
                pages.firstOrNull { it.id == current.id() }?.content?.invoke()
            }
        }
        val overlays = LocalOverlays.current
        val shell = LocalShell.current
        SideEffect {
            integrations.shell = shell
            integrations.notify = { title, detail -> overlays?.toast(title, detail.orEmpty()) }
        }
        plugins.flatMap { it.overlays }.sortedWith(compareBy({ it.layer }, { it.order })).forEach { it.content() }
        ApprovalDialog(integrations)
        val setup = stripSetup
        StripSetupSheet(setup, onDismiss = { stripSetup = null }, onChange = { stripSetup = it }) {
            val draft = stripSetup ?: return@StripSetupSheet
            val selected = draft.frames.filter { s.library.frame(it.id) != null }
            if (selected.size >= 2) {
                stripFrom = setupFrom
                stripQueue = false
                strip = draft.copy(frames = selected, perRow = minOf(draft.perRow, selected.size))
                initialNegative = false
                stripSession++
                stripSetup = null
                screen = Screen.Table
            } else stripSetup = null
        }
        ImportNotices(s.library)
        UpdateReminder(app.updates) { screen = Screen.Updates }
        // over every page: the small sign that a print is under way somewhere else than on the bench
        if (screen != Screen.PrintQueue) PrintOverlay(s.prints, bench?.id?.takeIf { screen == Screen.Library && tab == 0 })
    }
}

/** Says so when files could not be imported. */
@Composable
private fun ImportNotices(library: Library) {
    val failures by library.importFailures.collectAsStateWithLifecycle()
    val overlays = LocalOverlays.current
    LaunchedEffect(failures) {
        if (failures.isNotEmpty()) {
            overlays?.toast(if (failures.size == 1) tr(R.string.ui_0812, (failures[0])) else tr(R.string.ui_0813, (failures.size), (failures[0])))
            library.clearImportFailures()
        }
    }
}
