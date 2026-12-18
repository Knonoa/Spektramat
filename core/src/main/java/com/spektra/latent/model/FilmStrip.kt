package com.spektra.latent.model

import com.spektra.latent.i18n.localizedLabel

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal enum class StripMode(label: String) {
    Horizontal("横向整卷"), Vertical("纵向整卷"), Sleeve("胶片袋");

    private val sourceLabel = label
    val label: String get() = localizedLabel(sourceLabel)
}

/** One uniform shape for the viewing gates, independent of each photograph's saved crop. */
internal enum class StripGate(label: String, val units: Int) {
    Classic("3:2", 108), FourThree("4:3", 96), FiveFour("5:4", 90), Square("1:1", 72),
    Wide("16:9", 128), Panorama("65:24", 195);

    private val sourceLabel = label
    val label: String get() = localizedLabel(sourceLabel)
}

internal enum class StripEdge(label: String) {
    Perforated("135 · 齿孔"), Smooth("120 · 无齿孔"), Clean("无片边");

    private val sourceLabel = label
    val label: String get() = localizedLabel(sourceLabel)
}

internal enum class StripStock(label: String, val edge: StripEdge) {
    Film135("135 · 双排齿孔", StripEdge.Perforated),
    Film120("120 · 无齿孔", StripEdge.Smooth),
    Borderless("无片边", StripEdge.Clean);
    private val sourceLabel = label
    val label: String get() = localizedLabel(sourceLabel)


    val formats get() = StripProfile.entries.filter { it.stock == this }
}

/** Exposure opening in half-millimetre units: along the roll × across the roll. */
internal enum class StripProfile(val stock: StripStock, label: String, val along: Int, val across: Int, val gap: Int) {
    Full135(StripStock.Film135, "全格 · 36 × 24", 72, 48, 4),
    Half135(StripStock.Film135, "半格 · 17 × 24", 34, 48, 4),
    Pano135(StripStock.Film135, "XPan · 65 × 24", 130, 48, 3),
    Six45(StripStock.Film120, "645 · 41.5 × 56", 83, 112, 5),
    Six6(StripStock.Film120, "6×6 · 56 × 56", 112, 112, 5),
    Six7(StripStock.Film120, "6×7 · 68.5 × 56", 137, 112, 5),
    Six8(StripStock.Film120, "6×8 · 76 × 56", 152, 112, 5),
    Six9(StripStock.Film120, "6×9 · 约 83 × 56", 165, 112, 5),
    Six12(StripStock.Film120, "6×12 · 2:1", 224, 112, 8),
    Six17(StripStock.Film120, "6×17 · 168 × 56", 336, 112, 10);
    private val sourceLabel = label
    val label: String get() = localizedLabel(sourceLabel)


    val format get() = when (this) {
        Full135 -> Format.F135; Half135 -> Format.HALF; Pano135 -> Format.XPAN
        Six45 -> Format.F645; Six6 -> Format.F66; Six7 -> Format.F67; Six8 -> Format.F68
        Six9 -> Format.F69; Six12 -> Format.F612; Six17 -> Format.F617
    }

    // Nominal 35/61 mm stock width (120 is rounded here for display).
    val track get() = if (stock == StripStock.Film135) 70 else 122
}

internal data class StripFrame(val id: Long, val zoom: Float = 1f, val x: Float = 0f, val y: Float = 0f) {
    fun crop(width: Int, height: Int, vertical: Boolean): StripRect =
        crop(width, height, if (vertical) 2.0 / 3 else 3.0 / 2)

    fun crop(width: Int, height: Int, ratio: Double): StripRect {
        val w = (minOf(width.toDouble(), height * ratio) / zoom).roundToInt().coerceIn(1, width)
        val h = (minOf(height.toDouble(), width / ratio) / zoom).roundToInt().coerceIn(1, height)
        return StripRect(((width - w) * ((x + 1f) / 2f)).roundToInt(),
            ((height - h) * ((y + 1f) / 2f)).roundToInt(), w, h)
    }
}

internal data class FilmStrip(
    val name: String,
    val frames: List<StripFrame>,
    val mode: StripMode = StripMode.Horizontal,
    val perRow: Int = 5,
    val recipe: Look? = null,
    // null is the original strip geometry used by exports queued before the viewer.
    val gate: StripGate? = null,
    val edge: StripEdge = StripEdge.Perforated,
    val profile: StripProfile? = null,
    val gateShape: String = "auto",
    /** Null retains the date back configured for each photograph. */
    val dateBack: DateBack? = null,
) {
    init {
        require(frames.size in 2..MAX_FRAMES && frames.map { it.id }.distinct().size == frames.size)
        require(perRow in 1..MAX_FRAMES)
        require(frames.all { it.id > 0 && it.zoom in 1f..3f && it.x in -1f..1f && it.y in -1f..1f })
    }

    val usesViewerGeometry get() = profile != null || gate != null
    val viewingEdge get() = profile?.stock?.edge ?: edge
    val stock get() = profile?.stock ?: when (edge) {
        StripEdge.Perforated -> StripStock.Film135
        StripEdge.Smooth -> StripStock.Film120
        StripEdge.Clean -> StripStock.Borderless
    }
    val gateLabel get() = profile?.label ?: (gate ?: StripGate.Classic).label

    fun withStock(stock: StripStock) = if (stock == StripStock.Borderless) {
        copy(profile = null, gate = gate ?: StripGate.Classic, edge = stock.edge)
    } else withProfile(profile?.takeIf { it.stock == stock } ?: stock.formats.first())

    fun withProfile(profile: StripProfile) = copy(profile = profile, gate = null, edge = profile.stock.edge)

    val viewingGate get() = if (viewingEdge == StripEdge.Clean) "auto" else gateShape
    fun backFor(look: Look): DateBack? {
        if (!usesViewerGeometry || viewingEdge == StripEdge.Clean) return null
        if (!(profile?.format ?: Format.of(look.format)).hasDateBack) return null
        return (dateBack ?: look.date).takeIf { it.on && it.opacity > 0f }
    }

    val rollCode: String get() = "R" + Math.floorMod(name.hashCode(), 10_000).toString().padStart(4, '0')

    fun toJson(): JSONObject = JSONObject().put("name", name).put("mode", mode.name).put("perRow", perRow)
        .put("recipe", recipe?.toJson()).put("gate", gate?.name).put("edge", viewingEdge.name).put("profile", profile?.name)
        .put("gateShape", gateShape).put("dateBack", dateBack?.toJson()).put("frames", JSONArray(frames.map {
            JSONObject().put("id", it.id).put("zoom", it.zoom.toDouble()).put("x", it.x.toDouble()).put("y", it.y.toDouble())
        }))

    companion object {
        const val MAX_FRAMES = 36
        fun fromJson(json: JSONObject): FilmStrip {
            val frames = json.getJSONArray("frames")
            require(frames.length() in 2..MAX_FRAMES)
            return FilmStrip(json.getString("name"), List(frames.length()) { index ->
                val o = frames.getJSONObject(index)
                StripFrame(o.getLong("id"), o.optDouble("zoom", 1.0).toFloat(),
                    o.optDouble("x", 0.0).toFloat(), o.optDouble("y", 0.0).toFloat())
            }, StripMode.valueOf(json.getString("mode")), json.getInt("perRow"),
                json.optJSONObject("recipe")?.let { Look.fromJson(it.toString()) },
                StripGate.entries.firstOrNull { it.name == json.optString("gate") },
                StripEdge.entries.firstOrNull { it.name == json.optString("edge") } ?: StripEdge.Perforated,
                StripProfile.entries.firstOrNull { it.name == json.optString("profile") },
                EdgeChoices.valid(EdgeChoices.rollGates, json.optString("gateShape")),
                json.optJSONObject("dateBack")?.let(DateBack::fromJson))
        }
    }
}

internal data class StripRect(val x: Int, val y: Int, val w: Int, val h: Int) {
    val right get() = x + w
    val bottom get() = y + h
    fun contains(px: Float, py: Float) = px >= x && px < right && py >= y && py < bottom
}

/** Preview and export use the same integer frame geometry. */
internal class StripLayout(mode: StripMode, count: Int, perRow: Int, val scale: Int,
                           gate: StripGate? = null, edge: StripEdge = StripEdge.Perforated, profile: StripProfile? = null,
                           private val pixelDivisor: Int = 1) {
    constructor(strip: FilmStrip, scale: Int) : this(strip, scale, 1)
    private constructor(strip: FilmStrip, scale: Int, pixelDivisor: Int) : this(strip.mode, strip.frames.size, strip.perRow,
        scale, strip.gate, strip.viewingEdge, strip.profile, pixelDivisor)

    val pixelScale: Float get() = scale.toFloat() / pixelDivisor
    private fun px(units: Int) = (units * scale + pixelDivisor / 2) / pixelDivisor

    private val dense = profile != null || gate != null
    private val trim = profile == null && dense && edge == StripEdge.Clean
    private val cellLong = profile?.along ?: gate?.units ?: 30
    private val cellShort = profile?.across ?: if (dense) 72 else 20
    private val gap = profile?.gap ?: if (dense) 3 else 1
    val pitch = cellLong + gap
    val rebate = profile?.let { (it.track - cellShort) / 2 }
        ?: if (trim) 0 else if (!dense) 5 else if (edge == StripEdge.Smooth) 9 else 11
    val vertical = mode == StripMode.Vertical
    val sleeve = mode == StripMode.Sleeve
    val columns = if (sleeve) perRow.coerceIn(1, count) else count
    val rows = if (sleeve) (count + columns - 1) / columns else 1
    private val lead = if (profile != null) profile.gap + (if (sleeve) 1 else 3)
        else if (trim) 0 else if (dense) 5 else if (sleeve) 4 else 18
    private val tail = if (dense) lead else if (sleeve) 4 else 12
    private val along = lead + columns * pitch - gap + tail
    private val margin = if (sleeve && !dense) 6 else 0
    private val head = if (sleeve && !dense) 16 else 0
    val track = cellShort + 2 * rebate
    private val rowPitch = track + if (profile != null) 9 else if (dense) 14 else 5
    val width = px(if (vertical) track else along + 2 * margin)
    val height = px(if (vertical) along else head + (rows - 1) * rowPitch + track + margin)
    val cells = List(count) { i ->
        val row = i / columns
        val u = lead + (i % columns) * pitch
        val v = rebate
        if (vertical) StripRect(px(v), px(u), px(cellShort), px(cellLong))
        else StripRect(px(margin + u), px(head + row * rowPitch + v), px(cellLong), px(cellShort))
    }

    fun rail(row: Int) = if (vertical) StripRect(0, 0, width, height)
        else StripRect(px(margin), px(head + row * rowPitch), px(along), px(track))

    fun occupiedIn(row: Int) = (cells.size - row * columns).coerceIn(0, columns)
    fun occupiedLength(row: Int): Int = px(if (sleeve) lead + occupiedIn(row) * pitch - gap + tail else along)
    fun leadLength() = lead * scale
    fun tailLength() = tail * scale

    companion object {
        const val MAX_EDGE = 12_000
        const val MAX_PIXELS = 8_000_000
        fun output(strip: FilmStrip): StripLayout {
            val base = StripLayout(strip, 1)
            val scale = minOf(60, MAX_EDGE / maxOf(base.width, base.height),
                floor(sqrt(MAX_PIXELS.toDouble() / (base.width.toLong() * base.height))).toInt())
            // A maximum-length 6×17 roll can already exceed the edge limit at 2 px/mm.
            // Its opening has even dimensions, so 1 px/mm still preserves its exact aspect ratio.
            return if (scale == 0) StripLayout(strip, 1, 2) else StripLayout(strip, scale)
        }
    }
}
