package com.spektra.latent.i18n

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.LocaleList
import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

enum class AppLanguage(val tag: String, val nativeName: String) {
    System("system", "跟随系统"), Simplified("zh-Hans", "简体中文"),
    Traditional("zh-Hant", "繁體中文"), English("en", "English");
}

/** Explicit script wins over region; all unsupported system languages use English. */
internal fun supportedLocale(locale: Locale): Locale = Locale.forLanguageTag(when {
    locale.language != "zh" -> "en"
    locale.script.equals("Hant", true) -> "zh-Hant"
    locale.script.equals("Hans", true) -> "zh-Hans"
    locale.country.uppercase(Locale.ROOT) in setOf("TW", "HK", "MO") -> "zh-Hant"
    else -> "zh-Hans"
})

object Languages {
    private var base: Context? = null
    var selected by mutableStateOf(AppLanguage.System)
        private set
    private var revision by mutableStateOf(0)
    @Volatile private var localized: Context? = null

    val initialized: Boolean get() = localized != null

    fun init(context: Context) {
        base = context.applicationContext
        selected = runCatching {
            AppLanguage.valueOf(context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
                .getString("language", AppLanguage.System.name)!!)
        }.getOrDefault(AppLanguage.System)
        refresh()
    }

    fun select(language: AppLanguage) {
        base?.getSharedPreferences("appearance", Context.MODE_PRIVATE)?.edit()?.putString("language", language.name)?.apply()
        selected = language
        refresh()
    }

    fun refresh() {
        val context = base ?: return
        val system = Resources.getSystem().configuration.locales.let { if (it.isEmpty) Locale.ENGLISH else it[0] }
        val locale = if (selected == AppLanguage.System) supportedLocale(system) else Locale.forLanguageTag(selected.tag)
        val config = Configuration(context.resources.configuration).apply { setLocales(LocaleList(locale)); setLayoutDirection(locale) }
        localized = context.createConfigurationContext(config)
        revision++
    }

    /** Reading the revision makes Compose callers observe both manual and system changes. */
    fun context(fallback: Context): Context { revision; return localized ?: fallback }

    internal fun texts(@ArrayRes id: Int): Array<String> {
        revision
        return checkNotNull(localized).resources.getStringArray(id)
    }

    fun text(@StringRes id: Int, vararg args: Any?): String {
        revision
        val context = checkNotNull(localized) { "Languages must be initialized before displaying app text" }
        return if (args.isEmpty()) context.getString(id) else context.getString(id, *args)
    }
}

fun tr(@StringRes id: Int, vararg args: Any?): String = Languages.text(id, *args)
