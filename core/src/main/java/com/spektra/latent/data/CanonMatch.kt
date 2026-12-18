package com.spektra.latent.data

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import com.spektra.latent.engine.ReferenceAnalysis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.sqrt

/** Optional CanonCGT inference. Supply oriented, opaque SDR sRGB software proxies
 * (long edge <= 1024 px). The caller owns them and must keep them unchanged until return. */
internal object CanonMatch {
    const val DIMENSIONS = 64

    /** Two absolute, unclipped 17鲁 tables. RGB channel c at ((b*17 + g)*17 + r)*3 + c. */
    class Luts(val canonicalizer: FloatArray, val restyler: FloatArray)

    // A single attention pass can use tens of MiB. Serialize even independent batch jobs.
    private val gate = Mutex()

    /** Packaging/native availability, not a guarantee of a successful fit. No sessions opened. */
    fun isAvailable(context: Context): Boolean = optional { canonBackend?.available(context.assets) } == true

    suspend fun embedding(context: Context, reference: Bitmap): FloatArray? = embedding(context, listOf(reference))

    /** One vote per distinct image. An unreadable or invalid input fails the entire set. */
    suspend fun embedding(context: Context, references: List<Bitmap>): FloatArray? = inference {
        if (references.size !in 1..ReferenceAnalysis.MAX_IMAGES) null else encode(context.assets, references)
    }

    /** For 1–12 distinct images; streaming callers must reject the set if any encoding failed. */
    fun average(embeddings: List<FloatArray>): FloatArray? {
        if (embeddings.size !in 1..ReferenceAnalysis.MAX_IMAGES || !embeddings.all(::isUnit)) return null
        if (embeddings.size == 1) return embeddings.single().copyOf()
        val mean = DoubleArray(DIMENSIONS) { i -> embeddings.sumOf { it[i].toDouble() } / embeddings.size }
        val norm = sqrt(mean.sumOf { it * it })
        if (norm < .1) return null // Opposing styles do not define a stable direction.
        return FloatArray(DIMENSIONS) { (mean[it] / norm).toFloat() }
    }

    internal fun isUnit(values: FloatArray): Boolean = values.size == DIMENSIONS &&
        abs(sqrt(values.sumOf { it.toDouble() * it }) - 1.0) <= 2e-5

    suspend fun predict(context: Context, source: Bitmap, embedding: FloatArray): Luts? = inference {
        if (embedding.size != DIMENSIONS) return@inference null
        val target = embedding.copyOf()
        if (isUnit(target)) fit(context.assets, source, target) else null
    }

    private suspend fun <T> inference(block: suspend CanonBackend.() -> T?): T? {
        currentCoroutineContext().ensureActive()
        val backend = canonBackend ?: return null
        return withContext(Dispatchers.Default) {
            gate.withLock {
                ensureActive()
                val result = optional { backend.block() }
                ensureActive()
                result
            }
        }
    }

    // A missing ABI, corrupt model, failed native allocation or invalid tensor must never
    // publish a partial pair or an identity substitute. Cancellation is not a failed fit.
    private inline fun <T> optional(block: () -> T): T? = try { block() }
    catch (e: CancellationException) { throw e }
    catch (_: LinkageError) { null }
    catch (_: OutOfMemoryError) { null }
    catch (_: Exception) { null }
}

/** Only the opt-in source set links against ORT. No session or context escapes an operation. */
internal interface CanonBackend {
    fun available(assets: AssetManager): Boolean
    suspend fun encode(assets: AssetManager, references: List<Bitmap>): FloatArray?
    suspend fun fit(assets: AssetManager, source: Bitmap, target: FloatArray): CanonMatch.Luts
}
