package com.spektra.latent.data

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.spektra.latent.APP_NAME
import com.spektra.latent.Journal
import androidx.exifinterface.media.ExifInterface
import com.spektra.latent.engine.DevelopCancelled
import com.spektra.latent.engine.FilmEngine
import com.spektra.latent.engine.LinearImage
import com.spektra.latent.engine.PhotoPixels
import com.spektra.latent.engine.Rebate
import com.spektra.latent.engine.StageListener
import com.spektra.latent.model.Look
import com.spektra.latent.model.Shooting
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

/** A finished print: where it was saved, and a screen-sized copy to show. */
class Printed(val uri: Uri, val width: Int, val height: Int, internal val preview: Bitmap?, val inGallery: Boolean,
              val highlightReport: HighlightReport? = null, val location: String? = null) {
    val shown: Bitmap get() = checkNotNull(preview)
}

/**
 * Makes the finished print of a frame: the original is read again at the
 * native size, corrected with the look's grade and sent through the full engine.
 * Only the finished float32 pixels are resized to the requested output size.
 * The selected encoder receives the full finished pixels, never a preview.
 *
 * The stages reported while it works are real ones:
 * 0 reading the original, 1 film exposed, 2 film developed, 3 printed,
 * 4 scanned, 5 saved.
 */
object Printer {
    private const val TAG = "latent-print"
    const val STAGES = 5
    private val cancellationGuard = Any()
    private val exportOwner = Any()
    private var renderingOwner: Any? = null

    suspend fun print(
        context: Context,
        library: Library,
        frame: Frame,
        look: Look,
        longEdge: Int,
        format: PrintFormat = PrintFormat.JPEG,
        shouldStop: () -> Boolean = { false },
        checkHighlights: Boolean = false,
        previewEdge: Int = 1600,
        outputKey: String? = null,
        onStage: (Int) -> Unit,
    ): Printed = withContext(Dispatchers.IO) {
        PrintStorage.renderGate.withLock {
            val exportContext = currentCoroutineContext()
            fun stopRequested(): Boolean { exportContext.ensureActive(); return shouldStop() }
            val nativeFrameEdge = look.frameSize(frame.width, frame.height).max()
            var gate = floatArrayOf()
            var dates = floatArrayOf()
            val print = developOriginal(context, frame, look, ::stopRequested, onStage) { original, rebate ->
                if (checkHighlights) {
                    gate = rebate.pictureGate(original.width, original.height)
                    dates = rebate.dateBounds(original.width, original.height, look.formatUm / 1000f)
                }
            }
            try {
                // Cancellation can arrive during decoding, before the native
                // engine resets its cancellation flag, or just after rendering.
                if (stopRequested()) throw DevelopCancelled()
                val target = if (longEdge in 1 until nativeFrameEdge)
                    (maxOf(print.width, print.height).toDouble() * longEdge / nativeFrameEdge).roundToInt().coerceAtLeast(1)
                else 0
                val resized = if (target > 0) print.scaled(target) else null
                try {
                    val output = resized ?: print
                    val report = if (checkHighlights) HighlightCheck.inspect(output, format, gate, dates, drawMask = false) {
                        if (stopRequested()) throw DevelopCancelled()
                    }.report else null
                    val name = fileName(frame, look, format)
                    // save() also carries the shooting data while it still owns the
                    // row / the file; a published gallery row may refuse "rw" on
                    // some phones.
                    // Allocate the display before committing a file, so display OOM cannot make a
                    // successful save appear to have failed. A small thumbnail is an acceptable fallback.
                    val shown = try { output.display(previewEdge) } catch (_: OutOfMemoryError) { output.display(320) }
                    var delivered = false
                    try {
                        val token = outputKey?.let { PrintStorage.Output(it, output.width, output.height, report) }
                        val saved = save(context, output, name, format, frame.file, ::stopRequested, token)
                        val printed = Printed(saved.uri, output.width, output.height, shown, saved.inGallery, report, saved.location)
                        register(library, frame, look, printed)
                        onStage(STAGES)
                        delivered = true
                        printed
                    } finally { if (!delivered) shown.recycle() }
                } finally { resized?.close() }
            } finally {
                print.close()
            }
        }
    }

    internal suspend fun register(library: Library, frame: Frame, look: Look, printed: Printed) = withContext(NonCancellable) {
        try {
            val registered = library.addPrint(frame.id, printed.uri.toString(), printed.width, printed.height, look.film)
            if (registered == -1L) Journal.w(TAG, "print saved; catalogue entry was unavailable")
        } catch (failure: Exception) {
            Journal.w(TAG, "print saved; catalogue registration failed", failure)
        }
    }

    /**
     * Shared by export and the read-only loupe. Caller holds PrintStorage.renderGate, runs on IO
     * and owns the returned float buffer. Inspecting the input must not modify or retain it.
     * Cropping before development would change pixel pitch, grain, halation and the film gate.
     */
    internal suspend fun developOriginal(
        context: Context, frame: Frame, look: Look, shouldStop: () -> Boolean, onStage: (Int) -> Unit,
        owner: Any = exportOwner, inspectSource: (LinearImage, Rebate) -> Unit,
    ): PhotoPixels {
        val job = currentCoroutineContext()
        fun checkStop() { job.ensureActive(); if (shouldStop()) throw DevelopCancelled() }
        checkStop()
        onStage(0)
        val shooting = if (look.edge.on || look.date.on) Shooting.of(frame) else null
        val order = look.photoOrder(seed = frame.printSeed, shooting = shooting,
            frameSeed = Library.frameSeed(frame), number = frame.number)
        val decoded = Decoder.decode(frame.file, 0, look.lensShading, look.aspect)
        val prepared = try {
            checkStop()
            inspectSource(decoded, order.rebate)
            checkStop()
            if (look.creative.active) decoded.use { CreativeSource(context).apply(it, look, 0) } else decoded
        } catch (failure: Throwable) { decoded.close(); throw failure }
        return prepared.use { original ->
            withNativeCancellation(owner) {
                checkStop()
                FilmEngine.developFloat(original, look.photoGrade(), order, look.finish(), look.finishTable(),
                    object : StageListener { override fun onStage(stage: Int) = onStage(stage) })
            }
        }
    }

    /** The mutex serializes native PRINT work. A late cancel must never cross a lease boundary. */
    internal fun <T> withNativeCancellation(owner: Any = exportOwner, render: () -> T): T {
        synchronized(cancellationGuard) { renderingOwner = owner }
        try { return render() }
        finally { synchronized(cancellationGuard) { renderingOwner = null } }
    }

    fun cancel() = cancel(exportOwner)

    internal fun cancel(owner: Any) = synchronized(cancellationGuard) {
        if (renderingOwner === owner) FilmEngine.cancelDevelop()
    }

    private fun fileName(frame: Frame, look: Look, format: PrintFormat): String {
        val base = frame.name.substringBeforeLast('.').ifBlank { "frame-${frame.number}" }
        // Do not put a full model digest or an unbounded document name in an export filename.
        val custom = FilmEngine.catalog.film(look.film)?.takeIf { it.custom }
        val film = if (custom != null) custom.name.take(24) + "-" + custom.id.substringAfterLast(':').take(8)
            else look.film.substringAfter('_').replace('_', '-')
        val stamp = System.currentTimeMillis().toString()
        val extension = format.extension
        return "${base}_${film}_$stamp.$extension".replace(Regex("[^\\w.\\-\\u4e00-\\u9fff]"), "_")
    }

    /**
     * The finished pixels as a file the gallery (or, when the gallery refuses,
     * the app's own storage) will keep. The shooting data of [original] rides
     * along while this function still owns the bytes.
     */
    private fun save(context: Context, pixels: PhotoPixels, name: String, format: PrintFormat, original: File,
                     shouldStop: () -> Boolean, token: PrintStorage.Output?): SavedPrint = PrintStorage.save(
        context, name, format.mime, shouldStop,
        metadata = { if (format == PrintFormat.JPEG) copyExif(original, it) },
        output = token,
    ) { output ->
        when (format) {
            PrintFormat.PNG -> PhotoPng.write(context, pixels, output, shouldStop)
            PrintFormat.DNG -> LinearDng.write(context, pixels, output, shouldStop)
            PrintFormat.JPEG -> {
                val srgb = pixels.display(0)
                try {
                    if (!srgb.compress(Bitmap.CompressFormat.JPEG, 95, output)) throw IOException(tr(R.string.ui_0931))
                } finally { srgb.recycle() }
            }
        }
    }
    /** When, with what and how the original was taken travels with the print. Its location does not. */
    private fun copyExif(original: File, print: File) {
        try {
            val from = ExifInterface(original)
            run {
                val to = ExifInterface(print)
                for (tag in TAGS) from.getAttribute(tag)?.let { to.setAttribute(tag, it) }
                to.setAttribute(ExifInterface.TAG_SOFTWARE, APP_NAME)
                to.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                to.saveAttributes()
            }
        } catch (e: Exception) {
            Journal.w(TAG, "the print was saved without its shooting data", e)
        }
    }

    private val TAGS = listOf(
        ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_LENS_MAKE, ExifInterface.TAG_LENS_MODEL,
        ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
        ExifInterface.TAG_EXPOSURE_BIAS_VALUE, ExifInterface.TAG_FLASH,
    )
}
