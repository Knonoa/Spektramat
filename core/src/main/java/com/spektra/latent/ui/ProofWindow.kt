package com.spektra.latent.ui

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/** A proof covers the editor or an existing sheet without changing its selection or back stack. */
@Composable
internal fun ProofWindow(onDismiss: () -> Unit, name: String, content: @Composable (Modifier) -> Unit) {
    // A floating window can be measured against the entire display even when Android places
    // its origin below the status bar. Bound the controls to the host's actual safe area.
    val host = LocalView.current
    var viewport by remember(host) { mutableStateOf(IntSize(host.width, host.height)) }
    DisposableEffect(host) {
        val listener = View.OnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            viewport = IntSize(v.width, v.height)
        }
        host.addOnLayoutChangeListener(listener)
        onDispose { host.removeOnLayoutChangeListener(listener) }
    }
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val direction = LocalLayoutDirection.current
    val safeWidth = with(LocalDensity.current) { viewport.width.toDp() } -
        insets.calculateLeftPadding(direction) - insets.calculateRightPadding(direction)
    val safeHeight = with(LocalDensity.current) { viewport.height.toDp() } -
        insets.calculateTopPadding() - insets.calculateBottomPadding()
    val windows = com.spektra.latent.integration.LocalFilinWindows.current
    val local = remember { Overlays() }
    Dialog(onDismissRequest = {
        if (windows?.closeChat?.invoke() != true) {
            val sheet = local.sheets.lastOrNull { it.visible }
            if (sheet != null) sheet.onDismiss() else onDismiss()
        }
    }, properties = DialogProperties(
        usePlatformDefaultWidth = false, dismissOnClickOutside = false,
    )) {
        Box(Modifier.sizeIn(maxWidth = safeWidth.coerceAtLeast(1.dp), maxHeight = safeHeight.coerceAtLeast(1.dp))
            .fillMaxSize().background(Ink.Bg)) {
            CompositionLocalProvider(LocalOverlays provides local) {
                com.spektra.latent.integration.FilinWindowContent(name, onDismiss) {
                    content(Modifier.fillMaxSize())
                    OverlayHost(local)
                }
            }
        }
    }
}
