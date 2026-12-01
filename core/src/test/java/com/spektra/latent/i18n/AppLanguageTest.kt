package com.spektra.latent.i18n

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

class AppLanguageTest {
    @Test fun chineseScriptsOverrideRegionsAndOtherLanguagesUseEnglish() {
        mapOf("zh" to "zh-Hans", "zh-CN" to "zh-Hans", "zh-SG" to "zh-Hans",
            "zh-TW" to "zh-Hant", "zh-HK" to "zh-Hant", "zh-MO" to "zh-Hant",
            "zh-Hans-TW" to "zh-Hans", "zh-Hant-CN" to "zh-Hant",
            "en-US" to "en", "fr-FR" to "en", "ja-JP" to "en", "ar" to "en", "" to "en")
            .forEach { (system, expected) -> assertEquals(system, expected, supportedLocale(Locale.forLanguageTag(system)).toLanguageTag()) }
    }
}
