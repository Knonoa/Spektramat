package com.spektra.latent.i18n

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.spektra.latent.R
import com.spektra.latent.model.EdgeChoices
import com.spektra.latent.model.Format
import com.spektra.latent.model.Controls
import com.spektra.latent.ui.Opt
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppLanguageDeviceTest {
    @Test fun languageChangesExistingLabelsAndPersistsWithoutChangingUserNames() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Languages.init(context)
        val original = Languages.selected
        val existingChoice = EdgeChoices.faces.first { it.wire == "dots" }
        val existingControl = Controls.scene.first { it.id == "exposure" }
        val userRecipe = Opt("custom-recipe", "曝光")
        try {
            val labels = mapOf(AppLanguage.Simplified to listOf("设置", "点阵", "曝光", "半格"),
                AppLanguage.Traditional to listOf("設定", "點陣", "曝光", "半格"),
                AppLanguage.English to listOf("Settings", "Dot matrix", "Exposure", "Half-frame"))
            labels.forEach { (language, expected) ->
                Languages.select(language)
                assertEquals(expected[0], tr(R.string.ui_0658))
                assertEquals(expected[1], existingChoice.label)
                assertEquals(expected[2], existingControl.label)
                assertEquals(expected[3], Format.HALF.label)
                assertEquals("曝光", userRecipe.label)
                // Dynamic values that resemble app labels are data, not translation keys.
                assertTrue(tr(R.string.ui_0817, "设置").contains("设置"))
                assertFalse(tr(R.string.ui_0651, 28, 9).contains("%1\$s"))
                assertTrue(tr(R.string.ui_0907, "1.2%", "0.4%").contains("1.2%"))
                Languages.init(context)
                assertEquals(language, Languages.selected)
                assertEquals(expected[0], tr(R.string.ui_0658))
            }
            Languages.select(AppLanguage.System)
            val system = android.content.res.Resources.getSystem().configuration.locales[0]
            assertEquals(supportedLocale(system).toLanguageTag(), Languages.context(context).resources.configuration.locales[0].toLanguageTag())
        } finally { Languages.select(original) }
    }
}
