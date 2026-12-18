package com.spektra.latent.engine

import java.security.MessageDigest

/** Stable wire codes, not enum positions. Camera profiles are input-only; Rec.709
 * signal and display gamma are deliberately different full-range transforms. */
enum class LutEncoding(val code: Int, val label: String) {
    SRGB(0, "sRGB"), BT709(1, "BT.709 OETF"), GAMMA24(2, "Rec.709 γ2.4"), LINEAR(3, "Linear sRGB"),
    VLOG(4, "V-Log / V-Gamut"), SLOG3_CINE(5, "S-Log3 / S-Gamut3.Cine"),
    SLOG3(6, "S-Log3 / S-Gamut3"), DLOG(7, "D-Log / D-Gamut");

    val display get() = code <= 3
}

data class LutProfile(val input: LutEncoding = LutEncoding.SRGB, val output: LutEncoding = LutEncoding.SRGB) {
    init { require(output.display) }
    val wire get() = 10 * input.code + output.code
    val label get() = "${input.label} → ${output.label}"

    // Keep legacy file IDs byte-for-byte; variants must never overwrite or recolour a saved look.
    internal fun hash(original: String): String = if (wire == 0) original else
        MessageDigest.getInstance("SHA-256").digest("Spektramat LUT v1:$wire:$original".toByteArray()).hex()
    internal fun id(hash: String) = if (wire == 0) "lut:user:$hash" else "lut:user:p${input.code}${output.code}:$hash"

    companion object {
        val Default = LutProfile()
        internal fun fromWire(n: Int) = LutProfile(LutEncoding.entries.first { it.code == n / 10 },
            LutEncoding.entries.first { it.code == n % 10 })
    }
}

/** Grid is zero for pure 1D curves; do not mislabel 4096 samples as a 4096³ grid. */
data class LutInfo(val grid: Int, val curve: Int = 0, val bits3dl: Int = 0, val hald: Int = 0) {
    init {
        require(grid in 2..65 || (grid == 0 && curve != 0))
        require(curve == 0 || curve in 2..65536)
        require(bits3dl == 0 || (grid >= 4 && curve == 0 && hald == 0 && bits3dl in listOf(8,10,12,16)))
        require(hald == 0 || (hald in 2..8 && grid == hald*hald && curve == 0))
    }
    val label get() = when {
        hald != 0 -> "Hald $hald · $grid³"
        bits3dl != 0 -> "3DL · $grid³ · $bits3dl-bit"
        grid == 0 -> "1D · $curve"
        curve != 0 -> "1D $curve + 3D $grid³"
        else -> "3D · $grid³"
    }
    internal val legacy get() = curve == 0 && bits3dl == 0 && hald == 0
    companion object {
        internal fun read(path: String) = Native.validateCube(path).let { LutInfo(it[0], it[1], it[2], it[3]) }
    }
}
