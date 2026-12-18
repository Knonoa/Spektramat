package com.spektra.latent.integration

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.spektra.latent.ui.LocalOverlays
import com.spektra.latent.ui.Overlays
import com.spektra.latent.plugin.PluginScope
import com.spektra.latent.plugin.Schema
import com.spektra.latent.plugin.ToolResult
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

/**
 * Only app-owned controls opt in. No Android accessibility service, window capture,
 * device coordinates or external app access. All lookups and callbacks run on main.
 */
internal class FilinActions {
    internal class Action(val label: String, val type: String) {
        // Only the action actually returned to the assistant may be dispatched.
        var ticket: Long? = null
        var context: String? = null
        var enabled = false
        var state: Any? = null
        var invoke: (String?) -> Unit = {}
    }
    private val actions = linkedSetOf<Action>()
    val size get() = actions.size
    var dock by mutableStateOf<PetDock?>(null)
    var proof: FilinProof? = null
    var back: (() -> Unit)? = null
    fun register(action: Action) { actions.add(action) }
    fun remove(action: Action) { actions.remove(action) }
    fun consume(id: Long, label: String, context: String): Action {
        val action = actions.firstOrNull { it.ticket == id }
        check(action != null && action.label == label && action.context == context) { "页面或控件已变化，请重新读取 app__controls。" }
        check(action.enabled) { "当前操作不可用，请检查选择和页面状态。" }
        action.ticket = null
        return action
    }
    fun describe(offset: Int, context: String) = obj("total" to actions.size, "offset" to offset,
        "controls" to JSONArray(actions.drop(offset).take(60).map {
            if (it.context != context || it.ticket == null) {
                it.ticket = nextControl.incrementAndGet()
                it.context = context
            }
            obj("id" to it.ticket, "label" to it.label, "type" to it.type, "enabled" to it.enabled, "state" to it.state)
        }))
}

private val nextControl = AtomicLong()
internal val LocalFilinActions = compositionLocalOf<FilinActions?> { null }

/** Stable only while this instance, its label and its owning surface are still present. */
@Composable
internal fun FilinControl(label: String, enabled: Boolean = true, type: String = "button", state: Any? = null,
                          target: Any? = null, invoke: (String?) -> Unit) {
    val board = LocalFilinActions.current ?: return
    if (label.isBlank()) return
    val action = remember(board, label, type, target) { FilinActions.Action(label, type) }
    DisposableEffect(board, action) {
        board.register(action)
        onDispose { board.remove(action) }
    }
    SideEffect {
        if (action.enabled != enabled || action.state != state) action.ticket = null
        action.invoke = invoke
        action.enabled = enabled
        action.state = state
    }
}

/** Keep programmatic back in the current page, just like the system Back gesture.
 * The assistant's chat remains visible while it navigates the app underneath. */
@Composable
internal fun FilinBackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    androidx.activity.compose.BackHandler(enabled, onBack)
    val board = LocalFilinActions.current ?: return
    val latest by rememberUpdatedState(onBack)
    if (enabled) DisposableEffect(board) {
        val back = { latest() }
        board.back = back
        onDispose { if (board.back === back) board.back = null }
    }
}

internal class PhotoSelection(val name: String, val ids: List<Long>, val reference: Long?,
                              val replace: ((List<Long>) -> Unit)?)

internal class FilinWindow(val name: String, val overlays: Overlays?) {
    var selection: PhotoSelection? = null
    val controls = FilinActions()
    var back: (() -> Unit)? = null
    val sheet get() = overlays?.sheets?.lastOrNull { it.visible }
    var page by mutableStateOf<FilinActions?>(null)
    val activeControls get() = sheet?.controls ?: page ?: controls
    fun dismiss(): Boolean {
        val close = sheet?.onDismiss ?: activeControls.back ?: back ?: return false
        close()
        return true
    }
}

internal class FilinWindows(val host: Integrations) {
    val layers = mutableStateListOf<FilinWindow>()
    val top get() = layers.lastOrNull()
    var foreground by mutableStateOf<@Composable () -> Unit>({})
    var closeChat: (() -> Boolean)? = null
    var configuring: Boolean = false
    var autoDock by mutableStateOf(false)
    private var draftSession: String? = null
    private var draft = mutableStateOf("")
    fun draftFor(session: String): MutableState<String> {
        if (draftSession != session) {
            draftSession = session
            draft = mutableStateOf("")
        }
        return draft
    }
}

internal val LocalFilinWindows = staticCompositionLocalOf<FilinWindows?> { null }
private val LocalFilinWindow = staticCompositionLocalOf<FilinWindow?> { null }

/** Reserve space in the active row, even while the user is chatting. Each surface
 * owns its own place, so a proof cannot move the pet on the sheet behind it. */
@Composable
internal fun FilinDock(size: Dp = 48.dp) {
    val board = LocalFilinActions.current ?: return
    if (LocalFilinWindows.current?.autoDock != true) return
    val slot = remember(board) { Any() }
    Spacer(Modifier.size(size).onGloballyPositioned {
        val centre = it.positionInRoot() + Offset(it.size.width / 2f, it.size.height / 2f)
        board.dock = PetDock(slot, centre, size.value)
    })
    DisposableEffect(board) {
        onDispose { if (board.dock?.owner === slot) board.dock = null }
    }
}

/** Subcompositions such as the tool tray may keep outgoing buttons until layout.
 * Switch registries as soon as navigation commits, including a rapid A → B → A.
 * Remembering only the photo ID in a button would reuse a disposed editor. */
@Composable
internal fun FilinPage(active: Boolean, vararg identity: Any?, content: @Composable () -> Unit) {
    val layer = LocalFilinWindow.current
    val controls = remember(layer, active, *identity) { if (active) FilinActions() else null }
    if (layer != null && controls != null) DisposableEffect(layer, controls) {
        layer.page = controls
        onDispose { if (layer.page === controls) layer.page = null }
    }
    CompositionLocalProvider(LocalFilinActions provides controls, content = content)
}

@Composable
internal fun BindPhotoSelection(name: String, ids: List<Long>, reference: Long? = null,
                                replace: ((List<Long>) -> Unit)? = null) {
    val layer = LocalFilinWindow.current ?: return
    val binding = remember { arrayOfNulls<PhotoSelection>(1) }
    SideEffect {
        val selection = PhotoSelection(name, ids, reference, replace)
        layer.selection = selection
        binding[0] = selection
    }
    DisposableEffect(layer) {
        onDispose { if (layer.selection === binding[0]) layer.selection = null }
    }
}

/** A Dialog is a separate Android window. Move the one companion and its approvals
 * to the front window, including proofs nested above a sync confirmation sheet. */
@Composable
internal fun FilinWindowContent(name: String, back: (() -> Unit)?, content: @Composable () -> Unit) {
    val windows = LocalFilinWindows.current
    if (windows == null) { content(); return }
    val overlays = LocalOverlays.current
    val layer = remember(windows, name, overlays) { FilinWindow(name, overlays) }
    SideEffect { layer.back = back }
    DisposableEffect(windows, layer) {
        windows.layers.add(layer)
        onDispose { windows.layers.remove(layer) }
    }
    Box(Modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalFilinWindow provides layer, LocalFilinActions provides layer.controls) { content() }
        if (windows.top === layer) {
            CompositionLocalProvider(LocalFilinActions provides null) { windows.foreground() }
        }
    }
}

internal fun Integrations.requireBaseWindow() {
    val layer = windows?.top ?: return
    check(layer.name == "activity" && layer.sheet == null && windows?.configuring != true) {
        "请先完成当前窗口的操作，或用 app__back 返回后再切换页面。"
    }
}

internal fun Integrations.surfaceState(): JSONObject {
    val layer = windows?.top
    val selection = layer?.selection
    val selected = selection?.ids.orEmpty()
    return obj("page" to place.value, "window" to layer?.name, "sheet" to layer?.sheet?.title,
        "dialog" to (layer?.sheet != null || layer != null && layer.name != "activity"),
        "navigation_open" to (shell?.navOpen == true), "details" to pageDetails?.invoke(),
        "selection" to selection?.name, "reference" to selection?.reference, "selected_count" to selected.size, "selected_ids" to JSONArray(selected.take(100)))
}

internal fun PluginScope.installUiTools(integrations: Integrations) {
    fun identity(): String = integrations.surfaceState().toString() +
        integrations.windows?.top?.selection?.ids.orEmpty().toString() + integrations.filin.session.value +
        integrations.newsroom?.state?.invoke()?.optString("draft").orEmpty() +
        integrations.windows?.top?.activeControls?.proof?.id.orEmpty()
    fun active(): FilinActions {
        check(integrations.visible && integrations.approval.value == null) { "请回到应用并完成当前确认。" }
        check(integrations.windows?.configuring != true) { "请先在手机上完成助手设置。" }
        check(integrations.shell?.navOpen != true) { "请先关闭导航栏。" }
        return checkNotNull(integrations.windows?.top) { "页面尚未准备好。" }.activeControls
    }
    tool("controls", "查看当前窗口可用操作、选中的照片和面板", Schema.obj(
        "offset" to Schema.integer("起点，每页最多 60 项", 0, 100000)), read = true, external = false,
        detail = "优先使用对应功能工具。补充查询当前最上层面板的按钮、开关、参数与输入框；每次切换界面后重新查询。") { call ->
        // A newly visible sheet registers its children on the next composition.
        // Wait briefly for that frame instead of reporting a falsely empty panel.
        if (active().size == 0) {
            for (attempt in 1..8) {
                kotlinx.coroutines.delay(32)
                if (active().size > 0) break
            }
        }
        val controls = active().describe(call.long("offset")?.toInt() ?: 0, identity())
        val latest = integrations.windows?.top?.overlays?.toasts?.lastOrNull { !it.leaving }
        val proof = if (integrations.providerStore.load().imageInput) active().proof?.describe() else null
        ToolResult.json(controls.put("surface", integrations.surfaceState()).put("notice", latest?.text?.take(160)).put("proof", proof))
    }
    tool("proof", "读取前台校样中的左右对比图", Schema.obj(
        "id" to Schema.string("刚才 app__controls 返回的 proof.id"), required = listOf("id")), external = false,
        detail = "仅当面板中已有追色、LUT、光谱拟合或单张校样对比时可用。返回小尺寸左右拼图，附两侧标签。") { call ->
        val proof = checkNotNull(active().proof?.takeIf { it.id == call.require("id") }) { "校样未就绪或已更新，请重新查询控件。" }
        val image = proof.render()
        check(active().proof === proof && integrations.providerStore.load().imageInput) { "校样已变化，请重新读取。" }
        image
    }
    tool("select_photos", "按顺序选择当前项目、同步或观片台的照片",
        Schema.obj("ids" to Schema.ids("当前列表中的照片 ID，空数组清空选择"), required = listOf("ids")),
        external = false) { c ->
        active()
        val layer = checkNotNull(integrations.windows?.top)
        val selection = checkNotNull(layer.selection) { "请先打开项目、同步选图或观片台选图。" }
        check(layer.sheet == null || selection.name == "table") { "请先返回选图。" }
        val array = c.array("ids")
        val ids = (0 until array.length()).map { array.getLong(it) }.distinct()
        checkNotNull(selection.replace) { "该界面不可更改选择。" }(ids)
        ToolResult.json(obj("selection" to selection.name, "selected_ids" to JSONArray(ids)))
    }
    tool("act", "操作应用当前面板的控件", Schema.obj(
        "id" to Schema.integer("当前 controls 返回的 ID", 1), "label" to Schema.string("原样填写控件标题"),
        "value" to Schema.string("toggle 填 true/false，number 填数值文本，text 填新文字；按钮不填"),
        required = listOf("id", "label")), confirm = true, external = false,
        detail = "仅在没有专用工具时使用。需手机确认。只触发一次界面操作，不表示后台任务已完成；随后重新读取状态。") { call ->
        val control = active().consume(call.requireLong("id"), call.require("label"), identity())
        val value = call.string("value")
        if (control.type in setOf("button", "choice", "icon")) require(value == null) { "按钮无需 value。" }
        control.invoke(value)
        ToolResult.json(obj("dispatched" to control.label, "verify" to "app__controls"))
    }
}
