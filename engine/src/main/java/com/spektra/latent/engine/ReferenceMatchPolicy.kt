package com.spektra.latent.engine

import kotlin.math.*

private fun smooth(lo: Double, hi: Double, x: Double): Double {
    val t = ((x-lo)/(hi-lo)).coerceIn(0.0, 1.0)
    return t*t*(3-2*t)
}

/** Global, colour-only guard. A wall and a cheek with the same input RGB get the same weight.
 * All thresholds here are in normalized sRGB codes, before either stage of the match. */
internal class NearSkinProtection(samples: IntArray) {
    private companion object {
        const val MAX_SWATCHES = 16
        const val GENERIC = .68
        const val DISTANT = .20
        const val ANCHORED = .90
        const val CHROMA_RADIUS = .13
        const val LIGHT_RADIUS = .34
    }

    private class Anchor(val r: Double, val g: Double, val b: Double)

    private val anchors = samples.asSequence().map { pixel ->
        Anchor((pixel ushr 16 and 255)/255.0, (pixel ushr 8 and 255)/255.0, (pixel and 255)/255.0)
    }.filter { warm(it.r, it.g, it.b) >= .30 }.take(MAX_SWATCHES).toList()

    private fun warm(r: Double, g: Double, b: Double): Double {
        if (r <= max(g,b)) return 0.0
        val chroma = r-min(g,b)
        val hue = (g-b)/chroma // signed sixths of a turn from red
        val sat = chroma/r
        val light = .2126*r + .7152*g + .0722*b
        return smooth(-.12,.16,hue) * (1-smooth(.62,.94,hue)) *
            smooth(.04,.15,sat) * (1-smooth(.60,.88,sat)) *
            smooth(.04,.18,light) * (1-smooth(.87,.99,light))
    }

    fun weight(r: Double, g: Double, b: Double): Double {
        val band = warm(r,g,b)
        if (band == 0.0 || anchors.isEmpty()) return GENERIC*band
        // Match opponent differences more tightly than lightness. Use the closest swatch,
        // never average different people or let repeated samples accumulate protection.
        var distance = 1.0
        for (a in anchors) {
            val u = ((r-g)-(a.r-a.g))/CHROMA_RADIUS
            val v = ((g-b)-(a.g-a.b))/CHROMA_RADIUS
            val l = (g-a.g)/LIGHT_RADIUS
            distance = min(distance, u*u+v*v+l*l)
        }
        val near = 1-smooth(.04,1.0,distance)
        return DISTANT*band + (ANCHORED-DISTANT)*near*smooth(0.0,.50,band)
    }
}

/** Shared point operations for both the fitting probes and the full-strength output grid. */
internal object MatchPolicy {
    fun decode(code: Double): Double {
        val x = code.coerceIn(0.0, 1.0)
        return if (x <= .04045) x/12.92 else ((x+.055)/1.055).pow(2.4)
    }

    fun encode(linear: Double): Double {
        val v = linear.coerceIn(0.0, 1.0)
        return if (v <= .0031308) 12.92*v else 1.055*v.pow(1/2.4)-.055
    }

    fun luma(rgb: DoubleArray, i: Int) = .2126*rgb[i] + .7152*rgb[i+1] + .0722*rgb[i+2]

    /** [source] and [graded] are linear RGB; [code] is the unmodified sRGB input. */
    fun finish(source: DoubleArray, code: FloatArray, graded: DoubleArray, lockLight: Boolean,
               skin: NearSkinProtection?) {
        if (!lockLight && skin == null) return
        for (i in graded.indices step 3) {
            if (lockLight) {
                // match.py: restore source Y and scale chroma about the neutral axis. Stop
                // all three channels together at the first black or white gamut boundary.
                val y = luma(source,i)
                val old = luma(graded,i)
                val scale = (y+.006)/(old+.006)
                val hi = (maxOf(graded[i],graded[i+1],graded[i+2])-old)*scale
                val lo = (old-minOf(graded[i],graded[i+1],graded[i+2]))*scale
                val room = min((1-y)/max(hi,1e-12), y/max(lo,1e-12)).coerceIn(0.0, 1.0)
                for (j in i..i+2) graded[j] = (y + (graded[j]-old)*scale*room).coerceIn(0.0, 1.0)
            }
            if (skin != null) {
                val keep = skin.weight(code[i].toDouble(), code[i+1].toDouble(), code[i+2].toDouble())
                // Both endpoints have the same linear Y. Do not let the solver undo the guard.
                for (j in i..i+2) graded[j] += keep*(source[j]-graded[j])
            }
        }
    }

    /** RMS displacement in 8-bit code values on the actual proxy, not on unused cube corners. */
    fun movement(code: FloatArray, graded: DoubleArray): Double {
        var sum = 0.0
        for (i in code.indices) {
            val d = encode(graded[i])-code[i]
            sum += d*d
        }
        return 255*sqrt(sum/code.size)
    }

    /** Starting point, not a confidence score. Around the old 60% for moderate casts;
     * back off for large changes, poorly separated tones or subject-dominated colours. */
    fun strength(move: Double, toneSpan: Double, referenceChroma: Float): Float {
        val subtle = 10*(1-smooth(1.0,8.0,move))
        val strong = 30*smooth(8.0,32.0,move)
        val narrow = 10*(1-smooth(.08,.35,toneSpan))
        val saturated = 8*smooth(.50,.85,referenceChroma.toDouble())
        return (60 + subtle - strong - narrow - saturated).roundToInt().coerceIn(0,100).toFloat()
    }
}
