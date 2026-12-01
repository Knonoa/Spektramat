package com.spektra.latent.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The scale everything is laid out on: how far each thing stands from the
 * next. A window gets one of two steps. A phone is held in the hand and keeps
 * things close; a desk, a window with room in both directions, has room on
 * every side.
 *
 * The pages take their measurements from [LocalScale] and never from the
 * screen themselves, so that the one change of step moves all of them
 * together and nothing is left at the phone's spacing on a wide window.
 */
class Scale(
    /** Floating glass from the edge of the screen. */
    val gap: Dp,
    /** A page's content from the edge of the page. */
    val page: Dp,
    /** Around the words that stand alone on an empty page. */
    val room: Dp,
    /** Between cards laid side by side. */
    val card: Dp,
    /** The narrowest a card of a grid is made; a page with more room has more of them. */
    val cell: Dp,
    /** Between the rows of a list. */
    val row: Dp,
    /** A list's last row from the foot of the page, so that it scrolls clear of what the page keeps there. */
    val foot: Dp,
    /** The widest a tray is made: the capsules a page keeps at its foot. */
    val tray: Dp,
    /** The widest a sheet is made. */
    val sheet: Dp,
    /** The widest a column of cards or words is made; a page with more room than that stands it in the middle. */
    val column: Dp,
) {
    companion object {
        /** The window this many dp across and down before the scale steps up from the phone's. */
        const val DESK_WIDTH = 900
        const val DESK_HEIGHT = 600

        val Phone = Scale(
            gap = 10.dp, page = 16.dp, room = 24.dp, card = 14.dp, cell = 150.dp, row = 10.dp, foot = 28.dp,
            tray = 520.dp, sheet = 560.dp, column = 680.dp,
        )
        val Desk = Scale(
            gap = 16.dp, page = 24.dp, room = 40.dp, card = 18.dp, cell = 180.dp, row = 12.dp, foot = 32.dp,
            tray = 640.dp, sheet = 640.dp, column = 760.dp,
        )

        /** The scale of a window this many dp across and down. */
        fun of(widthDp: Int, heightDp: Int): Scale =
            if (widthDp >= DESK_WIDTH && heightDp >= DESK_HEIGHT) Desk else Phone
    }
}

/** The scale of the window. The shell sets it; a page drawn without a shell is laid out as on a phone. */
val LocalScale = staticCompositionLocalOf { Scale.Phone }

/**
 * The part of a page a column of cards or words is laid out in: the page
 * without the cutouts. It is where a [middleColumn] stands.
 */
@Composable
fun ColumnPage(content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.fillMaxSize().padding(start = leftInset(), end = rightInset()), content = content)
}

/** A column standing in a [ColumnPage]: as wide as the scale's column, or as wide as there is room, in the middle of it. */
@Composable
fun BoxScope.middleColumn(): Modifier =
    Modifier.align(Alignment.TopCenter).widthIn(max = LocalScale.current.column).fillMaxWidth().fillMaxHeight()
