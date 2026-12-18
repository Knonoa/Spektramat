package com.spektra.latent.ui.monitor

import com.spektra.latent.integration.FilinControl
import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.spektra.latent.APP_NAME
import com.spektra.latent.camera.Dials
import com.spektra.latent.data.Recipes
import com.spektra.latent.data.Roll
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.model.Look
import com.spektra.latent.tether.Monitor
import com.spektra.latent.ui.Btn
import com.spektra.latent.ui.BtnKind
import com.spektra.latent.ui.Chip
import com.spektra.latent.ui.Chips
import com.spektra.latent.ui.Ctl
import com.spektra.latent.ui.CtlColumn
import com.spektra.latent.ui.FileImage
import com.spektra.latent.ui.GAP
import com.spektra.latent.ui.Gap
import com.spektra.latent.ui.GlassPage
import com.spektra.latent.ui.GlassTone
import com.spektra.latent.ui.Glyph
import com.spektra.latent.ui.GlyphField
import com.spektra.latent.ui.GlyphSubject
import com.spektra.latent.ui.Icon
import com.spektra.latent.ui.IconButton
import com.spektra.latent.ui.Ink
import com.spektra.latent.ui.Lamp
import com.spektra.latent.ui.LampState
import com.spektra.latent.ui.LocalOverlays
import com.spektra.latent.ui.LocalScale
import com.spektra.latent.ui.Notice
import com.spektra.latent.ui.Opt
import com.spektra.latent.ui.Orb
import com.spektra.latent.ui.Seg
import com.spektra.latent.ui.Sheet
import com.spektra.latent.ui.PageScheme
import com.spektra.latent.ui.Toggle
import com.spektra.latent.ui.TopBar
import com.spektra.latent.ui.Txt
import com.spektra.latent.ui.Type
import com.spektra.latent.ui.activity
import com.spektra.latent.ui.ambientOf
import com.spektra.latent.ui.bottomInset
import com.spektra.latent.ui.camera.Corners
import com.spektra.latent.ui.camera.Shutter
import com.spektra.latent.ui.darkroom.FilmPanel
import com.spektra.latent.ui.darkroom.LookHost
import com.spektra.latent.ui.glass
import com.spektra.latent.ui.leftInset
import com.spektra.latent.ui.library.ProjectEditor
import com.spektra.latent.ui.rightInset
import com.spektra.latent.ui.shortName
import com.spektra.latent.ui.softShadow
import com.spektra.latent.ui.topInset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * The monitor: tethered shooting. A camera on a USB cable becomes a
 * viewfinder here, and what it shoots arrives as originals.
 *
 * Tethering starts only after a project has been chosen: every original is
 * filed under that project, and it is the same list of projects the lab shows.
 */
@Composable
fun MonitorScreen(monitor: Monitor, recipes: Recipes, onProject: (Long) -> Unit, onOpen: (Long) -> Unit) {
    val context = LocalContext.current
    val overlays = LocalOverlays.current
    val projects by monitor.projects.collectAsStateWithLifecycle()
    val saved by recipes.all.collectAsStateWithLifecycle()
    var settings by remember { mutableStateOf(false) }
    var colour by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }

    DisposableEffect(monitor) {
        monitor.watched = true
        monitor.refresh()
        onDispose { monitor.watched = false }
    }
    DisposableEffect(monitor.connected) {
        val window = context.activity()?.window
        if (monitor.connected) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    Notice(monitor.notice, { monitor.notice = null })

    if (monitor.connected) Live(monitor, projects, onOpen, onProject, { colour = true }, { settings = true })
    else Waiting(monitor, projects, onProject, { colour = true }, { settings = true }) { creating = true }

    // ---- which project, how sharp, what is burnt in
    Sheet(settings, { settings = false }, title = tr(R.string.ui_0581)) {
        CtlColumn(Modifier.fillMaxWidth()) {
            Ctl(tr(R.string.ui_0582), note = tr(R.string.ui_0583)) {
                ProjectChips(monitor, projects, 20.dp) { settings = false; creating = true }
            }
            Ctl(tr(R.string.ui_0584), note = tr(R.string.ui_0585), trailing = {
                Toggle(monitor.autoReconnect, monitor::autoReconnect, tr(R.string.ui_0584))
            })
            Ctl(tr(R.string.ui_0586)) {
                Seg(listOf(Opt("480", "480p"), Opt("720", "720p")), monitor.resolution.toString(), { monitor.pickResolution(it.toInt()) }, Modifier.fillMaxWidth(), block = true)
            }
            Ctl(tr(R.string.ui_0587), note = tr(R.string.ui_0588), trailing = { Toggle(monitor.burnIn, monitor::burnIn, tr(R.string.ui_0587)) })
            Ctl(tr(R.string.ui_0589), note = tr(R.string.ui_0590, (APP_NAME)), trailing = { Toggle(monitor.publicCopy, monitor::publicCopy, tr(R.string.ui_0589)) })
            Column(Modifier.padding(vertical = 10.dp)) {
                if (monitor.connected) Btn(tr(R.string.ui_0591), { settings = false; monitor.disconnect() }, Modifier.fillMaxWidth(), BtnKind.Line)
                else Btn(tr(R.string.ui_0592), monitor::refresh, Modifier.fillMaxWidth())
            }
        }
    }
    // ---- the film the monitor is seen through, and that received originals are filed with
    val host = remember(monitor) {
        object : LookHost {
            override val look: Look get() = monitor.look
            override fun change(next: Look) = monitor.change(next)
            override fun commit() = Unit
        }
    }
    Sheet(colour, { colour = false }, title = tr(R.string.ui_0593)) {
        CtlColumn(Modifier.fillMaxWidth()) {
            Ctl(tr(R.string.ui_0594), note = tr(R.string.ui_0595), trailing = { Toggle(monitor.filmOn, monitor::film, tr(R.string.ui_0594)) })
            FilmPanel(host, monitor.recentShots.firstOrNull(), saved, onKeep = null, bleed = 20.dp)
        }
    }
    ProjectEditor(creating, { creating = false }) { label, notes, film ->
        monitor.createProject(label, notes, film)
        overlays?.toast(tr(R.string.ui_0544), label)
    }
}

private fun filmName(monitor: Monitor) = shortName(FilmEngine.catalog.film(monitor.look.film)?.name ?: monitor.look.film)

/** The room the tray takes under the picture on an upright window. */
private val UNDER = 270.dp
/** The tray, standing beside the picture where the window has no height to spare under it. */
private val BESIDE = 340.dp

/** The lab's projects as chips, and a way to start a new one. */
@Composable
private fun ProjectChips(monitor: Monitor, projects: List<Roll>, bleed: androidx.compose.ui.unit.Dp, onCreate: () -> Unit) {
    Chips(
        projects.map { Opt(it.id.toString(), it.name) }, monitor.projectId?.toString(), { monitor.selectProject(it.toLong()) },
        bleed = bleed, trailing = { Chip(tr(R.string.ui_0527), false, onCreate, icon = Glyph.Plus) },
    )
}

// ------------------------------------------------------------------ not connected: pick the project, then plug in

@Composable
private fun Waiting(monitor: Monitor, projects: List<Roll>, onProject: (Long) -> Unit,
                    onColour: () -> Unit, onSettings: () -> Unit, onCreate: () -> Unit) {
    val scale = LocalScale.current
    val chosen = projects.any { it.id == monitor.projectId }
    GlassPage(
        behind = {
            Box(Modifier.fillMaxSize().background(Ink.Bg))
            // a camera on the end of a cable
            GlyphField(GlyphSubject.Camera(.27f), Modifier.fillMaxSize(), cell = 8.dp, noise = .12f)
        },
        chrome = {
            TopBar(title = tr(R.string.ui_0597), sub = if (monitor.busy) monitor.status else tr(R.string.ui_0598), actions = {
                IconButton(Glyph.Film, tr(R.string.ui_0599), onColour)
                IconButton(Glyph.More, tr(R.string.ui_0581), onSettings)
            })
            BoxWithConstraints(Modifier.fillMaxSize()) {
                Column(
                    Modifier
                        .align(Alignment.BottomStart)
                        .padding(start = scale.room + leftInset(), end = scale.room + rightInset(), bottom = maxHeight * .05f + bottomInset())
                        .heightIn(max = maxHeight * .62f)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Txt(tr(R.string.ui_0600), Type.display)
                    Txt(
                        tr(R.string.ui_0601),
                        Type.body.copy(lineHeight = 24.5.sp), Modifier.widthIn(max = 336.dp), color = Ink.Dim, maxLines = 4,
                    )
                    // before tethering: which project the originals are filed under
                    Column(
                        Modifier.padding(top = 8.dp).widthIn(max = 430.dp).fillMaxWidth().glass(26.dp).padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.Bottom) {
                            Txt(tr(R.string.ui_0582), Type.body, Modifier.weight(1f), color = Ink.GlassText)
                            Txt(tr(R.string.ui_0602), Type.micro, color = Ink.GlassDim)
                        }
                        ProjectChips(monitor, projects, 14.dp, onCreate)
                        monitor.projectId?.let { id ->
                            Btn(tr(R.string.ui_0603), { onProject(id) }, Modifier.fillMaxWidth(), BtnKind.Line, icon = Glyph.Folder)
                        }
                        if (monitor.devices.isEmpty()) {
                            Btn(tr(R.string.ui_0604), monitor::refresh, Modifier.fillMaxWidth(), BtnKind.Key, icon = Glyph.Plug, enabled = chosen && !monitor.busy)
                        } else {
                            monitor.devices.forEachIndexed { index, d ->
                                Btn(
                                    if (monitor.busy) tr(R.string.ui_0605) else tr(R.string.ui_0606, (d.name)), { monitor.connect(d) }, Modifier.fillMaxWidth(),
                                    if (index == 0) BtnKind.Key else BtnKind.Glass, icon = Glyph.Plug, enabled = chosen && !monitor.busy,
                                )
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Lamp(if (monitor.busy) LampState.On else LampState.Off)
                        Txt(if (!chosen) tr(R.string.ui_0607) else monitor.status, Type.label, color = Ink.Faint, maxLines = 2)
                    }
                }
            }
        },
    )
}

// ------------------------------------------------------------------ connected

@Composable
private fun Live(
    monitor: Monitor, projects: List<Roll>, onOpen: (Long) -> Unit, onProject: (Long) -> Unit,
                    onColour: () -> Unit, onSettings: () -> Unit,
) {
    val scale = LocalScale.current
    val haptic = LocalHapticFeedback.current
    // a short window, a phone on its side, has no height to spare under the picture: the tray stands beside it
    val beside = LocalConfiguration.current.screenHeightDp < 520
    var reviewing by remember { mutableStateOf<Long?>(null) }
    val shotForReview = monitor.recentShots.firstOrNull { it.id == reviewing }
    val picture = monitor.picture
    val project = projects.firstOrNull { it.id == monitor.projectId }
    PageScheme(light = false)
    Sheet(shotForReview != null, { reviewing = null }, title = tr(R.string.ui_0608)) {
        shotForReview?.let { shot ->
            FileImage(shot.thumb, Modifier.fillMaxWidth().height(240.dp), scale = ContentScale.Fit)
            Txt("${shot.number} · ${shot.name}", Type.label, maxLines = 2)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn(tr(R.string.ui_0609), { reviewing = null; onOpen(shot.id) }, Modifier.weight(1f), BtnKind.Key)
            }
        }
    }
    // a few times a second is enough for the light in the room
    var room by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            monitor.picture?.let { room = withContext(Dispatchers.Default) { runCatching { ambientOf(it.asAndroidBitmap(), 24) }.getOrNull() } ?: room }
            delay(300)
        }
    }
    GlassPage(
        behind = {
            Box(Modifier.fillMaxSize().background(Color.Black))
            // the picture's own light fills the room behind it
            room?.let {
                val richer = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(1.4f) }) }
                Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = .7f, colorFilter = richer, filterQuality = FilterQuality.High)
            }
            BoxWithConstraints(
                Modifier.fillMaxSize().padding(
                    start = leftInset(), top = topInset() + 4.dp, end = rightInset() + if (beside) BESIDE + GAP else 0.dp,
                    bottom = bottomInset() + if (beside) GAP else UNDER,
                ),
                contentAlignment = Alignment.Center,
            ) {
                if (picture != null) {
                    val shape = picture.width.toFloat() / picture.height
                    val across = if (maxWidth < maxHeight * shape) maxWidth else maxHeight * shape
                    val faded = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(.3f) }) }
                    Box(
                        Modifier
                            .size(across, across / shape)
                            .drawBehind { softShadow(Rect(Offset.Zero, size), 0f, Color.Black.copy(alpha = .9f), 30.dp.toPx(), 60.dp.toPx(), -30.dp.toPx()) },
                    ) {
                        Image(
                            picture, tr(R.string.ui_0610), Modifier.fillMaxSize().graphicsLayer { alpha = if (monitor.stale) .6f else 1f },
                            contentScale = ContentScale.FillBounds, colorFilter = if (monitor.stale) faded else null,
                        )
                        Corners(Modifier.matchParentSize())
                        if (monitor.recording && monitor.burnIn) {
                            Txt(
                                listOf("ISO ${monitor.readings.iso}", monitor.readings.aperture, monitor.readings.shutter).filter { it.isNotBlank() }.joinToString("  "),
                                Type.num.copy(fontSize = 12.sp, letterSpacing = .12.em, shadow = Shadow(Color.Black.copy(alpha = .8f), Offset(0f, 1f), 4f)),
                                Modifier.align(Alignment.BottomStart).padding(start = 14.dp, bottom = 10.dp), color = Color.White,
                            )
                        }
                        // a photograph is coming over the cable
                        if (monitor.transfer >= 0f) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(monitor.transfer.coerceIn(.02f, 1f)).height(3.dp).background(Ink.Amber))
                    }
                } else GlyphField(GlyphSubject.Room, Modifier.fillMaxSize(), noise = .2f, ink = Color(0xFFB6B0A4))
            }
        },
        chrome = {
            TopBar(
                title = tr(R.string.ui_0597),
                sub = if (monitor.recording) tr(R.string.ui_0611, (Dials.clock(monitor.recordedMs)))
                else "${monitor.model} · ${monitor.resolution}p" + if (monitor.stale) tr(R.string.ui_0612) else " · ${String.format(Locale.US, "%.0f", monitor.fps)} fps",
                subInk = if (monitor.recording) Ink.Rec else Color.Unspecified,
                actions = { IconButton(Glyph.More, tr(R.string.ui_0581), onSettings) },
            )
            if (picture != null && monitor.stale) {
                Row(
                    Modifier.align(Alignment.Center).padding(start = leftInset(), end = rightInset() + if (beside) BESIDE + GAP else 0.dp, bottom = if (beside) 0.dp else 180.dp)
                        .glass(19.dp, shadow = false).height(38.dp).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Lamp(LampState.Off)
                    Txt(tr(R.string.ui_0613), Type.body.copy(fontSize = 13.sp), color = Ink.GlassText)
                }
            }
            Column(
                if (beside) Modifier.align(Alignment.CenterEnd).padding(top = topInset(), end = GAP + rightInset(), bottom = GAP + bottomInset()).width(BESIDE)
                else Modifier.align(Alignment.BottomCenter).padding(start = GAP + leftInset(), end = GAP + rightInset(), bottom = GAP + bottomInset()).widthIn(max = scale.tray).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // ---- where the originals are going, and the ones that have arrived
                Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilinControl(tr(R.string.ui_0614, project?.name.orEmpty()), project != null, target = project?.id) {
                        project?.let { onProject(it.id) }
                    }
                    Row(
                        Modifier
                            .weight(1f, fill = false)
                            .clickable(remember { MutableInteractionSource() }, indication = null, enabled = project != null) { project?.let { onProject(it.id) } }
                            .semantics { contentDescription = tr(R.string.ui_0614, (project?.name ?: "")) }
                            .glass(21.dp, GlassTone.Thin, shadow = false)
                            .height(42.dp)
                            .padding(start = 11.dp, end = 14.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Glyph.Folder, tint = Ink.GlassText, size = 17.dp)
                        Txt(project?.name ?: tr(R.string.ui_0615), Type.body.copy(fontSize = 13.sp), Modifier.weight(1f, fill = false), color = Ink.GlassText)
                        Txt(
                            if (monitor.transfer >= 0f) tr(R.string.ui_0616, ((monitor.transfer * 100).toInt())) else if (monitor.received > 0) tr(R.string.ui_0617, (monitor.received)) else tr(R.string.ui_0618),
                            Type.numSmall, color = Ink.GlassDim,
                        )
                    }
                    LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.End), reverseLayout = false) {
                        items(monitor.recentShots, key = { it.id }) { shot ->
                            FilinControl(tr(R.string.ui_0619, shot.name), target = shot.id) { reviewing = shot.id }
                            Box(
                                Modifier.size(46.dp).border(2.dp, Ink.Paper)
                                    .clickable(remember { MutableInteractionSource() }, indication = null) { reviewing = shot.id }
                                    .semantics { contentDescription = tr(R.string.ui_0619, (shot.name)) },
                            ) {
                                FileImage(shot.thumb, Modifier.fillMaxSize().padding(2.dp))

                            }
                        }
                    }
                }
                // ---- how the camera is set
                Row(Modifier.fillMaxWidth().glass(27.dp, shadow = false).height(54.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    listOf(tr(R.string.ui_0331) to monitor.readings.iso, tr(R.string.ui_0620) to monitor.readings.aperture, tr(R.string.ui_0332) to monitor.readings.shutter).forEachIndexed { index, (label, value) ->
                        if (index > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(Ink.Line))
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Txt(label, Type.micro.copy(lineHeight = 14.sp), color = Ink.GlassDim)
                            Txt(value.ifEmpty { "—" }, Type.num.copy(lineHeight = 17.sp), color = Ink.GlassText)
                        }
                    }
                }
                // ---- the film it is seen through, the release, the recorder
                Row(Modifier.fillMaxWidth().glass(36.dp).height(104.dp).padding(horizontal = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilinControl(tr(R.string.ui_0594), state = if (monitor.filmOn) filmName(monitor) else tr(R.string.ui_0621)) { onColour() }
                    Column(
                        Modifier.weight(1f).clickable(remember { MutableInteractionSource() }, indication = null, onClick = onColour).padding(vertical = 8.dp, horizontal = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Txt(tr(R.string.ui_0594), Type.micro, color = Ink.GlassDim)
                        Txt(if (monitor.filmOn) filmName(monitor) else tr(R.string.ui_0621), Type.film.copy(fontSize = 13.sp), color = if (monitor.filmOn) Ink.Accent else Ink.GlassText)
                    }
                    Shutter(
                        tr(R.string.ui_0622), enabled = monitor.canRelease && monitor.transfer < 0f,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            monitor.release()
                        },
                    )
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        Orb(if (monitor.recording) tr(R.string.ui_0623) else tr(R.string.ui_0624), {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            monitor.toggleRecording()
                        }) {
                            Box(
                                Modifier
                                    .size(18.dp)
                                    .graphicsLayer { val s = if (monitor.recording) .8f else 1f; scaleX = s; scaleY = s }
                                    .clip(if (monitor.recording) RoundedCornerShape(5.dp) else CircleShape)
                                    .background(Ink.Rec),
                            )
                        }
                    }
                }
            }
        },
    )
}
