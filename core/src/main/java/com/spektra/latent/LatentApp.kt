package com.spektra.latent

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.app.Application
import com.spektra.latent.data.Library
import com.spektra.latent.data.LutBatch
import com.spektra.latent.data.LightTableStore
import com.spektra.latent.tether.Monitor
import com.spektra.latent.data.PrintDesk
import com.spektra.latent.data.Recipes
import com.spektra.latent.data.PhotoProxyStore
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.gl.GlCore
import com.spektra.latent.integration.Integrations
import com.spektra.latent.integration.installBuiltins
import com.spektra.latent.integration.installCompanion
import com.spektra.latent.integration.restoreExtensions
import com.spektra.latent.update.UpdateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The app's name where it shows outside the app: its album in the gallery, its folders in Movies and
 * Download, and the software named in a print's metadata. (The launcher's label is `app_name` in
 * strings.xml. The package and the names in the code keep the working name, latent.)
 */
const val APP_NAME = "Spektramat"

/** What the process needs before any screen can work: the film data and the library. */
sealed interface Startup {
    data object Loading : Startup
    data class Failed(val reason: String) : Startup
    data class Ready(
        val library: Library, val prints: PrintDesk, val recipes: Recipes, val monitor: Monitor, val table: LightTableStore,
    ) : Startup
}

class LatentApp : Application() {
    /** Work that belongs to the app, not to a screen: it survives leaving the screen that started it. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val printBackground = PrintBackground(this)
    val updates by lazy { UpdateManager(this, scope) }

    // ---- what the shell's activity asks of the app; the shell knows nothing else of its insides
    internal val dsh by lazy { com.spektra.latent.integration.DshRuntime(this) }

    internal var integrations: Integrations? = null
        private set
    private var foreground = false
    private var filinOpenRequested = false

    fun openFilinChat() {
        if (!dsh.enabled.value) return
        val host = integrations
        if (host == null) filinOpenRequested = true else host.openFilin.value = true
    }

    /** The shell's activity is on screen, or is not: the export budget follows. */
    fun activityVisible(visible: Boolean) {
        foreground = visible
        integrations?.visible = visible
        printBackground.setActivityVisible(visible)
        if (visible) dsh.warm()
    }

    /** While the shell's activity is on screen: prints that waited for the app to be looked at go on. */
    suspend fun resumePrints() {
        val ready = startup.first { it !is Startup.Loading } as? Startup.Ready
        if (ready?.prints?.nextWaiting() != null) printBackground.request()
    }

    /** The shell's activity came back to the front. */
    fun checkForUpdate() = updates.check(manual = false)

    private val _startup = MutableStateFlow<Startup>(Startup.Loading)
    val startup: StateFlow<Startup> = _startup

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        com.spektra.latent.i18n.Languages.refresh()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) PhotoProxyStore.trimSharedMemory()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        PhotoProxyStore.trimSharedMemory()
    }

    override fun onCreate() {
        super.onCreate()
        com.spektra.latent.i18n.Languages.init(this)
        AppInfo.init(this)   // before anything that names the version or the build kind
        updates.check(manual = false)
        if (AppInfo.debug) Journal.open(this)   // before anything else can speak
        GlCore   // start the GL thread now; its context is ready before the first picture
        scope.launch(Dispatchers.IO) {
            val failure = try {
                FilmEngine.start(this@LatentApp)
            } catch (t: Throwable) {
                t.message ?: tr(R.string.ui_0863)
            }
            if (failure != null) {
                _startup.value = Startup.Failed(failure)
                return@launch
            }
            // No sheet exists before startup is published. Clean only interrupted LUT reviews.
            try { LutBatch.discardInterruptedReviews(this@LatentApp) }
            catch (e: SecurityException) { Journal.w("latent", "LUT cache cleanup unavailable", e) }
            Journal.i("latent", "engine ready: ${FilmEngine.catalog.films.size} films, ${FilmEngine.catalog.papers.size} papers, ${FilmEngine.catalog.luts.size} LUTs")
            // the catalogue is read after the engine: a saved look names film stocks
            val library = Library(this@LatentApp)
            library.load()
            val recipes = Recipes(this@LatentApp)
            recipes.load()
            // Create and publish Compose state on the main thread, between composition frames.
            withContext(Dispatchers.Main) {
                val ready = Startup.Ready(
                    library, PrintDesk(this@LatentApp, scope, library, printBackground), recipes,
                    Monitor(this@LatentApp, library, scope), LightTableStore(this@LatentApp),
                )
                val host = Integrations(this@LatentApp, ready)
                host.installBuiltins(this@LatentApp)
                host.installCompanion()
                host.restoreExtensions(this@LatentApp)
                integrations = host
                host.visible = foreground
                host.openFilin.value = filinOpenRequested
                filinOpenRequested = false
                host.filin.initialize()
                _startup.value = ready
                host.restoreMcp()
            }
            launch { library.refreshPreviews() }
            if (AppInfo.debug) importInbox(library)
        }
    }

    /**
     * Development builds only: files pushed with adb into the app's external
     * `files/inbox` folder are imported at launch, so the app can be exercised
     * with real photographs without going through the system pickers.
     */
    private suspend fun importInbox(library: Library) {
        val files = getExternalFilesDir("inbox")?.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        if (files.isEmpty()) return
        library.import(files.map { android.net.Uri.fromFile(it) })
        files.forEach { it.delete() }
    }
}
