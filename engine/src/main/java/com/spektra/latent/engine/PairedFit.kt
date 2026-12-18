package com.spektra.latent.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import kotlin.math.*

/** Solve the augmented positive-definite normal equations in place, after ridge regularization. */
internal fun solveNormal(m: Array<DoubleArray>): DoubleArray {
    val n = m.size
    for (j in 0 until n) {
        val pivot = m[j][j]
        require(pivot.isFinite() && pivot > 0)
        for (i in j+1 until n) {
            val factor = m[i][j]/pivot
            for (k in j..n) m[i][k] -= m[j][k]*factor
        }
    }
    val result = DoubleArray(n)
    for (i in n-1 downTo 0) result[i] = (m[i][n] - (i+1 until n).sumOf { m[i][it]*result[it] })/m[i][i]
    return result
}

/** Matched sRGB source samples and target patch means. No photo IDs or originals. */
class PatchPair private constructor(
    val source: FloatArray, val target: FloatArray, val validation: BooleanArray,
    val agreement: Double, internal val ambiguous: Boolean,
) {
    companion object {
        const val GRID = 16
        const val MAX_PAIRS = 6
        val trainingCapacity = (0 until GRID*GRID).count { !holdout(it) }
        internal fun holdout(cell: Int) = (cell%GRID + 2*(cell/GRID))%5 == 0

        internal fun cell(index: Int, w: Int, h: Int) = (index/w*GRID/h)*GRID + index%w*GRID/w
        internal fun edge(index: Int, size: Int) = (index*size+GRID-1)/GRID
        private fun area(cell: Int, w: Int, h: Int): Int {
            val x = cell%GRID; val y = cell/GRID
            return (edge(x+1,w)-edge(x,w))*(edge(y+1,h)-edge(y,h))
        }

        /** Target patch means. Require at least half the actual cell area. */
        fun patches(width: Int, height: Int, pixels: IntArray): FloatArray {
            require(width >= GRID*2 && height >= GRID*2 && width*height == pixels.size)
            val result = FloatArray(GRID*GRID*3)
            val counts = IntArray(GRID*GRID)
            for (y in 0 until height) for (x in 0 until width) {
                val argb = pixels[y*width+x]
                if ((argb ushr 24) < 224) continue
                val i = (y*GRID/height)*GRID + x*GRID/width
                counts[i]++
                for (c in 0..2) result[3*i+c] += ((argb ushr (16-8*c)) and 255).toFloat()
            }
            for (i in counts.indices) for (c in 0..2) result[3*i+c] =
                if (2*counts[i] < area(i,width,height)) Float.NaN else result[3*i+c]/(255f*counts[i])
            return result
        }

        const val STRATA = 8

        /** A nonlinear stock applied to an average colour is not the average print.
         * Keep luminance strata for tonal detail. Where chromatic variation
         * dominates, use RGB median cut to avoid mixing equally bright hues.
         * Fractional boundary pixels preserve the mean even for small cells. */
        fun sourcePatches(width: Int, height: Int, pixels: IntArray): FloatArray {
            require(width >= GRID*2 && height >= GRID*2 && width*height == pixels.size)
            val result = FloatArray(GRID*GRID*3*STRATA)
            val tile = LongArray(((width+GRID-1)/GRID)*((height+GRID-1)/GRID))
            for (cell in 0 until GRID*GRID) {
                val cx = cell%GRID; val cy = cell/GRID
                var n = 0
                for (y in edge(cy,height) until edge(cy+1,height)) for (x in edge(cx,width) until edge(cx+1,width)) {
                    val p = pixels[y*width+x]
                    if ((p ushr 24) < 224) continue
                    val luma = 54*(p ushr 16 and 255) + 183*(p ushr 8 and 255) + 19*(p and 255)
                    tile[n++] = (luma.toLong() shl 24) or (p.toLong() and 0xffffff)
                }
                val start = cell*3*STRATA
                if (2*n < area(cell,width,height)) {
                    result.fill(Float.NaN, start, start+3*STRATA)
                    continue
                }
                if (mostlyChroma(tile, n)) partition(tile, 0, n, STRATA) else tile.sort(0,n)
                for (s in 0 until STRATA) {
                    val lo = s*n; val hi = lo+n
                    for (i in lo/STRATA..(hi-1)/STRATA) {
                        val weight = min(hi,(i+1)*STRATA) - max(lo,i*STRATA)
                        for (c in 0..2) result[start+3*s+c] += weight * ((tile[i].toInt() ushr (16-8*c)) and 255).toFloat()
                    }
                    for (c in 0..2) result[start+3*s+c] /= 255f*n
                }
            }
            return result
        }

        // Compare centred RGB variance along the neutral axis (1,1,1)/sqrt(3)
        // with the variance in its orthogonal plane. Use only this source cell.
        private fun mostlyChroma(tile: LongArray, n: Int): Boolean {
            var r = 0L; var g = 0L; var b = 0L
            var rgb2 = 0L; var tone2 = 0L
            for (i in 0 until n) {
                val p = tile[i].toInt()
                val x = p ushr 16 and 255; val y = p ushr 8 and 255; val z = p and 255
                r += x; g += y; b += z
                rgb2 += x*x + y*y + z*z
                tone2 += (x+y+z)*(x+y+z)
            }
            val total = n*rgb2 - r*r - g*g - b*b
            val tone = n*tone2 - (r+g+b)*(r+g+b)
            return 3*total > 2*tone
        }

        // Sort on the widest RGB axis, with packed RGB as a deterministic tie breaker.
        // Subdivide only whole pixels; fractional weights are applied after ordering.
        private fun partition(tile: LongArray, start: Int, end: Int, groups: Int) {
            if (groups == 1 || end - start < 2) return
            var axis = 0; var widest = 0
            for (shift in 0..16 step 8) {
                var lo = 255; var hi = 0
                for (i in start until end) {
                    val v = (tile[i].toInt() ushr shift) and 255
                    lo = min(lo, v); hi = max(hi, v)
                }
                if (hi - lo > widest) { widest = hi - lo; axis = shift }
            }
            if (widest == 0) return
            for (i in start until end) {
                val rgb = tile[i] and 0xffffff
                tile[i] = (((rgb ushr axis) and 255) shl 24) or rgb
            }
            tile.sort(start, end)
            val mid = (start + end) / 2
            partition(tile, start, mid, groups / 2)
            partition(tile, mid, end, groups / 2)
        }

        /** Intersect masks before reducing either image. No original, path or
         * validation pixel enters the learned start. */
        fun match(source: PairProxy, target: PairProxy, net: ReferenceNet? = null): Pair<PatchPair, DoubleArray?> {
            val ratio = (source.width.toDouble()*target.height)/(source.height.toDouble()*target.width)
            if (max(ratio,1/ratio) > 1.03) throw PairFailure(PairFailure.Reason.ASPECT)
            val w = min(source.width, target.width); val h = min(source.height, target.height)
            val x = source.sample(w,h); val y = target.sample(w,h)
            fun usable(p: Int) = p ushr 24 >= 224 && (p ushr 16 and 255) in 1..254 &&
                (p ushr 8 and 255) in 1..254 && (p and 255) in 1..254
            for (i in x.indices) if (!usable(x[i]) || !usable(y[i])) { x[i] = 0; y[i] = 0 }
            val training = BooleanArray(GRID*GRID)
            val pair = align(sourcePatches(w,h,x), patches(w,h,y), training) {
                PairRegistration.detail(x,y,w,h,training)
            }
            // Averaging a dithered two-level source into strata can invent
            // several intermediate tones. Check the actual training pixels too.
            val tones = IntArray(16)
            var count = 0
            for (i in x.indices) {
                if (!training[cell(i,w,h)] || x[i] == 0) { y[i] = 0; continue }
                val p = x[i]
                val luma = .2126*(p ushr 16 and 255) + .7152*(p ushr 8 and 255) + .0722*(p and 255)
                tones[(16*luma/255).toInt()]++
                count++
            }
            if (tones.count { it >= .015*count } < 4 || FitEvidence.measure(listOf(pair)).tones < 4)
                throw PairFailure(PairFailure.Reason.TONES)
            if (pair.ambiguous) throw PairFailure(PairFailure.Reason.TEXTURE)
            return pair to net?.predict(y,w,paired = true)
        }

        /** Reduced grids can still be used for point/solver tests. Ambiguous
         * grids are never eligible for a material fit, even without proxies. */
        fun align(a: FloatArray, b: FloatArray): PatchPair = align(a,b,BooleanArray(GRID*GRID),null)

        private fun align(a: FloatArray, b: FloatArray, training: BooleanArray, detail: (() -> Double)?): PatchPair {
            require(b.size == GRID*GRID*3 && (a.size == b.size || a.size == STRATA*b.size))
            val strata = a.size / b.size
            val src = FloatArray(a.size); val dst = FloatArray(b.size)
            val validation = BooleanArray(GRID*GRID)
            val left = DoubleArray(training.size) { Double.NaN }; val right = left.copyOf()
            var valid = 0; var n = 0
            var sx = 0.0; var sy = 0.0; var xx = 0.0; var yy = 0.0; var xy = 0.0
            fun luma(v: FloatArray, i: Int) = .2126*v[i] + .7152*v[i+1] + .0722*v[i+2]
            for (k in 0 until GRID*GRID) {
                val i = k*3
                if ((i until i+3).any { b[it] !in 0f..1f } ||
                    (i*strata until (i+3)*strata).any { a[it] !in 0f..1f }) continue
                val x = (0 until strata).sumOf { luma(a,i*strata+it*3) }/strata
                val y = luma(b,i)
                if (x !in 0.02..0.98 || y !in 0.01..0.99) continue
                a.copyInto(src, valid*3*strata, i*strata, (i+3)*strata)
                b.copyInto(dst, valid*3, i, i+3)
                val check = holdout(k)
                validation[valid++] = check
                if (!check) {
                    n++; sx += x; sy += y; xx += x*x; yy += y*y; xy += x*y
                    left[k] = x; right[k] = y; training[k] = true
                }
            }
            if (n < 40) throw PairFailure(PairFailure.Reason.COVERAGE)
            val vx = xx/n - (sx/n).pow(2); val vy = yy/n - (sy/n).pow(2)
            if (vx <= .001 || vy <= .0004) throw PairFailure(PairFailure.Reason.TONES)
            if ((xy/n - sx*sy/(n*n))/sqrt(vx*vy) <= .67) throw PairFailure(PairFailure.Reason.ALIGNMENT)
            val spatial = PairRegistration.check(left, right)
            val agreement = min(spatial.agreement, detail?.invoke() ?: 1.0)
            return PatchPair(src.copyOf(valid*3*strata), dst.copyOf(valid*3), validation.copyOf(valid),
                agreement, spatial.ambiguous || agreement == 0.0)
        }
    }
}

/** Small, bounded inverse problem. Fit two colour ratios per zone, curve slope,
 * layer separation and log-exposure shift against the actual material response.
 * The holdout is not used in the Jacobian, line search, or choice of strength. */
object PairedFit {
    data class Score(val baseline: Float, val fitted: Float, val checks: Int, val worst: Float = fitted) {
        val available get() = checks >= 8 && baseline.isFinite() && fitted.isFinite() && worst.isFinite()
    }
    data class Comparison(val cold: Float, val warm: Float, val choseWarm: Boolean) {
        val available get() = cold.isFinite() && warm.isFinite()
    }
    enum class Confidence { UNCHECKED, NO_GAIN, LARGE_ERROR, LIMITED, SUPPORTED }
    data class Result(val model: ReferenceModel, val score: Score, val comparison: Comparison?,
                      val evidence: FitEvidence, val active: Int, val atLimit: Boolean) {
        val guarded get() = evidence.limited || active < N

        /** Display only: never used for selecting an initialisation or a model. */
        fun confidence(current: Score): Confidence = when {
            !current.available -> Confidence.UNCHECKED
            current.fitted >= current.baseline -> Confidence.NO_GAIN
            current.worst > 10f -> Confidence.LARGE_ERROR
            guarded || atLimit || current.fitted > 5f || current.baseline-current.fitted < .5f -> Confidence.LIMITED
            else -> Confidence.SUPPORTED
        }
    }
    internal fun bound(index: Int) = limits[index]
    private const val N = 9
    private const val FINE = .012
    private const val RELAX = .1
    private const val DAMPING = .00001
    private fun ridge(j: Int) = .000018/(limits[j]*limits[j])
    private val limits = doubleArrayOf(1.7,1.7,1.7,1.7,1.7,1.7,.36,.23,1.5)

    class Samples(val pairs: List<PatchPair>, seed: DoubleArray? = null, private val seedAsset: String? = null) {
        init { require(pairs.size in 1..PatchPair.MAX_PAIRS) }
        val evidence = FitEvidence.measure(pairs)
        private val seed = seed?.copyOf()
        internal fun seedFor(base: FilmStock) = seed?.takeIf { seedAsset != null &&
            seedAsset == ReferenceNet.assetFor(base) && it.size == N && it.indices.all { j -> abs(it[j]) <= limits[j] } }

        val input = flatten { it.source }
        private val output = flatten { it.target }

        private fun flatten(values: (PatchPair) -> FloatArray): FloatArray {
            val result = FloatArray(pairs.sumOf { values(it).size })
            var start = 0
            for (pair in pairs) {
                val v = values(pair)
                v.copyInto(result, start)
                start += v.size
            }
            return result
        }

        private val weight = DoubleArray(output.size)
        private val holdout = DoubleArray(output.size)

        // Compact training and holdout points separately. No holdout colour,
        // even a duplicate of its neighbour, can change a native training batch.
        private inner class Points(check: Boolean) {
            private val offsets = IntArray(input.size/3) { -1 }
            private val compact: FloatArray
            init {
                var end = 0; var point = 0
                val points = FloatArray(input.size)
                for (pair in pairs) {
                    val strata = pair.source.size / pair.target.size
                    for (test in pair.validation) repeat(strata) {
                        val src = point*3
                        if (test == check) {
                            // A flat colour often occupies several consecutive strata.
                            if (end == 0 || input[src] != points[end-3] || input[src+1] != points[end-2] ||
                                input[src+2] != points[end-1]) {
                                input.copyInto(points, end, src, src+3)
                                end += 3
                            }
                            offsets[point] = end-3
                        }
                        point++
                    }
                }
                compact = points.copyOf(end)
            }

            fun render(base: FilmStock, model: ReferenceModel?, strength: Float = 1f) =
                average(StockLab.points(base, compact, model, strength), offsets)
        }
        private val training = Points(check = false)
        private val validation = Points(check = true)
        internal fun train(base: FilmStock, model: ReferenceModel) = training.render(base, model)

        /** Average the *rendered* strata, not their input colours. */
        fun reduce(response: FloatArray): FloatArray {
            require(response.size == input.size)
            return if (input.size == output.size) response else average(response, null)
        }

        private fun average(response: FloatArray, offsets: IntArray?): FloatArray {
            val result = FloatArray(output.size)
            var src = 0; var dst = 0
            for (pair in pairs) {
                val n = pair.source.size / pair.target.size
                for (cell in pair.validation.indices) {
                    repeat(n) {
                        val offset = offsets?.get(src) ?: (3*src)
                        if (offset >= 0) for (c in 0..2) result[dst+c] += response[offset+c] / n
                        src++
                    }
                    dst += 3
                }
            }
            return result
        }
        init {
            var k = 0
            for (pair in pairs) {
                val count = pair.validation.count { it }
                for (test in pair.validation) repeat(3) {
                    if (test) holdout[k] = 1.0/(count*3*pairs.size)
                    else weight[k] = 1.0/((pair.validation.size-count)*3*pairs.size)
                    k++
                }
            }
        }
        private val checks = pairs.sumOf { pair -> pair.validation.count { it } }
        val canCheck = pairs.all { pair -> pair.validation.count { it } >= 8 }

        fun error(prediction: FloatArray): Float {
            require(prediction.size == output.size)
            if (!canCheck) return Float.NaN
            return prediction.indices.sumOf { i ->
                if (holdout[i] == 0.0) 0.0 else abs(prediction[i]-output[i])*holdout[i]
            }.toFloat()*255f
        }
        // A missing validation region only suppresses the report. It cannot
        // remove a training pair, change the guard, or trigger a route switch.
        internal fun validationError(base: FilmStock, model: ReferenceModel?) = error(validation.render(base, model))

        fun score(base: FilmStock, model: ReferenceModel, strength: Float): Score {
            if (canCheck) try {
                return measure(base, model, strength)
            } catch (_: IOException) {
                // labPoints failed on the holdout only. Keep the chosen material.
            }
            return Score(Float.NaN, Float.NaN, checks)
        }

        private fun measure(base: FilmStock, model: ReferenceModel, strength: Float): Score {
            val baseline = validationError(base, null)
            val prediction = validation.render(base, model, strength)
            var i = 0
            val worst = pairs.maxOf { pair ->
                val end = i + pair.target.size
                var sum = 0.0
                while (i < end) {
                    if (holdout[i] > 0) sum += abs(prediction[i]-output[i])*holdout[i]
                    i++
                }
                sum*pairs.size*255
            }
            return Score(baseline, error(prediction), checks, worst = worst.toFloat())
        }

        // Tighten Huber only when a majority of the training weight already
        // fits within the final band in all three channels of the same cell.
        private fun closeFit(y: FloatArray): Boolean {
            var close = 0.0
            for (i in y.indices step 3) {
                if (weight[i] == 0.0) continue
                if ((i..i+2).all { abs(y[it]-output[it]) <= FINE }) close += 3*weight[i]
            }
            return close > .5
        }

        internal fun loss(y: FloatArray, threshold: Double = .07) = y.indices.sumOf { i ->
            if (weight[i] == 0.0) return@sumOf 0.0
            val d = abs(y[i]-output[i]).toDouble()
            weight[i] * (if (d <= threshold) d*d else threshold*(2*d-threshold))
        }

        suspend fun solve(render: (DoubleArray) -> FloatArray, progress: suspend (Int) -> Unit,
                          initial: DoubleArray = DoubleArray(N)): DoubleArray =
            optimize(render, progress, initial).first

        // Retain the accepted response for route selection, including early exits where
        // the last trial rendered may have been rejected.
        internal suspend fun optimize(render: (DoubleArray) -> FloatArray, progress: suspend (Int) -> Unit,
                                      initial: DoubleArray = DoubleArray(N), guard: FitGuard? = null): Pair<DoubleArray, FloatArray> {
            require(initial.size == N && initial.indices.all { abs(initial[it]) <= limits[it] })
            var p = initial.copyOf()
            var y = render(p)
            for (pass in 0 until 3) {
                currentCoroutineContext().ensureActive()
                val refine = pass > 0 && closeFit(y)
                val threshold = if (!refine) .07 else if (pass == 1) .025 else FINE
                val currentLoss = loss(y, threshold)
                if (currentLoss == 0.0) break
                val jac = Array(N) { j ->
                    currentCoroutineContext().ensureActive()
                    if (guard != null && !guard[j]) return@Array DoubleArray(y.size)
                    val h = if (p[j] > 0) -.035 else .035
                    val trial = render(p.copyOf().apply { this[j] += h })
                    progress(pass*(N+1)+j+1)
                    DoubleArray(y.size) { (trial[it]-y[it])/h }
                }
                val lhs = Array(N) { DoubleArray(N+1) }
                for (i in y.indices) {
                    if (weight[i] == 0.0) continue
                    val d = (output[i]-y[i]).toDouble()
                    val w = weight[i] * min(1.0, threshold/max(.00001, abs(d)))
                    for (j in 0 until N) {
                        val f = jac[j][i]*w
                        for (k in 0 until N) lhs[j][k] += f*jac[k][i]
                        lhs[j][N] += f*d
                    }
                }
                // Ridge towards the neutral prior keeps poorly observed zones stable.
                if (pass == 0) guard?.constrain(lhs)
                if (guard != null) for (j in 0 until N) if (!guard[j]) {
                    lhs[j].fill(0.0)
                    for (k in 0 until N) lhs[k][j] = 0.0
                }
                val factor = if (refine && guard?.limited != true && observable(lhs)) RELAX else 1.0
                for (j in 0 until N) {
                    val prior = ridge(j)*factor
                    lhs[j][j] += prior + DAMPING*factor
                    lhs[j][N] -= prior*p[j]
                }
                val step = solveNormal(lhs)
                var improved = false
                for (scale in listOf(1.0, .45, .15)) {
                    currentCoroutineContext().ensureActive()
                    val trial = DoubleArray(N) { (p[it]+scale*step[it]).coerceIn(-limits[it], limits[it]) }
                    val next = render(trial)
                    if (loss(next, threshold) < currentLoss) { p = trial; y = next; improved = true; break }
                }
                progress((pass+1)*(N+1))
                if (!improved) break
            }
            return p to y
        }
    }

    // Do not relax the prior if a direction has less curvature in the
    // training data than in the proposed reduced regularizer (H - R > 0).
    private fun observable(lhs: Array<DoubleArray>): Boolean {
        val m = Array(N) { lhs[it].copyOf(N) }
        for (j in 0 until N) {
            val pivot = m[j][j] - RELAX*(ridge(j) + DAMPING)
            if (pivot <= 0) return false
            for (i in j+1 until N) {
                val factor = m[i][j]/pivot
                for (k in j+1 until N) m[i][k] -= m[j][k]*factor
            }
        }
        return true
    }

    fun material(p: DoubleArray, count: Int, paired: Boolean = false): ReferenceModel {
        require(p.size == N && p.indices.all { abs(p[it]) <= limits[it] })
        val colors = FloatArray(9)
        for (z in 0..2) {
            val r = exp(p[z*2]); val b = exp(p[z*2+1]); val peak = maxOf(1.0, r, b)
            colors[z*3] = (r/peak).toFloat(); colors[z*3+1] = (1/peak).toFloat(); colors[z*3+2] = (b/peak).toFloat()
        }
        return ReferenceModel(Native.estimateSpectra(colors).toList(), (.64+p[6]).toFloat(),
            (.23+p[7]).toFloat(), count, p[8].toFloat(), paired)
    }

    private class WarmRenderFailure(cause: Exception) : Exception(cause)

    suspend fun fit(samples: Samples, base: FilmStock, progress: suspend (Int) -> Unit): Result {
        fun make(p: DoubleArray) = material(p, samples.pairs.size, paired = true)
        fun render(p: DoubleArray) = samples.train(base, make(p))
        if (samples.pairs.any { it.ambiguous }) throw PairFailure(PairFailure.Reason.TEXTURE)
        val guard = FitGuard(samples.evidence)
        currentCoroutineContext().ensureActive()
        val (cold, a) = samples.optimize(::render, progress, guard = guard)
        val seed = if (guard.limited) null else samples.seedFor(base)
        val warm = if (seed == null) null else try {
            // Scope the recovery to the optional forward pass. In particular,
            // caller exceptions (progress, cancellation) must still propagate.
            samples.optimize({ p ->
                try { render(p) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (failure: Exception) { throw WarmRenderFailure(failure) }
            }, { progress(30+it) }, seed)
        } catch (_: WarmRenderFailure) { null }
        // Lock the selection before looking at any holdout errors.
        val useWarm = warm != null && samples.loss(warm.second) < samples.loss(a)
        val p = if (useWarm) checkNotNull(warm).first else cold
        currentCoroutineContext().ensureActive()
        val model = make(p)
        val score = samples.score(base, model, 1f)
        val comparison = warm?.let {
            currentCoroutineContext().ensureActive()
            val other = if (!score.available) Float.NaN else try {
                samples.validationError(base, make(if (useWarm) cold else it.first))
            } catch (_: IOException) { Float.NaN }
            if (useWarm) Comparison(other, score.fitted, true) else Comparison(score.fitted, other, false)
        }
        return Result(model,score,comparison,samples.evidence,guard.count,
            p.indices.any { abs(p[it]) >= .99*limits[it] })
    }
}
