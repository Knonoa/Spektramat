package com.spektra.latent.ui.settings

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.spektra.latent.APP_NAME
import com.spektra.latent.AppInfo
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.model.Format
import com.spektra.latent.tether.Monitor
import com.spektra.latent.ui.Btn
import com.spektra.latent.ui.BtnKind
import com.spektra.latent.ui.BtnSize
import com.spektra.latent.ui.CtlColumn
import com.spektra.latent.ui.ColumnPage
import com.spektra.latent.ui.Gap
import com.spektra.latent.ui.GlassPage
import com.spektra.latent.ui.Ink
import com.spektra.latent.ui.LocalScale
import com.spektra.latent.ui.LocalShell
import com.spektra.latent.ui.middleColumn
import com.spektra.latent.ui.Opt
import com.spektra.latent.ui.Seg
import com.spektra.latent.ui.SegStyle
import com.spektra.latent.ui.ThemeMode
import com.spektra.latent.ui.Toggle
import com.spektra.latent.ui.TopBar
import com.spektra.latent.ui.Txt
import com.spektra.latent.ui.Type
import com.spektra.latent.data.HIGHLIGHT_PREF
import com.spektra.latent.ui.bottomInset
import com.spektra.latent.ui.topInset
import com.spektra.latent.ui.Sheet

/**
 * Settings. Words, not pictures: this page uses solid cards, because glass
 * with nothing behind it is just grey.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(monitor: Monitor, agentEnabled: Boolean = false, agentAvailable: Boolean = false,
    onEnableAgent: () -> Unit = {}, extensions: @Composable () -> Unit = {}) {
    val context = LocalContext.current
    val shell = LocalShell.current
    val scale = LocalScale.current
    val appearance = remember { context.getSharedPreferences("appearance", Context.MODE_PRIVATE) }
    var launchPage by remember { mutableStateOf(LaunchPage.saved(context)) }
    var confirmAgent by remember { mutableStateOf(false) }
    var warning by remember { mutableStateOf(appearance.getBoolean(HIGHLIGHT_PREF, false)) }
    var edge by remember { mutableIntStateOf(appearance.getInt("exportEdge", 0)) }

    GlassPage(
        behind = {
            Box(Modifier.fillMaxSize().background(Ink.Bg))
            ColumnPage {
                // words are read down a column: on a page with more room than it, the column stands in the middle
                Column(
                    middleColumn()
                        .padding(top = topInset())
                        .clipToBounds()
                        .verticalScroll(rememberScrollState())
                        .padding(start = scale.page, end = scale.page, bottom = scale.foot + bottomInset()),
                ) {
                    Txt(tr(R.string.ui_0626), Type.body.copy(fontSize = 13.sp, lineHeight = 22.sp), color = Ink.Dim, maxLines = 3)

                    Section(tr(R.string.ui_0627))
                    Card {
                        Line(tr(R.string.ui_0628), tr(R.string.ui_0629)) {
                            androidx.compose.foundation.layout.FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                com.spektra.latent.i18n.AppLanguage.entries.forEach { language ->
                                    com.spektra.latent.ui.Chip(
                                        if (language == com.spektra.latent.i18n.AppLanguage.System) tr(R.string.ui_0171) else language.nativeName,
                                        language == com.spektra.latent.i18n.Languages.selected,
                                        { com.spektra.latent.i18n.Languages.select(language) },
                                    )
                                }
                            }
                        }
                        var touched by remember { mutableStateOf<Offset?>(null) }
                        var corner by remember { mutableStateOf(Offset.Zero) }
                        Line(tr(R.string.ui_0630), tr(R.string.ui_0631)) {
                            Seg(
                                ThemeMode.entries.map { Opt(it.name, it.label) }, shell.theme.name,
                                { shell.changeTheme(ThemeMode.valueOf(it), touched) },
                                Modifier
                                    .onGloballyPositioned { corner = it.positionInRoot() }
                                    .pointerInput(Unit) {
                                        awaitEachGesture { touched = corner + awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).position }
                                    },
                                style = SegStyle.Small,
                            )
                        }
                        Line(tr(R.string.ui_0632), tr(R.string.ui_0633)) { Toggle(shell.reduced, shell::changeReduced, tr(R.string.ui_0632)) }
                        Line(tr(R.string.ui_0634), tr(R.string.ui_0635)) {
                            Seg(LaunchPage.entries.map { Opt(it.name, it.label) }, launchPage.name, {
                                val selected = LaunchPage.valueOf(it)
                                if (selected == LaunchPage.Agent && !agentEnabled) confirmAgent = true
                                else { launchPage = selected; selected.save(context) }
                            }, style = SegStyle.Small)
                        }
                    }

                    Section(tr(R.string.ui_0381))
                    Card {
                        Line(tr(R.string.ui_0636), tr(R.string.ui_0637)) {
                            Toggle(warning, { warning = it; appearance.edit().putBoolean(HIGHLIGHT_PREF, it).apply() }, tr(R.string.ui_0636))
                        }
                        Line(tr(R.string.ui_0638), tr(R.string.ui_0639)) {
                            Seg(listOf(0, 2048, 3072, 4096).map { Opt(it.toString(), if (it == 0) tr(R.string.ui_0397) else it.toString()) }, edge.toString(), {
                                edge = it.toInt()
                                appearance.edit().putInt("exportEdge", edge).apply()
                            }, style = SegStyle.Small)
                        }
                        Line(tr(R.string.ui_0640), tr(R.string.ui_0641)) { Value(tr(R.string.ui_0642)) }
                        Line(tr(R.string.ui_0643), tr(R.string.ui_0644)) {
                            Btn(tr(R.string.ui_0645), {
                                val page = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    android.net.Uri.fromParts("package", context.packageName, null))
                                context.startActivity(page)
                            }, kind = BtnKind.Line, size = BtnSize.Small)
                        }
                        Line(tr(R.string.ui_0646), tr(R.string.ui_0647, (APP_NAME))) {
                            Toggle(monitor.publicCopy, monitor::publicCopy, tr(R.string.ui_0646))
                        }
                    }

                    extensions()

                    Section(tr(R.string.ui_0648))
                    Card {
                        Line(tr(R.string.ui_0649)) { Value("$APP_NAME ${AppInfo.versionName}") }
                        Line(tr(R.string.ui_0650)) {
                            val luts = FilmEngine.catalog.luts.size
                            Value(tr(R.string.ui_0651, (FilmEngine.catalog.films.size), (FilmEngine.catalog.papers.size)) +
                                (if (luts > 0) tr(R.string.ui_0652, (luts)) else "") + tr(R.string.ui_0653, (Format.entries.size)))
                        }
                        Line(tr(R.string.ui_0654), tr(R.string.ui_0655)) { Value(tr(R.string.ui_0656)) }
                        Line(tr(R.string.ui_0657)) { Value("GPL-3.0") }
                    }
                }
            }
        },
        chrome = { TopBar(title = tr(R.string.ui_0658)) },
    )
    Sheet(confirmAgent, { confirmAgent = false }, title = tr(R.string.ui_0659), foot = {
        Btn(tr(R.string.ui_0057), { confirmAgent = false }, Modifier.weight(1f), size = BtnSize.Small)
        Btn(tr(R.string.ui_0660), {
            onEnableAgent()
            launchPage = LaunchPage.Agent
            launchPage.save(context)
            confirmAgent = false
        }, Modifier.weight(1f), kind = BtnKind.Key, size = BtnSize.Small, enabled = agentAvailable)
    }) {
        Txt(if (agentAvailable) tr(R.string.ui_0661)
            else tr(R.string.ui_0662), Type.body, maxLines = 8)
    }
}

@Composable
private fun Section(title: String) {
    Txt(title, Type.label.copy(letterSpacing = .1.em), Modifier.padding(start = 4.dp, end = 4.dp, top = 24.dp, bottom = 9.dp), color = Ink.Dim)
}

/** A solid card of rows. */
@Composable
private fun Card(content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    val hi = Ink.CardHi
    CtlColumn(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Ink.Card)
            .border(1.dp, Ink.Line, shape)
            .drawBehind {
                // lit along its upper edge
                drawRoundRect(
                    Brush.verticalGradient(0f to hi, .2f to Color.Transparent), Offset(1.5.dp.toPx(), 1.5.dp.toPx()),
                    Size(size.width - 3.dp.toPx(), size.height - 3.dp.toPx()), CornerRadius(19.dp.toPx()), style = Stroke(1.dp.toPx()),
                )
            },
        content,
    )
}

@Composable
private fun Line(title: String, sub: String = "", control: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val label: @Composable () -> Unit = {
            Column {
                Txt(title, Type.body, maxLines = 2)
                if (sub.isNotEmpty()) {
                    Gap(height = 4.dp)
                    Txt(sub, Type.micro.copy(lineHeight = 16.5.sp), maxLines = 6)
                }
            }
        }
        if (maxWidth < 480.dp) Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            label(); control()
        } else Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).padding(end = 16.dp)) { label() }; control()
        }
    }
}

@Composable
private fun Value(text: String) {
    Txt(text, Type.num.copy(fontSize = 13.sp), color = Ink.Dim, maxLines = 4)
}
