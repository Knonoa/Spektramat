package com.spektra.latent.plugin

/**
 * The version of this contract. A plugin names the one it was written against
 * in [PluginInfo.api]; a host refuses a plugin that needs a newer one, and
 * never removes or changes what an older plugin may already use.
 */
const val PLUGIN_API = 1

/** What a plugin may touch. Declared, shown to the person before it runs, and asked for again where it bites. */
enum class Capability(val label: String) {
    LIBRARY_READ("读取片库和照片"),
    LIBRARY_WRITE("修改或删除片库里的照片与项目"),
    PRINTS("下冲印单、改动冲印队列"),
    CAMERA("使用相机"),
    MONITOR("连接联机相机"),
    TABLE("改动观片台"),
    SETTINGS("读取或改动设置"),
    NETWORK("访问网络"),
    OVERLAY("在页面上方显示内容"),
}

/** Who a plugin is: its names, its version, and what it needs from the host. */
data class PluginInfo(
    /** Unique, lowercase: letters, digits and hyphens, at most 24 characters. The first part of every tool name it serves. */
    val id: String,
    /** What the person calls it. */
    val name: String,
    val version: String,
    val description: String = "",
    val author: String = "",
    /** The host contract it was written against. */
    val api: Int = PLUGIN_API,
    val capabilities: Set<Capability> = emptySet(),
) {
    init {
        require(ID.matches(id)) { "plugin id must be lowercase letters, digits and hyphens, at most 24 characters: $id" }
    }

    companion object {
        val ID = Regex("[a-z0-9][a-z0-9-]{0,23}")
    }
}

/**
 * One feature of the app: a place in the sidebar, what floats over the pages,
 * and what an agent can ask of it. The app's own features are plugins in the
 * same way as the ones that are loaded from an APK.
 *
 * The class needs a constructor without arguments: the host finds plugins by
 * name. Everything a plugin needs it is given in [start].
 */
interface SpektraPlugin {
    val info: PluginInfo

    /** Registers what the plugin contributes. Everything registered here lives until the plugin stops. */
    suspend fun start(scope: PluginScope)

    /** Lets go of what [start] took that is not a registration. Runs when the plugin is disabled or the app ends. */
    suspend fun stop() {}
}
