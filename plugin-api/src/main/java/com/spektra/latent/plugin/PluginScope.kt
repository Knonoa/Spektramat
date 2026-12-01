package com.spektra.latent.plugin

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

/**
 * What a plugin may do while it runs. The host hands one to [SpektraPlugin.start]
 * and keeps everything registered through it, so that stopping the plugin takes
 * all of it back at once.
 */
interface PluginScope {
    val info: PluginInfo

    /** The application context. */
    val context: Context

    /** Cancelled when the plugin stops: work started in it must not outlive the plugin. */
    val coroutineScope: CoroutineScope

    /** The host's services, by type: the library, the print desk, the light table, and the rest of the app. */
    val services: ServiceRegistry

    /** Where the person is, and how to ask them something. */
    val host: Host

    /** Preferences private to this plugin. */
    val prefs: SharedPreferences

    /** Puts a place in the sidebar. A page id is taken by one plugin only. */
    fun addPage(page: Page)

    /** Puts something over the pages: a bubble, a badge, a sign of what is going on elsewhere. */
    fun addOverlay(overlay: Overlay)

    /** Lets an agent call something this plugin can do. It is served over MCP as `<plugin id>__<name>`. */
    fun addTool(tool: PluginTool)

    /** Lets an agent read something this plugin keeps: a photograph, a setting, the state of a page. */
    fun addResource(resource: PluginResource)

    /** Offers a conversation an agent can start: what this plugin is good for, put in a few words. */
    fun addPrompt(prompt: PluginPrompt)

    /** Puts a section in the settings page. */
    fun addSettingsSection(section: SettingsSection)

    /** Runs when the plugin stops, after its pages, tools and the rest are gone. */
    fun onDispose(action: () -> Unit)
}

/** The host's services. A plugin asks for a type; what it gets is the app's own instance of it. */
interface ServiceRegistry {
    operator fun <T : Any> get(type: Class<T>): T?

    /** The service of that type, or an error saying the host does not have one. */
    fun <T : Any> need(type: Class<T>): T = get(type) ?: error("the host has no service ${type.name}")
}

inline fun <reified T : Any> ServiceRegistry.get(): T? = get(T::class.java)
inline fun <reified T : Any> ServiceRegistry.need(): T = need(T::class.java)

/**
 * What the person using the app can be asked for, and where they are. Plugins
 * talk to the person through the host, never by reaching into the shell.
 */
interface Host {
    /** The page the person is on: a page id, or null before the first one. */
    val place: StateFlow<String?>

    /** Shows a page: one of the ids the plugins have registered. */
    fun open(page: String)

    /** Leaves the page for where the person came from. True when there was somewhere to go back to. */
    fun back(): Boolean

    /** Says something for a moment, over whatever is on screen. */
    fun toast(text: String, detail: String? = null)

    /** The version of the installed app. */
    val version: String

    /**
     * Asks the person whether something may happen. The call waits for the
     * answer; when nobody can answer, or nobody does in time, it is a denial.
     */
    suspend fun confirm(request: ConfirmRequest): ConfirmDecision
}

/** What is put to the person before a plugin does something they would want a say in. */
data class ConfirmRequest(
    /** What is about to happen, in one line: "删除 3 张照片". */
    val title: String,
    /** Which ones, and what cannot be taken back. */
    val detail: String = "",
    /** The word on the button that lets it happen. */
    val confirmLabel: String = "允许",
    /** Whether to offer letting it go on without asking again in this conversation. */
    val allowAlways: Boolean = false,
)

enum class ConfirmDecision {
    /** This once. */
    ONCE,

    /** This once, and the rest of this conversation. */
    ALWAYS,

    /** Not at all: the person said no, or could not be asked. */
    DENIED,
}
