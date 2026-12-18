package com.spektra.latent.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** A film stock the engine has data for, or a look that is a colour table ([lut]). */
data class FilmStock(
    val id: String,
    val name: String,
    /** Reversal (slide) film: no print, the film itself is the picture. */
    val positive: Boolean,
    val blackAndWhite: Boolean,
    val cine: Boolean,
    /** The paper (or print film) this stock is normally printed on; empty for slides. */
    val paper: String,
    /** A bundled or imported colour table, with optional [LutTexture] independent of material film and paper. */
    val lut: Boolean = false,
    /** A LUT look's own grain, as its sidecar sets it; 0 when the look has none. */
    val lutGrain: Float = 0f,
    val cubeSize: Int = 0,
    val reference: ReferenceModel? = null,
    val base: String? = null,
    val strength: Float = 1f,
    val favorite: Boolean = false,
    val archived: Boolean = false,
    val parentId: String? = null,
    val lutInfo: LutInfo? = null,
    val lutProfile: LutProfile = LutProfile.Default,
) {
    val custom: Boolean get() = cubeSize > 0 || lutInfo != null || reference != null
}

data class PaperStock(val id: String, val name: String, val blackAndWhite: Boolean, val cine: Boolean)

class Catalog(val films: List<FilmStock>, val papers: List<PaperStock>, val luts: List<FilmStock> = emptyList()) {
    /** The film, or the LUT look, called [id]. */
    fun film(id: String): FilmStock? = byId[id]
    fun paper(id: String): PaperStock? = papers.firstOrNull { it.id == id }
    /** The films, then the LUT looks: every stock a photograph can wear. */
    val stocks: List<FilmStock> = films + luts
    private val byId = stocks.associateBy { it.id }
}

/**
 * A decoded picture: scene-linear sRGB floats held by the engine.
 * Close it; the pixels are native memory the garbage collector does not see.
 */
class LinearImage internal constructor(internal val id: Long) : AutoCloseable {
    val width: Int
    val height: Int
    /** A RAW that could only be read from the camera's embedded JPEG. */
    val previewOnly: Boolean
    /** How many lens-shading corrections the file carried (0: the lens-shading choice does nothing). */
    val lensOpcodes: Int
    private var closed = false

    init {
        val info = Native.imageInfo(id)
        width = info[0]
        height = info[1]
        previewOnly = info[2] != 0
        lensOpcodes = info[3]
    }

    /** RGB floats, top row first, in place. Valid until [close]. */
    fun pixels(): ByteBuffer =
        (Native.imagePixels(id) ?: throw IllegalStateException("picture released")).order(ByteOrder.nativeOrder())

    /** A copy whose long edge is at most [maxEdge]. */
    fun scaled(maxEdge: Int): LinearImage = LinearImage(Native.scaled(id, maxEdge))

    /** The rectangle [x], [y], [w], [h] of this picture, as a new one. */
    fun cropped(x: Int, y: Int, w: Int, h: Int): LinearImage = LinearImage(Native.cropped(id, x, y, w, h))

    /** Display a window of the ungraded, scene-linear original. No resizing. */
    fun displayRegion(x: Int, y: Int, w: Int, h: Int): Bitmap = displayRegion(x, y, w, h, "sRGB", false)

    internal fun displayRegion(x: Int, y: Int, w: Int, h: Int, space: String, encoded: Boolean): Bitmap {
        require(w > 0 && h > 0 && x >= 0 && y >= 0 && x <= width - w && y <= height - h)
        val matrix = PhotoPreviewLut.displayMatrix(space)
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            Native.displayRegion(id, x, y, space, encoded, matrix, bitmap)?.let { throw IOException(it) }
            return bitmap
        } catch (failure: Throwable) { bitmap.recycle(); throw failure }
    }

    /** spektrafilm's centre-weighted metering: the EV that brings this picture to mid grey. */
    fun meterEv(): Float = Native.meter(id)

    @Synchronized
    override fun close() {
        if (!closed) {
            closed = true
            Native.release(id)
        }
    }
}

/** Streams extra originals through a native float32 weighted exposure. */
class ExposureComposite internal constructor(source: LinearImage, baseWeight: Float) : AutoCloseable {
    val image: LinearImage = source.scaled(0)
    private val weights: ByteBuffer
    private var closed = false
    private var detached = false
    private var extraImages = 0

    init {
        try {
            require(baseWeight.isFinite() && baseWeight in 0f..100f)
            val bytes = image.width.toLong() * image.height * 4
            require(bytes <= Int.MAX_VALUE) { "exposure is too large" }
            weights = ByteBuffer.allocateDirect(bytes.toInt()).order(ByteOrder.nativeOrder())
            val floats = weights.asFloatBuffer()
            val value = baseWeight / 100f
            for (i in 0 until floats.capacity()) floats.put(i, value)
        } catch (failure: Throwable) { image.close(); throw failure }
    }

    fun add(layer: LinearImage, weight: Float, x: Float = 0f, y: Float = 0f, scale: Float = 1f,
            rotation: Float = 0f, gradient: Boolean = false, angle: Float = 0f, midpoint: Float = 0f, feather: Float = .5f) {
        check(!closed && !detached) { "exposure released" }
        require(extraImages < 4) { "最多合成 5 张照片，包含当前底图" }
        require(weight.isFinite() && weight in 0f..100f)
        Native.accumulateExposure(image.id, layer.id, weights, weight / 100f,
            x, y, scale, rotation, gradient, angle, midpoint, feather)
        extraImages++
    }

    /** Transfers the composed image to the caller, which must close it. */
    fun detach(): LinearImage {
        check(!closed && !detached) { "exposure released" }
        detached = true
        return image
    }

    override fun close() {
        if (!closed) { closed = true; if (!detached) image.close() }
    }
}

/** Full precision finished pixels in the requested output space and encoding.
 * This buffer never passes through Android's F16 or 8-bit display surfaces. */
class PhotoPixels internal constructor(private val image: LinearImage, val model: PhotoModel) : AutoCloseable {
    val width: Int get() = image.width
    val height: Int get() = image.height
    fun pixels(): ByteBuffer = image.pixels()
    fun scaled(maxEdge: Int): PhotoPixels = PhotoPixels(
        LinearImage(Native.scaledPhoto(image.id, maxEdge, model.outputColorSpace, model.outputCctfEncoding)), model)

    /** Crop and resize on finished float pixels without copying the whole native frame. */
    fun cropScaled(x: Int, y: Int, width: Int, height: Int, outWidth: Int, outHeight: Int): PhotoPixels = PhotoPixels(
        LinearImage(Native.cropScalePhoto(image.id, x, y, width, height, outWidth, outHeight,
            model.outputColorSpace, model.outputCctfEncoding)), model)

    /** A colour-managed display/share copy, never a source for float export. */
    fun display(maxEdge: Int = 1600): Bitmap {
        if (maxEdge > 0 && maxOf(width, height) > maxEdge) return scaled(maxEdge).use { it.display(0) }
        return displayRegion(0, 0, width, height)
    }

    /** Same final sRGB transfer as display(0), without a second full-size float or Java buffer. */
    fun displayRegion(x: Int, y: Int, w: Int, h: Int): Bitmap =
        image.displayRegion(x, y, w, h, model.outputColorSpace, model.outputCctfEncoding)

    override fun close() = image.close()
}

/**
 * The film model as tables for the GPU (lt_tables.hpp). One instance follows one
 * look around: [bake] refreshes only the groups whose inputs changed and the
 * three versions say which those were.
 */
class FilmTables : AutoCloseable {
    internal val id = Native.newTables()
    private var closed = false

    var filmVersion = 0; private set
    var printVersion = 0; private set
    var scanVersion = 0; private set
    var tcSize = 0; private set
    var curvesWidth = 0; private set
    var filmWidth = 0; private set
    var paperWidth = 0; private set
    var enlargerSize = 0; private set
    var scanSize = 0; private set
    var positive = false; private set
    var blackAndWhite = false; private set
    var scanFilm = false; private set
    /** Halation strength per layer, then its radius on the film in micrometres. */
    var halation = FloatArray(6); private set

    /** @throws IOException when the engine has no data for the stock or paper */
    fun bake(
        film: String, paper: String, scanFilm: Boolean,
        interLayer: Boolean = true, interLayerAmount: Float = 1f, yShift: Float = 0f, mShift: Float = 0f,
    ) {
        Native.bake(id, film, paper, scanFilm, interLayer, interLayerAmount, yShift, mShift)?.let { throw IOException(it) }
        val v = Native.tablesInfo(id)
        filmVersion = v[0]; printVersion = v[1]; scanVersion = v[2]
        tcSize = v[3]; curvesWidth = v[4]; filmWidth = v[5]; paperWidth = v[6]
        enlargerSize = v[7]; scanSize = v[8]
        positive = v[9] != 0; blackAndWhite = v[10] != 0; this.scanFilm = v[11] != 0
        halation = Native.tablesHalation(id)
    }

    /** RGB floats in place; valid until the next [bake] or [close]. */
    fun chromaticity(): ByteBuffer? = buffer(0)
    /** [curvesWidth] x 5 rows. */
    fun curves(): ByteBuffer? = buffer(1)
    fun enlarger(): ByteBuffer? = buffer(2)
    fun scan(): ByteBuffer? = buffer(3)

    private fun buffer(which: Int) = Native.tablesBuffer(id, which)?.order(ByteOrder.nativeOrder())

    /** The `Film` uniform block of latent.glsl for these tables. */
    fun filmBlock(filmGain: Float, printGain: Float, grainAmount: Float, grainScale: Float, seed: Float): FloatArray =
        Native.filmBlock(id, filmGain, printGain, grainAmount, grainScale, seed)

    @Synchronized
    override fun close() {
        if (!closed) {
            closed = true
            Native.freeTables(id)
        }
    }
}

/**
 * The film outside the frame (its edge print, perforations, fog and leaks) and
 * the date back: both are exposure on the negative, drawn by the engine. The
 * words are the engine's own (overscan.hpp).
 */
class Rebate(
    val edge: Boolean = false,
    /** 135 | 135_half | 135_xpan | 120_645 | 120_6x6 | 120_6x7 | 120_6x8 | 120_6x9 | 120_6x12 | 120_6x17 */
    val format: String = "135",
    /** strip | filed */
    val mode: String = "strip",
    /** auto | square | rounded | eared | shouldered | kicked | open (no gate: the picture covers the film, uncut) */
    val gate: String = "auto",
    /** white | black */
    val holes: String = "white",
    /** The lettering the stock carries along its edge. */
    val edgeText: String = "",
    /** The body the roll was shot in: gate, spacing, where it leaks. */
    val cameraSeed: Int = 1,
    /** This frame's advance and scan. */
    val frameSeed: Int = 1,
    /** 1..99, or 0 for the frame seed's draw. */
    val frameNumber: Int = 0,
    val fog: Float = 1f,
    val leaks: Float = 0f,
    val fNumber: Float = 0f,
    val date: Boolean = false,
    /** lcd | dots | data */
    val dateStyle: String = "lcd",
    val dateText: String = "",
    val dataText: String = "",
    /** frame | rebate */
    val datePlacement: String = "frame",
    /** br | bl | tr | tl */
    val dateCorner: String = "br",
    val dateSize: Float = 1f,
    val dateEv: Float = 3.5f,
    val dataInFrame: Boolean = true,
    val dateLeaks: Float = 0f,
    val dateGlow: Float = 0f,
    /** 0 hides both imprint lines without affecting stock markings. */
    val dateOpacity: Float = 1f,
) {
    /** Nothing of this reaches the negative. */
    val idle: Boolean get() = !edge && !(date && dateOpacity > 0f && (dateText.isNotEmpty() || dataText.isNotEmpty()))

    fun dateBounds(width:Int,height:Int,longMm:Float):FloatArray =
        Native.proofDateBounds(width,height,longMm,strings(),numbers()) ?: floatArrayOf()

    fun pictureGate(width:Int,height:Int):FloatArray =
        Native.proofGate(width,height,strings(),numbers()) ?: floatArrayOf(0f,0f,1f,0f,1f,1f,0f,1f)

    /** Source crop (LTRB), then the source's TL/TR/BR/BL in normalized print coordinates.
     * Unlike pictureGate this is neither inset for metering nor ordered along the film. */
    fun pictureSource(width:Int,height:Int):FloatArray =
        Native.proofSource(width,height,strings(),numbers()) ?: floatArrayOf(0f,0f,1f,1f,0f,0f,1f,0f,1f,1f,0f,1f)

    internal fun strings(): Array<String> =
        arrayOf(format, mode, gate, holes, edgeText, dateStyle, dateText, dataText, datePlacement, dateCorner)

    internal fun numbers() = floatArrayOf(
        if (edge) 1f else 0f, cameraSeed.toFloat(), frameSeed.toFloat(), frameNumber.toFloat(), fog, leaks, fNumber,
        if (date) 1f else 0f, dateSize, dateEv, if (dataInFrame) 1f else 0f,
        dateLeaks, dateGlow, dateOpacity,
    )
}

/** Everything the finished print needs besides the picture and its grade. */
data class PrintOrder(
    val film: String,
    val paper: String,
    val scanFilm: Boolean,
    val printExposure: Float = 1f,
    val yShift: Float = 0f,
    val mShift: Float = 0f,
    val interLayer: Boolean = true,
    val interLayerAmount: Float = 1f,
    val halation: Boolean = true,
    val halationAmount: Float = 1f,
    val scatter: Float = 1f,
    val grain: Boolean = true,
    val grainAmount: Float = 1f,
    val glare: Boolean = true,
    val glareAmount: Float = 1f,
    val sharpen: Boolean = true,
    val filmFormatMm: Float = 35f,
    val seed: Long = 0,
    val rebate: Rebate = Rebate(),
    /** spektrafilm camera.exposure_compensation_ev for print normalization. */
    val exposureEv: Float = 0f,
    val model: PhotoModel = PhotoModel(),
    /** How much of a LUT stock's look is taken: 0 the bare scene, 1 the whole look, up to 2 beyond it. */
    val lutIntensity: Float = 1f,
    /** On LUTs, enabled texture replaces the stock's built-in grain rather than stacking with it.
     * Disabling it restores the stock's own grain. Material films ignore this setting. */
    val lutTexture: LutTexture = LutTexture.Default,
) {
    init {
        require(interLayerAmount.isFinite() && interLayerAmount in 0f..1.5f) {
            "DIR amount must be between 0 and 1.5"
        }
        require(lutIntensity.isFinite() && lutIntensity in 0f..2f) { "LUT intensity must be between 0 and 2" }
    }

    /** Legacy 16-float block for colour cubes and video metadata. Intensity stays at index 15. */
    internal fun pointwiseFloats(): FloatArray = floatArrayOf(
        printExposure, yShift, mShift, if (interLayer) 1f else 0f, interLayerAmount,
        if (halation) 1f else 0f, halationAmount, scatter, if (grain) 1f else 0f, grainAmount,
        if (glare) 1f else 0f, glareAmount, if (sharpen) 1f else 0f, filmFormatMm, exposureEv,
        lutIntensity,
    )

    /** Full JNI `look`: copyOf leaves slots 16..19 zero for material films and disabled texture. */
    internal fun floats(): FloatArray = pointwiseFloats().copyOf(20).also { block ->
        // Mirror spk::lut::is_lut_stock without depending on a loaded catalogue.
        if (lutTexture.enabled && film.startsWith("lut:")) {
            val texture = lutTexture.clamped()
            block[16] = 1f
            block[17] = texture.grain / 100f
            block[18] = texture.halation / 100f
            block[19] = texture.paper / 100f
        }
    }
}

class DevelopCancelled : IOException("cancelled")

/** Both modes execute the complete algorithm; preview changes only source resolution. */
enum class PhotoRenderMode(internal val nativeValue: Int) {
    PHOTO_FULL(0), PHOTO_PREVIEW_FULL(1),
}

object FilmEngine {
    /** Number of floats in the `Grade` block of latent.glsl. */
    const val GRADE_FLOATS = 11

    /**
     * The three engines [develop] can use. They do not wait for each other: a
     * print under way does not hold up the darkroom's proof, and neither holds
     * up a thumbnail. [cancelDevelop] stops the print, [cancelProof] the proof;
     * nothing stops a thumbnail.
     */
    const val PRINT = 0
    const val PROOF = 1
    const val THUMB = 2

    @Volatile
    var catalog: Catalog = Catalog(emptyList(), emptyList())
        private set

    /** Changes whenever the pipeline contract or its spectral data changes. */
    var renderCacheKey: String = "exact-v6-lut-border-float-white-point"
        private set

    private val catalogs = MutableStateFlow(catalog)
    val catalogFlow = catalogs.asStateFlow()
    private lateinit var custom: CustomStocks

    private fun publish() {
        catalog = custom.catalog()
        catalogs.value = catalog
    }

    /** Caller owns the stream and performs IO on a worker thread. */
    @Synchronized
    fun importCube(input: InputStream, name: String): FilmStock = custom.importCube(input, name).also { publish() }

    data class LutRequest(val draft: CubeDraft, val name: String, val profile: LutProfile = LutProfile.Default)

    /** Publish once even on cancellation. Unlike batch matching, these are visible stocks. */
    @Synchronized
    fun saveLuts(requests: List<LutRequest>, onItem: (Int) -> Unit = {}): List<FilmStock?> {
        val names = catalog.stocks.mapTo(hashSetOf()) { it.name.lowercase() }
        var changed = false
        try {
            return requests.mapIndexed { index, request ->
                onItem(index)
                val id = request.draft.id(request.profile)
                catalog.film(id)?.takeUnless { it.archived }?.let { return@mapIndexed it }
                try {
                    val base = request.name.filterNot { it.isISOControl() }.trim().take(40)
                    require(base.isNotBlank())
                    var name = base
                    var suffix = 2
                    while (name.lowercase() in names) {
                        val number = " ($suffix)"
                        name = base.take(40 - number.length) + number
                        suffix++
                    }
                    request.draft.open().use { custom.importCube(it, name, profile = request.profile, expectedId = id) }
                        .also { changed = true; names.add(it.name.lowercase()) }
                } catch (_: IOException) { null }
                catch (_: IllegalArgumentException) { null }
                catch (_: SecurityException) { null }
            }
        } finally { if (changed) publish() }
    }

    @Synchronized
    internal fun importBatchCube(input: InputStream, name: String): FilmStock =
        custom.importCube(input, name, batch = true).also { if (catalog.film(it.id) == null) publish() }

    /** Expand the three representative colours into relative spectral curves. */
    fun estimateReference(analysis: ReferenceAnalysis) = ReferenceModel(
        Native.estimateSpectra(analysis.colors.toFloatArray()).toList(), analysis.contrast, analysis.chroma, analysis.count)

    @Synchronized
    fun createReference(name: String, base: String, model: ReferenceModel, strength: Float, parentId: String? = null): FilmStock =
        custom.createReference(name, base, model, strength, parentId).also { publish() }

    @Synchronized
    fun editStock(id: String, name: String? = null, favorite: Boolean? = null, archived: Boolean? = null): FilmStock =
        custom.edit(id, name, favorite, archived).also { publish() }

    @Synchronized
    fun importStock(input: InputStream): FilmStock = custom.restore(input).also { publish() }

    // Capture an immutable stock descriptor before doing potentially slow provider IO.
    fun exportStock(id: String, output: java.io.OutputStream) = custom.backup(requireNotNull(catalog.film(id)), output)

    private var assetsChecked = false

    /** Loads the film data. Returns null when ready, else what went wrong. Safe to call again. */
    @Synchronized
    fun start(context: Context): String? {
        if (!assetsChecked) {
            try {
                val manifest = context.assets.open("engine/manifest.json").bufferedReader().use { JSONObject(it.readText()) }
                if (manifest.getInt("schema_version") != 1 || manifest.getInt("engine_format_version") != 4)
                    return "Unsupported spectral asset manifest"
                if (manifest.getString("spektrafilm_commit") != PhotoModel.REFERENCE_COMMIT)
                    return "Spectral assets do not match the configured spektrafilm version"
                val expected = manifest.getString("engine_sha256")
                val digest = MessageDigest.getInstance("SHA-256")
                context.assets.open("engine/engine.bin").use { input ->
                    val bytes = ByteArray(64 * 1024)
                    while (true) {
                        val size = input.read(bytes)
                        if (size < 0) break
                        digest.update(bytes, 0, size)
                    }
                }
                val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
                if (actual != expected) return "Spectral asset checksum mismatch"
                renderCacheKey = "exact-v6-lut-border-float-white-point-${actual.take(12)}"
                assetsChecked = true
            } catch (e: Exception) {
                return "Cannot validate spectral assets: ${e.message}"
            }
        }
        val directory = File(context.applicationContext.filesDir, "custom-stocks")
        Native.init(context.applicationContext.assets, directory.path)?.let { return it }
        if (catalog.films.isEmpty()) {
            val o = JSONObject(Native.catalog())
            val films = o.getJSONArray("films")
            val papers = o.getJSONArray("papers")
            val bundled = Catalog(
                List(films.length()) {
                    val f = films.getJSONObject(it)
                    FilmStock(
                        f.getString("stock"), f.getString("name"), f.getBoolean("positive"),
                        f.getBoolean("bw"), f.getBoolean("cine"), f.getString("paper"),
                    )
                },
                List(papers.length()) {
                    val p = papers.getJSONObject(it)
                    PaperStock(p.getString("stock"), p.getString("name"), p.getBoolean("bw"), p.getBoolean("cine"))
                },
                luts = luts(o.optJSONArray("luts")),
            )
            custom = CustomStocks(directory, bundled,
                context.applicationContext.getSharedPreferences("stock-favorites", Context.MODE_PRIVATE))
            custom.load()
            publish()
        }
        return null
    }

    /** The .cube files under assets/luts, as stocks: a look has no material behind it. */
    private fun luts(array: JSONArray?): List<FilmStock> = List(array?.length() ?: 0) { i ->
        val l = array!!.getJSONObject(i)
        FilmStock(
            l.getString("stock"), l.getString("name"), positive = false, blackAndWhite = l.optBoolean("bw", false), cine = false,
            paper = "", lut = true, lutGrain = l.optDouble("grain", 0.0).toFloat().takeIf { it.isFinite() && it > 0f } ?: 0f,
        )
    }

    fun isRaw(path: String): Boolean = Native.isRaw(path)

    /** Oriented dimensions of a supported original, or null when the engine cannot read it. */
    fun probe(path: String): IntArray? = Native.probe(path)

    /** A validated JPEG with an HDR gain map. No fallback to the base JPEG. */
    fun probeHdrJpeg(path: String): IntArray = Native.probeHdrJpeg(path)
    fun decodeHdrJpeg(path: String, maxEdge: Int): LinearImage = LinearImage(Native.decodeHdrJpeg(path, maxEdge))
    fun probeHeif(path: String, avif: Boolean): IntArray = Native.probeHeif(path, avif)
    fun decodeHeif(path: String, avif: Boolean, maxEdge: Int): LinearImage = LinearImage(Native.decodeHeif(path, avif, maxEdge))

    /**
     * Develops a supported original directly into colour-managed float32 RGB.
     * [maxEdge] 0 keeps the native size; a positive value is only for proxies.
     * @throws IOException with the decoder's reason
     */
    fun decode(path: String, maxEdge: Int, lensShading: Boolean = true): LinearImage =
        LinearImage(Native.decodeFile(path, maxEdge, lensShading))

    /** An sRGB ARGB_8888 or extended linear-sRGB RGBA_F16 bitmap as a scene-linear picture. */
    fun fromBitmap(bitmap: Bitmap): LinearImage = LinearImage(Native.fromBitmap(bitmap))

    /** Preserve each source 8-bit code before float32 ICC conversion. */
    fun fromEncodedBitmap(bitmap: Bitmap): LinearImage {
        require(bitmap.config == Bitmap.Config.ARGB_8888) { "Expected an 8-bit encoded source" }
        val space = bitmap.colorSpace ?: ColorSpace.get(ColorSpace.Named.SRGB)
        val converter = ColorSpace.connect(space, ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB))
        val codes = ByteBuffer.allocate(bitmap.byteCount)
        bitmap.copyPixelsToBuffer(codes)
        val image = LinearImage(Native.newFloatImage(bitmap.width, bitmap.height))
        try {
            val output = image.pixels().asFloatBuffer()
            val rgb = FloatArray(3)
            val premultiplied = bitmap.isPremultiplied
            val stride = bitmap.rowBytes
            for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                val at = y * stride + x * 4
                val alpha = if (premultiplied) codes[at + 3].toInt() and 255 else 255
                val inv = 1f / (if (alpha == 0) 255 else alpha)
                for (c in 0..2) rgb[c] = (codes[at + c].toInt() and 255) * inv
                output.put(converter.transform(rgb))
            }
            return image
        } catch (failure: Throwable) { image.close(); throw failure }
    }

    /** Copy extended linear RGB float32 values without clipping or an intermediate bitmap. */
    fun fromLinearRgb(width: Int, height: Int, rgb: FloatArray): LinearImage {
        require(width > 0 && height > 0 && rgb.size.toLong() == width.toLong() * height * 3)
        require(rgb.all { it.isFinite() })
        val image = LinearImage(Native.newFloatImage(width, height))
        try {
            image.pixels().asFloatBuffer().put(rgb)
            return image
        } catch (failure: Throwable) { image.close(); throw failure }
    }

    /** Optional optics keep scene-linear float32 precision and extended range. */
    fun creativeOptics(source: LinearImage, softFocus: Float, flare: Float, glow: Float): LinearImage {
        require(listOf(softFocus, flare, glow).all { it.isFinite() && it in 0f..100f })
        return LinearImage(Native.creativeOptics(source.id, softFocus / 100f, flare / 100f, glow / 100f))
    }

    /** Owns a copy; decoding can release each added original immediately. */
    fun exposureComposite(source: LinearImage, baseWeight: Float = 100f) = ExposureComposite(source, baseWeight)

    /** Restores a disposable float32 source proxy without discarding RAW provenance. */
    fun restoreProxy(width: Int, height: Int, rgb: ByteBuffer, previewOnly: Boolean, lensOpcodes: Int): LinearImage {
        val count = width.toLong() * height * 3 * 4
        require(width > 0 && height > 0 && count <= Int.MAX_VALUE && rgb.remaining().toLong() == count)
        val image = LinearImage(Native.newProxyImage(width, height, previewOnly, lensOpcodes))
        try {
            image.pixels().put(rgb.duplicate())
            return image
        } catch (failure: Throwable) { image.close(); throw failure }
    }

    /** Owns a copy of already finished float32 samples, tagged with their output colour space. */
    fun outputPixels(width: Int, height: Int, rgb: FloatArray, model: PhotoModel): PhotoPixels {
        require(model.outputColorSpace in PhotoModel.outputColorSpaces)
        return PhotoPixels(fromLinearRgb(width, height, rgb), model)
    }

    /** White-balance gains (r, g, b) for temperature and tint in -100..100; grey keeps its luminance. */
    fun whiteBalance(temperature: Float, tint: Float): FloatArray = Native.wbGains(temperature, tint)

    /** A grade that changes nothing. */
    fun neutralGrade() = floatArrayOf(1f, 1f, 1f, 1f, 1f, 0f, 0f, 0f, 0f, 0f, 1f)

    /** See lt_fast.hpp: the grain's noise scale for picture elements of [shownUm] when the print's pixels are [printUm]. */
    fun grainScale(amount: Float, shownUm: Float, printUm: Float): Float = Native.grainScale(amount, shownUm, printUm)

    /** The picture as an ordinary sRGB bitmap, no film: what "the original" looks like. */
    fun display(image: LinearImage): Bitmap {
        val out = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        Native.display(image.id, out)?.let { throw IOException(it) }
        return out
    }

    /** The source with scene and finishing adjustments, with no film or paper simulation. */
    fun adjustPhoto(image: LinearImage, grade: FloatArray, finish: FloatArray, finishTable: FloatArray): Bitmap {
        val out = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        Native.adjustPhoto(image.id, grade, finish, finishTable, out)?.let {
            out.recycle()
            throw IOException(it)
        }
        return out
    }

    /** Legacy table path retained only for the video GPU/LUT bridge. Photo
     * callers must use [develop], which executes the full spectral pipeline. */
    @Deprecated("Photo renders must use develop(); this API is video-only", level = DeprecationLevel.ERROR)
    fun renderFast(
        image: LinearImage, tables: FilmTables, grade: FloatArray, film: FloatArray,
        finish: FloatArray, finishTable: FloatArray,
    ): Bitmap {
        val out = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        Native.renderFast(image.id, tables.id, grade, film, finish, finishTable, out)?.let { throw IOException(it) }
        return out
    }

    /**
     * The finished print through the full engine: every neighbourhood effect, at
     * the picture's size. Source pixels are preserved. The proof lane reuses its
     * developed negative for print-only edits. Blocks; one print per lane.
     * @throws DevelopCancelled after [cancelDevelop]
     */
    fun develop(
        image: LinearImage, grade: FloatArray, order: PrintOrder, finish: FloatArray, finishTable: FloatArray,
        listener: StageListener? = null, lane: Int = PRINT,
        mode: PhotoRenderMode = if (lane == PRINT) PhotoRenderMode.PHOTO_FULL else PhotoRenderMode.PHOTO_PREVIEW_FULL,
        highPrecision: Boolean = false,
    ): Bitmap {
        val idle = order.rebate.idle
        val strings = if (idle) null else order.rebate.strings()
        val numbers = if (idle) null else order.rebate.numbers()
        val size = developSize(image.width, image.height, order.rebate)
        require(order.model.outputColorSpace in PhotoModel.outputColorSpaces)
        // These are display surfaces only. Final export uses developFloat,
        // avoiding both Android F16 and 8-bit intermediates.
        val cs = when (order.model.outputColorSpace) {
            "Display P3" -> ColorSpace.Named.DISPLAY_P3
            "Adobe RGB (1998)" -> ColorSpace.Named.ADOBE_RGB
            "ProPhoto RGB" -> ColorSpace.Named.PRO_PHOTO_RGB
            else -> ColorSpace.Named.SRGB
        }
        val out = if (!highPrecision && cs == ColorSpace.Named.SRGB && order.model.outputCctfEncoding)
            Bitmap.createBitmap(size[0], size[1], Bitmap.Config.ARGB_8888)
        else {
            val colorSpace = if (order.model.outputCctfEncoding) ColorSpace.get(cs) else {
                val encoded = ColorSpace.get(cs) as ColorSpace.Rgb
                // Bitmap requires an ICC parametric transfer function; lambda
                // identity functions lose that metadata and are rejected.
                ColorSpace.Rgb("Linear ${order.model.outputColorSpace}", encoded.primaries, encoded.whitePoint,
                    ColorSpace.Rgb.TransferParameters(1.0, 0.0, 1.0, 0.0, 1.0))
            }
            Bitmap.createBitmap(size[0], size[1], Bitmap.Config.RGBA_F16, true, colorSpace)
        }
        val error = Native.develop(
            image.id, grade, order.film, order.paper, order.scanFilm, order.floats(), finish, finishTable,
            strings, numbers, lane, order.seed, out, listener, order.model.floats(), mode.nativeValue,
            order.model.outputColorSpace,
            0L,
        )
        if (error != null) {
            out.recycle()
            throw if (error == "cancelled") DevelopCancelled() else IOException(error)
        }
        return out
    }

    /** Render from the decoded original straight into float32 export pixels. */
    fun developFloat(
        image: LinearImage, grade: FloatArray, order: PrintOrder, finish: FloatArray, finishTable: FloatArray,
        listener: StageListener? = null,
    ): PhotoPixels {
        require(!image.previewOnly) { "无法完整解码此 RAW，不能使用内嵌预览图导出" }
        return renderFloat(image, grade, order, finish, finishTable, PRINT, PhotoRenderMode.PHOTO_FULL, listener)
    }

    /** Keeps values above white available to the workbench before display conversion. */
    fun proofFloat(image: LinearImage, grade: FloatArray, order: PrintOrder, finish: FloatArray, finishTable: FloatArray): PhotoPixels =
        renderFloat(image, grade, order, finish, finishTable, PROOF, PhotoRenderMode.PHOTO_PREVIEW_FULL)

    private fun renderFloat(
        image: LinearImage, grade: FloatArray, order: PrintOrder, finish: FloatArray, finishTable: FloatArray,
        lane: Int, mode: PhotoRenderMode, listener: StageListener? = null,
    ): PhotoPixels {
        require(order.model.outputColorSpace in PhotoModel.outputColorSpaces)
        val size = developSize(image.width, image.height, order.rebate)
        val out = LinearImage(Native.newFloatImage(size[0], size[1]))
        try {
            val idle = order.rebate.idle
            val error = Native.develop(
                image.id, grade, order.film, order.paper, order.scanFilm, order.floats(), finish, finishTable,
                if (idle) null else order.rebate.strings(), if (idle) null else order.rebate.numbers(),
                lane, order.seed, null, listener, order.model.floats(), mode.nativeValue,
                order.model.outputColorSpace, out.id,
            )
            if (error != null) throw if (error == "cancelled") DevelopCancelled() else IOException(error)
            return PhotoPixels(out, order.model)
        } catch (failure: Throwable) {
            out.close()
            throw failure
        }
    }

    /**
     * The size [develop] gives for a picture of [width] x [height]: its own, or
     * with the film's edge on, the piece of film around it.
     * @throws IOException when the engine cannot lay that film out
     */
    fun developSize(width: Int, height: Int, rebate: Rebate): IntArray {
        if (!rebate.edge) return intArrayOf(width, height)
        return Native.developSize(width, height, rebate.strings(), rebate.numbers())
            ?: throw IOException("这个片幅的片边排不出来")
    }

    fun limitExportWorkers(count: Int) = Native.limitExportWorkers(count)

    fun cancelDevelop() = Native.cancelDevelop()

    /** Stops the proof under way, if any: a newer one is about to replace it. */
    fun cancelProof() = Native.cancelProof()
}
