package com.spektra.latent.ui

import androidx.compose.runtime.Composable
import com.spektra.latent.R
import com.spektra.latent.i18n.localizedLabel
import com.spektra.latent.i18n.tr
import com.spektra.latent.model.StampContent

internal fun StampContent.label() = localizedLabel(when (this) {
    StampContent.Date -> "日期"
    StampContent.Parameters -> "参数"
    StampContent.Both -> "日期和参数"
})

@Composable
internal fun StampChoices(content: StampContent, note: String?, choose: (StampContent) -> Unit) {
    Ctl(tr(R.string.stamp_content), note = note) {
        Chips(StampContent.entries.map { Opt(it.name, it.label()) }, content.name,
            { choose(StampContent.valueOf(it)) }, wrap = true)
    }
}
