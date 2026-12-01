package com.spektra.latent.plugin

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp

/** Something a plugin keeps that an agent can read: a photograph, a setting, the state of a page. Served over MCP under its URI. */
class PluginResource(
    /** Unique in the app: `spektra://<plugin id>/...`. */
    val uri: String,
    val name: String,
    val description: String = "",
    val mimeType: String?,
    /** What the resource holds: text, or bytes. */
    val read: suspend (caller: Caller) -> ResourceContents,
)

sealed class ResourceContents {
    class Text(val text: String, val mimeType: String?) : ResourceContents()
    class Bytes(val data: ByteArray, val mimeType: String) : ResourceContents()
}

/** A conversation an agent can start: a few words on what to do, with room for what the person wants. */
class PluginPrompt(
    /** Unique in its plugin. */
    val name: String,
    val description: String = "",
    val arguments: List<PromptArgument> = emptyList(),
    val render: (arguments: Map<String, String>) -> List<PromptMessage>,
)

class PromptArgument(val name: String, val description: String = "", val required: Boolean = false)

class PromptMessage(val role: PromptRole, val text: String)

enum class PromptRole { USER, ASSISTANT }

// ------------------------------------------------------------------ what appears in the app

/**
 * A place in the sidebar and what it shows.
 *
 * @param order where it stands: lower comes first
 * @param home the app opens on it (the last page marked so wins when a plugin is added later)
 * @param bottom it and what follows it are kept at the bottom of the sidebar
 * @param live its ground moves by itself, as a viewfinder does: the glass over it stays live
 * @param themed its ground is the theme's page colour; the chrome follows the theme again when the person comes here
 * @param badge a reading at the right of its line, null for none; read again whenever the page is shown or the library changes
 */
class Page(
    val id: String,
    val title: String,
    val icon: (@Composable (tint: Color, size: Dp) -> Unit)?,
    val order: Int = 100,
    val home: Boolean = false,
    val bottom: Boolean = false,
    val live: Boolean = false,
    val themed: Boolean = true,
    val badge: (suspend () -> String?)? = null,
    val content: @Composable () -> Unit,
)

/** How high something floats. */
enum class OverlayLayer {
    /** Over the pages, under the sidebar and the sheets. */
    ABOVE_PAGES,

    /** Over everything. */
    ABOVE_ALL,
}

/** Something drawn over the pages: a bubble, a badge, a sign of what is going on elsewhere. */
class Overlay(
    /** Unique in the app. */
    val id: String,
    val layer: OverlayLayer = OverlayLayer.ABOVE_PAGES,
    val order: Int = 0,
    val content: @Composable () -> Unit,
)

/** A part of the settings page. */
class SettingsSection(
    /** Unique in the app. */
    val id: String,
    val order: Int = 100,
    val content: @Composable () -> Unit,
)
