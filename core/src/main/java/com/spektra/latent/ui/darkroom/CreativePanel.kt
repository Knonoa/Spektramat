package com.spektra.latent.ui.darkroom

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.spektra.latent.data.Frame
import com.spektra.latent.model.CreativeLook
import com.spektra.latent.model.ExposureLayer
import com.spektra.latent.model.ExposurePlacement
import com.spektra.latent.ui.Btn
import com.spektra.latent.ui.BtnKind
import com.spektra.latent.ui.BtnSize
import com.spektra.latent.ui.Ctl
import com.spektra.latent.ui.FileImage
import com.spektra.latent.ui.Glyph
import com.spektra.latent.ui.IconButton
import com.spektra.latent.ui.Ink
import com.spektra.latent.ui.Ruler
import com.spektra.latent.ui.Opt
import com.spektra.latent.ui.Seg
import com.spektra.latent.ui.SegStyle
import com.spektra.latent.ui.Toggle
import com.spektra.latent.ui.Txt
import com.spektra.latent.ui.Type
import java.io.File
import kotlin.math.roundToInt

@Composable
internal fun CreativePanel(
    host: LookHost,
    frame: Frame,
    importing: Boolean,
    composingLayer: String?,
    onComposeLayer: (String?) -> Unit,
    onImport: (List<Uri>) -> Unit,
    thumbnail: (ExposureLayer) -> File?,
) {
    val creative = host.look.creative
    fun change(value: CreativeLook) = host.change(host.look.copy(creative = value))
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) onImport(uris)
    }
    Ctl(tr(R.string.ui_0338), value = "${creative.layers.size + 1} / ${CreativeLook.MAX_IMAGES}",
        valueSet = creative.layers.isNotEmpty(), note = tr(R.string.ui_0339)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Camera RAWs often have an application/* MIME type in document providers.
            Btn(if (importing) tr(R.string.ui_0340) else tr(R.string.ui_0341), { picker.launch(arrayOf("*/*")) },
                kind = BtnKind.Line, size = BtnSize.Small, icon = Glyph.Plus,
                enabled = !importing && creative.layers.size < CreativeLook.MAX_LAYERS)
            if (creative.layers.isNotEmpty()) {
                ExposureRow(tr(R.string.ui_0342, (frame.name)), frame.thumb, creative.baseWeight, null,
                    { change(host.look.creative.copy(baseWeight = it.coerceAtLeast(1f))) }, host::commit, minimum = 1f)
                for (layer in creative.layers) {
                    ExposureRow(layer.name, thumbnail(layer), layer.weight, {
                        change(host.look.creative.copy(layers = host.look.creative.layers.filterNot { it.id == layer.id }))
                        host.commit()
                    }, { amount ->
                        change(host.look.creative.copy(layers = host.look.creative.layers.map {
                            if (it.id == layer.id) it.copy(weight = amount) else it
                        }))
                    }, host::commit)
                    val open = composingLayer == layer.id
                    Btn(if (open) tr(R.string.ui_0343) else tr(R.string.ui_0344, (layer.name)), {
                        onComposeLayer(if (open) null else layer.id)
                    }, kind = BtnKind.Line, size = BtnSize.Small)
                    if (open) {
                        fun place(edit: (ExposurePlacement) -> ExposurePlacement) {
                            change(host.look.creative.copy(layers = host.look.creative.layers.map {
                                if (it.id == layer.id) it.copy(placement = edit(it.placement)) else it
                            }))
                        }
                        val p = layer.placement
                        Txt(tr(R.string.ui_0345), Type.micro, color = Ink.GlassDim, maxLines = 2)
                        DetailGroup(tr(R.string.ui_0346), p.x != 0f || p.y != 0f || p.scale != 1f || p.rotation != 0f) {
                            PlacementRuler(tr(R.string.ui_0347), p.x * 100, -100f, 100f, 0f, "%", { n -> place { it.copy(x = n / 100) } }, host::commit)
                            PlacementRuler(tr(R.string.ui_0348), p.y * 100, -100f, 100f, 0f, "%", { n -> place { it.copy(y = n / 100) } }, host::commit)
                            PlacementRuler(tr(R.string.ui_0349), p.scale * 100, 25f, 300f, 100f, "%", { n -> place { it.copy(scale = n / 100) } }, host::commit)
                            PlacementRuler(tr(R.string.ui_0350), p.rotation, -180f, 180f, 0f, "°", { n -> place { it.copy(rotation = n) } }, host::commit)
                        }
                        Ctl(tr(R.string.ui_0351), note = tr(R.string.ui_0352), trailing = {
                            Toggle(p.gradient, { enabled -> place { it.copy(gradient = enabled) }; host.commit() }, tr(R.string.ui_0351))
                        })
                        if (p.gradient) {
                            PlacementRuler(tr(R.string.ui_0353), p.angle, -180f, 180f, 0f, "°", { n -> place { it.copy(angle = n) } }, host::commit)
                            PlacementRuler(tr(R.string.ui_0354), p.midpoint * 100, -100f, 100f, 0f, "%", { n -> place { it.copy(midpoint = n / 100) } }, host::commit)
                            PlacementRuler(tr(R.string.ui_0355), p.feather * 100, 2f, 100f, 50f, "%", { n -> place { it.copy(feather = n / 100) } }, host::commit)
                        }
                        Btn(tr(R.string.ui_0356), { place { ExposurePlacement() }; host.commit() }, kind = BtnKind.Glass, size = BtnSize.Small)
                    }
                }
                Btn(tr(R.string.ui_0357), {
                    change(host.look.creative.copy(baseWeight = 100f, layers = emptyList()))
                    host.commit()
                }, kind = BtnKind.Glass, size = BtnSize.Small)
                Txt(tr(R.string.ui_0358), Type.micro, color = Ink.GlassDim, maxLines = 2)
            }
        }
    }
    var effect by rememberSaveable { mutableIntStateOf(0) }
    val effects = listOf(tr(R.string.ui_0359), tr(R.string.ui_0360), tr(R.string.ui_0361))
    val amounts = listOf(creative.softFocus, creative.flare, creative.glow)
    Ctl(tr(R.string.ui_0362)) {
        Seg(effects.mapIndexed { i, name -> Opt(i.toString(), if (amounts[i] > 0f) "$name ·" else name) },
            effect.toString(), { effect = it.toInt() }, Modifier.fillMaxWidth(), SegStyle.Workbench, block = true)
    }
    val label = effects[effect]
    Ctl(label, value = "${amounts[effect].roundToInt()}%", valueSet = amounts[effect] > 0f) {
        Ruler(label, amounts[effect], 0f, 100f, 1f, 0f, { amount ->
            val l = host.look.creative
            change(when (effect) {
                0 -> l.copy(softFocus = amount)
                1 -> l.copy(flare = amount)
                else -> l.copy(glow = amount)
            })
        }, host::commit)
    }

}

@Composable
private fun ExposureRow(
    name: String, thumb: File?, weight: Float, onRemove: (() -> Unit)?,
    onChange: (Float) -> Unit, onSettled: () -> Unit, minimum: Float = 0f,
) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (thumb != null) FileImage(thumb, Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)))
            Txt(name, Type.label, Modifier.weight(1f), color = Ink.GlassText, maxLines = 1)
            Txt("${weight.roundToInt()}%", Type.numSmall, color = Ink.GlassDim)
            if (onRemove != null) IconButton(Glyph.Close, tr(R.string.ui_0363, (name)), onRemove, size = 36.dp)
        }
        Ruler(tr(R.string.ui_0364, (name)), weight, minimum, 100f, 1f, 100f, onChange, onSettled)
    }
}

@Composable
private fun PlacementRuler(label: String, value: Float, min: Float, max: Float, reset: Float, unit: String,
                           change: (Float) -> Unit, settled: () -> Unit) {
    Ctl(label, value = "${value.roundToInt()}$unit", valueSet = value != reset) {
        Ruler(label, value, min, max, 1f, reset, change, settled)
    }
}
