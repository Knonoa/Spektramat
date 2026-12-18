package com.spektra.latent.ui.darkroom

import kotlin.math.roundToInt

/** Centre of the part being inspected, in normalized finished-print coordinates. */
internal data class ProofFocus(val x: Float = .5f, val y: Float = .5f, val source: Boolean = false) {
    /** A proxy without the rebate uses source coordinates, not the outer frame. */
    fun inPrint(quad: FloatArray): ProofFocus {
        if (!source || PhotoComparison.from(quad) == null) return this
        val u = ((x - quad[0]) / (quad[2] - quad[0])).coerceIn(0f, 1f)
        val v = ((y - quad[1]) / (quad[3] - quad[1])).coerceIn(0f, 1f)
        fun coord(i: Int) = quad[i] + (quad[i + 2] - quad[i]) * u + (quad[i + 6] - quad[i]) * v
        return ProofFocus(coord(4), coord(5))
    }

    companion object {
        /** Convert from the fitted (and possibly panned) workbench, not the device screen. */
        fun fromPreview(width: Float, height: Float, panX: Float, panY: Float): ProofFocus {
            fun fraction(span: Float, pan: Float) = if (span > 0 && pan.isFinite())
                (.5f - pan / span).coerceIn(0f, 1f) else .5f
            return ProofFocus(fraction(width, panX), fraction(height, panY))
        }
    }
}

/**
 * Whole-pixel origin: never let half a screen pixel blur a 1:1 grain sample. If an axis of the
 * print fits on screen, centre it without upscaling. Panning is clamped in physical pixels.
 */
internal class PixelWindow(
    val w: Int, val h: Int, val viewW: Int, val viewH: Int, val zoom: Int, private val focus: ProofFocus,
) {
    init { require(w > 0 && h > 0 && viewW > 0 && viewH > 0 && zoom in 1..2) }
    private val scaledW = w * zoom
    private val scaledH = h * zoom
    private fun origin(view: Int, span: Int, fraction: Float): Int = if (span <= view) (view - span) / 2
        else (view / 2f - span * fraction).roundToInt().coerceIn(view - span, 0)
    val left = origin(viewW, scaledW, focus.x)
    val top = origin(viewH, scaledH, focus.y)
    val x0 = (-left.toFloat() / scaledW).coerceAtLeast(0f)
    val y0 = (-top.toFloat() / scaledH).coerceAtLeast(0f)
    val x1 = ((viewW - left).toFloat() / scaledW).coerceAtMost(1f)
    val y1 = ((viewH - top).toFloat() / scaledH).coerceAtMost(1f)

    fun pan(dx: Float, dy: Float): ProofFocus {
        fun move(f: Float, view: Int, span: Int, delta: Float): Float {
            if (span <= view) return .5f
            // Start from the actual viewport after clamping, but retain subpixel drags.
            val half = view / (2f * span)
            val position = f.coerceIn(half, 1f - half)
            return (position - delta / span).coerceIn(half, 1f - half)
        }
        return ProofFocus(move(focus.x, viewW, scaledW, dx), move(focus.y, viewH, scaledH, dy))
    }
}
