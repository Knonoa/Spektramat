package com.spektra.latent.engine

import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Recoverable input errors; do not pass decoder exceptions or filenames into the UI. */
class PairFailure(val reason: Reason) : IllegalArgumentException(reason.name) {
    enum class Reason { SIZE, ASPECT, DUPLICATE, COVERAGE, TONES, TEXTURE, ALIGNMENT }
}

/** A decoded, oriented display-sRGB proxy. Only the patch summaries survive matching. */
class PairProxy(val width: Int, val height: Int, val pixels: IntArray) {
    init {
        if (min(width,height) < 2*PatchPair.GRID || width.toLong()*height != pixels.size.toLong())
            throw PairFailure(PairFailure.Reason.SIZE)
    }

    /** Nearest centres *inside each original cell*, even at non-integral scale ratios.
     * No resize kernel or shifted comparison may read across a holdout boundary. */
    internal fun sample(w: Int, h: Int): IntArray {
        if (w == width && h == height) return pixels.copyOf()
        fun axis(size: Int, count: Int) = IntArray(count) { i ->
            val cell = i*PatchPair.GRID/count
            val first = PatchPair.edge(cell, size)
            val last = PatchPair.edge(cell+1, size) - 1
            ((i+.5)*size/count).toInt().coerceIn(first, last)
        }
        val x = axis(width, w); val y = axis(height, h)
        return IntArray(w*h) { i -> pixels[y[i/w]*width+x[i%w]] }
    }
}

/** Verify identity, never warp the target. All comparisons are on *training* edges only,
 * including both endpoints in both images at competing displacements. */
internal object PairRegistration {
    private const val GRID = PatchPair.GRID
    data class Check(val agreement: Double, val ambiguous: Boolean)

    // Keep spatial detail down to a quarter of a fitting cell. Mask cells excluded
    // by the coarse tone/coverage test before computing even a single gradient.
    fun detail(a: IntArray, b: IntArray, w: Int, h: Int, training: BooleanArray): Double {
        val width = GRID*min(4, w/GRID); val height = GRID*min(4, h/GRID)
        val x = DoubleArray(width*height); val y = DoubleArray(x.size); val counts = IntArray(x.size)
        fun luma(c: Int) = .2126*(c ushr 16 and 255) + .7152*(c ushr 8 and 255) + .0722*(c and 255)
        for (i in a.indices) {
            if (a[i] == 0 || !training[PatchPair.cell(i, w, h)]) continue
            val j = (i/w*height/h)*width + i%w*width/w
            x[j] += luma(a[i]); y[j] += luma(b[i]); counts[j]++
        }
        for (i in x.indices) {
            x[i] /= counts[i]*255.0 // NaN for holes, never interpreted as black
            y[i] /= counts[i]*255.0
        }
        return check(x, y, width, height, fine = true).agreement
    }

    private class Edges {
        var n = 0
        var xx = 0.0; var yy = 0.0; private var xy = 0.0
        fun add(a: Double, b: Double) {
            n++; xx += a*a; yy += b*b; xy += a*b
        }
        fun score() = xy / sqrt(xx*yy).coerceAtLeast(1e-12)
        fun textured() = n >= 16 && min(xx, yy) > n*.012*.012
    }

    // Correlation of signed, clipped neighbour differences is insensitive to a
    // global offset and tolerates nonlinear contrast better than pixel distances.
    fun check(x: DoubleArray, y: DoubleArray, width: Int = GRID, height: Int = GRID, fine: Boolean = false): Check {
        val all = Edges(); val axes = Array(2) { Edges() }; val regions = Array(5) { Edges() }
        var ambiguous = false
        fun compare(dx: Int, dy: Int, zoom: Int = 0) {
            val centre = Edges(); val other = Edges()
            // The whole frame can be convincing while one subject has moved.
            // Check quadrants and an overlapping centre on matched support.
            val local = Array(5) { Edges() }
            val shifted = Array(5) { Edges() }
            val identity = dx == 0 && dy == 0 && zoom == 0
            for (i in x.indices) {
                if (!x[i].isFinite()) continue
                val u = i%width; val v = i/width
                val s = u + dx + (zoom*((2*u+1.0)/width-1)).roundToInt()
                val t = v + dy + (zoom*((2*v+1.0)/height-1)).roundToInt()
                if (s !in 0 until width || t !in 0 until height) continue
                if (!identity && s == u && t == v) continue
                val quadrant = (2*v/height)*2+2*u/width
                val middle = u in width/4 until width*3/4 && v in height/4 until height*3/4
                val j = t*width+s
                if (!x[j].isFinite()) continue
                for (axis in 0..1) {
                    if (if (axis == 0) u+1 == width || s+1 == width else v+1 == height || t+1 == height) continue
                    val step = if (axis == 0) 1 else width
                    if (!x[i+step].isFinite() || !x[j+step].isFinite()) continue
                    val a = (x[i+step]-x[i]).coerceIn(-.15,.15)
                    val b = (y[i+step]-y[i]).coerceIn(-.15,.15)
                    if (identity) {
                        all.add(a,b); axes[axis].add(a,b)
                        regions[quadrant].add(a,b)
                        if (middle) regions[4].add(a,b)
                    } else {
                        val moved = (y[j+step]-y[j]).coerceIn(-.15,.15)
                        centre.add(a,b); other.add(a,moved)
                        if (fine) {
                            local[quadrant].add(a,b); shifted[quadrant].add(a,moved)
                            if (middle) { local[4].add(a,b); shifted[4].add(a,moved) }
                        }
                    }
                }
            }
            if (identity || centre.n < all.n/4 || !centre.textured() || !other.textured()) return
            val gain = other.score()-centre.score()
            if (gain > (if (zoom == 0) .04 else .02)) throw PairFailure(PairFailure.Reason.ALIGNMENT)
            if (fine) for (k in local.indices) {
                val here = local[k]; val there = shifted[k]
                if (here.n >= maxOf(80, all.n/12) && here.textured() && there.textured() &&
                    there.score() > .72 && there.score()-here.score() > .09)
                    throw PairFailure(PairFailure.Reason.ALIGNMENT)
            }
            if (!fine && gain >= -.035) ambiguous = true
        }
        compare(0,0)
        if (!all.textured()) return Check(0.0, true)
        if (all.score() < .62 || regions.any { it.textured() && it.n >= all.n/8 && it.score() < .30 })
            throw PairFailure(PairFailure.Reason.ALIGNMENT)
        for (dy in -1..1) for (dx in -1..1) if (dx != 0 || dy != 0) compare(dx,dy)
        // Include larger subject motion through two full fitting cells on
        // the detail grid. The coarse search also checks longer repetitions.
        for (d in 2..(if (fine) 2*width/GRID else 4)) { compare(d,0); compare(-d,0) }
        for (d in 2..(if (fine) 2*height/GRID else 4)) { compare(0,d); compare(0,-d) }
        if (fine) for (zoom in intArrayOf(-2,-1,1,2)) compare(0,0,zoom)
        return Check(all.score(), ambiguous || axes.any { !it.textured() })
    }
}
