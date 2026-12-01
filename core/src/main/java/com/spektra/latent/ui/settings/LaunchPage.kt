package com.spektra.latent.ui.settings

import com.spektra.latent.i18n.localizedLabel

import android.content.Context

internal enum class LaunchPage(label: String) {
    Workbench("工作台"), Camera("相机"), Agent("智能体");
    private val sourceLabel = label
    val label: String get() = localizedLabel(sourceLabel)


    fun save(context: Context) {
        context.getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().putString(KEY, name).apply()
    }

    companion object {
        private const val KEY = "launchPage"

        fun saved(context: Context): LaunchPage {
            val value = context.getSharedPreferences("appearance", Context.MODE_PRIVATE).getString(KEY, null)
            return entries.firstOrNull { it.name == value } ?: Workbench
        }
    }
}
