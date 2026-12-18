package com.spektra.latent.ui.darkroom

import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import com.spektra.latent.R
import com.spektra.latent.engine.FilmStock
import com.spektra.latent.engine.PairFailure
import com.spektra.latent.engine.PairedFit
import com.spektra.latent.engine.PatchPair
import com.spektra.latent.engine.ReferenceModel
import com.spektra.latent.i18n.tr
import com.spektra.latent.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal fun pairFailureText(reason: PairFailure.Reason, number: Int) = tr(when (reason) {
    PairFailure.Reason.SIZE -> R.string.fit_small
    PairFailure.Reason.ASPECT -> R.string.fit_aspect
    PairFailure.Reason.DUPLICATE -> R.string.fit_duplicate
    PairFailure.Reason.COVERAGE -> R.string.fit_coverage
    PairFailure.Reason.TONES -> R.string.fit_flat
    PairFailure.Reason.TEXTURE -> R.string.fit_texture
    PairFailure.Reason.ALIGNMENT -> R.string.fit_alignment
}, number)

/** The training decision and diagnostics stay fixed. Only the current proof is
 * re-scored on edit; never leave the previous proof's grade on screen. */
@Composable
internal fun PairFitReport(result: PairedFit.Result, samples: PairedFit.Samples, base: FilmStock,
                           model: ReferenceModel, strength: Float, hybrid: Boolean) {
    var expanded by remember(result) { mutableStateOf(false) }
    val auto = result.score
    var current by remember(result, model, strength, base) {
        mutableStateOf(auto.takeIf { !samples.canCheck || (model === result.model && strength == 1f) })
    }
    var failed by remember(result, model, strength, base) { mutableStateOf(false) }
    LaunchedEffect(result, model, strength, base) {
        if (current != null) return@LaunchedEffect
        delay(250)
        try {
            current = withContext(Dispatchers.Default) { samples.score(base, model, strength) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    val score = current
    val evidence = result.evidence
    val confidence = score?.let(result::confidence)
    val summary = when (confidence) {
        null -> if (failed) R.string.fit_score_failed else R.string.lab_pending
        PairedFit.Confidence.UNCHECKED -> if (samples.canCheck) R.string.fit_score_failed else R.string.fit_unchecked
        PairedFit.Confidence.NO_GAIN -> R.string.lab_pair_warn
        PairedFit.Confidence.LARGE_ERROR -> R.string.fit_error
        PairedFit.Confidence.LIMITED -> when {
            evidence.narrowTones || evidence.missingZone -> R.string.fit_tones
            evidence.narrowColour -> R.string.fit_colour
            evidence.weakStructure || evidence.sparse -> R.string.fit_sparse
            result.active < 9 -> R.string.fit_rank
            result.atLimit -> R.string.fit_limit
            else -> R.string.fit_marginal
        }
        PairedFit.Confidence.SUPPORTED -> R.string.fit_supported
    }
    val warning = summary == R.string.fit_score_failed || confidence == PairedFit.Confidence.NO_GAIN ||
        confidence == PairedFit.Confidence.LARGE_ERROR
    if (samples.canCheck) {
        Txt(tr(R.string.lab_pair_test, auto.checks), Type.micro, maxLines = 2)
        if (score != null && score.available) Txt(tr(R.string.lab_pair_scores, score.baseline, score.fitted), Type.body,
            color = if (warning) Ink.Rec else Ink.Accent, maxLines = 2)
    }
    Gap(height = 4.dp)
    val verdict = tr(summary)
    StockStatus(tr(R.string.lab_pair_summary, evidence.pairs), if (score != null && score.available)
        "${tr(R.string.lab_pair_scores, score.baseline, score.fitted)} · $verdict" else verdict)
    Txt(verdict, Type.label, color = if (warning) Ink.Rec else Ink.GlassText, maxLines = 4)
    val comparison = result.comparison
    if (hybrid && comparison == null) {
        Txt(tr(if (result.guarded) R.string.fit_guarded else R.string.studio_no_net), Type.micro, maxLines = 3)
    } else if (comparison != null && comparison.available) {
        Txt(tr(if (comparison.choseWarm) R.string.studio_warm else R.string.studio_cold,
            comparison.cold, comparison.warm), Type.micro, maxLines = 4)
    } else if (comparison != null) {
        Txt(tr(if (comparison.choseWarm) R.string.fit_used_warm else R.string.fit_used_cold), Type.micro, maxLines = 2)
    }
    Gap(height = 6.dp)
    Chip(tr(if (expanded) R.string.fit_hide else R.string.fit_details), expanded, { expanded = !expanded }, height = 32.dp)
    if (expanded) {
        Gap(height = 6.dp)
        Txt(tr(R.string.fit_cells, evidence.trainingCells, evidence.pairs * PatchPair.trainingCapacity, auto.checks,
            evidence.minAgreement), Type.micro, maxLines = 4)
        Txt(tr(R.string.fit_zones, evidence.shadows, evidence.midtones, evidence.highlights,
            evidence.tones, evidence.hues), Type.micro, maxLines = 4)
        Txt(tr(R.string.fit_params, result.active, evidence.coloured), Type.micro, maxLines = 3)
        if (result.atLimit && summary != R.string.fit_limit) Txt(tr(R.string.fit_limit), Type.micro, maxLines = 3)
        if (score != null && score.available && evidence.pairs > 1)
            Txt(tr(R.string.fit_worst, score.worst), Type.micro, maxLines = 2)
        Gap(height = 4.dp)
        Txt(tr(R.string.fit_scope), Type.micro, color = Ink.GlassDim, maxLines = 5)
    }
}
