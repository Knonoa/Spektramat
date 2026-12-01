package com.spektra.latent.integration

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.spektra.latent.plugin.*
import com.spektra.latent.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val PREF = "declarative-extensions-v1"
private const val MAX_BYTES = 24_576
private const val MAX_PLUGINS = 16

/** The manifest exposes either host aliases or tools implemented in a separate Android app. */
private data class Extension(val info: PluginInfo, val title: String, val body: String, val manifest: JSONObject,
    val actions: List<Action>, val service: ExtensionService?) {
    data class Action(val name: String, val label: String, val target: String?, val schema: JSONObject, val detail: String)
    fun plugin(host: Integrations, invoke: (String, String, String) -> Unit) = object : SpektraPlugin {
        override val info = this@Extension.info
        override suspend fun start(scope: PluginScope) = with(scope) {
            addPage(Page("extension-${info.id}", title, null) {
                val scale = LocalScale.current
                // a page of words and buttons: on a window with more room than the column, it stands in the middle
                ColumnPage {
                    Column(
                        middleColumn().verticalScroll(rememberScrollState())
                            .padding(start = scale.page, end = scale.page, top = topInset(), bottom = scale.foot + bottomInset()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Txt(title, Type.title)
                        Txt(body, Type.body, color = Ink.Dim, maxLines = 6)
                        actions.forEach { action ->
                            if (service != null) ExtensionActionForm(host, info.id, action)
                            else if (action.target in setOf("app__pages", "library__projects", "prints__queue", "settings__get")) {
                                Btn(action.label, { invoke(info.id, action.name, action.label) })
                            }
                        }
                    }
                }
                TopBar(title = title)
            })
            tool("info", tr(R.string.ui_0975), read = true) { ToolResult.json(obj("name" to title, "description" to body, "version" to info.version, "android_package" to service?.component?.packageName)) }
            actions.forEach { a ->
                if (service != null) {
                    tool(a.name, "$title：${a.label}", a.schema, confirm = true, detail = a.detail) { call ->
                        service.call(a.name, call.arguments)
                    }
                } else {
                    val target = checkNotNull(a.target)
                    val original = host.tools().first { it.name == target }.tool
                    tool(a.name, a.label, original.inputSchema, read = true,
                        external = original.external, detail = "${a.label}：${original.description}") { call ->
                        host.server.callTool(target, call.arguments, call.caller)
                    }
                }
            }
        }
    }
}

// What a JSON manifest may wrap as its own read-only tool: names and numbers, never a picture or a path
private val allowed = setOf("app__pages", "library__projects", "library__photos", "library__photo", "library__prints",
    "library__import_status", "darkroom__catalog", "darkroom__look", "recipes__list", "prints__queue", "tether__status",
    "settings__get", "updates__status")
private fun parse(host: Integrations, context: Context, raw: String): Extension {
    require(raw.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { tr(R.string.ui_0976) }
    val json = JSONObject(raw)
    require(json.getInt("api") == PLUGIN_API) { tr(R.string.ui_0977) }
    val id = json.getString("id")
    require(id.startsWith("ext-") && PluginInfo.ID.matches(id)) { tr(R.string.ui_0978) }
    fun text(object_: JSONObject, key: String, limit: Int) = object_.getString(key).trim().also {
        require(it.isNotBlank() && it.length <= limit) { tr(R.string.ui_0979, (key)) }
    }
    val title = text(json, "name", 40)
    val body = text(json, "description", 500)
    val service = if (json.has("service")) json.getJSONObject("service").let { config ->
        val pkg = text(config, "package", 160)
        val cls = text(config, "class", 220)
        val sha = text(config, "sha256", 64).lowercase()
        require(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+").matches(pkg) &&
            cls.startsWith("$pkg.") && Regex("[A-Za-z0-9_.$]+").matches(cls) && Regex("[a-f0-9]{64}").matches(sha)) {
            tr(R.string.ui_0980)
        }
        ExtensionService(context.applicationContext, ComponentName(pkg, cls), sha)
    } else null
    val actions = if (json.has("actions")) json.getJSONArray("actions") else JSONArray()
    require(service == null || actions.length() > 0) { tr(R.string.ui_0981) }
    require(actions.length() <= 12) { tr(R.string.ui_0982) }
    val values = List(actions.length()) { i ->
        val a = actions.getJSONObject(i)
        val name = text(a, "name", 36)
        require(PluginTool.NAME.matches(name) && name != "info") { tr(R.string.ui_0983, (name)) }
        val label = text(a, "label", 48)
        if (service == null) {
            val target = text(a, "target", 64)
            require(target in allowed && host.tools().any { it.name == target && it.tool.readOnly }) { tr(R.string.ui_0984, (target)) }
            Extension.Action(name, label, target, Schema.obj(), label)
        } else {
            val inputs = if (a.has("inputs")) a.getJSONObject("inputs") else JSONObject()
            require(inputs.length() <= 16) { tr(R.string.ui_0985) }
            val properties = inputs.keys().asSequence().map { key ->
                require(Regex("[a-z][a-z0-9_]{0,31}").matches(key)) { tr(R.string.ui_0986, (key)) }
                val type = inputs.getString(key)
                require(type in setOf("string", "integer", "number", "boolean")) { tr(R.string.ui_0987, (type)) }
                key to obj("type" to type)
            }.toList()
            val required = if (a.has("required")) a.getJSONArray("required") else JSONArray()
            val names = List(required.length()) { required.getString(it) }
            require(names.distinct() == names && names.all(inputs::has)) { tr(R.string.ui_0988) }
            Extension.Action(name, label, null, Schema.obj(*properties.toTypedArray(), required = names), text(a, "description", 300))
        }
    }
    require(values.map { it.name }.distinct().size == values.size) { tr(R.string.ui_0989) }
    return Extension(PluginInfo(id, title, text(json, "version", 32), body), title, body, json, values, service)
}

@Composable
private fun ExtensionActionForm(host: Integrations, pluginId: String, action: Extension.Action) {
    var expanded by remember(action.name) { mutableStateOf(false) }
    val values = remember(action.name) { mutableStateMapOf<String, String>() }
    val fields = action.schema.getJSONObject("properties")
    val names = remember(action) { fields.keys().asSequence().toList() }
    Btn(action.label, { expanded = !expanded }, size = BtnSize.Small)
    if (expanded) {
        Txt(action.detail, Type.label, color = Ink.Dim, maxLines = 5)
        names.forEach { name ->
            val type = fields.getJSONObject(name).getString("type")
            Input("$name ($type)", values[name].orEmpty(), { values[name] = it })
        }
        Btn(tr(R.string.ui_0990), {
            val args = JSONObject()
            try {
                for (name in names) {
                    val input = values[name].orEmpty().trim()
                    if (input.isEmpty()) continue
                    val value: Any = when (fields.getJSONObject(name).getString("type")) {
                        "integer" -> input.toLongOrNull() ?: error(name)
                        "number" -> input.toDoubleOrNull()?.takeIf { it.isFinite() } ?: error(name)
                        "boolean" -> input.toBooleanStrictOrNull() ?: error(name)
                        else -> input
                    }
                    args.put(name, value)
                }
                val required = action.schema.optJSONArray("required") ?: JSONArray()
                for (i in 0 until required.length()) require(args.has(required.getString(i))) { required.getString(i) }
                host.runExtensionTool("${pluginId}__${action.name}", action.label, args)
            } catch (e: Exception) { host.toast(tr(R.string.ui_0991), e.message) }
        }, size = BtnSize.Small, kind = BtnKind.Key)
    }
}

private fun installable(host: Integrations, source: Extension): SpektraPlugin = source.plugin(host) { _, action, label ->
    val target = source.actions.first { it.name == action }.target
    val page = when (target) {
        "library__projects" -> "library"; "prints__queue" -> "prints"; "settings__get" -> "settings"; else -> null
    }
    if (page != null) host.open(page) else host.toast(label, tr(R.string.ui_0992))
}

internal suspend fun Integrations.restoreExtensions(context: Context) {
    val entries = runCatching { JSONArray(prefs.getString(PREF, "[]")) }.getOrElse { JSONArray() }
    repeat(minOf(entries.length(), MAX_PLUGINS)) { i ->
        try { install(installable(this, parse(this, context, entries.getJSONObject(i).toString())), bundled = false) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { /* An invalid manifest must not stop the built-in app. */ }
    }
}

internal suspend fun Integrations.importExtension(context: Context, uri: Uri): String {
    require(plugins.value.count { !it.bundled } < MAX_PLUGINS) { tr(R.string.ui_0993, (MAX_PLUGINS)) }
    val raw = withContext(Dispatchers.IO) {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(4096)
            val data = java.io.ByteArrayOutputStream()
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                require(data.size() + n <= MAX_BYTES) { tr(R.string.ui_0976) }
                data.write(buffer, 0, n)
            }
            data.toByteArray().toString(Charsets.UTF_8)
        } ?: error(tr(R.string.ui_0994))
    }
    val source = parse(this, context, raw)
    source.service?.let { withContext(Dispatchers.IO) { it.verify() } }
    val identity = source.service?.let { tr(R.string.ui_0995, (it.component.packageName), (it.sha256)) }.orEmpty()
    val outcome = confirm(ConfirmRequest(tr(R.string.ui_0996, (source.title)), tr(R.string.ui_0997, (source.body), (identity), (source.actions.joinToString { it.target ?: it.name }.ifBlank { tr(R.string.ui_1083) })), tr(R.string.ui_0998)))
    check(outcome != ConfirmDecision.DENIED) { tr(R.string.ui_0999) }
    install(installable(this, source), bundled = false)
    val entries = JSONArray(prefs.getString(PREF, "[]"))
    prefs.edit().putString(PREF, entries.put(source.manifest).toString()).apply()
    return source.title
}

internal suspend fun Integrations.removeExtension(id: String) {
    uninstall(id)
    val entries = JSONArray(prefs.getString(PREF, "[]"))
    val next = JSONArray()
    repeat(entries.length()) { val entry = entries.optJSONObject(it); if (entry != null && entry.optString("id") != id) next.put(entry) }
    prefs.edit().putString(PREF, next.toString()).apply()
}
