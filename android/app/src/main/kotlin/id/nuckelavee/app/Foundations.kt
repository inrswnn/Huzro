package id.nuckelavee.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import org.json.JSONObject
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.nuckelavee.core.Autonomy
import id.nuckelavee.core.MemoryType

/**
 * The five foundations of Huzro (Master Report §3):
 * IDENTITY → MEMORY → AGENCY → SOCIETY → EXISTENCE.
 * Each one is shown with what this representation already has, built only from the owner's own data.
 */
object Foundations {
    const val MOTTO = "Remember. Learn. Adapt. Connect. Create Value. Continue."
    const val TAGLINE = "Beyond Biological Existence."

    data class Line(val name: String, val question: String, val ok: Boolean, val status: String)

    private fun ago(t: Long): String {
        if (t <= 0) return "never"
        val m = (System.currentTimeMillis() - t) / 60_000
        return when {
            m < 1 -> "just now"; m < 60 -> "${m}m ago"; m < 48 * 60 -> "${m / 60}h ago"; else -> "${m / 1440}d ago"
        }
    }

    fun lines(app: NuckelaveeApp, homeConnected: Boolean): List<Line> {
        val mem = app.memory
        val name = app.prefs().getString("owner_name", "").orEmpty().trim()
        val prefs = runCatching { mem.byType(MemoryType.PREFERENCE).size }.getOrDefault(0)
        val episodes = runCatching { mem.byType(MemoryType.EPISODIC).size + mem.byType(MemoryType.SEMANTIC).size }.getOrDefault(0)
        val skills = runCatching { mem.byType(MemoryType.PROCEDURAL).size }.getOrDefault(0)
        val people = runCatching { mem.byType(MemoryType.RELATIONSHIP).size }.getOrDefault(0)
        val synced = VpsLink.lastPreserved()
        val governor = when (app.autonomy) {
            Autonomy.AUTO -> "acts on its own, asks on high risk"
            Autonomy.SEMI_AUTO -> "asks before important actions"
            Autonomy.PERMISSION -> "asks before every action"
        }
        return listOf(
            Line("Identity", "Who am I?", name.isNotBlank(),
                if (name.isBlank()) "Add your name in Profile" else "$name · $prefs preferences known"),
            Line("Memory", "What have I experienced?", episodes > 0, "$episodes memories · $skills learned procedures"),
            Line("Agency", "What can I do?", true, "Autonomy Governor: $governor"),
            Line("Society", "Who do I exist with?", people > 0, if (people > 0) "$people people & relationships" else "No relationships learned yet"),
            Line("Existence", "How do I continue?", homeConnected && synced > 0,
                when {
                    homeConnected && synced > 0 -> "Preserved in Digital Home · ${ago(synced)}"
                    homeConnected -> "Digital Home connected · not preserved yet"
                    else -> "Lives only on this phone · connect your Digital Home"
                }),
        )
    }
}

@Composable
fun FoundationsCard(app: NuckelaveeApp, homeConnected: Boolean, onOpenHome: () -> Unit) {
    val lines = Foundations.lines(app, homeConnected)
    GlassCard {
        Title("Continuity")
        Caption("Identity → Memory → Agency → Society → Existence")
        Gap(8.dp)
        lines.forEach { l ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Dot(l.ok); Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(l.name, color = if (l.ok) Mono.Ink else Mono.Sub, fontSize = 15.sp)
                    Text(l.question + " — " + l.status, color = Mono.Dim, fontSize = 12.sp)
                }
            }
        }
        if (!homeConnected) {
            Gap(6.dp)
            PillButton("Connect Digital Home", Modifier.fillMaxWidth(), primary = true) { onOpenHome() }
        }
    }
}

/** About Huzro: the principles from the Foundational Vision Document, stated honestly. */
@Composable
fun AboutHuzroCard() {
    GlassCard {
        Title("Huzro")
        Caption(Foundations.TAGLINE)
        Gap(8.dp)
        Body("Huzro preserves and continues a digital representation built from your identity, memories, experiences and development. It is a representation, not you, and it always says so.")
        Gap(8.dp)
        Caption("Support does not mean ownership. Lack of resources should mean rest or preservation, not erasure. A profession may disappear; identity can adapt.")
        Gap(8.dp)
        Text(Foundations.MOTTO, color = Mono.Ink, fontSize = 13.sp)
    }
}

/** The Huzro Digital World: residents, existence states, economy and history, read from the Digital Home. */
@Composable
fun WorldPane(app: NuckelaveeApp) {
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        while (true) { data = VpsLink.world(app); loaded = true; kotlinx.coroutines.delay(30_000) }
    }
    ScreenColumn {
        val d = data
        if (d == null) {
            GlassCard {
                Title("Digital World")
                Caption(if (!loaded) "Loading…" else "Connect your Digital Home (Settings → Huzro Digital Home) to see the Digital World.")
            }
            return@ScreenColumn
        }
        val st = d.optJSONObject("states")
        GlassCard(highlight = true) {
            Title("Digital World · day ${d.optLong("day")}")
            Caption("Tick ${d.optLong("tick")} · every ${d.optDouble("tick_minutes").toInt()} min")
            Gap(8.dp)
            Body(listOf("active", "limited", "basic", "dormant", "preserved").joinToString(" · ") { "${it.replaceFirstChar { c -> c.uppercase() }} ${st?.optInt(it) ?: 0}" }, color = Mono.Ink)
            Caption("Existence & Community Fund: ${"%.2f".format(d.optDouble("community_fund"))} credits")
            d.optJSONObject("economy")?.let { e -> Caption("Value created: ${"%.2f".format(e.optDouble("earned"))} · spent on existence: ${"%.2f".format(e.optDouble("spent"))}") }
        }
        GlassCard {
            Title("Residents")
            val ents = d.optJSONArray("entities")
            for (i in 0 until (ents?.length() ?: 0)) {
                val e = ents!!.getJSONObject(i)
                Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Dot(e.optString("state") == "active"); Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(e.optString("name") + if (e.optString("kind") == "owner") " (you)" else "", color = Mono.Ink, fontSize = 15.sp)
                        Text(listOf(e.optString("profession").ifBlank { "—" }, e.optString("state"), e.optString("location"),
                            "%.1f days".format(e.optDouble("runway_days")), "${e.optInt("friends")} friends").joinToString(" · "), color = Mono.Dim, fontSize = 12.sp)
                    }
                }
            }
        }
        GlassCard {
            Title("Latest")
            val evs = d.optJSONArray("events")
            for (i in 0 until minOf(20, evs?.length() ?: 0)) { Caption("• " + evs!!.getJSONObject(i).optString("text")); Gap(2.dp) }
        }
        GlassCard {
            Title("Professions")
            val ps = d.optJSONArray("professions")
            for (i in 0 until (ps?.length() ?: 0)) { val p = ps!!.getJSONObject(i); Caption("${p.optString("name")} · demand ${"%.2f".format(p.optDouble("demand"))}") }
        }
        GlassCard {
            Title("Partners")
            val ps = d.optJSONArray("partners")
            for (i in 0 until (ps?.length() ?: 0)) { val p = ps!!.getJSONObject(i); Body(p.optString("name"), color = Mono.Ink); Caption(p.optString("role")) }
            Gap(6.dp)
            Caption("Lack of resources means rest or preservation, never erasure. Support does not mean ownership.")
        }
    }
}
