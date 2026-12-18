package com.spektra.latent.data

import com.spektra.latent.model.Look

/** Picking and rating are catalogue metadata, independent of the render revision. */
enum class Pick(val code: Int) { None(0), Keep(1), Reject(-1) }

internal enum class PhotoFilter {
    All, Picks, Rated, Edited, Untouched, Rejected;

    fun accepts(frame: Frame): Boolean = when (this) {
        All -> true
        Picks -> frame.pick == Pick.Keep
        Rated -> frame.rating >= 4 && frame.pick != Pick.Reject
        Edited -> frame.edited
        Untouched -> !frame.edited
        Rejected -> frame.pick == Pick.Reject
    }
}

/** Stock and paper travel together, so switching between colour and B&W never pairs incompatible materials. */
internal enum class SyncPart {
    Film, Finish, Tone, Exposure, Balance, Border, Optics;

    companion object { val defaults = setOf(Film, Finish, Tone) }
}

/** Start with the destination: new Look fields and private sources are opt-in, never copied by accident. */
internal fun Look.syncedFrom(source: Look, parts: Set<SyncPart>): Look {
    var result = this
    if (SyncPart.Film in parts) result = result.copy(
        film = source.film, paper = source.paper, scan = source.scan, whitePoint = source.whitePoint,
        lutIntensity = source.lutIntensity, lutTexture = source.lutTexture,
        grain = source.grain, halation = source.halation,
        interLayer = source.interLayer, printExposure = source.printExposure, filterY = source.filterY,
        filterM = source.filterM, glare = source.glare, model = source.model,
    )
    if (SyncPart.Finish in parts) result = result.copy(
        curve = source.curve, curveR = source.curveR, curveG = source.curveG, curveB = source.curveB,
        mixer = source.mixer, grading = source.grading, gradingBalance = source.gradingBalance,
        gradingBlending = source.gradingBlending, vignette = source.vignette,
    )
    if (SyncPart.Tone in parts) result = result.copy(
        contrast = source.contrast, highlights = source.highlights, shadows = source.shadows,
        whites = source.whites, blacks = source.blacks, vibrance = source.vibrance, saturation = source.saturation,
    )
    if (SyncPart.Exposure in parts) result = result.copy(exposure = source.exposure)
    if (SyncPart.Balance in parts) result = result.copy(temperature = source.temperature, tint = source.tint)
    if (SyncPart.Border in parts) result = result.copy(
        edge = source.edge.copy(frameNumber = edge.frameNumber), date = source.date.copy(manual = date.manual),
    )
    if (SyncPart.Optics in parts) result = result.copy(
        creative = creative.copy(softFocus = source.creative.softFocus, glow = source.creative.glow, flare = source.creative.flare),
    )
    return result
}

/** The preview and the write use the same immutable selection. No expansion to later imports. */
internal class SyncPlan(val source: Frame, targets: List<Frame>, parts: Set<SyncPart>, includeEdited: Boolean,
                        meters: Map<Long, SceneMeter>? = null, textureOnly: Boolean = false) {
    private val match = if (textureOnly) null else meters?.get(source.id)?.let { SmartMatch(source.look,it) }
    private val copyParts = if (meters == null) parts else parts - SyncPart.Balance - SyncPart.Exposure
    // Keep the explicit texture-only mode fail-closed even for a stale or non-LUT reference.
    private val candidates = targets.distinctBy { it.id }.filter {
        it.rollId == source.rollId && it.id != source.id &&
            (!textureOnly || (source.look.film.startsWith("lut:") && it.look.film.startsWith("lut:")))
    }
    val rejected = candidates.count { it.pick == Pick.Reject }
    val protected = candidates.count { it.pick != Pick.Reject && it.edited }
    private val eligible = candidates.filter { it.pick != Pick.Reject && (includeEdited || !it.edited) }
    val eligibleCount get() = eligible.size
    // Offer an explicit opt-in when only a non-default group (often the date back)
    // differs. Never turn on exposure, white balance or overwrite protection implicitly.
    val otherDifferences: Set<SyncPart> by lazy {
        if (textureOnly) emptySet() else SyncPart.entries.filterTo(linkedSetOf()) { part ->
            part !in copyParts && (meters == null || (part != SyncPart.Exposure && part != SyncPart.Balance)) &&
                eligible.any { it.look.syncedFrom(source.look, setOf(part)) != it.look }
        }
    }
    val changes = eligible.mapNotNull { frame ->
        val style = if (textureOnly) frame.look.copy(lutTexture = source.look.lutTexture)
            else frame.look.syncedFrom(source.look, copyParts)
        val reading = meters?.get(frame.id)
        val next = if (match != null && reading != null) match.apply(style,reading) else style
        if (next == frame.look) null else frame to next
    }
}

internal data class SyncUndo(val projectId: Long, val originals: List<Frame>, val matched: Boolean)
