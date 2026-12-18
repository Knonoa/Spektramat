package com.spektra.latent.engine

import android.graphics.Bitmap
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/** Private, bounded snapshot of one document. The provider may change or disappear
 * while the photographer is reviewing it; never reopen its URI on approval. */
class CubeDraft private constructor(private val file: File, val info: LutInfo, private val header: String,
                                    private val sha256: String) : AutoCloseable {
    val size get() = info.grid
    val bytes get() = file.length()
    fun id(profile: LutProfile = LutProfile.Default) = profile.id(profile.hash(sha256))
    internal fun open() = file.inputStream()
    enum class Problem { TooLarge, Archive, Shaper, Format, Hald, ThreeDL }
    class Invalid(val problem: Problem) : IOException(problem.name)

    /** A hint is not a color-space detector. Never silently insert a transfer function. */
    fun checkEncoding(displayName: String): Boolean = encoding.containsMatchIn("$displayName\n$header")

    fun proof(image: LinearImage, grade: FloatArray, ev: Float, finish: FloatArray, table: FloatArray,
              profile: LutProfile = LutProfile.Default): Bitmap {
        require(maxOf(image.width, image.height) <= ReferenceMatch.EDGE)
        val out = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        Native.cubeProof(image.id, grade, ev, file.path, profile.wire, finish, table, out)?.let {
            out.recycle()
            throw IOException(it)
        }
        return out
    }

    fun save(name: String): FilmStock = file.inputStream().use { FilmEngine.importCube(it, name) }
    override fun close() { file.delete() }

    companion object {
        const val MAX_BYTES = StockPackage.MAX_CUBE
        private val shaper = Regex("(?im)^[ \\t]*LUT_1D_(?:SIZE|INPUT_RANGE)\\b")
        private val encoding = Regex(
            "(?i)(?:^|[^a-z])(?:[a-z]?[-_ ]?log(?:c[234]?|[2-4]|[-_ ]?m)?(?:(?:to|2)(?:video|rec|bt|srgb)[0-9.]*)?" +
                "|hlg|pq|hdr|aces(?:cg|cc|cct)?|(?:rec|bt)[. _-]?(?:2020|709|1886)|eotf|linear|[vsd][-_. ]?gamut3?)(?:$|[^a-z])"
        )

        /** Caller owns input. Native.validateCube is the same strict parser as import and final print. */
        fun read(cache: File, input: InputStream): CubeDraft {
            val file = File.createTempFile("review-", ".cube", cache)
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(65536)
                var bytes = 0L
                file.outputStream().use { out ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (n == 0) throw IOException("Invalid document stream")
                        bytes += n
                        if (bytes > MAX_BYTES) throw Invalid(Problem.TooLarge)
                        digest.update(buffer, 0, n)
                        out.write(buffer, 0, n)
                    }
                }
                val length = file.inputStream().use { it.read(buffer) }.coerceAtLeast(0)
                val png = length >= 8 && buffer[0] == 0x89.toByte() && buffer[1] == 80.toByte() &&
                    buffer[2] == 78.toByte() && buffer[3] == 71.toByte()
                val header = if (png) "" else String(buffer, 0, length, Charsets.UTF_8).removePrefix("\uFEFF")
                if (header.startsWith("PK\u0003\u0004") || header.startsWith("Rar!") || (length >= 3 && buffer[0] == 0x37.toByte() && buffer[1] == 0x7a.toByte() && buffer[2] == 0xbc.toByte()))
                    throw Invalid(Problem.Archive)
                val info = try { LutInfo.read(file.path) } catch (e: IOException) {
                    throw Invalid(when {
                        png -> Problem.Hald
                        shaper.containsMatchIn(header) -> Problem.Shaper
                        e.message.orEmpty().contains("3dl") -> Problem.ThreeDL
                        else -> Problem.Format
                    })
                }
                return CubeDraft(file, info, header.take(4096), digest.digest().hex())
            } catch (error: Throwable) {
                file.delete()
                throw error
            }
        }
    }
}
