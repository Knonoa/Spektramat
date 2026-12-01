package com.spektra.latent.integration

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.spektra.latent.ui.*
import kotlinx.coroutines.delay

internal enum class PetSignal { None, Processing, Question, Finished }

internal fun petSignal(phase: FilinPhase, hasMessages: Boolean, confirmation: Boolean, unread: Boolean = true): PetSignal = when {
    confirmation || phase in setOf(FilinPhase.ApprovalNeeded, FilinPhase.ForegroundNeeded, FilinPhase.ResumeAvailable) -> PetSignal.Question
    FilinView(phase = phase).running -> PetSignal.Processing
    unread && hasMessages && phase in setOf(FilinPhase.Done, FilinPhase.Failed, FilinPhase.Interrupted, FilinPhase.Stopped) -> PetSignal.Finished
    else -> PetSignal.None
}

@Composable
internal fun rememberPetSignal(phase: FilinPhase, messages: Int, confirmation: Boolean, unread: Boolean) = petSignal(phase, messages > 0, confirmation, unread)

@Composable
internal fun FilinPetWithSignal(modifier: Modifier, mood: PetMood, visible: Boolean, signal: PetSignal) {
    Box(modifier) {
        FilinPixelPet(Modifier.align(Alignment.BottomCenter).size(56.dp), mood, visible)
        if (visible) PetSignalBubble(signal, Modifier.align(Alignment.TopCenter))
    }
}

@Composable
internal fun PetSignalBubble(signal: PetSignal, modifier: Modifier = Modifier) {
    if (signal == PetSignal.None) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val reduced = LocalReducedMotion.current
    var dots by remember(signal) { mutableIntStateOf(3) }
    var raised by remember(signal) { mutableStateOf(false) }
    LaunchedEffect(signal, lifecycle, reduced) {
        if (reduced) { dots = 3; raised = false; return@LaunchedEffect }
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (signal == PetSignal.Processing) while (true) { dots = dots % 3 + 1; delay(420) }
            else { raised = true; delay(180); raised = false }
        }
    }
    val bounce by animateFloatAsState(if (raised) -4f else 0f, tween(180), label = "pet-signal")
    val fill = Ink.Text
    val label = when (signal) { PetSignal.Processing -> tr(R.string.ui_0062); PetSignal.Question -> tr(R.string.ui_0063); else -> tr(R.string.ui_0064) }
    Column(modifier.width(34.dp).graphicsLayer { translationY = bounce.dp.toPx() }.semantics { contentDescription = label },
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(23.dp).background(fill, RoundedCornerShape(7.dp)), contentAlignment = Alignment.Center) {
            Txt(when (signal) { PetSignal.Processing -> ".".repeat(dots); PetSignal.Question -> "?"; else -> "!" }, Type.label, color = Ink.Bg)
        }
        Canvas(Modifier.size(width = 8.dp, height = 5.dp)) {
            drawPath(Path().apply { moveTo(0f, 0f); lineTo(size.width, 0f); lineTo(size.width * .3f, size.height); close() }, fill)
        }
    }
}
