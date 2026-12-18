package com.spektra.latent.data

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.PairFailure
import com.spektra.latent.engine.PairProxy
import com.spektra.latent.engine.PairedFit
import com.spektra.latent.engine.PatchPair
import com.spektra.latent.engine.ReferenceAnalysis
import com.spektra.latent.engine.ReferenceModel
import com.spektra.latent.engine.ReferenceNet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.math.max

/** Analysis only: decode one bounded display-sRGB proxy at a time. The chosen
 * documents never enter the photo library, cache, model metadata or logs. */
internal object ReferencePhotos {
    private const val EDGE = 384

    data class Drafts(val classic: ReferenceModel, val learned: ReferenceModel?, val asset: String?)

    suspend fun analyze(resolver: ContentResolver, images: List<Uri>, progress: (Int) -> Unit) =
        drafts(resolver, images, null, progress).classic

    // Keep at most twelve 384 px sRGB proxies while this sheet is open. They are the
    // exact deduplicated samples used by the spectral analysis, not tiny UI crops.
    data class MatchReferences(val model: ReferenceModel, val thumbnails: List<Bitmap>)

    suspend fun forMatch(resolver: ContentResolver, images: List<Uri>, progress: (Int) -> Unit): MatchReferences {
        val thumbnails = mutableListOf<Bitmap>()
        val seen = mutableSetOf<List<Byte>>()
        val stats = measure(resolver, images, progress) { pixels, bitmap ->
            val bytes = java.nio.ByteBuffer.allocate(pixels.size*4+8)
            bytes.putInt(bitmap.width).putInt(bitmap.height).asIntBuffer().put(pixels)
            if (!seen.add(java.security.MessageDigest.getInstance("SHA-256").digest(bytes.array()).toList())) false
            else {
                thumbnails += bitmap.copy(Bitmap.Config.ARGB_8888, false)
                true
            }
        }
        return MatchReferences(FilmEngine.estimateReference(stats), thumbnails)
    }

    private suspend fun measure(resolver: ContentResolver, images: List<Uri>, progress: (Int) -> Unit,
                                accept: (IntArray, Bitmap) -> Boolean): ReferenceAnalysis {
        require(images.size in 1..ReferenceAnalysis.MAX_IMAGES)
        val stats = images.mapIndexedNotNull { index, uri ->
            progress(index + 1)
            withContext(Dispatchers.IO) {
                val bitmap = decode(resolver, uri)
                try {
                    currentCoroutineContext().ensureActive()
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    if (accept(pixels, bitmap)) ReferenceAnalysis.image(pixels) else null
                } finally { bitmap.recycle() }
            }
        }
        return ReferenceAnalysis.combine(stats)
    }

    suspend fun drafts(resolver: ContentResolver, images: List<Uri>, net: ReferenceNet?, progress: (Int) -> Unit): Drafts {
        val predictions = mutableListOf<DoubleArray>()
        val stats = measure(resolver, images, progress) { pixels, bitmap ->
            net?.predict(pixels, bitmap.width)?.let(predictions::add)
            true
        }
        val classic = FilmEngine.estimateReference(stats)
        // Failure to construct the optional spectrum must not discard a valid
        // classic estimate or be reported as a photo decoding failure.
        val learned = if (predictions.size != images.size) null else try {
            PairedFit.material(ReferenceNet.average(predictions), images.size)
        } catch (_: IOException) { null }
        catch (_: IllegalArgumentException) { null }
        return Drafts(classic, learned, net?.asset)
    }

    suspend fun pairs(resolver: ContentResolver, images: List<Uri>, net: ReferenceNet? = null, progress: (Int) -> Unit): PairedFit.Samples {
        require(images.size % 2 == 0 && images.size/2 in 1..PatchPair.MAX_PAIRS)
        val seen = mutableSetOf<Uri>()
        val predictions = mutableListOf<DoubleArray>()
        val matches = images.chunked(2).mapIndexed { index, pair ->
            progress(index+1)
            if (!seen.add(pair[0]) || !seen.add(pair[1])) throw PairFailure(PairFailure.Reason.DUPLICATE)
            withContext(Dispatchers.IO) {
                suspend fun read(uri: Uri): PairProxy {
                    currentCoroutineContext().ensureActive()
                    val bitmap = decode(resolver, uri)
                    try {
                        currentCoroutineContext().ensureActive()
                        val w = bitmap.width; val h = bitmap.height
                        val pixels = IntArray(w*h)
                        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                        return PairProxy(w,h,pixels)
                    } finally { bitmap.recycle() }
                }
                val (match, seed) = PatchPair.match(read(pair[0]),read(pair[1]),net)
                seed?.let(predictions::add)
                match
            }
        }
        val seed = if (predictions.size == matches.size) ReferenceNet.average(predictions) else null
        return PairedFit.Samples(matches,seed,net?.asset)
    }

    /** Bounded, oriented sRGB decode for the photo picker, without importing the document. */
    internal fun decode(resolver: ContentResolver, uri: Uri, maxEdge: Int = EDGE): Bitmap {
        require(maxEdge > 0)
        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetColorSpace(srgb)
                val size = info.size
                val edge = max(size.width, size.height)
                if (edge > maxEdge) decoder.setTargetSize(max(1, (size.width.toLong()*maxEdge/edge).toInt()),
                    max(1, (size.height.toLong()*maxEdge/edge).toInt()))
            }
        }
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true; inPreferredColorSpace = srgb }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        require(options.outWidth > 0 && options.outHeight > 0)
        options.inJustDecodeBounds = false
        options.inSampleSize = 1
        while (max(options.outWidth, options.outHeight) / options.inSampleSize > maxEdge)
            options.inSampleSize *= 2
        val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IOException("Unreadable image")
        // BitmapFactory (API 26–27) does not apply EXIF orientation; paired patches need it.
        val exif = try { resolver.openInputStream(uri)?.use { ExifInterface(it) } } catch (_: IOException) { null }
        if (exif == null || (!exif.isFlipped && exif.rotationDegrees == 0)) return bitmap
        val matrix = android.graphics.Matrix().apply {
            if (exif.isFlipped) postScale(-1f, 1f)
            postRotate(exif.rotationDegrees.toFloat())
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, false).also {
            if (it !== bitmap) bitmap.recycle()
        }
    }
}
