package id.huzro.shared

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * AI brain settings shared by both editions: one card per provider (key, address, model, test) and a card to add one.
 * Keys are stored encrypted by [ProviderCatalog]; each owner enters their own key.
 */
@Composable
fun AiBrainCards(ctx: Context, intro: String) {
    var list by remember { mutableStateOf(ProviderCatalog.load(ctx)) }
    var adding by remember { mutableStateOf(false) }
    fun commit(l: List<ProviderConfig>) { list = l; ProviderCatalog.save(ctx, l) }

    GlassCard {
        Title("AI brain")
        Caption(intro)
    }
    list.forEach { c ->
        ProviderCard(
            c,
            onChange = { n -> commit(list.map { if (it.uid == n.uid) n else it }) },
            onPrimary = { commit(list.map { it.copy(primary = it.uid == c.uid) }) },
            onDelete = { commit(list.filter { it.uid != c.uid }) },
        )
    }
    GlassCard {
        PillButton(if (adding) "Close" else "+ Add AI brain", Modifier.fillMaxWidth(), primary = !adding) { adding = !adding }
        if (adding) {
            Gap(10.dp)
            Caption("Your key stays encrypted on this phone. Ollama is optional.")
            Gap(8.dp)
            ProviderCatalog.presets.sortedByDescending { it.recommended }.forEach { p ->
                GlassCard(corner = 18.dp, padding = 12.dp, onClick = {
                    commit(list + ProviderCatalog.newConfig(p).copy(primary = list.none { it.primary }))
                    adding = false
                }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.name, color = Mono.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        if (p.recommended) Text(tx("Recommended"), color = Mono.Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Caption("${tx(placeLabel(p.place))} · ${tx(p.note)}" + if (p.keyUrl.isNotBlank()) " · key: ${p.keyUrl}" else "")
                }
                Gap(8.dp)
            }
        }
    }
}

fun placeLabel(p: Place) = when (p) { Place.CLOUD -> "Cloud API"; Place.PHONE -> "on phone"; Place.VPS -> "Digital Home" }

@Composable
fun ProviderCard(c: ProviderConfig, onChange: (ProviderConfig) -> Unit, onPrimary: () -> Unit, onDelete: () -> Unit) {
    val scope = rememberCoroutineScope()
    var key by remember(c.uid) { mutableStateOf(c.key) }
    var url by remember(c.uid) { mutableStateOf(c.baseUrl) }
    var model by remember(c.uid) { mutableStateOf(c.model) }
    var name by remember(c.uid) { mutableStateOf(c.name) }
    var models by remember(c.uid) { mutableStateOf<List<String>>(emptyList()) }
    var filter by remember(c.uid) { mutableStateOf("") }
    var msg by remember(c.uid) { mutableStateOf("") }
    var busy by remember(c.uid) { mutableStateOf(false) }
    fun cur() = c.copy(key = key.trim(), baseUrl = url.trim().trimEnd('/'), model = model.trim(), name = name)

    GlassCard(highlight = c.primary) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(c.name + if (c.primary) "  Primary" else "", color = Mono.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Caption("${placeLabel(c.place)} · ${if (c.usable) "ready" else "incomplete"}")
            }
            androidx.compose.material3.Switch(
                checked = c.enabled, onCheckedChange = { onChange(cur().copy(enabled = it)) },
                colors = androidx.compose.material3.SwitchDefaults.colors(checkedThumbColor = Mono.OnAccent, checkedTrackColor = Mono.Accent, uncheckedTrackColor = Mono.tint(0.08f)),
            )
        }
        if (c.presetId == "custom") GlassField(name, { name = it; onChange(cur()) }, "Name")
        if (c.place != Place.PHONE) GlassField(key, { key = it; onChange(cur()) }, if (c.place == Place.VPS) "Digital Home token" else "API key", secret = true)
        GlassField(url, { url = it; onChange(cur()) }, "Address (base URL)")
        GlassField(model, { model = it; onChange(cur()) }, "Model")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton("List models", Modifier.weight(1f), enabled = !busy) {
                busy = true; msg = "Fetching model list…"
                scope.launch {
                    runCatching { ProviderCatalog.listModels(cur()) }
                        .onSuccess { models = it; msg = "${it.size} models found — tap to pick" }
                        .onFailure { msg = "Failed: ${it.message}" }
                    busy = false
                }
            }
            PillButton("Test", Modifier.weight(1f), enabled = !busy) {
                busy = true; msg = "Testing…"
                scope.launch {
                    runCatching { ProviderCatalog.test(cur()) }
                        .onSuccess { (ms, out) -> msg = "OK in $ms ms: $out" }
                        .onFailure { msg = "Failed: ${it.message}" }
                    busy = false
                }
            }
        }
        if (models.isNotEmpty()) {
            GlassField(filter, { filter = it }, "Filter models")
            ChipRow { models.filter { it.contains(filter, true) }.take(40).forEach { m -> GlassChip(m, m == model) { model = m; onChange(cur()) } } }
        }
        GlassToggle("Can see images (vision)", "For sending screenshots to the model", c.vision) { onChange(cur().copy(vision = it)) }
        Caption("This model\u2019s roles (empty = all roles / backup):")
        ChipRow {
            ProviderCatalog.ROLES.forEach { (r, label) ->
                GlassChip(label, r in c.roles) { onChange(cur().copy(roles = if (r in c.roles) c.roles - r else c.roles + r)) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!c.primary) PillButton("Make primary", Modifier.weight(1f)) { onPrimary() }
            PillButton("Delete", Modifier.weight(1f)) { onDelete() }
        }
        if (msg.isNotBlank()) { Gap(6.dp); Caption(msg) }
    }
}
