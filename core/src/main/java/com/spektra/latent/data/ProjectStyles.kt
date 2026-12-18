package com.spektra.latent.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.spektra.latent.engine.ReferenceModel
import java.nio.ByteBuffer

/** A project-local analysis, independent of reference documents and of any baked per-photo LUT. */
class ProjectStyle internal constructor(
    val id: Long, val rollId: Long, val name: String, val model: ReferenceModel,
    val embedding: FloatArray? = null,
)

/** Accessed only under Library's catalogue lock. There are no image, URI or arbitrary metadata fields. */
internal object ProjectStyles {
    // Big-endian SPS1: marker, contrast, chroma, EV, count, flags (all 32 bits), then three spectra.
    private const val FORMAT = 0x53505331
    private const val SAMPLES = 3 * ReferenceModel.BANDS
    private const val MODEL_BYTES = (6 + SAMPLES) * 4
    private const val EMBEDDING_BYTES = CanonMatch.DIMENSIONS * 4
    // tools/color_match/match.py: the same vector length does not imply compatible SSL weights.
    private const val EMBEDDING_VERSION = "spektramat/canoncgt-ssl/style-v1:" +
        "5630c6dd5ceefa0d36d69ad298a5b87f1260dd02620a60af84cb4e259b4ad362"
    private val location = Regex("""(?i)(?:[a-z][a-z0-9+.-]*:[/\\]|(?:^|\s)[a-z][a-z0-9+.-]*:\S|^[/\\])""")

    fun validName(name: String): Boolean = name.length in 1..40 && name == name.trim() &&
        name.none { it.isISOControl() || it == '\u2028' || it == '\u2029' } &&
        Charsets.UTF_8.newEncoder().canEncode(name) && !location.containsMatchIn(name)

    fun encodeModel(model: ReferenceModel): ByteArray = ByteBuffer.allocate(MODEL_BYTES).apply {
        require(!model.paired) // ReferenceMatch only accepts unpaired analyses.
        putInt(FORMAT)
        putFloat(model.contrast); putFloat(model.chroma); putFloat(model.biasEv)
        putInt(model.count); putInt(0)
        model.spectra.forEach { putFloat(it) }
    }.array()

    fun decodeModel(bytes: ByteArray): ReferenceModel? {
        if (bytes.size != MODEL_BYTES) return null
        val data = ByteBuffer.wrap(bytes)
        if (data.int != FORMAT) return null
        val contrast = data.float; val chroma = data.float; val biasEv = data.float
        val count = data.int
        if (data.int != 0) return null // No paired models or other flags in SPS1.
        return try {
            ReferenceModel.fromAnalysis(List(SAMPLES) { data.float }, contrast, chroma, count, biasEv)
        } catch (_: IllegalArgumentException) { null } // Skip just this damaged row.
    }

    fun encodeEmbedding(values: FloatArray): ByteArray {
        require(CanonMatch.isUnit(values))
        return ByteBuffer.allocate(EMBEDDING_BYTES).apply { asFloatBuffer().put(values) }.array()
    }

    fun decodeEmbedding(bytes: ByteArray): FloatArray? {
        if (bytes.size != EMBEDDING_BYTES) return null
        val data = ByteBuffer.wrap(bytes)
        return FloatArray(CanonMatch.DIMENSIONS) { data.float }.takeIf(CanonMatch::isUnit)
    }

    fun insert(db: SQLiteDatabase, rollId: Long, name: String, model: ReferenceModel, embedding: FloatArray?): ProjectStyle {
        val label = name.trim()
        require(validName(label))
        val snapshot = ReferenceModel.fromAnalysis(model.spectra, model.contrast, model.chroma, model.count, model.biasEv, model.paired)
        require(embedding == null || embedding.size == CanonMatch.DIMENSIONS)
        val vector = embedding?.copyOf()
        val id = db.insertOrThrow("project_style", null, ContentValues().apply {
            put("roll_id", rollId); put("name", label); put("model", encodeModel(snapshot))
            if (vector != null) {
                put("embedding_version", EMBEDDING_VERSION)
                put("embedding", encodeEmbedding(vector))
            }
        })
        return ProjectStyle(id, rollId, label, snapshot, vector)
    }

    // Bound every projected value before it reaches CursorWindow. An incompatible or broken
    // optional vector leaves the independently validated spectral path available.
    fun list(db: SQLiteDatabase, rollId: Long, id: Long? = null): List<ProjectStyle> = db.rawQuery(
        """SELECT s.id, s.name, s.model,
                  CASE WHEN s.embedding_version=? AND typeof(s.embedding)='blob'
                       AND length(s.embedding)=$EMBEDDING_BYTES THEN s.embedding END
           FROM project_style s JOIN roll r ON r.id=s.roll_id
           WHERE s.roll_id=? AND r.archived=0 AND s.id>0 ${if (id == null) "" else "AND s.id=?"}
             AND typeof(s.name)='text' AND length(CAST(s.name AS BLOB)) BETWEEN 1 AND 160
             AND typeof(s.model)='blob' AND length(s.model)=$MODEL_BYTES
           ORDER BY s.id DESC""",
        listOfNotNull(EMBEDDING_VERSION, rollId.toString(), id?.toString()).toTypedArray(),
    ).use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val name = cursor.getString(1)
                if (!validName(name)) continue
                val model = decodeModel(cursor.getBlob(2)) ?: continue
                val vector = if (cursor.isNull(3)) null else decodeEmbedding(cursor.getBlob(3))
                add(ProjectStyle(cursor.getLong(0), rollId, name, model, vector))
            }
        }
    }
}
