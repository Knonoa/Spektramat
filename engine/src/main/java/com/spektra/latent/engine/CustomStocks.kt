package com.spektra.latent.engine

import android.content.SharedPreferences
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest

/** Reference tones, not a measured emulsion. Spectra are zone-major (shadows, midtones, highlights). */
class ReferenceModel internal constructor(
    val spectra: List<Float>, val contrast: Float, val chroma: Float, val count: Int,
    val biasEv: Float = 0f, val paired: Boolean = false,
) {
    companion object {
        const val BANDS = 81
        const val START_NM = 380
        const val STEP_NM = 5

        /** Rebuild a stored analysis without normalizing or retaining the caller's mutable samples. */
        fun fromAnalysis(spectra: List<Float>, contrast: Float, chroma: Float, count: Int,
                         biasEv: Float = 0f, paired: Boolean = false): ReferenceModel {
            require(spectra.size == 3 * BANDS)
            return ReferenceModel(spectra.toList(), contrast, chroma, count, biasEv, paired)
        }
    }

    init {
        require(spectra.size == 3 * BANDS && spectra.all { it in 0f..1f })
        require(biasEv in -1.5f..1.5f && spectra.chunked(BANDS).all { it.max() == 1f })
        require(contrast in 0f..1f && chroma in 0f..1f && count in 1..ReferenceAnalysis.MAX_IMAGES)
    }

    /** A variation is a new immutable model. Each zone keeps a unit peak. */
    fun adjusted(values: List<Float> = spectra, slope: Float = contrast, saturation: Float = chroma,
                 exposure: Float = biasEv): ReferenceModel {
        require(values.size == BANDS * 3 && values.all { it.isFinite() && it >= 0 })
        val curves = if (values == spectra) spectra else values.chunked(BANDS).flatMap { zone ->
            val peak = zone.max().also { require(it > 0) }
            zone.map { it / peak }
        }
        return ReferenceModel(curves, slope, saturation, count, exposure, paired)
    }

    /** Local 40 nm cosine brush. All other zones are preserved exactly. */
    fun paint(zone: Int, band: Int, level: Float): ReferenceModel {
        require(zone in 0..2 && band in 0 until BANDS && level in 0f..1f)
        val values = spectra.toMutableList()
        val delta = level - values[zone*BANDS+band]
        for (i in maxOf(0, band-8)..minOf(BANDS-1, band+8)) {
            val at = zone*BANDS+i
            val weight = .5 + .5*kotlin.math.cos((i-band)*Math.PI/8)
            values[at] = (values[at]+delta*weight.toFloat()).coerceIn(0f,1f)
        }
        if (values.subList(zone*BANDS, (zone+1)*BANDS).none { it > 0f }) return this
        return adjusted(values)
    }

    /** Plain numbers only; no local paths, EXIF, stock names or locale-dependent separators. */
    fun spectraCsv(): String = buildString {
        appendLine("wavelength_nm,shadows_relative,midtones_relative,highlights_relative")
        for (i in 0 until BANDS) {
            append(START_NM + i * STEP_NM)
            for (zone in 0..2) append(',').append(spectra[zone * BANDS + i])
            appendLine()
        }
    }

    internal fun hash(base: String, strength: Float): String {
        val digest = MessageDigest.getInstance("SHA-256")
        // Do not change any pre-lab ID when the new exposure term is zero.
        if (biasEv != 0f) digest.update(ByteBuffer.allocate(4).putFloat(biasEv).array())
        digest.update("ref-v1:$base:".toByteArray())
        val data = ByteBuffer.allocate((spectra.size + 3)*4)
        spectra.forEach { data.putFloat(it) }
        return digest.digest(data.putFloat(contrast).putFloat(chroma).putFloat(strength).array()).hex()
    }
}

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }

/** The JSON file is the commit marker. Only validated, immutable data is
 * published, before the photo library and recipes resolve their stock IDs. */
internal class CustomStocks(
    private val root: File, private val bundled: Catalog, private val stars: SharedPreferences,
) {
    private val entries = linkedMapOf<String, FilmStock>()
    private val hashPattern = Regex("[a-f0-9]{64}")

    // A bundled stock has no custom payload. Preferences never modify the material or its ID.
    private fun withFavorite(stock: FilmStock) =
        if (stars.getBoolean(stock.id, false)) stock.copy(favorite = true) else stock

    fun catalog() = Catalog(bundled.films.map(::withFavorite) + entries.values.filterNot { it.lut }, bundled.papers,
        bundled.luts.map(::withFavorite) + entries.values.filter { it.lut })

    fun load() {
        root.listFiles()?.filter { it.extension == "json" }?.sortedBy { it.lastModified() }?.forEach { file ->
            try {
                val hash = file.nameWithoutExtension
                require(hashPattern.matches(hash) && file.length() in 1..32768)
                val json = JSONObject(file.readText())
                val stock = decode(hash, json, File(root, "$hash.cube"), importing = false)
                entries[stock.id] = stock
            } catch (e: Exception) {
                // One damaged import must not prevent the built-in catalog from starting.
                Log.w("CustomStocks", "Skipped ${file.name}", e)
            }
        }
    }

    private fun clean(name: String) = name.filterNot { it.isISOControl() }.trim().take(40).also { require(it.isNotBlank()) }

    private fun metadata(stock: FilmStock): JSONObject {
        val json = JSONObject().put("name", stock.name).put("v", 1).put("favorite", stock.favorite)
            .put("archived", stock.archived).put("parentId", stock.parentId)
        if (stock.lut) {
            val info = requireNotNull(stock.lutInfo)
            if (!info.legacy || stock.lutProfile.wire != 0) json.put("v", 2)
                .put("curve", info.curve).put("bits3dl", info.bits3dl).put("hald", info.hald)
                .put("profile", stock.lutProfile.wire)
            return json.put("type", "cube").put("size", info.grid).put("bytes", cubeFile(stock).length())
        }
        val model = requireNotNull(stock.reference)
        return json.put("type", "reference").put("base", stock.base).put("strength", stock.strength.toDouble())
            .put("contrast", model.contrast.toDouble()).put("chroma", model.chroma.toDouble())
            .put("biasEv", model.biasEv.toDouble()).put("paired", model.paired).put("count", model.count)
            .put("spectra", JSONArray(model.spectra.map { it.toDouble() }))
    }

    private fun decode(hash: String, json: JSONObject, file: File, importing: Boolean): FilmStock {
        val version = json.getInt("v")
        require((version == 1 || (version == 2 && json.getString("type") == "cube")) && hashPattern.matches(hash))
        val name = clean(json.getString("name"))
        val stock = when (json.getString("type")) {
            "cube" -> {
                require(file.isFile && file.length() == json.getLong("bytes") && file.length() in 1..StockPackage.MAX_CUBE)
                val size = json.getInt("size")
                val info = if (version == 1) LutInfo(size) else
                    LutInfo(size, json.getInt("curve"), json.getInt("bits3dl"), json.getInt("hald"))
                val profile = if (version == 1) LutProfile.Default else LutProfile.fromWire(json.getInt("profile"))
                if (importing) {
                    require(profile.hash(file.inputStream().use { copyAndHash(it, null) }) == hash)
                    require(LutInfo.read(file.path) == info)
                }
                lut(hash, name, info, profile)
            }
            "reference" -> {
                require(!importing || (file.length() == 0L && json.getString("referenceCommit") == PhotoModel.REFERENCE_COMMIT))
                val samples = json.getJSONArray("spectra")
                require(samples.length() == 3 * ReferenceModel.BANDS)
                val model = ReferenceModel(List(samples.length()) { samples.getDouble(it).toFloat() },
                    json.getDouble("contrast").toFloat(), json.getDouble("chroma").toFloat(), json.getInt("count"),
                    json.optDouble("biasEv", 0.0).toFloat(), json.optBoolean("paired"))
                reference(hash, name, json.getString("base"), model, json.getDouble("strength").toFloat())
            }
            else -> error("Unknown stock type")
        }
        val parent = json.optString("parentId").takeIf { it.startsWith("ref:") && hashPattern.matches(it.drop(4)) && it != stock.id }
        return stock.copy(favorite = json.optBoolean("favorite"), archived = !importing && json.optBoolean("archived"), parentId = parent)
    }

    private fun cubeFile(stock: FilmStock) = File(root, "${stock.id.substringAfterLast(':')}.cube")

    private fun commit(stock: FilmStock, payload: File? = null): FilmStock {
        val hash = stock.id.substringAfterLast(':')
        val temp = File.createTempFile("stock-", ".pending", root)
        try {
            if (payload != null) Files.move(payload.toPath(), cubeFile(stock).toPath(), ATOMIC_MOVE)
            temp.writeText(metadata(stock).toString())
            Files.move(temp.toPath(), File(root, "$hash.json").toPath(), ATOMIC_MOVE)
            entries[stock.id] = stock
            return stock
        } catch (e: Exception) {
            if (payload != null && !payload.exists()) cubeFile(stock).delete()
            throw e
        } finally { temp.delete() }
    }

    // Removal is reversible: the ID and its assets must still resolve for saved looks,
    // queued prints and undo stacks, even after a cold start.
    fun edit(id: String, name: String?, favorite: Boolean?, archived: Boolean?): FilmStock {
        val builtin = bundled.film(id)
        if (builtin != null) {
            require(name == null && archived == null && favorite != null)
            val edit = stars.edit()
            if (favorite) edit.putBoolean(id, true) else edit.remove(id)
            if (!edit.commit()) throw IOException("Failed to store favorite")
            return builtin.copy(favorite = favorite)
        }
        val current = requireNotNull(entries[id])
        return commit(current.copy(name = name?.let(::clean) ?: current.name,
            favorite = favorite ?: current.favorite, archived = archived ?: current.archived))
    }

    private fun existing(id: String): FilmStock? = entries[id]?.let {
        if (it.archived) edit(id, null, null, false) else it
    }

    fun backup(stock: FilmStock, output: OutputStream) {
        require(stock.custom)
        val data = metadata(stock).put("hash", stock.id.substringAfterLast(':'))
            .put("referenceCommit", PhotoModel.REFERENCE_COMMIT)
        if (stock.lut) {
            val cube = cubeFile(stock)
            cube.inputStream().use { StockPackage.write(output, data.toString(), cube.length(), it) }
        } else {
            data.put("source", "Andrea Volpato / https://github.com/andreavolpato/spektrafilm")
                .put("changes", "Spektramat: custom spectral and density response")
                .put("license", "CC BY-SA 4.0 https://creativecommons.org/licenses/by-sa/4.0/")
            StockPackage.write(output, data.toString(), 0, null)
        }
    }

    fun restore(input: InputStream): FilmStock {
        root.mkdirs()
        val temp = File.createTempFile("restore-", ".pending", root)
        try {
            val text = temp.outputStream().use { StockPackage.read(input, it) }
            // Only the single spectra array and the outer object are expected. Bound
            // nesting before handing third-party text to Android's recursive reader.
            var quoted = false; var escaped = false; var depth = 0
            for (ch in text) {
                if (escaped) { escaped = false; continue }
                if (ch == '\\' && quoted) escaped = true
                else if (ch == '"') quoted = !quoted
                else if (!quoted && (ch == '{' || ch == '[')) require(++depth <= 2)
                else if (!quoted && (ch == '}' || ch == ']')) require(--depth >= 0)
                else if (!quoted) require(ch !in "'/#")
            }
            require(depth == 0 && !quoted)
            val json = JSONObject(text)
            val stock = decode(json.getString("hash"), json, temp, importing = true)
            return existing(stock.id) ?: commit(stock, temp.takeIf { stock.lut })
        } finally { temp.delete() }
    }

    private fun lut(hash: String, name: String, info: LutInfo, profile: LutProfile) =
        FilmStock(profile.id(hash), name, false, false, false, "", lut = true, cubeSize = info.grid,
            lutInfo = info, lutProfile = profile)

    private fun copyAndHash(input: InputStream, output: OutputStream?): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        val buffer = ByteArray(65536)
        while (true) {
            val n = input.read(buffer)
            if (n == -1) break
            bytes += n
            if (n == 0) throw IOException("Invalid LUT stream")
            if (bytes > StockPackage.MAX_CUBE) throw IOException("LUT exceeds 16 MiB")
            digest.update(buffer, 0, n)
            output?.write(buffer, 0, n)
        }
        return digest.digest().hex()
    }

    fun importCube(input: InputStream, name: String, batch: Boolean = false,
                   profile: LutProfile = LutProfile.Default, expectedId: String? = null): FilmStock {
        root.mkdirs()
        val temp = File.createTempFile("lut-", ".pending", root)
        try {
            val hash = profile.hash(temp.outputStream().use { copyAndHash(input, it) })
            val id = profile.id(hash)
            require(expectedId == null || expectedId == id)
            // Per-photo tables stay resolvable for prints and undo, but must not flood Mine
            // or unarchive an existing entry when a project style is applied in bulk.
            (if (batch) entries[id] else existing(id))?.let { return it }
            return commit(lut(hash, clean(name), LutInfo.read(temp.path), profile).copy(archived = batch), temp)
        } finally { temp.delete() }
    }

    private fun reference(hash: String, name: String, base: String, model: ReferenceModel, strength: Float): FilmStock {
        val parent = requireNotNull(bundled.film(base))
        require(!parent.lut && !parent.positive && !parent.cine && !parent.blackAndWhite)
        require(strength in 0f..1f && hash == model.hash(base, strength))
        val stock = parent.copy(id = "ref:$hash", name = name, reference = model, base = base, strength = strength)
        Native.registerReference(stock.id, base, model.spectra.toFloatArray(), model.contrast, model.chroma, strength, model.biasEv)
        return stock
    }

    fun createReference(name: String, base: String, model: ReferenceModel, strength: Float, parentId: String?): FilmStock {
        root.mkdirs()
        val hash = model.hash(base, strength)
        existing("ref:$hash")?.let { return it }
        require(parentId == null || entries[parentId]?.reference != null)
        return commit(reference(hash, clean(name), base, model, strength).copy(parentId = parentId))
    }
}
