package com.spektra.latent.data

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.res.AssetManager
import android.graphics.Bitmap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.DataInputStream
import java.nio.FloatBuffer
import java.security.MessageDigest

internal val canonBackend: CanonBackend? = CanonRuntime

/** Full ORT CPU, CanonCGT SSL_updated_251111, ONNX contract v1. The only process-wide
 * native object is ORT's shared environment. Release each graph before opening the next. */
private object CanonRuntime : CanonBackend {
    private val imageShape = longArrayOf(1, 3, CanonPixels.SIDE.toLong(), CanonPixels.SIDE.toLong())
    private val styleShape = longArrayOf(1, CanonMatch.DIMENSIONS.toLong())
    private val lutShape = longArrayOf(1, CanonPixels.NODES.toLong(), 3)

    private enum class Graph(val file: String, val length: Int, val sha256: String) {
        ENCODER("embedding.onnx", 9218482, "4d75c323cea652742dd30a93855b83d155440564777ce4e1b986019ff0179559"),
        CANONICALIZER("canonicalizer.onnx", 5819360, "1d0aade0734d6f0f0d15b81bae11f7d850d433d1a3448d92c14dc5525634c34d"),
        RESTYLER("restyler.onnx", 5819355, "fd3c7d84028427f10752f806fc4afe8a4fc88713f4ca441dab0d9f888e459b20");

        val path get() = "canoncgt/$file"

        // The LUT graphs have identical I/O. Pin by role, not just by interface or
        // the manifest that shipped alongside a potentially mismatched export.
        fun read(assets: AssetManager): ByteArray {
            val bytes = ByteArray(length)
            DataInputStream(assets.open(path)).use {
                it.readFully(bytes)
                require(it.read() == -1)
            }
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
            require(hash.indices.all { (hash[it].toInt() and 255) == sha256.substring(it*2, it*2+2).toInt(16) })
            return bytes
        }
    }

    override fun available(assets: AssetManager): Boolean =
        Graph.entries.all { graph -> assets.open(graph.path).use { it.available() == graph.length } } &&
            OrtProvider.CPU in OrtEnvironment.getAvailableProviders()

    override suspend fun encode(assets: AssetManager, references: List<Bitmap>): FloatArray? {
        val seen = mutableSetOf<List<Byte>>()
        val rows = mutableListOf<FloatArray>()
        Graph.ENCODER.withSession(assets) { session ->
            for (reference in references) {
                currentCoroutineContext().ensureActive()
                val proxy = reference.snapshot()
                if (references.size > 1 && !seen.add(proxy.fingerprint())) continue
                rows += session.infer(proxy.tensor())
            }
        }
        return CanonMatch.average(rows)
    }

    override suspend fun fit(assets: AssetManager, source: Bitmap, target: FloatArray): CanonMatch.Luts {
        val proxy = source.snapshot()
        val image = proxy.tensor()
        val sourceStyle = Graph.ENCODER.withSession(assets) { it.infer(image) }
        val first = Graph.CANONICALIZER.withSession(assets) { it.infer(image, sourceStyle) }
        currentCoroutineContext().ensureActive()
        val canonicalImage = proxy.tensor(first)
        val second = Graph.RESTYLER.withSession(assets) { it.infer(canonicalImage, target) }
        return CanonMatch.Luts(first, second)
    }

    private fun Bitmap.snapshot(): CanonPixels {
        require(!isRecycled && config != Bitmap.Config.HARDWARE && colorSpace?.isSrgb == true)
        val w = width; val h = height
        // Callers supply bounded proxies, not full-resolution camera originals.
        require(w in 1..1024 && h in 1..1024)
        val pixels = IntArray(w * h)
        getPixels(pixels, 0, w, 0, 0, w, h)
        return CanonPixels(w, h, pixels)
    }

    private suspend inline fun <T> Graph.withSession(assets: AssetManager, block: (OrtSession) -> T): T {
        currentCoroutineContext().ensureActive()
        val env = OrtEnvironment.getEnvironment()
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(2)
            options.setInterOpNumThreads(1)
            options.setCPUArenaAllocator(false)
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
            env.createSession(read(assets), options).use { session ->
                val inputs = session.inputInfo
                val outputs = session.outputInfo
                val encoder = this == Graph.ENCODER
                require(inputs.size == (if (encoder) 1 else 2) && outputs.size == 1)
                checkTensor(inputs.getValue("image").info as TensorInfo, imageShape)
                if (!encoder) checkTensor(inputs.getValue("style").info as TensorInfo, styleShape)
                val out = outputs.getValue(if (encoder) "embedding" else "lut")
                checkTensor(out.info as TensorInfo, if (encoder) styleShape else lutShape)
                currentCoroutineContext().ensureActive()
                return block(session)
            }
        }
    }

    private fun checkTensor(info: TensorInfo, shape: LongArray) {
        require(info.type == OnnxJavaType.FLOAT && info.shape.contentEquals(shape))
    }

    private fun OrtSession.infer(image: FloatArray, style: FloatArray? = null): FloatArray {
        val env = OrtEnvironment.getEnvironment()
        OnnxTensor.createTensor(env, FloatBuffer.wrap(image), imageShape).use { rgb ->
            style?.let { OnnxTensor.createTensor(env, FloatBuffer.wrap(it), styleShape) }.use { token ->
                val inputs = if (token == null) mapOf("image" to rgb) else mapOf("image" to rgb, "style" to token)
                run(inputs).use { result ->
                    val tensor = result[0] as OnnxTensor
                    checkTensor(tensor.info, if (token == null) styleShape else lutShape)
                    val output = FloatArray(if (token == null) CanonMatch.DIMENSIONS else CanonPixels.NODES * 3)
                    tensor.floatBuffer.get(output)
                    require(if (token == null) CanonMatch.isUnit(output) else output.all { it.isFinite() })
                    return output
                }
            }
        }
    }
}
