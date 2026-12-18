package com.spektra.latent.integration

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.spektra.latent.ui.Ink
import com.spektra.latent.ui.LocalReducedMotion
import com.spektra.latent.ui.Motion

/** The corners of the window the ball keeps its distance from. */
internal enum class PetCorner { TopStart, TopEnd, BottomStart, BottomEnd }

/**
 * Where the ball was put: a corner of the window and the gaps, in dp, from the two edges that
 * meet there. Kept that way round, she stays in sight however the window is turned or sized.
 */
internal data class PetPlace(val corner: PetCorner, val x: Float, val y: Float) {
    /** The gap between the window's left edge and the ball's; never so far that any of it leaves the window. */
    fun left(width: Float): Float = (if (corner == PetCorner.TopStart || corner == PetCorner.BottomStart) x else width - BALL_DP - x)
        .coerceIn(0f, (width - BALL_DP).coerceAtLeast(0f))

    /** The gap between the window's top edge and the ball's. */
    fun top(height: Float): Float = (if (corner == PetCorner.TopStart || corner == PetCorner.TopEnd) y else height - BALL_DP - y)
        .coerceIn(0f, (height - BALL_DP).coerceAtLeast(0f))

    companion object {
        /** The place that puts a ball whose top-left corner is at (left, top) of a window of this size. */
        fun at(left: Float, top: Float, width: Float, height: Float): PetPlace {
            val fromLeft = left.coerceIn(0f, (width - BALL_DP).coerceAtLeast(0f))
            val fromTop = top.coerceIn(0f, (height - BALL_DP).coerceAtLeast(0f))
            val fromRight = (width - BALL_DP - fromLeft).coerceAtLeast(0f)
            val fromBottom = (height - BALL_DP - fromTop).coerceAtLeast(0f)
            val end = fromRight < fromLeft
            val bottom = fromBottom < fromTop
            val corner = when {
                end && bottom -> PetCorner.BottomEnd
                end -> PetCorner.TopEnd
                bottom -> PetCorner.BottomStart
                else -> PetCorner.TopStart
            }
            return PetPlace(corner, if (end) fromRight else fromLeft, if (bottom) fromBottom else fromTop)
        }
    }
}

/** The ball's width in dp: at least the 48 a finger needs, and room for the art to be shown in whole pixels. */
internal const val BALL_DP = 58f

/** Bottom right, above where the shutter is: where she stood before she could be moved. */
internal val PET_HOME = PetPlace(PetCorner.BottomEnd, 13f, 96f)

/** Where the maid was last put, remembered from one start to the next. */
internal class PetPlaceStore(context: Context) {
    private val prefs = context.getSharedPreferences("filin-settings", Context.MODE_PRIVATE)

    fun load(): PetPlace {
        val corner = prefs.getString("pet-corner", null)?.let { runCatching { PetCorner.valueOf(it) }.getOrNull() }
            ?: return PET_HOME
        val x = prefs.getFloat("pet-x", Float.NaN)
        val y = prefs.getFloat("pet-y", Float.NaN)
        return if (x.isFinite() && y.isFinite()) PetPlace(corner, x, y) else PET_HOME
    }

    fun save(place: PetPlace) {
        prefs.edit().putString("pet-corner", place.corner.name).putFloat("pet-x", place.x).putFloat("pet-y", place.y).apply()
    }
}

/** The destination belongs to a specific slot, in pixels relative to its Android window. */
internal data class PetDock(val owner: Any, val centre: Offset, val size: Float)

/** Manual locations use the original area below the toolbar. A dock can also
 * be in the toolbar. Convert the centre when dropping so the pet stays under
 * the finger when it changes back to its normal floating size. */
internal class PetArea(val width: Float, val height: Float, header: Float, val size: Float) {
    private val inset = header.coerceIn(0f, (height - BALL_DP).coerceAtLeast(0f))

    fun resting(place: PetPlace, centre: Offset?, signal: PetSignal): Offset {
        if (centre != null) return Offset(
            (centre.x - size / 2).coerceIn(0f, (width - size).coerceAtLeast(0f)),
            (centre.y - size / 2).coerceIn(0f, (height - size).coerceAtLeast(0f)))
        val available = height - inset
        val gap = if (signal == PetSignal.None) 0f else minOf(24f, (available - BALL_DP).coerceAtLeast(0f))
        return Offset(place.left(width), inset + place.top(available).coerceAtLeast(gap))
    }

    fun dropped(at: Offset): PetPlace {
        val delta = (size - BALL_DP) / 2
        return PetPlace.at(at.x + delta, at.y + delta - inset, width, height - inset)
    }
}

/**
 * The maid as a ball floating over the pages. A tap opens the conversation. A hold picks her
 * up, with a tick under the finger, and she follows it anywhere in the room until it lifts.
 */
@Composable
internal fun FilinBall(modifier: Modifier, mood: PetMood, visible: Boolean, place: PetPlace,
    onPlace: (PetPlace) -> Unit, onTap: () -> Unit, signal: PetSignal = PetSignal.None,
    dock: PetDock? = null, header: Float = 0f) {
    if (!visible) return
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val reduced = LocalReducedMotion.current
    var lifted by remember { mutableStateOf(false) }
    // where she was when picked up, and where she is being carried to: both in dp from the window's corner
    var from by remember { mutableStateOf(Offset.Zero) }
    var carried by remember { mutableStateOf(Offset.Zero) }
    // picked up: she rises a little over a shadow. The box itself is not scaled, so that she keeps step with the finger.
    val lift by animateFloatAsState(if (lifted && !reduced) 1f else 0f, tween(if (lifted) 140 else 260, easing = Motion.Ease), label = "filin-lift")
    val rise = with(density) { 4.dp.toPx() }
    var origin by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(modifier.onGloballyPositioned { origin = it.positionInRoot() }) {
        val size = dock?.size ?: BALL_DP
        val area by rememberUpdatedState(PetArea(maxWidth.value, maxHeight.value, header, size))
        val centre = dock?.let { (it.centre - origin) / density.density }
        val resting by rememberUpdatedState(area.resting(place, centre, signal))
        val drop by rememberUpdatedState(onPlace)
        val at = if (lifted) from + carried else resting
        Box(
            Modifier
                .offset { IntOffset(with(density) { at.x.dp.roundToPx() }, with(density) { at.y.dp.roundToPx() }) }
                .size(size.dp)
                .background(if (lift > 0f) Ink.Scrim.copy(alpha = Ink.Scrim.alpha * .55f * lift) else Color.Transparent, CircleShape)
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                        // picked up where she was: she stays under the finger by the same hold until it lifts.
                        // The way is added up change by change: the pointer's place is given relative to
                        // the ball, which is itself on the move, so it cannot be read as a place on the window.
                        from = resting
                        carried = Offset.Zero
                        lifted = true
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        fun Offset.inDp() = with(density) { Offset(x.toDp().value, y.toDp().value) }
                        drag(held.id) { change ->
                            carried += change.positionChange().inDp()
                            change.consume()
                        }
                        val last = currentEvent.changes.firstOrNull { it.id == held.id }
                        // a finger that lifted puts her down where it was; a gesture taken back by something else takes her back
                        val letGo = last != null && !last.pressed
                        if (last != null) carried += last.positionChange().inDp()
                        if (letGo) last.consume()
                        lifted = false
                        if (letGo) drop(area.dropped(from + carried))
                    }
                }
                .clickable(role = Role.Button, onClick = onTap)
                .semantics { contentDescription = tr(R.string.ui_0014); stateDescription = tr(R.string.ui_0061) },
            contentAlignment = Alignment.Center,
        ) { FilinPixelPet(Modifier.size(size.dp - 2.dp).graphicsLayer { translationY = -rise * lift }, mood, visible) }
        if (visible) PetSignalBubble(signal, Modifier.offset {
            // In a title bar the signal sits at the top corner rather than pushing the pet onto the controls below.
            val x = if (at.y < 24f) (at.x - 16f).coerceAtLeast(0f) else at.x + (size - 34f) / 2
            IntOffset(with(density) { x.dp.roundToPx() }, with(density) { (at.y - 24f).coerceAtLeast(0f).dp.roundToPx() })
        })
    }
}
