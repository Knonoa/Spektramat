package com.spektra.latent.ui.settings

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.spektra.latent.AppInfo
import com.spektra.latent.ui.*
import com.spektra.latent.update.UpdateManager

@Composable
internal fun UpdateScreen(updates: UpdateManager) {
    val state by updates.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scale = LocalScale.current
    LaunchedEffect(Unit) { updates.dismissReminder(); updates.check() }
    GlassPage(
        behind = {
            Box(Modifier.fillMaxSize().background(Ink.Bg))
            ColumnPage {
                Column(
                    middleColumn().padding(top = topInset()).clipToBounds().verticalScroll(rememberScrollState())
                        .padding(start = scale.page, end = scale.page, bottom = scale.foot + bottomInset()),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Txt(tr(R.string.ui_0663, (AppInfo.versionName)), Type.body, color = Ink.Dim)
                    Txt(state.message.ifBlank { tr(R.string.ui_0664) }, Type.body.copy(lineHeight = 22.sp), maxLines = 6)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Btn(if (state.checking) tr(R.string.ui_0665) else tr(R.string.ui_0666), { updates.check() }, enabled = !state.checking && !state.downloading, kind = BtnKind.Line)
                        Btn(tr(R.string.ui_0667), { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/Knonoa/Spektramat/releases"))) }, kind = BtnKind.Line)
                    }
                    val release = state.release
                    if (release != null) {
                        Hairline()
                        Txt(release.title, Type.title, maxLines = 3)
                        Txt("${release.tag} · ${"%.1f".format(release.apk.size / 1048576.0)} MB", Type.num, color = Ink.Dim)
                        when {
                            state.downloading -> {
                                val progress = if (state.total > 0) "${state.downloaded * 100 / state.total}%" else "${state.downloaded / 1048576} MB"
                                Txt(tr(R.string.ui_0668, (progress)), Type.body)
                                Btn(tr(R.string.ui_0669), updates::cancelDownload, kind = BtnKind.Line)
                            }
                            state.file != null -> Btn(tr(R.string.ui_0670), updates::install)
                            else -> Btn(tr(R.string.ui_0671), updates::download, enabled = !state.checking)
                        }
                        Txt(tr(R.string.ui_0672), Type.micro.copy(lineHeight = 19.sp), color = Ink.Dim, maxLines = 4)
                        Gap(height = 4.dp)
                        Txt(tr(R.string.ui_0673), Type.label)
                        Txt(release.notes.ifBlank { tr(R.string.ui_0674) }, Type.body.copy(lineHeight = 23.sp), maxLines = Int.MAX_VALUE)
                    }
                }
            }
        },
        chrome = { TopBar(title = tr(R.string.ui_0675)) },
    )
}

@Composable
internal fun UpdateReminder(updates: UpdateManager, onOpen: () -> Unit) {
    val state by updates.state.collectAsStateWithLifecycle()
    Sheet(state.remind && state.release != null, updates::dismissReminder, title = tr(R.string.ui_0676)) {
        Txt("Spektramat ${state.release?.tag.orEmpty()}", Type.title)
        Gap(height = 10.dp)
        Txt(tr(R.string.ui_0677), Type.body, maxLines = 3)
        Gap(height = 20.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Btn(tr(R.string.ui_0678), { updates.dismissReminder(); onOpen() })
            Btn(tr(R.string.ui_0679), updates::dismissReminder, kind = BtnKind.Line)
        }
    }
}
