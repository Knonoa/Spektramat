package com.spektra.latent.ui.darkroom

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.spektra.latent.R
import com.spektra.latent.data.ProjectStyle
import com.spektra.latent.data.SkinGuard
import com.spektra.latent.i18n.tr
import com.spektra.latent.integration.FilinControl
import com.spektra.latent.ui.*

@Composable
internal fun StyleRows(styles: List<ProjectStyle>, selectedId: Long?, enabled: Boolean,
                       select: (ProjectStyle) -> Unit, remove: ((ProjectStyle) -> Unit)? = null) {
    var confirm by remember { mutableStateOf<Long?>(null) }
    for (item in styles) key(item.id) {
        val active = item.id == selectedId
        if (confirm != item.id) {
            val choose = { select(item) }
            FilinControl(tr(R.string.match_styles_in, item.name), enabled, "choice", active, target = item.id) { choose() }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                .background(if (active) Ink.AccentSoft else Color.Transparent), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable(enabled, onClick = choose).semantics { selected = active }
                    .heightIn(min = 54.dp).padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (active) Glyph.Check else Glyph.Spectrum, tint = if (active) Ink.Accent else Ink.GlassDim)
                    Column(Modifier.weight(1f)) {
                        Txt(item.name, Type.body, color = Ink.GlassText)
                        Txt(tr(R.string.match_style_count, item.model.count) + if (item.embedding == null) "" else "  ·  AI", Type.micro)
                    }
                    if (remove != null) Icon(Glyph.Chevron, size = 15.dp, tint = Ink.GlassDim)
                }
                if (remove != null) IconButton(Glyph.Trash, "${tr(R.string.match_style_remove)} · ${item.name}",
                    { confirm = item.id }, enabled = enabled)
            }
        } else if (remove != null) {
            val prompt = tr(R.string.match_style_confirm, item.name)
            StockStatus(tr(R.string.match_styles), prompt)
            Txt(prompt, Type.label, maxLines = 4)
            Row(Modifier.padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn(tr(R.string.match_batch_stop), { confirm = null }, Modifier.weight(1f), BtnKind.Line, BtnSize.Small, enabled = enabled)
                Btn(tr(R.string.match_style_remove), { confirm = null; remove(item) }, Modifier.weight(1f), BtnKind.Danger,
                    BtnSize.Small, enabled = enabled)
            }
        }
    }
}

@Composable
internal fun MatchOptions(canUseAI: Boolean, ai: Boolean, skin: SkinGuard, face: Boolean?, enabled: Boolean,
                          onAI: (Boolean) -> Unit, onSkin: (SkinGuard) -> Unit) {
    if (canUseAI) {
        Gap(height = 6.dp)
        Seg(listOf(Opt("fast", tr(R.string.match_quick)), Opt("ai", tr(R.string.match_neural))),
            if (ai) "ai" else "fast", { if (enabled) onAI(it == "ai") }, Modifier.fillMaxWidth(), SegStyle.Small, block = true)
    }
    val note = when {
        skin == SkinGuard.Off -> null
        face == true -> R.string.match_face_note
        skin == SkinGuard.On -> R.string.match_skin_note
        else -> R.string.match_skin_auto_note
    }
    SettingRow(tr(R.string.match_skin), note?.let { tr(it) }.orEmpty()) {
        Seg(listOf(Opt(SkinGuard.Auto.name, tr(R.string.match_guard_auto)),
            Opt(SkinGuard.On.name, tr(R.string.match_guard_on)), Opt(SkinGuard.Off.name, tr(R.string.match_guard_off))),
            skin.name, { if (enabled) onSkin(SkinGuard.valueOf(it)) }, style = SegStyle.StockFilter, minItem = 43.dp)
    }
}
