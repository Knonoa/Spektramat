package com.spektra.latent.integration

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.content.Context
import com.spektra.latent.AppInfo
import com.spektra.latent.LatentApp
import com.spektra.latent.Startup
import com.spektra.latent.camera.CameraRig
import com.spektra.latent.mcp.*
import com.spektra.latent.model.FilmStrip
import com.spektra.latent.plugin.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

internal class Integrations(internal val app: LatentApp, val ready: Startup.Ready) : McpSource, Host {
    override val version get() = AppInfo.versionName
    override val instructions = "Spektramat 胶片暗房。先列出项目及照片以获得 ID。所有更改通过宿主工具执行。"
    override val place = MutableStateFlow<String?>(null)
    val approval = MutableStateFlow<Approval?>(null)
    val plugins = MutableStateFlow<List<Registered>>(emptyList())
    val port = MutableStateFlow<Int?>(null)
    val networkError = MutableStateFlow<String?>(null)
    val prefs = app.getSharedPreferences("mcp-host", Context.MODE_PRIVATE)
    private val _mcpEnabled = MutableStateFlow(prefs.getBoolean("enabled", false))
    val mcpEnabled = _mcpEnabled.asStateFlow()
    private val guard = Mutex()
    private val registrations = linkedMapOf<String, Registered>()
    private val active = ConcurrentHashMap<String, Unit>()
    private var http: HttpServer? = null
    private var starting = false
    private var listenGeneration = 0
    val providerStore = ProviderStore(app)
    val filin = FilinRuntime(app, this, providerStore)
    val openFilin = MutableStateFlow(false)
    private val visibility = MutableStateFlow(false)
    var visible: Boolean
        get() = visibility.value
        set(value) {
            visibility.value = value
            if (!value) approval.value?.takeUnless { it.retainInBackground }?.answer?.complete(ConfirmDecision.DENIED)
        }
    var windows: FilinWindows? = null
    var newsroom: NewsroomSession? = null
    var openNewsroom: ((Long?) -> Unit)? = null
    var pageDetails: (() -> JSONObject)? = null
    var browse: ((String, Long?, com.spektra.latent.data.PhotoFilter) -> Unit)? = null
    var editPanel: ((String) -> Unit)? = null
    var showEditor: ((JSONObject?) -> JSONObject)? = null
    var openPage: ((String) -> Unit)? = null
    var goBack: (() -> Boolean)? = null
    var notify: ((String, String?) -> Unit)? = null
    var workbench: ((Long) -> Unit)? = null
    var removeBench: ((Long) -> Unit)? = null
    var benchPhotos: (() -> List<Long>)? = null
    var currentPhoto: (() -> Long?)? = null
    var viewRoll: ((FilmStrip, Boolean) -> Unit)? = null
    var activeRoll: (() -> FilmStrip?)? = null
    var rollNegative: (() -> Boolean)? = null
    var requestPhotos: ((Boolean) -> Unit)? = null
    var closeRoll: (() -> Boolean)? = null
    var changeRoll: ((Int?, Boolean?) -> Unit)? = null
    var camera: CameraRig? = null
    var pickLayers: ((Long) -> Unit)? = null
    var darkroom: com.spektra.latent.ui.darkroom.DarkroomState? = null
    var darkroomFrame: Long? = null
    var shell: com.spektra.latent.ui.Shell? = null
    var sharePrints: ((List<Pair<android.net.Uri, String>>) -> Unit)? = null
    var tableView: ((Boolean, Boolean, Boolean?, Int?, Int?, String?) -> Unit)? = null
    var tableBinding: Any? = null
    var tableState: (() -> com.spektra.latent.data.TableDoc)? = null
    var addTablePhotos: ((List<com.spektra.latent.data.Frame>) -> Unit)? = null
    var modifyTable: (((com.spektra.latent.data.TableDoc) -> com.spektra.latent.data.TableDoc) -> Unit)? = null
    var exportTable: (() -> Boolean)? = null
    var tableHistory: ((Boolean) -> Boolean)? = null

    override fun open(page: String) { require(plugins.value.any { p -> p.pages.any { it.id == page } }) { tr(R.string.ui_1084, (page)) }; checkNotNull(openPage) { tr(R.string.ui_1085) }(page) }
    override fun back(): Boolean = goBack?.invoke() ?: false
    override fun toast(text: String, detail: String?) { notify?.invoke(text, detail) }

    data class Approval(val request: ConfirmRequest, val answer: CompletableDeferred<ConfirmDecision>, val retainInBackground: Boolean)
    override suspend fun confirm(request: ConfirmRequest): ConfirmDecision = withContext(Dispatchers.Main.immediate) {
        val turn = currentCoroutineContext()[FilinTurn]
        if (turn != null) awaitVisible(turn, request.title)
        if (!visible || approval.value != null) return@withContext ConfirmDecision.DENIED
        val pending = Approval(request, CompletableDeferred(), turn != null)
        approval.value = pending
        turn?.status?.invoke(FilinPhase.ApprovalNeeded, tr(R.string.ui_1086, (request.title)))
        try {
            val decision = withTimeoutOrNull(if (turn != null) 180_000L else 30_000L) { pending.answer.await() } ?: ConfirmDecision.DENIED
            if (approval.value === pending) approval.value = null
            turn?.status?.invoke(FilinPhase.RunningTool, tr(R.string.ui_1020, (request.title)))
            if (turn != null && decision != ConfirmDecision.DENIED) awaitVisible(turn, request.title)
            decision
        } finally {
            if (approval.value === pending) approval.value = null
            turn?.status?.invoke(FilinPhase.RunningTool, tr(R.string.ui_1020, (request.title)))
        }
    }
    private suspend fun awaitVisible(turn: FilinTurn, title: String) {
        if (visible) return
        turn.status(FilinPhase.ForegroundNeeded, tr(R.string.ui_1087, (title)))
        visibility.first { it }
        turn.status(FilinPhase.RunningTool, tr(R.string.ui_1020, (title)))
    }

    /** Describe the same target and values that will be checked again after consent. */
    private suspend fun approvalSummary(name: String, args: JSONObject): String {
        fun photo(id: Long) = ready.library.frame(id)?.let { "${it.name} (#$id)" } ?: "#$id"
        return when (name) {
            "app__act" -> buildList {
                windows?.top?.sheet?.title?.let { add(it) }
                add(tr(R.string.filin_confirm_control, args.optString("label")))
                if (args.has("value")) add(tr(R.string.filin_confirm_value, args.optString("value")))
                windows?.top?.selection?.ids?.takeIf { it.isNotEmpty() }?.let {
                    add(tr(R.string.filin_confirm_photos, it.size))
                }
            }.joinToString("\n")
            "studio__sync_apply" -> buildList {
                add(tr(R.string.flow_source, photo(args.optLong("source"))))
                args.optJSONArray("ids")?.let { ids ->
                    add(tr(R.string.filin_confirm_targets, ids.length()))
                    for (i in 0 until minOf(5, ids.length())) add(photo(ids.optLong(i)))
                    if (ids.length() > 5) add("…")
                }
            }.joinToString("\n")
            "studio__restore_version", "studio__delete_version" -> {
                val id = args.optLong("id")
                val version = args.optLong("version")
                val label = ready.library.versions(id).find { it.id == version }?.name.orEmpty()
                tr(R.string.filin_confirm_version, photo(id)) + "\n$label (#$version)"
            }
            "newsroom__share" -> newsroom?.state?.invoke()?.optJSONObject("content")?.optString("headline").orEmpty()
            else -> args.toString().take(450)
        }
    }

    /** The say a person has in what an agent does; it is the same for the engine inside and for a client outside. */
    private val gate = CallGate { served, call ->
        val turn = currentCoroutineContext()[FilinTurn]
        if (turn != null && (requiresAppOnScreen(served.name) ||
                (served.name in printStartingTools && !app.printBackground.running))) awaitVisible(turn, served.tool.title)
        if (served.tool.destructive || (call.caller == Caller.OUTSIDE && !served.tool.readOnly)) {
            val summary = withContext(Dispatchers.Main.immediate) { approvalSummary(served.name, call.arguments) }
            val outcome = confirm(ConfirmRequest(served.tool.title,
                (if (call.caller == Caller.OUTSIDE) tr(R.string.ui_1088) else tr(R.string.ui_1089)) + "\n" + summary))
            if (outcome == ConfirmDecision.DENIED) tr(R.string.ui_1090) else null
        } else null
    }
    val server = McpServer("Spektramat", version, this, gate)

    /** Vision tools use the same authenticated bridge as every other app operation. */
    private val agentSource = object : McpSource {
        override val instructions get() = this@Integrations.instructions
        override fun tools(): List<ServedTool> {
            val vision = providerStore.load().imageInput
            return this@Integrations.tools().filterNot { !vision && it.name in VISUAL_TOOLS }
        }
        override fun resources() = this@Integrations.resources()
        override fun prompts() = this@Integrations.prompts()
        override fun callerFor(peer: String?) = this@Integrations.callerFor(peer)
    }
    val inside = McpServer("Spektramat", version, agentSource, gate)
    val visuals by lazy { AgentVisuals(this) }

    override fun tools() = plugins.value.flatMap { it.tools }
    override fun prompts() = plugins.value.flatMap { it.prompts }
    override fun resources() = plugins.value.flatMap { it.resources }
    override fun callerFor(peer: String?): Caller? = if (peer == "127.0.0.1") Caller.OUTSIDE else null

    fun token(): String = prefs.getString("token", null) ?: ByteArray(32).also(SecureRandom()::nextBytes)
        .let { java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
        .also { prefs.edit().putString("token", it).apply() }

    // These settings are changed on the main thread. Agent depends on MCP, while MCP can run alone.
    fun restoreMcp() {
        if (_mcpEnabled.value || app.dsh.enabled.value) setMcpEnabled(true)
    }

    fun setAgentEnabled(enabled: Boolean) {
        if (enabled && !app.dsh.bundled) return
        if (enabled) setMcpEnabled(true)
        app.dsh.setEnabled(enabled)
    }

    fun setMcpEnabled(enabled: Boolean) {
        if (!enabled) setAgentEnabled(false)
        prefs.edit().putBoolean("enabled", enabled).apply()
        _mcpEnabled.value = enabled
        if (enabled) startMcp() else stopMcp()
    }

    private fun stopMcp() {
        listenGeneration++
        http?.stop()
        http = null
        port.value = null
        networkError.value = null
        approval.value?.takeUnless { it.retainInBackground }?.answer?.complete(ConfirmDecision.DENIED)
    }

    fun startMcp() {
        if (!_mcpEnabled.value || http != null || starting) return
        networkError.value = null
        starting = true
        val secret = token()
        val generation = listenGeneration
        app.scope.launch {
            val listener = HttpServer(McpOverHttp(server, token = secret, allowedHosts = {
                val host = it.substringBefore(':').lowercase(java.util.Locale.ROOT)
                val port = it.substringAfter(':', "8765").toIntOrNull()
                (host == "127.0.0.1" || host == "localhost") && port != null && port in 1..65535
            }).let { handler -> handler::handle }, maxBody = 64 * 1024)
            try {
                val bound = withContext(Dispatchers.IO) { listener.start(InetAddress.getByName("127.0.0.1"), 8765) }
                if (listenGeneration == generation && _mcpEnabled.value) {
                    http = listener; port.value = bound
                } else listener.stop()
            } catch (_: Exception) {
                listener.stop()
                if (listenGeneration == generation && _mcpEnabled.value) {
                    networkError.value = tr(R.string.ui_1091)
                }
            } finally {
                starting = false
                if (listenGeneration != generation) startMcp()
            }
        }
    }
    fun runExtensionTool(name: String, title: String, args: JSONObject) {
        app.scope.launch {
            try {
                val result = server.callTool(name, args, Caller.INSIDE)
                toast(if (result.isError) tr(R.string.ui_1092) else title, result.content.filterIsInstance<Content.Text>().joinToString("\n") { it.text }.take(500))
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { toast(tr(R.string.ui_1092), tr(R.string.ui_1093)) }
        }
    }

    fun rotateMcpToken() {
        stopMcp()
        prefs.edit().remove("token").apply()
        startMcp()
    }

    suspend fun install(plugin: SpektraPlugin, bundled: Boolean = true) = guard.withLock {
        require(plugin.info.api == PLUGIN_API && plugin.info.id !in registrations) { tr(R.string.ui_1094) }
        val state = Registered(plugin, bundled)
        val child = CoroutineScope(app.scope.coroutineContext + SupervisorJob(app.scope.coroutineContext[Job]))
        state.child = child
        val scope = object : PluginScope {
            override val info = plugin.info
            override val context = app
            override val coroutineScope = child
            override val services = object : ServiceRegistry { override fun <T : Any> get(type: Class<T>): T? = null }
            override val host: Host = this@Integrations
            override val prefs = app.getSharedPreferences("plugin-${info.id}", Context.MODE_PRIVATE)
            override fun addPage(page: Page) { require(page.id !in state.pages.map { it.id } && registrations.values.none { r -> r.pages.any { it.id == page.id } }); state.pages += page }
            override fun addOverlay(overlay: Overlay) { state.overlays += overlay }
            override fun addTool(tool: PluginTool) {
                val name = tool.wireName(info.id)
                require(state.tools.none { it.name == name }) { tr(R.string.ui_1095, (name)) }
                state.tools += ServedTool(info, PluginTool(tool.name, tool.description, JSONObject(tool.inputSchema.toString()), tool.title, tool.readOnly, tool.destructive, tool.external) { call ->
                    withContext(Dispatchers.Main.immediate) {
                        try {
                            require(active.containsKey(info.id)) { tr(R.string.ui_1096) }
                            validate(tool.inputSchema, call.arguments, tr(R.string.ui_1097))
                            tool.handler(call)
                        } catch (e: CancellationException) { throw e }
                        catch (e: IllegalArgumentException) { ToolResult.error(e.message ?: tr(R.string.ui_1098)) }
                        catch (e: IllegalStateException) { ToolResult.error(e.message ?: tr(R.string.ui_1099)) }
                    }
                })
            }
            override fun addResource(resource: PluginResource) {
                require(resource.uri.startsWith("spektra://${info.id}/") && state.resources.none { it.resource.uri == resource.uri })
                state.resources += ServedResource(info, resource)
            }
            override fun addPrompt(prompt: PluginPrompt) { require(state.prompts.none { it.prompt.name == prompt.name }); state.prompts += ServedPrompt(info, prompt) }
            override fun addSettingsSection(section: SettingsSection) { state.sections += section }
            override fun onDispose(action: () -> Unit) { state.dispose += action }
        }
        try {
            plugin.start(scope)
            require(state.tools.isNotEmpty()) { tr(R.string.ui_1100) }
            registrations[plugin.info.id] = state
            active[plugin.info.id] = Unit
            plugins.value = registrations.values.toList()
        } catch (e: Throwable) { child.cancel(); state.dispose.forEach { runCatching(it) }; throw e }
    }

    suspend fun uninstall(id: String) = guard.withLock {
        val state = registrations[id] ?: return@withLock
        require(!state.bundled) { tr(R.string.ui_1101) }
        if (state.pages.any { it.id == place.value }) open("library")
        registrations.remove(id); active.remove(id); plugins.value = registrations.values.toList()
        state.child?.cancel(); state.plugin.stop(); state.dispose.forEach { runCatching(it) }
    }

    class Registered(val plugin: SpektraPlugin, val bundled: Boolean) {
        var child: CoroutineScope? = null
        val pages = mutableListOf<Page>()
        val tools = mutableListOf<ServedTool>()
        val resources = mutableListOf<ServedResource>()
        val prompts = mutableListOf<ServedPrompt>()
        val overlays = mutableListOf<Overlay>()
        val sections = mutableListOf<SettingsSection>()
        val dispose = mutableListOf<() -> Unit>()
    }
}

private fun validate(schema: JSONObject, value: Any?, path: String) {
    fun bad(): Nothing = throw IllegalArgumentException(tr(R.string.ui_1102, (path)))
    when (schema.optString("type")) {
        "object" -> {
            val obj = value as? JSONObject ?: bad()
            val props = schema.optJSONObject("properties") ?: return
            val required = schema.optJSONArray("required") ?: JSONArray()
            for (i in 0 until required.length()) if (obj.isNull(required.getString(i))) throw IllegalArgumentException(tr(R.string.ui_1103, (required.getString(i))))
            obj.keys().forEach { k -> validate(props.optJSONObject(k) ?: throw IllegalArgumentException(tr(R.string.ui_1104, (path), (k))), obj.opt(k), "$path.$k") }
        }
        "array" -> {
            val a = value as? JSONArray ?: bad()
            if (a.length() > 200) bad()
            val items = schema.getJSONObject("items")
            for (i in 0 until a.length()) validate(items, a.opt(i), "$path[$i]")
        }
        "string" -> {
            val s = value as? String ?: bad()
            if (s.length > 4000) bad()
            val allowed = schema.optJSONArray("enum")
            if (allowed != null && (0 until allowed.length()).none { allowed.optString(it) == s }) bad()
        }
        "integer", "number" -> {
            val n = (value as? Number)?.toDouble() ?: bad()
            if (!n.isFinite() || (schema.optString("type") == "integer" && n % 1 != 0.0) ||
                n < schema.optDouble("minimum", -Double.MAX_VALUE) || n > schema.optDouble("maximum", Double.MAX_VALUE)) bad()
        }
        "boolean" -> if (value !is Boolean) bad()
    }
}

internal const val PREVIEW_TOOL = "library__preview"
internal val VISUAL_TOOLS = setOf(PREVIEW_TOOL, "library__queue_preview", "newsroom__preview", "app__proof")

// Tools that touch activity callbacks, an open viewfinder, or a system panel.
private val printStartingTools = setOf("prints__export", "prints__retry")
private val screenTools = setOf("app__controls", "app__proof", "app__act", "app__open", "app__back", "library__open_photo", "library__remove_from_bench",
    "library__pick_photos", "darkroom__add_exposure_layers", "darkroom__display", "darkroom__configure_display",
    "darkroom__history", "prints__share", "updates__show_install")
private fun requiresAppOnScreen(name: String) = name in screenTools || name == "app__select_photos" || name.startsWith("studio__") || name.startsWith("newsroom__") ||
    (name.startsWith("camera__") && name != "camera__status") ||
    (name.startsWith("table__") && name != "table__state")
