package id.huzro.app

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import id.huzro.core.*
import kotlinx.coroutines.launch
import java.io.File

/**
 * Glass-style Settings page. Text colour is FORCED light (LocalContentColor + text style), because the stock Material
 * components on this page previously inherited a dark colour, giving black text on a black background.
 */
@Composable
private fun Page(content: @Composable ColumnScope.() -> Unit) {
    CompositionLocalProvider(
        LocalContentColor provides Mono.Ink,
        LocalTextStyle provides LocalTextStyle.current.copy(color = Mono.Ink),
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp)
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(26.dp))
                .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Mono.GlassTop, Mono.GlassBottom)))
                .border(1.dp, androidx.compose.ui.graphics.Brush.linearGradient(listOf(Mono.StrokeHi, Mono.StrokeLo)), androidx.compose.foundation.shape.RoundedCornerShape(26.dp))
                .padding(16.dp),
            content = content,
        )
    }
}

@Composable
private fun H(text: String) { Text(text, color = Mono.Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 16.dp, bottom = 6.dp)) }

@Composable
private fun Note(text: String) { Text(text, color = Mono.Sub, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(vertical = 2.dp)) }

@Composable
private fun PrefField(app: HuzroApp, key: String, label: String, secret: Boolean = false, default: String = "") {
    var v by remember { mutableStateOf(app.prefs().getString(key, default) ?: default) }
    GlassField(v, { v = it; app.prefs().edit().putString(key, it).apply() }, label, secret = secret)
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) = GlassToggle(label, checked = checked, onChange = onChange)

@Composable
private fun StatusRow(label: String, ok: Boolean, onFix: () -> Unit) {
    Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text((if (ok) "On · " else "Not yet · ") + label, Modifier.padding(end = 8.dp))
        if (!ok) OutlinedButton(onClick = onFix) { Text(tx("Set up")) }
    }
}

// ============================ LIMITS ============================
private val ACTION_LABELS = listOf(
    null to "All actions", ActionKind.SEND to "Send message", ActionKind.PURCHASE to "Pay / buy", ActionKind.DELETE to "Delete",
    ActionKind.PUBLISH to "Posting", ActionKind.CONFIGURE to "Change settings", ActionKind.FILL to "Fill forms", ActionKind.NAVIGATE to "Open / navigate",
)
private fun actionLabel(a: ActionKind?) = ACTION_LABELS.firstOrNull { it.first == a }?.second ?: a?.name.orEmpty()
private fun zoneLabel(z: Zone) = when (z) { Zone.AUTONOMOUS -> "Can run on its own"; Zone.APPROVAL -> "Always ask me"; Zone.RESTRICTED -> "Blocked" }

@Composable
fun LimitsTab(activity: Activity, app: HuzroApp) {
    var list by remember { mutableStateOf(app.boundaries()) }
    var action by remember { mutableStateOf<ActionKind?>(ActionKind.SEND) }
    var env by remember { mutableStateOf("") }
    var topic by remember { mutableStateOf("") }
    var zone by remember { mutableStateOf(Zone.APPROVAL) }
    var adding by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    var retention by remember { mutableStateOf(app.retentionMode) }
    var bridgeOn by remember { mutableStateOf(app.prefs().getBoolean("bridge_enabled", false)) }
    var llmCalls by remember { mutableStateOf(app.prefs().getBoolean("llm_calls", false)) }
    var appQuery by remember { mutableStateOf("") }
    var blocked by remember { mutableStateOf(app.blockedPackages()) }
    val apps = remember { AppResolver.apps(activity) }

    ScreenColumn {
        // ---------- 1. Permission rules
        GlassCard {
            Title("Permission rules")
            Caption("Choose which actions may run on their own, must ask you, or are blocked. If several rules match, the strictest wins. Money, personal data, passwords, and account deletion always ask you regardless.")
            if (list.isEmpty()) { Gap(6.dp); Body("No custom rules yet. The agent follows the autonomy mode in the Agents tab.") }
            list.forEachIndexed { i, b ->
                Gap(8.dp)
                Body("${actionLabel(b.action)}" + (b.environment?.let { " in ${AppResolver.label(activity, it)}" } ?: " in all apps") +
                    (b.topic?.let { " about \"$it\"" } ?: ""), color = Mono.Ink)
                Caption(zoneLabel(b.zone))
                ChipRow { GlassChip("Delete rule", false) { list = list.filterIndexed { j, _ -> j != i }; app.saveBoundaries(list) } }
            }
            Gap(10.dp)
            PillButton(if (adding) "Close" else "+ Add rule", Modifier.fillMaxWidth(), primary = !adding) { adding = !adding }
            if (adding) {
                Gap(8.dp)
                Caption("1. Action type")
                ChipRow { ACTION_LABELS.forEach { (a, l) -> GlassChip(l, action == a) { action = a } } }
                Caption("2. In app (empty = all)")
                GlassField(env, { env = it }, "App", placeholder = "type a name, e.g. WhatsApp")
                val sug = if (env.length >= 2) apps.filter { it.label.contains(env, true) || it.pkg.contains(env, true) }.take(6) else emptyList()
                if (sug.isNotEmpty()) ChipRow { sug.forEach { a -> GlassChip(a.label, env == a.pkg) { env = a.pkg } } }
                Caption("3. Topic (optional, e.g. otp, salary, loan)")
                GlassField(topic, { topic = it }, "Topic")
                Caption("4. Treatment")
                ChipRow { Zone.values().forEach { z -> GlassChip(zoneLabel(z), zone == z) { zone = z } } }
                Gap(6.dp)
                PillButton("Save rule", Modifier.fillMaxWidth(), primary = true) {
                    list = list + Boundary(action, env.trim().ifBlank { null }, topic.trim().ifBlank { null }, zone)
                    app.saveBoundaries(list); env = ""; topic = ""; adding = false
                }
            }
        }

        // ---------- 2. Blocked apps
        GlassCard {
            Title("Apps the agent must not touch")
            Caption("The agent will not open, read, or tap anything in these apps. Banking apps are always excluded from recording.")
            blocked.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Body(AppResolver.label(activity, p), Modifier.weight(1f), color = Mono.Ink)
                    GlassChip("Allow again", false) { blocked = blocked - p; app.prefs().edit().putString("blocked_packages", blocked.joinToString(",")).apply() }
                }
            }
            GlassField(appQuery, { appQuery = it }, "Search an app to block")
            if (appQuery.length >= 2) ChipRow {
                apps.filter { (it.label.contains(appQuery, true) || it.pkg.contains(appQuery, true)) && it.pkg !in blocked }.take(8).forEach { a ->
                    GlassChip(a.label, false) { blocked = blocked + a.pkg; appQuery = ""; app.prefs().edit().putString("blocked_packages", blocked.joinToString(",")).apply() }
                }
            }
        }

        // ---------- 3. Work limits and anti-ban
        GlassCard {
            Title("Work limits & anti-ban")
            Caption("Prevents your WA/IG/Shopee accounts from being blocked for acting too fast, and stops the agent from looping too long.")
            PrefText(app, "rate_send_min", "Max sends/posts per minute per app", default = "8", number = true)
            PrefText(app, "rate_send_hour", "Max sends/posts per hour per app", default = "120", number = true)
            PrefText(app, "rate_gap_s", "Min gap between sends in the same app (seconds)", default = "2", number = true)
            PrefText(app, "max_agent_steps", "Max steps per task", default = "30", number = true)
        }

        // ---------- 4. How the screen is read
        GlassCard {
            var pmode by remember { mutableStateOf(app.prefs().getString("perception_mode", "AUTO")!!) }
            var vpol by remember { mutableStateOf(app.prefs().getString("vision_policy", "ANY")!!) }
            Title("How the agent sees the screen")
            Caption("Fastest: the screen button structure. If not enough, read text from an image on the phone (OCR), and last resort send the image to the AI brain.")
            ChipRow { listOf("AUTO" to "Automatic (recommended)", "TREE_ONLY" to "Structure only (fastest)", "OCR_ONLY" to "Always OCR", "VISION_ALWAYS" to "Always image").forEach { (k, l) ->
                GlassChip(l, pmode == k) { pmode = k; app.prefs().edit().putString("perception_mode", k).apply() } } }
            Gap(6.dp)
            Caption("May it send screen images to the AI brain?")
            ChipRow { listOf("OFF" to "Never", "LOCAL_ONLY" to "Only to models on my phone/VPS", "ANY" to "Allowed (cloud too)").forEach { (k, l) ->
                GlassChip(l, vpol == k) { vpol = k; app.prefs().edit().putString("vision_policy", k).apply() } } }
        }

        // ---------- 5. Calls
        GlassCard {
            Title("Phone calls")
            PrefText(app, "vip_numbers", "VIP numbers (always connected), comma-separated")
            PrefText(app, "blocked_numbers", "Rejected numbers, comma-separated")
            GlassToggle("AI assistant answers calls", "The assistant always introduces itself as a digital assistant", llmCalls) { llmCalls = it; app.prefs().edit().putBoolean("llm_calls", it).apply() }
        }

        // ---------- 6. Privacy
        GlassCard {
            Title("Conversation records")
            Caption("How much of calls/conversations is stored on the phone.")
            ChipRow { listOf("NONE" to "Not stored", "SUMMARY" to "Summary only", "TRANSCRIPT" to "Summary + transcript").forEach { (m, l) ->
                GlassChip(l, retention == m) { retention = m; app.retentionMode = m } } }
            var days by remember { mutableStateOf(app.prefs().getString("retention_days_text", "30")!!) }
            GlassField(days, { days = it.filter { c -> c.isDigit() }.take(3); app.prefs().edit().putString("retention_days_text", days).apply()
                days.toIntOrNull()?.let { d -> app.retentionDays = d.coerceIn(1, 365) } }, "Keep for how many days", number = true)
        }

        // ---------- 7. Advanced (collapsed)
        GlassCard(onClick = { advanced = !advanced }) {
            Title(if (advanced) "Advanced ▲" else "Advanced ▼")
            if (advanced) {
                Caption("Backup screen capture (MediaProjection) is used when the built-in capture fails; it shows a screen-recording indicator.")
                val projLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
                    if (r.resultCode == Activity.RESULT_OK && r.data != null)
                        activity.startForegroundService(Intent(activity, ProjectionService::class.java).putExtra("code", r.resultCode).putExtra("data", r.data))
                }
                PillButton("Allow backup screen capture", Modifier.fillMaxWidth()) {
                    projLauncher.launch(activity.getSystemService(android.media.projection.MediaProjectionManager::class.java).createScreenCaptureIntent())
                }
                Gap(8.dp)
                GlassToggle("Bluetooth bridge (Path B)", "For answering calls via a bridge device", bridgeOn) { bridgeOn = it; app.prefs().edit().putBoolean("bridge_enabled", it).apply() }
                if (bridgeOn) {
                    PrefText(app, "bridge_token", "Shared token (min. 16 chars)", secret = true)
                    PrefText(app, "stt_model", "Speech-to-text model", default = "whisper-1")
                    PrefText(app, "tts_model", "Text-to-speech model", default = "tts-1")
                    PrefText(app, "tts_voice", "Voice name", default = "alloy")
                }
            }
        }
    }
}

// ============================ MEMORY ============================
private enum class CertFilter(val label: String) { ALL("All"), MINE("From you"), LEARNED("AI-learned"), SEED("Starter pack"), OBSERVED("Observed") }

private fun certLabel(m: MemoryItem) = when {
    m.source == SeedMemory.SOURCE && m.certainty != Certainty.CONFIRMED -> "starter pack"
    m.certainty == Certainty.CONFIRMED -> "from you"
    m.certainty == Certainty.LEARNED -> "learned"
    else -> "observed"
}

@Composable
fun MemoryTab(app: HuzroApp) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var lesson by remember { mutableStateOf("") }
    var lessonType by remember { mutableStateOf<MemoryType?>(null) }
    var msg by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var typeFilter by remember { mutableStateOf<MemoryType?>(null) }
    var cert by remember { mutableStateOf(CertFilter.ALL) }
    var shown by remember { mutableIntStateOf(40) }
    var danger by remember { mutableStateOf(false) }
    @Suppress("UNUSED_EXPRESSION") tick

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        msg = runCatching {
            val text = ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
            if (text.trimStart().startsWith("{")) {
                val r = SeedMemory.apply(app.memory, text); app.saveMemory()
                "Pack imported: +${r.added} new, ${r.updated} updated, ${r.kept} already there."
            } else {
                var ok = 0; var no = 0
                text.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.take(2000).forEach { line ->
                    val l = Lessons.parse(line) ?: Lesson.Teach(Lessons.classify(line), line)
                    if (Lessons.apply(app.memory, l).startsWith("No")) no++ else ok++
                }
                app.saveMemory(); "Imported $ok lessons" + if (no > 0) ", $no skipped (empty/contains secrets)." else "."
            }
        }.getOrElse { "Failed to read file: ${it.message}" }
        tick++
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        msg = runCatching { ctx.contentResolver.openOutputStream(uri)!!.use { it.write(app.memory.export().toByteArray()) }; "Memory exported." }
            .getOrElse { "Export failed: ${it.message}" }
    }

    val all = app.memory.all().filter { it.type != MemoryType.WORKING }
    var showAlias by remember { mutableStateOf(false) }
    ScreenColumn {
        // ---------- 0. Living memory and senses
        LifeLogCard(app)
        SensesCard(app)
        // ---------- 1. Teach the AI
        GlassCard {
            Title("Teach the AI")
            Caption("Write one lesson at a time. You can also type \"teach: …\", \"remember: …\" or \"forget: …\" in the command box, overlay, or Telegram.")
            Gap(10.dp)
            GlassField(lesson, { lesson = it }, "Lesson", singleLine = false, minLines = 2,
                placeholder = "e.g. When I say \"order coffee\", open GoFood then pick Kopi Kenangan")
            Gap(8.dp)
            Caption("Type (leave Automatic if unsure):")
            ChipRow {
                GlassChip("Auto", lessonType == null) { lessonType = null }
                listOf(MemoryType.PROCEDURAL to "How-to", MemoryType.PREFERENCE to "Habit", MemoryType.SEMANTIC to "Fact", MemoryType.RELATIONSHIP to "Person")
                    .forEach { (t, l) -> GlassChip(l, lessonType == t) { lessonType = t } }
            }
            Gap(8.dp)
            PillButton("Save lesson", Modifier.fillMaxWidth(), primary = true, enabled = lesson.isNotBlank()) {
                val body = lesson.trim()
                val l = Lessons.parse(body)?.takeIf { it is Lesson.Teach } ?: Lesson.Teach(Lessons.classify(body), body)
                msg = Lessons.apply(app.memory, l, lessonType)
                if (!msg.startsWith("No")) { app.saveMemory(); lesson = "" }
                tick++
            }
            if (msg.isNotEmpty()) { Gap(8.dp); Body(msg, color = Mono.Ink) }
        }
        Gap()

        // ---------- 1b. How the AI learns
        GlassCard {
            var auto by remember { mutableStateOf(app.memoryAutoConfirm()) }
            var tools by remember { mutableStateOf(app.prefs().getBoolean("memory_tools", true)) }
            var repair by remember { mutableStateOf(app.prefs().getBoolean("memory_autorepair", true)) }
            var learn by remember { mutableStateOf(app.prefs().getBoolean("memory_autolearn", true)) }
            Title("How the AI learns")
            Gap(4.dp)
            GlassToggle("Auto-confirm", "On: all memories (starter pack, AI-learned, observed) are treated as correct right away. Off: you check them manually.", auto) {
                auto = it; app.prefs().edit().putBoolean("mem_auto_confirm", it).apply()
                if (it) { val n = app.memory.confirmAll(); app.saveMemory(); msg = "$n memories confirmed." }
                tick++
            }
            GlassToggle("Memories become tools", "Every \"how-to\" memory becomes a tool (cara.*) the agent can call: it opens the app + loads the guide. Includes new memories.", tools) {
                tools = it; app.prefs().edit().putBoolean("memory_tools", it).apply()
            }
            GlassToggle("Auto-repair", "If a task fails while using a guide, the AI rewrites it. The old version is kept and can be restored.", repair) {
                repair = it; app.prefs().edit().putBoolean("memory_autorepair", it).apply()
            }
            GlassToggle("Learn new how-tos", "If a task succeeds without a guide, its steps are saved as a new how-to (becomes a tool).", learn) {
                learn = it; app.prefs().edit().putBoolean("memory_autolearn", it).apply()
            }
            Caption("Memory tools: ${MemoryTools.all(app.memory).size}  •  AI-repaired: ${all.count { it.meta.containsKey("repaired") }}")
        }
        Gap()

        // ---------- 2. Starter memory pack
        GlassCard {
            val seeds = all.count { it.source == SeedMemory.SOURCE }
            Title("Import & export")
            Caption("Memory starts empty and grows as you use the phone and teach the AI. You can import a memory pack (.json) or a .txt file (one lesson per line).")
            Gap(8.dp)
            val ready by app.memoryReady.collectAsState()
            Body(if (!ready) "Loading memory…" else "Total: ${all.size}" + if (seeds > 0) " (imported pack: $seeds)" else "", color = Mono.Ink)
            Gap(10.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Import", Modifier.weight(1f), primary = true) { importer.launch("*/*") }
                PillButton("Export", Modifier.weight(1f)) { exporter.launch("huzro-memory.json") }
            }
        }
        Gap()

        // ---------- 3. Search and manage
        GlassCard {
            Title("Memory contents")
            Caption("From you = certain. Learned / starter = used as hints. Observed = unconfirmed, fades on its own if not repeated.")
            Gap(8.dp)
            GlassField(query, { query = it; shown = 40 }, "Search", placeholder = "e.g. shopee, transfer, mt5")
            ChipRow {
                GlassChip("All types", typeFilter == null) { typeFilter = null }
                listOf(MemoryType.PROCEDURAL to "How-to", MemoryType.SEMANTIC to "Fact", MemoryType.PREFERENCE to "Habit",
                    MemoryType.RELATIONSHIP to "Person", MemoryType.EPISODIC to "Peristiwa").forEach { (t, l) -> GlassChip(l, typeFilter == t) { typeFilter = t } }
            }
            ChipRow {
                CertFilter.values().forEach { c -> GlassChip(c.label, cert == c) { cert = c } }
                GlassChip("Command variations (${all.count { MemoryTools.isAlias(it) }})", showAlias) { showAlias = !showAlias }
            }
            val q = query.trim().lowercase()
            val list = all.asSequence()
                .filter { showAlias || !MemoryTools.isAlias(it) }
                .filter { typeFilter == null || it.type == typeFilter }
                .filter {
                    when (cert) {
                        CertFilter.ALL -> true
                        CertFilter.MINE -> it.certainty == Certainty.CONFIRMED
                        CertFilter.LEARNED -> it.certainty == Certainty.LEARNED && it.source != SeedMemory.SOURCE
                        CertFilter.SEED -> it.source == SeedMemory.SOURCE && it.certainty != Certainty.CONFIRMED
                        CertFilter.OBSERVED -> it.certainty == Certainty.OBSERVED
                    }
                }
                .filter { q.isEmpty() || it.text.lowercase().contains(q) || it.meta["keys"].orEmpty().contains(q) }
                .sortedWith(compareByDescending<MemoryItem> { it.certainty }.thenByDescending { it.importance })
                .toList()
            Gap(4.dp)
            Caption("${list.size} results")
            val pending = list.count { it.certainty != Certainty.CONFIRMED }
            if (pending > 0) {
                Gap(6.dp)
                PillButton("Confirm all shown ($pending)", Modifier.fillMaxWidth(), primary = true) {
                    val ids = list.map { it.id }.toSet()
                    val n = app.memory.confirmAll { it.id in ids }; app.saveMemory(); msg = "$n memories confirmed."; tick++
                }
            }
            list.take(shown).forEach { m ->
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    val u = MemoryRepair.usage(m)
                    Caption("${m.type.label} • ${certLabel(m)}" + (m.meta["app"]?.let { " • $it" } ?: "") +
                        (if (m.type == MemoryType.PROCEDURAL) " • tool ${MemoryTools.nameOf(m)}" else "") +
                        (if (u.total > 0) " • success ${u.ok}/${u.total}" else "") +
                        (if (m.meta.containsKey("repaired")) " • AI-repaired" else "") + if (m.conflictWith != null) " • conflicting" else "")
                    Body(m.text, color = Mono.Ink)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                        if (m.certainty != Certainty.CONFIRMED && !app.memoryAutoConfirm()) GlassChip("Confirm", false) { app.memory.confirm(m.id); app.saveMemory(); tick++ }
                        if (m.meta.containsKey("prev")) GlassChip("Restore old version", false) { MemoryRepair.revert(app.memory, m.id); app.saveMemory(); tick++ }
                        GlassChip("Delete", false) { app.memory.forget(m.id); app.saveMemory(); tick++ }
                    }
                }
            }
            if (list.size > shown) { Gap(6.dp); PillButton("Show more", Modifier.fillMaxWidth()) { shown += 60 } }
            if (list.isEmpty()) Body("No matches.")
        }
        Gap()

        if (!app.simpleMode()) {
        GraphCard()
        Gap()

        // ---------- 4. Trading journal
        GlassCard {
            Title("Trading journal (learn strategies)")
            Caption("The AI logs ideas & paper trades then scores each strategy. Real-money orders still need your approval & your PIN.")
            Gap(8.dp)
            val st = app.trades.stats()
            if (st.isEmpty()) Body("No closed trades yet. Example: \"make a paper trade BBCA breakout strategy\".")
            st.forEach { Body("• " + it.lesson(), color = Mono.Ink) }
            val open = app.trades.open()
            if (open.isNotEmpty()) { Gap(6.dp); Caption("Open positions:"); open.take(10).forEach { Body(it.describe()) } }
        }
        Gap()

        // ---------- 5. Delete zone (collapsed)
        GlassCard(onClick = { danger = !danger }) {
            Title(if (danger) "Bulk delete ▲" else "Bulk delete ▼")
            if (danger) {
                Caption("Cannot be undone.")
                Gap(8.dp)
                PillButton("Delete observed (unconfirmed)", Modifier.fillMaxWidth()) {
                    all.filter { it.certainty == Certainty.OBSERVED }.forEach { app.memory.forget(it.id) }; app.saveMemory(); tick++
                }
                Gap(6.dp)
                PillButton("Delete AI-learned", Modifier.fillMaxWidth()) {
                    all.filter { it.certainty == Certainty.LEARNED && it.source != SeedMemory.SOURCE }.forEach { app.memory.forget(it.id) }; app.saveMemory(); tick++
                }
                Gap(6.dp)
                PillButton("Delete ALL memory", Modifier.fillMaxWidth()) {
                    all.forEach { app.memory.forget(it.id) }; app.saveMemory(); tick++
                }
            }
        }
        } // !simpleMode
    }
}

// ============================ VOICE ============================
@Composable
fun VoiceTab(activity: Activity, app: HuzroApp) {
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var label by remember { mutableStateOf("") }
    var consent by remember { mutableStateOf(false) }
    var uses by remember { mutableStateOf(setOf(VoiceUse.READ_ALOUD)) }
    var phrase by remember { mutableStateOf(VoiceChallenge.generate()) }
    var sampleBytes by remember { mutableStateOf<ByteArray?>(null) }
    var challengeBytes by remember { mutableStateOf<ByteArray?>(null) }
    var sampleRec by remember { mutableStateOf<WavRecorder?>(null) }
    var challengeRec by remember { mutableStateOf<WavRecorder?>(null) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var bridgeMsg by remember { mutableStateOf("") }
    var sim by remember { mutableStateOf("") }
    var enrollOpen by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    val tts = remember { AndroidTts(activity) }
    DisposableEffect(Unit) { onDispose { tts.shutdown() } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) runCatching { sampleBytes = activity.contentResolver.openInputStream(uri)!!.use { it.readBytes() } }
    }
    @Suppress("UNUSED_EXPRESSION") tick
    fun useLabel(u: VoiceUse) = when (u.name) {
        "READ_ALOUD" -> "Read aloud"; "CALL_ASSISTANCE" -> "Answer calls"; "REPLY_TO_MESSAGES" -> "Reply to messages"
        else -> u.name.lowercase().replace('_', ' ')
    }

    ScreenColumn {
        // ---------- 1. Built-in voice
        GlassCard {
            Title("Assistant voice")
            Caption("With no setup, Huzro uses the built-in Android voice to read answers and reminders aloud.")
            Gap(8.dp)
            PillButton("Hear the built-in voice", Modifier.fillMaxWidth()) { scope.launch { tts.speak("Hi, this is ${app.callPolicy().config.ownerName}\u2019s digital assistant.") } }
        }

        // ---------- 2. Voice profile (clone)
        GlassCard {
            Title("Your own voice (clone)")
            Caption("Optional. Needs your own Voice Server (see voice-server/README.md). A cloned voice is used only when the profile is active, owner-verified, and the use is allowed. On calls, the assistant always introduces itself as a digital assistant.")
            Gap(6.dp)
            PrefText(app, "clone_url", "Voice Server address", placeholder = "https://your-pc:8800")
            PrefText(app, "clone_token", "Voice Server token", secret = true)
            val active = app.prefs().getString("active_voice_profile", "")
            val profiles = app.voiceProfiles.all()
            if (profiles.isEmpty()) { Gap(6.dp); Body("No voice profiles yet.") }
            profiles.forEach { p ->
                Gap(8.dp)
                Body(p.label + if (p.id == active) "  (active)" else "", color = Mono.Ink)
                Caption((if (p.revokedAt != null) "Revoked" else p.allowedUses.joinToString { useLabel(it) }) + " • " + if (p.ownerVerified) "verified" else "not verified")
                ChipRow {
                    if (p.revokedAt == null && p.ownerVerified) {
                        if (p.id != active) GlassChip("Make active", false) { app.prefs().edit().putString("active_voice_profile", p.id).apply(); tick++ }
                        GlassChip("Test", false) {
                            val svc = VoiceCloneClient.service(app)
                            scope.launch {
                                msg = try {
                                    if (svc == null) "Fill the Voice Server address & token first"
                                    else { playPcm(svc.synthesize(p.id, "Hi, this is a voice test for ${app.callPolicy().config.ownerName}.", VoiceUse.READ_ALOUD, "test")); "Playing." }
                                } catch (e: Exception) { "Failed: ${e.message}" }
                            }
                        }
                        GlassChip("Revoke", false) {
                            val svc = VoiceCloneClient.service(app)
                            scope.launch { runCatching { svc?.revoke(p.id) ?: app.voiceProfiles.revoke(p.id) }; app.saveProfiles(); tick++ }
                        }
                    }
                    GlassChip("Delete", false) {
                        val eng = VoiceCloneClient.fromPrefs(app)
                        scope.launch { runCatching { eng?.delete(p.id) }; app.voiceProfiles.delete(p.id); app.saveProfiles(); tick++ }
                    }
                }
            }
            Gap(10.dp)
            PillButton(if (enrollOpen) "Close" else "+ Enroll my voice", Modifier.fillMaxWidth(), primary = !enrollOpen) { enrollOpen = !enrollOpen }
            if (enrollOpen) {
                Gap(8.dp)
                GlassField(label, { label = it }, "Profile name", placeholder = "e.g. Risky\u2019s voice")
                Gap(6.dp)
                Caption("Step 1 — record ~30s of your voice speaking freely (or pick an audio file).")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(if (sampleRec != null) "Stop recording" else if (sampleBytes != null) "Re-record (have one)" else "Start recording", Modifier.weight(1f), primary = sampleRec != null) {
                        val r = sampleRec
                        if (r == null) { val n = WavRecorder(); if (n.start()) sampleRec = n else msg = "Microphone permission not granted" }
                        else { sampleBytes = r.stop(); sampleRec = null }
                    }
                    PillButton("Pick file", Modifier.weight(1f)) { pick.launch("audio/*") }
                }
                Gap(6.dp)
                Caption("Step 2 — read this sentence aloud now (proof it\u2019s your voice):")
                Text("“$phrase”", color = Mono.Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton(if (challengeRec != null) "Stop recording" else if (challengeBytes != null) "Re-record (have one)" else "Record sentence", Modifier.weight(1f), primary = challengeRec != null) {
                        val r = challengeRec
                        if (r == null) { val n = WavRecorder(); if (n.start()) challengeRec = n else msg = "Microphone permission not granted" }
                        else { challengeBytes = r.stop(); challengeRec = null }
                    }
                    PillButton("Another sentence", Modifier.weight(1f)) { phrase = VoiceChallenge.generate(); challengeBytes = null }
                }
                Gap(6.dp)
                Caption("Step 3 — this voice may be used for:")
                ChipRow { VoiceUse.values().forEach { u -> GlassChip(useLabel(u), u in uses) { uses = if (u in uses) uses - u else uses + u } } }
                GlassToggle("This is my own voice and I agree", "Used only for the purposes above; the assistant always states it is a digital assistant at the start of a call.", consent) { consent = it }
                PillButton(if (busy) "Processing…" else "Enroll & verify", Modifier.fillMaxWidth(), primary = true,
                    enabled = !busy && label.isNotBlank() && sampleBytes != null && challengeBytes != null && consent) {
                    val svc = VoiceCloneClient.service(app)
                    if (svc == null) { msg = "Fill the Voice Server address & token first." }
                    else {
                        busy = true; msg = "Verifying & creating profile…"
                        scope.launch {
                            msg = try {
                                val p = svc.enroll(label, null, sampleBytes!!, challengeBytes!!, phrase, consent, uses)
                                app.saveProfiles(); label = ""; sampleBytes = null; challengeBytes = null; phrase = VoiceChallenge.generate(); tick++; enrollOpen = false
                                "Profile '${p.label}' created and verified."
                            } catch (e: ConsentRequiredException) { "Check the consent box first."
                            } catch (e: OwnerNotVerifiedException) { e.message ?: "Verification failed"
                            } catch (e: Exception) { "Failed: ${e.message}" }
                            busy = false
                        }
                    }
                }
            }
            if (msg.isNotEmpty()) { Gap(6.dp); Body(msg, color = Mono.Ink) }
        }

        // ---------- 3. Tests and advanced
        GlassCard(onClick = { advanced = !advanced }) {
            Title(if (advanced) "Test calls & bridge ▲" else "Test calls & bridge ▼")
            if (advanced) {
                Caption("Simulation: tests the phone assistant on scenarios (scammer asking for OTP, courier, etc.) without a real call.")
                PillButton("Run all simulations", Modifier.fillMaxWidth()) {
                    scope.launch {
                        val policy = app.callPolicy()
                        val lines = mutableListOf<String>()
                        for (s in CallSimulator.scenarios) {
                            val r = CallSimulator.run(s, policy)
                            lines += "${if (r.passed) "LULUS" else "GAGAL"} $s → ${r.status}" + r.checks.filter { !it.pass }.joinToString("") { "\n    failed: ${it.label}" }
                        }
                        sim = lines.joinToString("\n")
                    }
                }
                if (sim.isNotEmpty()) { Gap(6.dp); Caption(sim) }
                Gap(10.dp)
                Caption(tx("Bluetooth bridge") + ": server " + tx(if (BridgeController.isRunning()) "running" else "off") + " • " + tx(if (BridgeController.isOnline()) "online" else "offline (using Path A)"))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton("Start", Modifier.weight(1f)) { scope.launch { bridgeMsg = BridgeController.start(app); tick++ } }
                    PillButton("Stop", Modifier.weight(1f)) { BridgeController.stop(); bridgeMsg = "Stopped."; tick++ }
                }
                if (bridgeMsg.isNotEmpty()) Caption(bridgeMsg)
            }
        }
    }
}
