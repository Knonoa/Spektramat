package com.spektra.latent.integration

import com.spektra.latent.i18n.localizedLabel

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.widget.TextView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.spektra.latent.agent.Provider
import com.spektra.latent.agent.ProviderConfig
import com.spektra.latent.ui.*
import io.noties.markwon.Markwon
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin

internal val thinkingLevels get() = listOf("auto" to "自动", "off" to "关闭", "low" to "低", "medium" to "中", "high" to "高", "max" to "最高").map { it.first to localizedLabel(it.second) }
internal fun thinkingLevels(provider: Provider) = thinkingLevels.filter { (id, _) -> when (provider) {
    Provider.Bailian -> id in setOf("auto", "off", "high")
    Provider.Zhipu, Provider.Ark -> id in setOf("auto", "low", "high", "max")
    else -> true
} }

@Composable
internal fun XiaofeiChat(host: Integrations, store: ProviderStore, configured: MutableState<ProviderConfig>, modifier: Modifier = Modifier,
    openProvider: () -> Unit, navigation: (() -> Unit)? = null, dismiss: (() -> Unit)? = null) {
    val progress by host.filin.view.collectAsStateWithLifecycle()
    val loaded by host.filin.loaded.collectAsStateWithLifecycle()
    val session by host.filin.session.collectAsStateWithLifecycle()
    val conversations by host.filin.conversations.collectAsStateWithLifecycle()
    val enabled by host.app.dsh.enabled.collectAsStateWithLifecycle()
    val engine by host.app.dsh.status.collectAsStateWithLifecycle()
    val pending by host.approval.collectAsStateWithLifecycle()
    val shell = LocalShell.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val windows = LocalFilinWindows.current
    // Reparenting the assistant into a dialog must not throw away unsent text.
    var draft by remember(session, windows) { windows?.draftFor(session) ?: mutableStateOf("") }
    val page by host.place.collectAsStateWithLifecycle()
    val suggestions = when (windows?.top?.name) {
        "newsroom" -> listOf(R.string.filin_news_copy, R.string.filin_news_pick, R.string.filin_news_preview)
        "sync", "batch_proof" -> listOf(R.string.filin_sync_check, R.string.filin_sync_stamp, R.string.filin_sync_compare)
        "motion_photo", "detail_proof" -> listOf(R.string.filin_help_here, R.string.ui_0086)
        else -> when (page) {
            "library" -> when (host.pageDetails?.invoke()?.optString("tab")) {
                "projects" -> if (windows?.top?.selection?.ids?.isNotEmpty() == true)
                    listOf(R.string.filin_color_style, R.string.filin_project_batch, R.string.filin_sync_check)
                else listOf(R.string.filin_project_picks, R.string.filin_project_batch, R.string.ui_0085)
                "album" -> listOf(R.string.filin_help_here, R.string.ui_0085)
                else -> if (host.currentPhoto?.invoke() != null)
                    listOf(R.string.ui_0086, R.string.filin_bench_color, R.string.filin_bench_version)
                else listOf(R.string.filin_help_here, R.string.ui_0085)
            }
            "camera" -> listOf(R.string.filin_camera_status, R.string.filin_help_here)
            "monitor" -> listOf(R.string.filin_monitor_status, R.string.filin_help_here)
            "table" -> listOf(R.string.filin_table_help, R.string.filin_help_here)
            "prints" -> listOf(R.string.ui_0087, R.string.filin_help_here)
            "settings", "updates" -> listOf(R.string.filin_help_here, R.string.ui_0087)
            else -> listOf(R.string.ui_0085, R.string.ui_0086, R.string.ui_0087)
        }
    }.map { tr(it) }
    var models by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var shortcuts by remember { mutableStateOf(false) }
    val config = configured.value
    val list = rememberLazyListState()
    val keyboardVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var messageHeight by remember { mutableIntStateOf(0) }
    val editable = loaded && !progress.running && progress.phase != FilinPhase.ResumeAvailable
    val title = conversations.firstOrNull { it.id == session }?.title ?: tr(R.string.ui_0069)
    // Opening history, showing a sheet, or leaving the app does not count as reading a reply.
    LaunchedEffect(session, progress.lines, progress.phase, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow {
                !history && !models && !shortcuts && !shell.navOpen && pending == null &&
                    list.layoutInfo.visibleItemsInfo.any { it.index == progress.lines.lastIndex }
            }.collect { visible -> if (visible) host.filin.markRead() }
        }
    }
    // The page owns bottom insets; the floating chat's dialog already consumes them.
    // safeDrawing includes the IME: adding its raw bottom padding after imePadding
    // reserves the keyboard twice and can squeeze the composer out of the viewport.
    BoxWithConstraints(modifier.then(if (navigation != null) Modifier.windowInsetsPadding(
        WindowInsets.ime.union(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))) else Modifier)) {
        val compact = maxHeight < 280.dp
        // A landscape IME can leave less than 150 dp for the entire page.
        // Reserve one line for the reply instead of spending it on padding.
        val tight = keyboardVisible && maxHeight < 190.dp
        // Keep the header still when the keyboard opens. In a wide phone
        // window use the top gap for text, not the status bar or touch targets.
        val lift = if (navigation != null && maxWidth >= 600.dp && LocalScale.current == Scale.Phone) 8.dp else 0.dp
        Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Ink.Bg3, Ink.Bg)))
            .padding(start = 12.dp + if (navigation != null) leftInset() else 0.dp,
                end = 12.dp + if (navigation != null) rightInset() else 0.dp,
                top = (if (navigation != null) topInset() - lift else GAP + 64.dp) - if (tight) 12.dp else if (compact) 10.dp else 0.dp,
                bottom = if (tight) 0.dp else 8.dp)) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth().clipToBounds().onSizeChanged { messageHeight = it.height }, state = list, verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 20.dp),
                contentPadding = PaddingValues(top = if (compact) 0.dp else 22.dp, bottom = if (compact) 0.dp else 12.dp)) {
                if (progress.lines.isEmpty() && !progress.running && !compact && draft.isBlank()) item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Txt(tr(R.string.filin_ideas), Type.label, color = Ink.Dim)
                        suggestions.forEach { text ->
                            Btn(text, { draft = text }, size = BtnSize.Small)
                        }
                        if (enabled && config.key.isBlank()) {
                            Btn(tr(R.string.filin_connect), openProvider, kind = BtnKind.Key, size = BtnSize.Small)
                        }
                    }
                }
                items(progress.lines) { line ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (line.mine) Arrangement.End else Arrangement.Start) {
                        Column(Modifier.fillMaxWidth(if (line.mine) .88f else 1f)
                            .background(if (line.mine) Ink.CardHi else Color.Transparent, RoundedCornerShape(20.dp))
                            .padding(if (line.mine) 14.dp else if (tight) 0.dp else 4.dp)) {
                            if (line.mine) SelectionContainer { Txt(line.text, Type.body, maxLines = Int.MAX_VALUE) }
                            else MarkdownMessage(line.text)
                        }
                    }
                }
                if (progress.detail.isNotBlank() && (progress.running || progress.phase in setOf(FilinPhase.Failed, FilinPhase.Interrupted, FilinPhase.ResumeAvailable))) item {
                    Txt(progress.detail, Type.label, color = Ink.Dim, maxLines = 5)
                }
                if (progress.steps.isNotEmpty()) item {
                    var details by remember(session) { mutableStateOf(false) }
                    Btn(tr(R.string.ui_0070, (progress.steps.size), (if (details) "⌃" else "⌄")), { details = !details }, size = BtnSize.Small)
                    if (details) progress.steps.forEach { Txt(tr(R.string.ui_0071, (it.index), (it.title), (if (it.success == true) tr(R.string.ui_0072) else if (it.success == false) tr(R.string.ui_0073) else tr(R.string.ui_0074))),
                        Type.label, Modifier.padding(top = 8.dp), maxLines = 3) }
                }
            }
            LaunchedEffect(session, progress.lines.size, progress.lines.lastOrNull()?.text, keyboardVisible, messageHeight) {
                if (list.layoutInfo.totalItemsCount > 0) list.scrollToItem(list.layoutInfo.totalItemsCount - 1)
            }
            if (!enabled && !compact) Btn(tr(R.string.ui_0075), { host.setAgentEnabled(true) }, kind = BtnKind.Key, size = BtnSize.Small)
            else if (enabled && engine.phase != DshPhase.Ready && !progress.running && !compact) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Txt(engine.detail, Type.label, Modifier.weight(1f), color = Ink.Dim, maxLines = 2)
                if (engine.phase == DshPhase.Failed) Btn(tr(R.string.ui_0033), host.app.dsh::warm, size = BtnSize.Small)
            }
            if (progress.phase == FilinPhase.ResumeAvailable) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn(tr(R.string.ui_0076), host.filin::resume, kind = BtnKind.Key, size = BtnSize.Small, enabled = engine.phase == DshPhase.Ready)
                Btn(tr(R.string.ui_0077), host.filin::stop, size = BtnSize.Small)
            }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Ink.CardHi)
                .border(1.dp, Ink.Line, RoundedCornerShape(28.dp)).padding(horizontal = 5.dp, vertical = if (tight) 6.dp else 5.dp), verticalAlignment = Alignment.Bottom) {
                ChatIcon(Glyph.Plus, tr(R.string.ui_0078), { shortcuts = true }, compact = compact)
                val placeholder = when {
                    !enabled -> tr(R.string.ui_0079)
                    config.key.isBlank() -> tr(R.string.ui_0080)
                    engine.phase != DshPhase.Ready -> tr(R.string.ui_0081)
                    else -> tr(R.string.ui_0082)
                }
                BasicTextField(draft, { draft = it.take(4000) }, Modifier.weight(1f).heightIn(min = if (compact) 36.dp else 46.dp, max = if (compact) 36.dp else 130.dp)
                    .padding(horizontal = 9.dp, vertical = if (compact) 8.dp else 13.dp).semantics { contentDescription = tr(R.string.ui_0082) },
                    textStyle = Type.body.copy(color = Ink.Text), cursorBrush = SolidColor(Ink.Accent), maxLines = if (compact) 1 else 5,
                    decorationBox = { inner -> Box { if (draft.isEmpty()) Txt(placeholder, Type.body, color = Ink.Faint, maxLines = if (compact) 1 else 2); inner() } })
                if (progress.running) ChatIcon(Glyph.Stop, tr(R.string.ui_0083), host.filin::stop, enabled = progress.phase != FilinPhase.Stopping, accent = true, compact = compact)
                else ChatIcon(Glyph.Send, tr(R.string.ui_0084), { if (host.filin.submit(config, draft.trim())) draft = "" }, accent = true,
                    enabled = editable && enabled && engine.phase == DshPhase.Ready && config.key.isNotBlank() && draft.isNotBlank(), compact = compact)
            }
        }
        ChatTopBar(title, config.model, progress.running,
            progress.phase == FilinPhase.ApprovalNeeded, editable, navigation != null, Modifier.offset(y = -lift),
            openHistory = { history = true }, openModels = { models = true }, dismiss = dismiss)
        if (history) {
            BackHandler { history = false }
            Box(Modifier.fillMaxSize().background(Ink.Scrim).clickable { history = false })
            ConversationDrawer(host, conversations, session, editable, engine.detail, navigation,
                openProvider = { history = false; openProvider() }, close = { history = false })
        }
    }
    ModelPicker(models, { models = false }, store, configured, openProvider)
    Sheet(shortcuts, { shortcuts = false }, title = tr(R.string.ui_0078)) {
        suggestions.forEach { text ->
            Btn(text, { draft = text; shortcuts = false }, Modifier.fillMaxWidth().padding(bottom = 8.dp), size = BtnSize.Small)
        }
    }
}

/** The page shares the app's navigation capsule; the floating chat keeps just its two selectors. */
@Composable
private fun ChatTopBar(title: String, model: String, running: Boolean, awaitingApproval: Boolean,
    editable: Boolean, fullPage: Boolean, modifier: Modifier, openHistory: () -> Unit, openModels: () -> Unit, dismiss: (() -> Unit)?) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val available = (maxWidth - GAP * 2 - (if (fullPage) leftInset() + rightInset() else if (dismiss != null) 50.dp else 0.dp)).coerceAtLeast(0.dp)
        val modelCapsuleWidth = ((available - 8.dp) * .48f).coerceAtMost(280.dp)
        val modelWidth = (modelCapsuleWidth - 10.dp).coerceAtLeast(0.dp)
        val titleWidth = (available - modelCapsuleWidth - 8.dp - (if (fullPage) 57.dp else 12.dp)).coerceAtLeast(0.dp).coerceAtMost(320.dp)
        val conversation: @Composable () -> Unit = {
            Row(Modifier.width(titleWidth).height(44.dp).clip(RoundedCornerShape(22.dp))
                .background(Ink.Well).clickable(onClick = openHistory)
                .semantics { contentDescription = tr(R.string.ui_0088) }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                    Txt(title, Type.label, color = Ink.GlassText, maxLines = 1)
                    if (running) Txt(if (awaitingApproval) tr(R.string.ui_0089) else tr(R.string.ui_0090), Type.micro, color = Ink.Accent)
                }
                Icon(Glyph.Down, size = 14.dp, tint = Ink.GlassDim)
            }
        }
        val modelSelector: @Composable () -> Unit = {
            Row(Modifier.width(modelWidth).height(44.dp).clip(RoundedCornerShape(22.dp))
                .clickable(enabled = editable, onClick = openModels)
                .semantics { contentDescription = tr(R.string.ui_0091) }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Txt(model.ifBlank { tr(R.string.ui_0091) }, Type.label, Modifier.weight(1f), color = if (editable) Ink.GlassText else Ink.GlassDim, maxLines = 1)
                Icon(Glyph.Down, size = 16.dp, tint = Ink.GlassDim)
            }
        }
        if (fullPage) TopBar(tabs = conversation, actions = { modelSelector() })
        else Row(Modifier.fillMaxWidth().padding(horizontal = GAP, vertical = GAP),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.glass(27.dp, shadow = false).height(54.dp).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) { conversation() }
            Box(Modifier.glass(27.dp, shadow = false).height(54.dp).padding(horizontal = 5.dp), contentAlignment = Alignment.Center) { modelSelector() }
            if (dismiss != null) IconButton(Glyph.Close, tr(R.string.ui_0216), dismiss, size = 44.dp)
        }
    }
}

@Composable
private fun ChatIcon(glyph: Glyph, label: String, action: () -> Unit, enabled: Boolean = true, accent: Boolean = false, compact: Boolean = false) {
    IconButton(glyph, label, action, Modifier.background(if (accent) Ink.AccentSoft else Ink.CardHi, CircleShape),
        enabled = enabled, tint = if (accent) Ink.Accent else Ink.Text, size = if (compact) 36.dp else 46.dp)
}

@Composable
private fun ConversationDrawer(host: Integrations, conversations: List<FilinConversation>, current: String, editable: Boolean,
    engine: String, navigation: (() -> Unit)?, openProvider: () -> Unit, close: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(tr(R.string.ui_0092)) }
    val filtered = conversations.filter { item -> item.title.contains(query, ignoreCase = true) && when (filter) {
        tr(R.string.ui_0090) -> item.phase in setOf(FilinPhase.Starting, FilinPhase.Thinking, FilinPhase.RunningTool, FilinPhase.ForegroundNeeded, FilinPhase.Stopping)
        tr(R.string.ui_0093) -> item.phase in setOf(FilinPhase.ApprovalNeeded, FilinPhase.ResumeAvailable)
        tr(R.string.ui_0094) -> item.unread
        else -> true
    } }
    Column(Modifier.fillMaxHeight().fillMaxWidth(.9f).widthIn(max = 380.dp).clip(RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp))
        .background(Ink.Bg3).clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null) {}
        .padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Txt(tr(R.string.ui_0014), Type.title, Modifier.weight(1f))
            Btn(tr(R.string.ui_0069), { host.filin.resetConversation(); close() }, size = BtnSize.Small, kind = BtnKind.Key, enabled = editable)
        }
        BasicTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
            .background(Ink.CardHi).padding(14.dp).semantics { contentDescription = tr(R.string.ui_0095) },
            textStyle = Type.body.copy(color = Ink.Text), cursorBrush = SolidColor(Ink.Accent), singleLine = true,
            decorationBox = { inner -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Glyph.Loupe, tint = Ink.Dim); Box { if (query.isEmpty()) Txt(tr(R.string.ui_0095), Type.body, color = Ink.Faint); inner() }
            } })
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(tr(R.string.ui_0092), tr(R.string.ui_0090), tr(R.string.ui_0093), tr(R.string.ui_0094)).forEach { label ->
                Btn(label, { filter = label }, size = BtnSize.Small, kind = if (filter == label) BtnKind.Key else BtnKind.Line)
            }
        }
        if (!editable) Txt(tr(R.string.ui_0096), Type.label, color = Ink.Dim, maxLines = 2)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (filtered.isEmpty()) item { Txt(tr(R.string.ui_0097), Type.label, color = Ink.Dim) }
            items(filtered, key = { it.id }) { item ->
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(if (item.id == current) Ink.AccentSoft else Color.Transparent)
                    .clickable(enabled = editable || item.id == current) { host.filin.selectConversation(item.id); close() }.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Txt(item.title, Type.body, Modifier.weight(1f), maxLines = 2)
                    if (item.unread) Box(Modifier.padding(start = 8.dp).size(6.dp).background(Ink.Accent, CircleShape))
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f)) { Txt(tr(R.string.ui_0098), Type.label); Txt(engine, Type.micro, color = Ink.Dim, maxLines = 2) }
            if (navigation != null) ChatIcon(Glyph.Lab, tr(R.string.ui_0099), { close(); navigation() })
            ChatIcon(Glyph.Settings, tr(R.string.ui_0021), openProvider, enabled = editable)
        }
    }
}

@Composable
private fun ModelPicker(visible: Boolean, close: () -> Unit, store: ProviderStore, configured: MutableState<ProviderConfig>, openProvider: () -> Unit) {
    var picked by remember(visible) { mutableStateOf(configured.value) }
    var modelId by remember(visible, picked.provider, picked.base) { mutableStateOf(picked.model) }
    val profiles = remember(visible, configured.value) { (listOf(configured.value) + store.profiles()).distinctBy { it.provider to it.base } }
    var error by remember(visible) { mutableStateOf<String?>(null) }
    fun save(next: ProviderConfig, dismiss: Boolean) {
        runCatching { if (next.key.isNotBlank()) store.save(next); configured.value = next; picked = next }
            .onSuccess { if (dismiss) close() }.onFailure { error = tr(R.string.ui_0100) }
    }
    Sheet(visible, close, title = tr(R.string.ui_0091), foot = {
        Btn(tr(R.string.ui_0101), { close(); openProvider() }, Modifier.weight(1f), size = BtnSize.Small)
        Btn(tr(R.string.ui_0102), { save(picked.copy(model = modelId.trim()), true) }, Modifier.weight(1f), BtnKind.Key,
            size = BtnSize.Small, enabled = modelId.isNotBlank())
    }) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            profiles.forEach { profile ->
                Btn(com.spektra.latent.i18n.localizedLabel(profile.provider.title) + if (profile.provider == Provider.Custom) " · ${runCatching { java.net.URI(profile.base).host }.getOrNull().orEmpty()}" else "",
                    { picked = profile; modelId = profile.model }, size = BtnSize.Small,
                    kind = if (picked.provider == profile.provider && picked.base == profile.base) BtnKind.Key else BtnKind.Line)
            }
        }
        val names = (listOf(picked.model).filter { it.isNotBlank() } + store.models(picked)).distinct()
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp)) {
        items(names.chunked(2)) { pair ->
            Row(Modifier.padding(top = 10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEach { name ->
                    val selected = modelId == name
                    Row(Modifier.weight(1f).heightIn(min = 76.dp).clip(RoundedCornerShape(20.dp))
                        .background(if (selected) Ink.AccentSoft else Ink.CardHi)
                        .border(1.dp, if (selected) Ink.Accent else Ink.Line, RoundedCornerShape(20.dp))
                        .clickable { modelId = name; save(picked.copy(model = name), false) }.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Txt(name, Type.body, Modifier.weight(1f), maxLines = 3)
                        if (selected) Icon(Glyph.Check, tint = Ink.Accent, size = 18.dp)
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        }
        if (names.isEmpty()) Txt(tr(R.string.ui_0103), Type.label,
            Modifier.padding(vertical = 12.dp), color = Ink.Dim, maxLines = 3)
        Column(Modifier.padding(top = 14.dp)) { Input(tr(R.string.ui_0104), modelId, { modelId = it.take(160) }) }
        Txt(tr(R.string.ui_0105), Type.label, Modifier.padding(top = 16.dp, bottom = 8.dp), color = Ink.Dim)
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Ink.CardHi).padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            thinkingLevels(picked.provider).forEach { (id, label) ->
                Box(Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(20.dp))
                    .background(if (picked.reasoning == id) Ink.AccentSoft else Color.Transparent)
                    .clickable { save(picked.copy(model = modelId.trim().ifBlank { picked.model }, reasoning = id), false) },
                    contentAlignment = Alignment.Center) {
                    Txt(label, Type.label, color = if (picked.reasoning == id) Ink.Accent else Ink.Text)
                }
            }
        }
        error?.let { Txt(it, Type.label, color = Ink.Rec, maxLines = 3) }
    }
}

@Composable
internal fun MarkdownMessage(text: String) {
    val context = LocalContext.current
    val renderer = remember(context) { Markwon.builder(context).usePlugin(TablePlugin.create(context)).usePlugin(StrikethroughPlugin.create()).build() }
    val color = Ink.Text.toArgb()
    AndroidView(factory = { TextView(it).apply { textSize = 15f; includeFontPadding = false; setTextIsSelectable(true); setLineSpacing(0f, 1.3f) } },
        modifier = Modifier.fillMaxWidth(), update = { it.setTextColor(color); renderer.setMarkdown(it, text) })
}
