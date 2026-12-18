package com.spektra.latent.engine

import kotlin.math.*

/** Observable properties of the *fitting* area, not probabilities. Histograms
 * have the same weighting as the solver: one vote per pair, not per pixel. */
data class FitEvidence(
    val trainingCells: Int, val pairs: Int, val minAgreement: Double, val minCells: Int,
    val shadows: Int, val midtones: Int, val highlights: Int,
    val tones: Int, val hues: Int, val coloured: Int,
) {
    val narrowTones get() = tones < 6
    val narrowColour get() = hues < 3 || coloured < 10
    val sparse get() = minCells < 100
    val weakStructure get() = minAgreement < .80
    val missingZone get() = minOf(shadows, midtones, highlights) < 5
    val limited get() = narrowTones || narrowColour || sparse || weakStructure || missingZone

    internal companion object {
        fun measure(pairs: List<PatchPair>): FitEvidence {
            val tone = DoubleArray(16); val hue = DoubleArray(8); val zones = DoubleArray(3)
            var cells = 0; var least = Int.MAX_VALUE
            for (pair in pairs) {
                val n = pair.validation.count { !it }; val strata = pair.source.size / pair.target.size
                cells += n; least = min(least,n)
                val w = 1.0/(pairs.size*n*strata)
                for (cell in pair.validation.indices) if (!pair.validation[cell]) for (s in 0 until strata) {
                    val i = (cell*strata+s)*3
                    val r = pair.source[i]; val g = pair.source[i+1]; val b = pair.source[i+2]
                    val l = .2126*r + .7152*g + .0722*b
                    tone[(16*l).toInt().coerceAtMost(15)] += w
                    zones[(3*l).toInt().coerceAtMost(2)] += w
                    if (maxOf(r,g,b)-minOf(r,g,b) >= .05f) {
                        val angle = atan2((b-g).toDouble(),(r-g).toDouble())
                        hue[((angle+PI)*4/PI).toInt() % 8] += w
                    }
                }
            }
            val dark = (100*zones[0]).roundToInt()
            // Both ends can round up at a half-percent boundary.
            val light = (100*zones[2]).roundToInt().coerceAtMost(100-dark)
            return FitEvidence(cells,pairs.size,pairs.minOf { it.agreement },least,dark,100-dark-light,light,
                tone.count { it >= .015 },hue.count { it >= .015 },(100*hue.sum()).roundToInt())
        }
    }
}

/** Per-fit policy. A weak direction stays at its neutral value on every pass.
 * Never infer data support from a diagonal that already contains the prior. */
internal class FitGuard(val evidence: FitEvidence) {
    private val active = BooleanArray(9) { true }
    var weakDirections = false
        private set
    val count get() = active.count { it }
    val limited get() = evidence.limited || weakDirections
    operator fun get(i: Int) = active[i]

    init {
        if (evidence.tones < 4) throw PairFailure(PairFailure.Reason.TONES)
        if (evidence.narrowColour) active[7] = false
        if (evidence.narrowTones) {
            // Do not explain a thin slice of the tone curve with an EV shift
            // and compensating slope or unobserved end-zone colours.
            for (j in intArrayOf(0,1,4,5,6,8)) active[j] = false
        }
    }

    /** Pivoted Cholesky on the unregularized, range-scaled J'WJ. Each pivot
     * measures sensitivity remaining after projecting out the stronger columns.
     * Freeze if a full-range change adds < .001 RMS or < 1% of the strongest. */
    fun constrain(lhs: Array<DoubleArray>) {
        val m = Array(9) { i -> DoubleArray(9) { j -> lhs[i][j]*PairedFit.bound(i)*PairedFit.bound(j) } }
        val remaining = active.indices.filter { active[it] }.toMutableList()
        val threshold = max(1e-6, remaining.maxOf { m[it][it] }*1e-4)
        while (remaining.isNotEmpty()) {
            val p = remaining.maxBy { m[it][it] }
            val pivot = m[p][p]
            if (pivot < threshold) {
                weakDirections = true
                for (i in remaining) active[i] = false
                if (count == 0) throw PairFailure(PairFailure.Reason.TONES)
                return
            }
            remaining.remove(p)
            for (i in remaining) for (j in remaining) m[i][j] -= m[i][p]*m[p][j]/pivot
        }
    }
}
