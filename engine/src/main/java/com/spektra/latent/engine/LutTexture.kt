package com.spektra.latent.engine

import org.json.JSONObject

/** Optional texture over a LUT, in percent. Its grain replaces the LUT's own grain while enabled. */
data class LutTexture(
    val enabled: Boolean = false,
    val grain: Float = 45f,
    val halation: Float = 55f,
    val paper: Float = 20f,
) {
    /** Apply the persisted/UI bounds without changing the disabled state. */
    fun clamped(): LutTexture {
        fun amount(value: Float, fallback: Float, max: Float) =
            if (value.isFinite()) value.coerceIn(0f, max) else fallback
        val g = amount(grain, Default.grain, 200f)
        val h = amount(halation, Default.halation, 200f)
        val p = amount(paper, Default.paper, 100f)
        return if (g == grain && h == halation && p == paper) this else LutTexture(enabled, g, h, p)
    }

    /** Omit only the factory setting: switching off must not discard edited amounts. */
    fun toJsonOrNull(): JSONObject? {
        val t = clamped()
        if (t == Default) return null
        return JSONObject().put("enabled", t.enabled).put("grain", t.grain.toDouble())
            .put("halation", t.halation.toDouble()).put("paper", t.paper.toDouble())
    }

    companion object {
        val Default = LutTexture()

        fun fromJson(o: JSONObject?): LutTexture {
            if (o == null) return Default
            return LutTexture(
                enabled = o.opt("enabled") as? Boolean ?: false,
                grain = o.optDouble("grain", Default.grain.toDouble()).toFloat(),
                halation = o.optDouble("halation", Default.halation.toDouble()).toFloat(),
                paper = o.optDouble("paper", Default.paper.toDouble()).toFloat(),
            ).clamped()
        }
    }
}
