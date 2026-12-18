package com.spektra.latent.data

import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.model.Look
import kotlinx.coroutines.*
import java.nio.FloatBuffer
import kotlin.math.*

/** Measurements on linear originals, never on film-graded thumbnails. */
internal data class SceneMeter(val median: Float, val high: Float, val warm: Float?, val magenta: Float?) {
    companion object {
        fun measure(rgb: FloatBuffer): SceneMeter? {
            val size = rgb.remaining()/3
            val light = FloatArray(size); val rb = FloatArray(size); val mg = FloatArray(size)
            var n = 0; var neutral = 0
            repeat(size) {
                val r = rgb.get(); val g = rgb.get(); val b = rgb.get()
                val y = .2126f*r + .7152f*g + .0722f*b
                if (y !in .006f..0.96f || minOf(r,g,b) < 0f) return@repeat
                light[n++] = y
                if (y in .035f..0.78f && minOf(r,g,b) > .68f * maxOf(r,g,b)) {
                    rb[neutral] = ln(r/b)
                    mg[neutral++] = ln(sqrt(r*b)/g)
                }
            }
            if (n < max(48, size/3)) return null
            light.sort(0,n)
            // With too little neutral evidence, only match the exposure.
            val reliable = neutral >= max(32,n/12)
            fun middle(v: FloatArray): Float? {
                if (!reliable) return null
                v.sort(0,neutral)
                return v[neutral/2].takeIf { v[neutral*3/4] - v[neutral/4] < .18f }
            }
            return SceneMeter(light[n/2], light[n*95/100], middle(rb), middle(mg))
        }
    }
}

/** Linearise the actual engine white balance around the reference instead of guessing Kelvin per slider unit. */
internal class SmartMatch(private val source: Look, private val reference: SceneMeter,
                         private val gains: (Float,Float) -> FloatArray = FilmEngine::whiteBalance) {
    private fun derivative(axis: Boolean): Pair<Float, Float> {
        fun at(d: Float): FloatArray = gains(source.temperature + if (axis) d else 0f,
            source.tint + if (axis) 0f else d)
        val a = at(-1f); val b = at(1f)
        val r = ln(b[0]/a[0])*.5f; val g = ln(b[1]/a[1])*.5f; val blue = ln(b[2]/a[2])*.5f
        return (r-blue) to ((r+blue)*.5f-g)
    }
    private val t = derivative(true)
    private val m = derivative(false)

    fun apply(look: Look, target: SceneMeter): Look {
        val delta = (.65f*log2(reference.median/target.median)).coerceIn(-.85f,.85f)
        val headroom = log2(reference.high/target.high).coerceAtLeast(0f)
        val ev = (source.exposure + min(delta,headroom)).coerceIn(-4f,4f)
        var result = look.copy(exposure = (ev*20f).roundToInt()/20f)
        val det = t.first*m.second - m.first*t.second
        if (reference.warm != null && target.warm != null && reference.magenta != null && target.magenta != null && abs(det) > 1e-8f) {
            val x = .6f*(reference.warm-target.warm); val y = .6f*(reference.magenta-target.magenta)
            fun shift(value: Float, d: Float) = (value + d.coerceIn(-18f,18f)).coerceIn(-100f,100f).roundToInt().toFloat()
            result = result.copy(temperature = shift(source.temperature,(x*m.second-y*m.first)/det),
                tint = shift(source.tint,(t.first*y-t.second*x)/det))
        }
        return result
    }
}

/** Sequential and cancellable. No catalogue lock or writes while the user previews the settings. */
internal suspend fun meterPhotos(frames: List<Frame>, progress: (Int) -> Unit): Map<Long, SceneMeter> {
    val readings = mutableMapOf<Long, SceneMeter>()
    for ((i,f) in frames.withIndex()) {
        currentCoroutineContext().ensureActive()
        val reading = withContext(Dispatchers.IO) {
            try {
                Decoder.decode(f.file, 192, f.look.lensShading, f.look.aspect).use {
                    SceneMeter.measure(it.pixels().asFloatBuffer())
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        }
        if (reading != null) readings[f.id] = reading
        progress(i+1)
    }
    return readings
}
