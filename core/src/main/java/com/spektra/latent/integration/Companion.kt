package com.spektra.latent.integration

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.spektra.latent.agent.*
import com.spektra.latent.plugin.*
import com.spektra.latent.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
internal val LocalBuiltInPage = compositionLocalOf<(@Composable (String) -> Unit)?> { null }

internal suspend fun Integrations.installCompanion() {
    val store = providerStore
    val configured = mutableStateOf(store.load())
    val panel = mutableStateOf(Panel.Closed)
    val places = PetPlaceStore(app)
    val petPlace = mutableStateOf(places.load())
    val host = this
    install(plugin("companion", tr(R.string.ui_0014), Capability.OVERLAY, Capability.SETTINGS) {
        addPage(Page("xiaofei", tr(R.string.ui_0014), null, order = 60) {
            XiaofeiChat(host, store, configured, Modifier.fillMaxSize().background(Ink.Bg),
                openProvider = { panel.value = Panel.Provider }, navigation = LocalShell.current::toggleNav)
        })
        addOverlay(Overlay("filin", OverlayLayer.ABOVE_PAGES, 90) {
            CompanionBubble(host, store, configured, panel, petPlace, places)
        })
        addSettingsSection(SettingsSection("companion", 70) {
            // Assistant keys, network access and private storage are phone-only settings.
            CompositionLocalProvider(LocalFilinActions provides null) {
                val state by host.filin.view.collectAsStateWithLifecycle()
                val enabled by host.app.dsh.enabled.collectAsStateWithLifecycle()
                val mcpEnabled by host.mcpEnabled.collectAsStateWithLifecycle()
                val mcpPort by host.port.collectAsStateWithLifecycle()
                val mcpError by host.networkError.collectAsStateWithLifecycle()
                val canConfigure = !state.running && state.phase != FilinPhase.ResumeAvailable
                Txt(tr(R.string.ui_0015), Type.title, Modifier.padding(top = 20.dp))
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Txt(tr(R.string.ui_0016), Type.body, Modifier.weight(1f))
                    Toggle(enabled, host::setAgentEnabled, tr(R.string.ui_0017), enabled = host.app.dsh.bundled)
                }
                Txt(if (host.app.dsh.bundled) tr(R.string.ui_0018)
                    else tr(R.string.ui_0019), Type.label, color = Ink.Dim, maxLines = 3)
                if (enabled) {
                    FilinEngineStatus(host)
                    FilinNotificationSetting()
                    // the ball can be put anywhere by holding it; this is the way back to where she started
                    if (petPlace.value != PET_HOME) Btn(tr(R.string.ui_0020), { petPlace.value = PET_HOME; places.save(PET_HOME) }, size = BtnSize.Small)
                }
                Btn(tr(R.string.ui_0021), { panel.value = Panel.Provider }, Modifier.padding(top = 8.dp), size = BtnSize.Small, enabled = canConfigure)
                Txt(tr(R.string.ui_0022), Type.label, color = Ink.Dim, maxLines = 4)
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Txt(tr(R.string.ui_0023), Type.body, Modifier.weight(1f))
                    Toggle(mcpEnabled, host::setMcpEnabled, tr(R.string.ui_0024))
                }
                Txt(tr(R.string.ui_0025), Type.label, color = Ink.Dim, maxLines = 3)
                if (mcpEnabled) Txt(mcpError ?: if (mcpPort == null) tr(R.string.ui_0026) else tr(R.string.ui_0027), Type.label,
                    color = if (mcpError == null) Ink.Dim else Ink.Rec)
                Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn(tr(R.string.ui_0028), { panel.value = Panel.Mcp }, size = BtnSize.Small)
                    Btn(tr(R.string.ui_0029), { panel.value = Panel.Extensions }, size = BtnSize.Small)
                }
                LocalDataControls(host, cache = true)
            }
        })
        tool("status", tr(R.string.ui_0030), read = true) {
            ToolResult.json(obj("enabled" to app.dsh.enabled.value, "configured" to configured.value.key.isNotBlank(),
                "mcp_enabled" to mcpEnabled.value, "mcp_listening" to (port.value != null), "plugins" to plugins.value.size))
        }
    })
}

private enum class Panel { Closed, Chat, Provider, Mcp, Extensions }

@Composable
private fun CompanionBubble(host: Integrations, store: ProviderStore, configured: MutableState<ProviderConfig>, panel: MutableState<Panel>,
    petPlace: MutableState<PetPlace>, places: PetPlaceStore) {
    val scope = rememberCoroutineScope()
    val shell = LocalShell.current
    val windows = LocalFilinWindows.current
    DisposableEffect(windows, panel) {
        val dismiss: () -> Boolean = {
            if (panel.value != Panel.Chat) false else { panel.value = Panel.Closed; true }
        }
        windows?.closeChat = dismiss
        onDispose { if (windows?.closeChat === dismiss) windows?.closeChat = null }
    }
    val progress by host.filin.view.collectAsStateWithLifecycle()
    val messages = progress.lines
    val page by host.place.collectAsStateWithLifecycle()
    val session by host.filin.session.collectAsStateWithLifecycle()
    val conversations by host.filin.conversations.collectAsStateWithLifecycle()
    val enabled by host.app.dsh.enabled.collectAsStateWithLifecycle()
    LaunchedEffect(enabled) {
        if (!enabled && panel.value == Panel.Chat) panel.value = Panel.Closed
    }
    SideEffect { windows?.autoDock = enabled && petPlace.value == PET_HOME }
    val inChat = page == "xiaofei" && windows?.top?.name == "activity"
    LaunchedEffect(inChat) {
        if (inChat && panel.value == Panel.Chat) panel.value = Panel.Closed
    }
    val engine by host.app.dsh.status.collectAsStateWithLifecycle()
    val openRequested by host.openFilin.collectAsStateWithLifecycle()
    LaunchedEffect(openRequested) {
        if (openRequested) {
            if (enabled && !inChat) panel.value = Panel.Chat
            host.openFilin.value = false
        }
    }
    val pending by host.approval.collectAsStateWithLifecycle()
    val mood = rememberPetMood(booting = engine.booting, phase = progress.phase, replies = messages.count { !it.mine })
    val signal = rememberPetSignal(progress.phase, messages.size, pending != null,
        conversations.firstOrNull { it.id == session }?.unread == true)
    if (enabled && !shell.navOpen && !inChat) {
        val dock = windows?.top?.activeControls?.dock?.takeIf { petPlace.value == PET_HOME }
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            FilinBall(Modifier.fillMaxSize(), mood, visible = panel.value == Panel.Closed || pending != null,
                place = petPlace.value, dock = dock, header = (GAP + 54.dp + 10.dp).value,
                onPlace = { petPlace.value = it; places.save(it) },
                onTap = { panel.value = Panel.Chat }, signal = signal)
        }
    }
    val open = panel.value.takeUnless { !enabled && it == Panel.Chat } ?: Panel.Closed
    SideEffect { windows?.configuring = open != Panel.Chat && open != Panel.Closed }
    if (open == Panel.Chat && pending == null) {
        // Keep the keyboard in the active window. The header owns the close action,
        // so the pet can never sit on the send button or intercept the composer.
        val closeChat = { panel.value = Panel.Closed }
        BackHandler { closeChat() }
        val chatOverlays = remember { Overlays() }
        CompositionLocalProvider(LocalOverlays provides chatOverlays) {
            Box(Modifier.fillMaxSize().background(Ink.Scrim)) {
                BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()
                    .clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                        indication = null, onClick = closeChat), contentAlignment = Alignment.Center) {
                    val compact = maxHeight < 320.dp
                    val shape = RoundedCornerShape(if (compact) 12.dp else 24.dp)
                    val bounds = Modifier.padding(horizontal = if (compact) 6.dp else 16.dp)
                        .widthIn(max = 640.dp).fillMaxWidth().height(if (compact) maxHeight else maxHeight * .88f)
                    XiaofeiChat(host, store, configured, bounds.clip(shape).background(Ink.Bg)
                        .border(1.dp, Ink.Line2, shape)
                        .clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) {},
                        openProvider = { panel.value = Panel.Provider }, dismiss = closeChat)
                }
                OverlayHost(chatOverlays)
            }
        }
    }
    DialogCard(open != Panel.Closed && open != Panel.Chat && pending == null, { panel.value = Panel.Closed }, when (open) {
        Panel.Chat -> tr(R.string.ui_0031); Panel.Provider -> tr(R.string.ui_0021); Panel.Mcp -> tr(R.string.ui_0032); Panel.Extensions -> tr(R.string.ui_0029); else -> ""
    }) {
        when (open) {
            Panel.Chat -> Unit
            Panel.Provider -> ProviderPanel(host, configured, store) { panel.value = Panel.Closed }
            Panel.Mcp -> McpPanel(host)
            Panel.Extensions -> ExtensionPanel(host, scope)
            Panel.Closed -> Unit
        }
    }
}

@Composable
private fun FilinEngineStatus(host: Integrations) {
    val state by host.app.dsh.status.collectAsStateWithLifecycle()
    val label = state.percent?.let { "${state.detail} · $it%" } ?: state.detail
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.booting) FilinPixelPet(Modifier.size(59.dp), mood = PetMood.Boot, visible = true)
        Txt(label, Type.label, Modifier.weight(1f), color = Ink.Dim, maxLines = 4)
        if (state.phase == DshPhase.Failed) Btn(tr(R.string.ui_0033), { host.app.dsh.warm() }, size = BtnSize.Small)
    }
}

@Composable
internal fun ApprovalDialog(host: Integrations) {
    val pending by host.approval.collectAsStateWithLifecycle()
    pending?.let { request ->
        fun close(decision: ConfirmDecision) { request.answer.complete(decision) }
        DialogCard(true, { close(ConfirmDecision.DENIED) }, request.request.title) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
                FilinPetWithSignal(Modifier.size(width = 70.dp, height = 86.dp), PetMood.Think, true, PetSignal.Question)
            }
            Txt(request.request.detail, Type.body, maxLines = Int.MAX_VALUE)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn(tr(R.string.ui_0034), { close(ConfirmDecision.DENIED) }, size = BtnSize.Small)
                Btn(request.request.confirmLabel, { close(ConfirmDecision.ONCE) }, kind = BtnKind.Key, size = BtnSize.Small)
            }
        }
    }
}

@Composable
private fun DialogCard(open: Boolean, close: () -> Unit, title: String, content: @Composable ColumnScope.() -> Unit) {
    if (!open) return
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn)) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(12.dp), contentAlignment = Alignment.Center) {
            val available = maxHeight
            Column(Modifier.widthIn(max = 460.dp).fillMaxWidth().heightIn(max = available).background(Ink.Bg, RoundedCornerShape(22.dp))
                .border(1.dp, Ink.Line2, RoundedCornerShape(22.dp)).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Txt(title, Type.title, Modifier.weight(1f), maxLines = 3)
                    Btn(tr(R.string.ui_0035), close, size = BtnSize.Small, kind = BtnKind.Line)
                }
                content()
            }
        }
    }
}

@Composable
private fun FilinNotificationSetting() {
    if (Build.VERSION.SDK_INT < 33) return
    val context = LocalContext.current
    val permission = android.Manifest.permission.POST_NOTIFICATIONS
    var granted by remember { mutableStateOf(context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    if (!granted) Btn(tr(R.string.ui_0036), {
        if (context.applicationInfo.targetSdkVersion >= 33) request.launch(permission)
        else context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName))
    }, size = BtnSize.Small)
}

@Composable
private fun ProviderPanel(host: Integrations, configured: MutableState<ProviderConfig>, store: ProviderStore, done: () -> Unit) {
    val old = configured.value
    var provider by remember { mutableStateOf(old.provider) }
    var api by remember { mutableStateOf(old.api) }
    var base by remember { mutableStateOf(old.base) }
    var model by remember { mutableStateOf(old.model) }
    var key by remember { mutableStateOf(old.key) }
    var reasoning by remember { mutableStateOf(old.reasoning) }
    var imageInput by remember { mutableStateOf(old.imageInput) }
    var error by remember { mutableStateOf<String?>(null) }
    // what the provider said this key may use, once the person asked
    var offered by remember { mutableStateOf<List<String>?>(null) }
    var asking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Txt(tr(R.string.ui_0037), Type.label, color = Ink.Dim, maxLines = 10)
    Provider.entries.chunked(2).forEach { group ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { group.forEach { p ->
            Btn(com.spektra.latent.i18n.localizedLabel(p.title), { if (provider != p) {
                val saved = store.profiles().firstOrNull { it.provider == p }
                provider = p; api = saved?.api ?: p.defaultApi; base = saved?.base ?: p.base; model = saved?.model ?: p.defaultModel
                key = saved?.key.orEmpty(); reasoning = saved?.reasoning ?: "auto"; offered = null
                imageInput = saved?.imageInput ?: true
            } },
                size = BtnSize.Small, kind = if (p == provider) BtnKind.Key else BtnKind.Line)
        } }
    }
    if (provider == Provider.Custom || provider == Provider.Go || provider == Provider.OpenAI) {
        Btn(api.title, { api = if (provider == Provider.OpenAI) { if (api == Api.Responses) Api.Chat else Api.Responses }
            else Api.entries[(api.ordinal + 1) % Api.entries.size] }, size = BtnSize.Small)
    }
    Input("Base URL", base, { if (base != it) { key = ""; offered = null }; base = it.take(250) })
    Input("API Key", key, { key = it.take(4096) }, hidden = true)
    Input(tr(R.string.ui_0038), model, { model = it.take(160) })
    Txt(tr(R.string.ui_0039), Type.label)
    Chips(thinkingLevels(provider).map { Opt(it.first, it.second) }, reasoning, { reasoning = it }, wrap = true)
    Btn(tr(if (imageInput) R.string.agent_vision_on else R.string.agent_vision_off), { imageInput = !imageInput }, size = BtnSize.Small)
    Txt(tr(R.string.agent_vision_help), Type.label, color = Ink.Dim, maxLines = 5)
    Btn(tr(R.string.ui_0040), {
        asking = true
        // the list does not depend on the model; one is named only because an address is read from a whole configuration
        val draft = ProviderConfig(provider, api, base.trim().trimEnd('/'), model.trim().ifBlank { "model" }, key.trim())
        scope.launch {
            val answer = runCatching { listModels(draft) }
            asking = false
            answer.onSuccess { pulled ->
                offered = pulled.sorted(); store.models(draft.provider, draft.base, pulled)
                error = if (pulled.isEmpty()) tr(R.string.ui_0041) else null
            }.onFailure { error = safe(it) }
        }
    }, size = BtnSize.Small, enabled = !asking && key.isNotBlank())
    if (asking) Txt(tr(R.string.ui_0042), Type.label, color = Ink.Dim)
    offered?.let { names ->
        // the preset's own model first, if the key may use it: in view without looking for it in a list of
        // two hundred. The list keeps a height of its own, so that the panel is not stretched by it.
        val ordered = names.filter { it == provider.defaultModel } + names.filter { it != provider.defaultModel }
        val list = rememberLazyListState()
        LaunchedEffect(ordered) { val at = ordered.indexOf(model); if (at > 0) list.scrollToItem(at) }
        Txt(tr(R.string.ui_0043, (names.size)), Type.label, color = Ink.Dim)
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 250.dp), state = list, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(ordered, key = { it }) { name ->
                Btn(name, { model = name }, size = BtnSize.Small, kind = if (name == model) BtnKind.Key else BtnKind.Line)
            }
        }
    }
    error?.let { Txt(it, Type.label, color = Ink.Rec, maxLines = 5) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Btn(tr(R.string.ui_0044), {
            val next = ProviderConfig(provider, api, base.trim().trimEnd('/'), model.trim(), key.trim(), reasoning, imageInput)
            runCatching { store.save(next) }.onSuccess { configured.value = next; done() }.onFailure { error = safe(it) }
        }, kind = BtnKind.Key, size = BtnSize.Small)
        Btn(tr(R.string.ui_0045), { store.clear(); configured.value = store.load(); done() }, size = BtnSize.Small)
    }
    LocalDataControls(host, cache = false)
}

@Composable
private fun LocalDataControls(host: Integrations, cache: Boolean) {
    val view by host.filin.view.collectAsStateWithLifecycle()
    val loaded by host.filin.loaded.collectAsStateWithLifecycle()
    var confirmation by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var chatSize by remember { mutableStateOf<String?>(null) }
    var cacheSize by remember { mutableStateOf<String?>(null) }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(host, cache, busy, lifecycle) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) {
                val sizes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    fun size(block: () -> Long) = runCatching {
                        android.text.format.Formatter.formatShortFileSize(host.app, block())
                    }.getOrDefault(tr(R.string.ui_0046))
                    size { conversationStorageBytes(host.app.noBackupFilesDir) } to
                        if (cache) size { previewStorageBytes(host.app.cacheDir) } else null
                }
                chatSize = sizes.first
                cacheSize = sizes.second
                kotlinx.coroutines.delay(5_000)
            }
        }
    }
    val available = loaded && !view.running && view.phase != FilinPhase.ResumeAvailable && !busy
    Column(Modifier.fillMaxWidth().padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Btn(tr(R.string.ui_0047), { confirmation = "chat" }, size = BtnSize.Small, enabled = available)
            Txt(chatSize ?: tr(R.string.ui_0048), Type.numSmall, Modifier.padding(start = 12.dp).weight(1f), color = Ink.Dim, maxLines = 2)
        }
        if (cache) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Btn(tr(R.string.ui_0049), { confirmation = "cache" }, size = BtnSize.Small, enabled = !busy)
                Txt(cacheSize ?: tr(R.string.ui_0048), Type.numSmall, Modifier.padding(start = 12.dp).weight(1f), color = Ink.Dim, maxLines = 2)
            }
            Txt(tr(R.string.ui_0050), Type.micro, color = Ink.Dim, maxLines = 3)
        }
        if (!available && !busy) Txt(tr(R.string.ui_0051), Type.label, color = Ink.Dim, maxLines = 3)
        if (busy) Txt(tr(R.string.ui_0052), Type.label, color = Ink.Dim)
        result?.let { Txt(it, Type.label, color = Ink.Dim, maxLines = 5) }
    }
    val kind = confirmation
    DialogCard(kind != null, { if (!busy) confirmation = null }, if (kind == "cache") tr(R.string.ui_0053) else tr(R.string.ui_0054)) {
        Txt(if (kind == "cache")
            tr(R.string.ui_0055)
        else tr(R.string.ui_0056), Type.body, maxLines = 16)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn(tr(R.string.ui_0057), { confirmation = null }, size = BtnSize.Small)
            Btn(tr(R.string.ui_0058), {
                if (!busy) {
                    busy = true
                    confirmation = null
                    result = null
                    // App scope survives closing this dialog or leaving Settings.
                    host.app.scope.launch {
                        try {
                            if (kind == "cache") {
                                com.spektra.latent.data.PhotoProxyStore.get(host.app).clearCache()
                                com.spektra.latent.data.PhotoLutCache.clearCache(host.app)
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    // Unlink completed swatches only; in-flight writers keep their directory.
                                    java.io.File(host.app.cacheDir, "stock-samples").listFiles()
                                        ?.filter { it.isFile && it.extension == "jpg" }?.forEach { java.nio.file.Files.deleteIfExists(it.toPath()) }
                                }
                                clearThumbnailMemory()
                                result = tr(R.string.ui_0059)
                            } else {
                                host.filin.clearConversations()
                                result = tr(R.string.ui_0060)
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { result = safe(e) }
                        finally { busy = false }
                    }
                }
            }, kind = BtnKind.Key, size = BtnSize.Small)
        }
    }
}

@Composable
private fun McpPanel(host: Integrations) {
    val context = LocalContext.current
    val enabled by host.mcpEnabled.collectAsStateWithLifecycle()
    val port by host.port.collectAsStateWithLifecycle()
    val error by host.networkError.collectAsStateWithLifecycle()
    var token by remember(port) { mutableStateOf<String?>(null) }
    Txt(when {
        !enabled -> tr(R.string.ui_0757)
        port != null -> tr(R.string.ui_0758, (port))
        error == null -> tr(R.string.ui_0026)
        else -> tr(R.string.ui_0759)
    }, Type.body)
    Txt(tr(R.string.ui_0760), Type.label, maxLines = 5)
    error?.let { Txt(it, Type.label, color = Ink.Rec) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (enabled && error != null) Btn(tr(R.string.ui_0033), host::startMcp, size = BtnSize.Small)
        if (port != null) Btn(if (token == null) tr(R.string.ui_0761) else tr(R.string.ui_0762), { token = if (token == null) host.token() else null }, size = BtnSize.Small)
    }
    token?.let { value ->
        Txt(value, Type.num, maxLines = 3)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn(tr(R.string.ui_0763), {
                val clip = ClipData.newPlainText("MCP bearer token", value)
                if (android.os.Build.VERSION.SDK_INT >= 33) clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(clip)
            }, size = BtnSize.Small)
            Btn(tr(R.string.ui_0764), { host.rotateMcpToken(); token = null }, size = BtnSize.Small)
        }
    }
    Txt("adb forward tcp:8765 tcp:8765", Type.numSmall)
}

@Composable
private fun ExtensionPanel(host: Integrations, scope: kotlinx.coroutines.CoroutineScope) {
    val context = LocalContext.current
    val plugins by host.plugins.collectAsStateWithLifecycle()
    var status by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            try { host.toast(tr(R.string.ui_0765), host.importExtension(context, uri)) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { host.toast(tr(R.string.ui_0766), safe(e)) }
        }
    }
    Txt(tr(R.string.ui_0767), Type.label, color = Ink.Dim, maxLines = 5)
    Btn(tr(R.string.ui_0768), { picker.launch("*/*") }, size = BtnSize.Small, kind = BtnKind.Key)
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        plugins.forEach { plugin ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Txt(tr(R.string.ui_0769, (plugin.plugin.info.name), (plugin.tools.size)), Type.body, Modifier.weight(1f))
                if (!plugin.bundled) Btn(tr(R.string.ui_0770), {
                    scope.launch { runCatching { host.removeExtension(plugin.plugin.info.id) }.onFailure { status = safe(it) } }
                }, size = BtnSize.Small)
            }
        }
    }
    status?.let { Txt(it, Type.label, color = Ink.Dim) }
}

private fun safe(error: Throwable): String = when (error) {
    is IllegalArgumentException, is IllegalStateException -> error.message?.take(300) ?: tr(R.string.ui_0771)
    else -> tr(R.string.ui_0772)
}

@Composable
internal fun Input(label: String, value: String, change: (String) -> Unit, hidden: Boolean = false, multiline: Boolean = false) {
    Txt(label, Type.label)
    BasicTextField(value = value, onValueChange = change, modifier = Modifier.fillMaxWidth().background(Ink.Well, RoundedCornerShape(9.dp))
        .padding(10.dp).semantics { contentDescription = label }, textStyle = Type.body, cursorBrush = SolidColor(Ink.Accent),
        singleLine = hidden || !multiline, maxLines = if (multiline) 3 else 1,
        keyboardOptions = KeyboardOptions(keyboardType = if (hidden) KeyboardType.Password else KeyboardType.Text),
        visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None)
}
