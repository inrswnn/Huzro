package id.nuckelavee.app

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.health.connect.client.HealthConnectClient
import id.nuckelavee.core.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun hm(t: Long) = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(t))

private fun stateLabel(s: TaskState) = when (s) {
    TaskState.PENDING -> "waiting its turn"; TaskState.PLANNING -> "planning"; TaskState.WAITING -> "waiting for your reply"
    TaskState.RUNNING -> "running"; TaskState.PAUSED -> "paused"; TaskState.COMPLETED -> "done"; TaskState.FAILED -> "failed"
    TaskState.CANCELLED -> "cancelled"; TaskState.REQUIRES_APPROVAL -> "needs your approval"
}

/** Tab Aktivitas: Tujuan, Timeline (audit), Jalur cepat, Log. */
@Composable
fun ActivityHub(activity: Activity, app: NuckelaveeApp, tick: Int) {
    var sub by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            ChipRow { listOf("Goals", "Timeline", "Fast lane", "Log", "World").forEachIndexed { i, s -> GlassChip(s, sub == i) { sub = i } } }
        }
        TabSwitch(sub, Modifier.weight(1f)) { s ->
            when (s) {
                0 -> GoalsPane(app, tick)
                1 -> AuditPane(app, tick)
                2 -> MacrosPane(app, tick)
                3 -> LogScreen(activity, app, tick)
                else -> WorldPane(app)
            }
        }
    }
}

@Composable
fun SuggestionsCard() {
    val list by Engines.suggestions.collectAsState()
    if (list.isEmpty()) return
    GlassCard(highlight = true) {
        Title("Suggestions for you")
        list.take(6).forEach { s ->
            Gap(6.dp)
            Body(s.title, color = Mono.Ink)
            if (s.detail.isNotBlank()) Caption(s.detail)
            if (s.task.isNotBlank()) Caption("Task: ${s.task.take(140)}")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                if (s.task.isNotBlank()) GlassChip("Run", false) { Engines.runSuggestion(s.id) }
                GlassChip("Dismiss", false) { Engines.dismissSuggestion(s.id) }
            }
        }
    }
}

@Composable
private fun GoalsPane(app: NuckelaveeApp, tick: Int) {
    val ch by Engines.changes.collectAsState()
    var hint by remember { mutableStateOf("") }
    @Suppress("UNUSED_EXPRESSION") tick; @Suppress("UNUSED_EXPRESSION") ch
    val goals = Engines.goalStore.all().sortedByDescending { it.updatedAt }
    ScreenColumn {
        SuggestionsCard()
        GlassCard {
            Title("Goals")
            Caption("Multi-step commands (\"…then…\", \"after that…\") are split into ordered subtasks, with retries that change strategy, checkpoints, and auto-resume after a phone/app restart. Actions that may already have happened are never repeated without your permission.")
            var on by remember { mutableStateOf(app.prefs().getBoolean("goal_engine", true)) }
            GlassToggle("Auto-split long tasks", "", on) { on = it; app.prefs().edit().putBoolean("goal_engine", it).apply() }
        }
        if (goals.isEmpty()) GlassCard { Body("No goals yet. Example: \"check Shopee orders that need shipping, then message the buyers on WA\".") }
        goals.take(40).forEach { g ->
            GlassCard(highlight = !g.state.terminal) {
                Body(g.objective.take(160), color = Mono.Ink)
                Caption("${stateLabel(g.state)} • ${(g.progress * 100).toInt()}% • ${g.tasks.count { it.state == TaskState.COMPLETED }}/${g.tasks.size} subtasks • ${hm(g.updatedAt)}")
                g.tasks.forEach { t -> Caption("  ${t.id}. ${t.title.take(70)} — ${stateLabel(t.state)}" + if (t.retries > 0) " (retry ${t.retries}×)" else "") }
                g.handoff?.let { h -> Gap(6.dp); Caption("HANDOFF"); Body(h.text()) }
                if (g.result.isNotBlank() && g.state.terminal) { Gap(4.dp); Caption("Result: ${g.result.take(300)}") }
                if (!g.state.terminal || g.state == TaskState.FAILED) {
                    Gap(6.dp)
                    if (g.state == TaskState.FAILED) GlassField(hint, { hint = it }, "Extra hint (optional)")
                    ChipRow {
                        when (g.state) {
                            TaskState.REQUIRES_APPROVAL -> {
                                GlassChip("Approve & continue", false) { Engines.goalEngine().approve(g.id, true); TaskQueue.submit("goal:${g.id}", "aktivitas", fastPath = false) }
                                GlassChip("Reject", false) { Engines.goalEngine().approve(g.id, false) }
                            }
                            TaskState.FAILED -> GlassChip("Retry", false) { Engines.goalEngine().retry(g.id, hint); hint = ""; TaskQueue.submit("goal:${g.id}", "aktivitas", fastPath = false) }
                            TaskState.PAUSED, TaskState.PENDING -> GlassChip("Continue", false) { TaskQueue.submit("goal:${g.id}", "aktivitas", fastPath = false) }
                            else -> Unit
                        }
                        if (!g.state.terminal) GlassChip("Cancel", false) { Engines.goalEngine().cancel(g.id) }
                    }
                }
            }
        }
    }
}

@Composable
private fun AuditPane(app: NuckelaveeApp, tick: Int) {
    var filter by remember { mutableStateOf("") }
    var onlyEffect by remember { mutableStateOf(false) }
    @Suppress("UNUSED_EXPRESSION") tick
    val recs = app.audit.recent(300).filter { r ->
        (!onlyEffect || r.approval != ApprovalStatus.NOT_NEEDED || r.risk >= Risk.MEDIUM) &&
            (filter.isBlank() || listOf(r.action, r.reason, r.result, r.context).any { it.contains(filter, true) })
    }
    ScreenColumn {
        GlassCard {
            Title("Timeline")
            Caption("A record of every important action: what, when, why, result, and who approved it.")
            GlassField(filter, { filter = it }, "Search")
            GlassToggle("Impactful actions only", "", onlyEffect) { onlyEffect = it }
        }
        if (recs.isEmpty()) GlassCard { Body("No records yet.") }
        recs.take(150).forEach { r ->
            GlassCard(corner = 18.dp, padding = 12.dp) {
                Caption("${hm(r.at)} • ${r.approval.label} • risk ${r.risk.name}" + (r.ok?.let { if (it) " • success" else " • failed" } ?: ""))
                Body(r.action, color = Mono.Ink)
                if (r.reason.isNotBlank()) Caption("Why: ${r.reason.take(220)}")
                if (r.result.isNotBlank()) Caption("Result: ${r.result.take(220)}")
                if (r.context.isNotBlank()) Caption("Context: ${r.context.take(100)}")
            }
        }
        val ev by Engines.outcomes.collectAsState()
        if (ev.isNotEmpty()) GlassCard {
            Title("Recent events")
            ev.take(25).forEach { o -> Caption("${hm(o.event.at)} ${o.event.type.label}: ${o.event.title.take(50)} → ${o.decision.name.lowercase()} (${o.reason.take(70)})") }
        }
    }
}

@Composable
private fun MacrosPane(app: NuckelaveeApp, tick: Int) {
    var t by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick; @Suppress("UNUSED_EXPRESSION") t
    ScreenColumn {
        GlassCard {
            Title("Fast lane")
            Caption("Commands that once succeeded are saved as a step sequence. The same command next time is replayed instantly without waiting for the AI (seconds). If the screen differs, the AI takes over.")
            var fast by remember { mutableStateOf(app.prefs().getBoolean("fast_lane", true)) }
            var rep by remember { mutableStateOf(app.prefs().getBoolean("macro_replay", true)) }
            GlassToggle("Instant commands without AI", "Alarm, timer, reminder, music, route, search, notifications, send WA \"send wa to Budi: …\"", fast) { fast = it; app.prefs().edit().putBoolean("fast_lane", it).apply() }
            GlassToggle("Replay steps that once worked", "", rep) { rep = it; app.prefs().edit().putBoolean("macro_replay", it).apply() }
        }
        val list = app.macros.all().sortedByDescending { it.updatedAt }
        if (list.isEmpty()) GlassCard { Body("None yet. Run any task to success; next time it becomes instant.") }
        list.forEach { m ->
            GlassCard(corner = 18.dp, padding = 12.dp) {
                Body(m.goal.take(140), color = Mono.Ink)
                Caption("${m.steps.size} steps • success ${m.ok}× • failed ${m.fail}× • ${hm(m.updatedAt)}")
                m.steps.take(8).forEach { s -> Caption("  • ${s.title.take(80)}") }
                ChipRow { GlassChip("Delete", false) { app.macros.remove(m.key); t++ } }
            }
        }
    }
}

// ============================================================== kartu untuk tab Agen
@Composable
fun RulesCard(app: NuckelaveeApp) {
    val ch by Engines.changes.collectAsState()
    @Suppress("UNUSED_EXPRESSION") ch
    var adding by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(EventType.MESSAGE) }
    var appF by remember { mutableStateOf("") }
    var contains by remember { mutableStateOf("") }
    var from by remember { mutableStateOf("") }
    var task by remember { mutableStateOf("") }
    var allowSend by remember { mutableStateOf(false) }
    GlassCard {
        Title("Automatic triggers")
        Caption("\"IF an event happens … THEN do …\". In the task, {from} = sender, {text} = content, {app} = app. Auto mode: runs right away. Semi-auto: triggers that send/pay become suggestions first. Permission: always ask.")
        Engines.rules().forEach { r ->
            Gap(6.dp)
            GlassToggle(r.name, "${r.type.label}" + (if (r.app.isNotBlank()) " • app ${r.app}" else "") + (if (r.from.isNotBlank()) " • from ${r.from}" else "") +
                (if (r.contains.isNotBlank()) " • contains \"${r.contains}\"" else "") + " → ${r.task.take(80)} • fired ${r.fired}×", r.enabled) { on ->
                Engines.saveRules(Engines.rules().map { if (it.id == r.id) it.copy(enabled = on) else it })
            }
            ChipRow { GlassChip("Delete", false) { Engines.saveRules(Engines.rules().filter { it.id != r.id }) } }
        }
        Gap(8.dp)
        PillButton(if (adding) "Close" else "+ Add trigger", Modifier.fillMaxWidth(), primary = !adding) { adding = !adding }
        if (adding) {
            Gap(8.dp)
            GlassField(name, { name = it }, "Trigger name", placeholder = "e.g. Reply to Kypso customers")
            Caption("If there is:")
            ChipRow {
                listOf(EventType.MESSAGE, EventType.NOTIFICATION, EventType.INCOMING_CALL, EventType.TASK_COMPLETED, EventType.TASK_FAILED,
                    EventType.BATTERY_CHANGE, EventType.NETWORK_CHANGE).forEach { t -> GlassChip(t.label, type == t) { type = t } }
            }
            GlassField(appF, { appF = it }, "From app (optional)", placeholder = "e.g. WhatsApp")
            GlassField(from, { from = it }, "From person (optional)")
            GlassField(contains, { contains = it }, "Contains word (optional)", placeholder = "e.g. price, ready, shipping")
            GlassField(task, { task = it }, "Then do", singleLine = false, minLines = 2,
                placeholder = "e.g. Reply to {from} on WhatsApp with price info from memory, polite and short")
            GlassToggle("May send messages", "Off = the trigger only reads/prepares (safest)", allowSend) { allowSend = it }
            PillButton("Save trigger", Modifier.fillMaxWidth(), primary = true, enabled = task.isNotBlank()) {
                Engines.saveRules(Engines.rules() + Engines.newRule(name, type, appF.trim(), contains.trim(), from.trim(), task.trim(),
                    if (allowSend) setOf(ActionKind.SEND) else emptySet()))
                name = ""; appF = ""; contains = ""; from = ""; task = ""; allowSend = false; adding = false
            }
        }
    }
}

@Composable
fun SkillsRegistryCard(app: NuckelaveeApp) {
    val ch by Engines.changes.collectAsState()
    @Suppress("UNUSED_EXPRESSION") ch
    var msg by remember { mutableStateOf("") }
    GlassCard {
        Title("Skill")
        Caption("List of skills with version, permissions, and reliability. AI-proposed skills pass sandbox test → validation → security check, then wait for your approval before activating.")
        var prop by remember { mutableStateOf(app.prefs().getBoolean("skill_propose", true)) }
        GlassToggle("AI may propose new skills", "", prop) { prop = it; app.prefs().edit().putBoolean("skill_propose", it).apply() }
        Engines.registry().forEach { m ->
            Gap(6.dp)
            Body("${m.name} v${m.version}", color = Mono.Ink)
            Caption("${m.stage.label} • origin ${m.origin.name.lowercase()} • permissions: ${m.permissions.joinToString { it.name.lowercase() }.ifBlank { "read" }} • reliable ${(m.reliability * 100).toInt()}% (${m.successes}/${m.runs})")
            if (m.description.isNotBlank()) Caption(m.description.take(140))
            if (m.issues.isNotEmpty()) Caption("Notes: " + m.issues.joinToString("; ").take(200))
            ChipRow {
                when (m.stage) {
                    SkillStage.AWAITING_APPROVAL -> {
                        GlassChip("Approve", false) { msg = Engines.approveSkill(m.name, true) }
                        GlassChip("Reject", false) { msg = Engines.approveSkill(m.name, false) }
                    }
                    SkillStage.DISABLED -> GlassChip("Enable", false) { Engines.disableSkill(m.name, false) }
                    SkillStage.DEPLOYED -> GlassChip("Disable", false) { Engines.disableSkill(m.name, true) }
                    else -> Unit
                }
            }
        }
        if (msg.isNotBlank()) { Gap(6.dp); Caption(msg) }
    }
}

@Composable
fun HealthCard() {
    val ch by Engines.changes.collectAsState()
    @Suppress("UNUSED_EXPRESSION") ch
    GlassCard {
        Title("System health")
        Caption("The watchdog checks every 30 seconds and self-heals: restarts accessibility, reconnects Telegram/VPS, waits for internet.")
        Engines.recovery.report().forEach { h ->
            StatusLine(h.ok, h.component.label, if (h.ok) "sehat" else "problem ${h.failures}× (${h.lastError.take(60)})" + if (h.restarts > 0) " • recovered ${h.restarts}×" else "")
        }
    }
}

@Composable
fun GraphCard() {
    var q by remember { mutableStateOf("") }
    var t by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") t
    val g = Engines.graph
    GlassCard {
        Title("Relationship map")
        Caption("People, apps, tasks, and their relationships learned from activity (e.g. Budi → chats via WhatsApp).")
        GlassField(q, { q = it }, "Search person/task")
        val nodes = g.nodes().filter { q.isBlank() || it.name.contains(q, true) }.take(30)
        if (nodes.isEmpty()) Caption("No data yet.")
        nodes.forEach { n ->
            Gap(4.dp)
            Body("${n.kind.label}: ${n.name}", color = Mono.Ink)
            g.neighbors(n.id).take(5).forEach { (e, other) -> Caption("  ${e.relation} → ${other.name} (${e.certainty.name.lowercase()})") }
            ChipRow { GlassChip("Forget", false) { g.forget(n.id); Engines.saveGraph(); t++ } }
        }
    }
}

/** Ingatan hidup: tanya ingatan, catat momen, lihat & hapus momen per hari. */
@Composable
fun LifeLogCard(app: NuckelaveeApp) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var q by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var expandedDay by remember { mutableStateOf<String?>(null) }
    @Suppress("UNUSED_EXPRESSION") tick
    GlassCard(highlight = true) {
        Title("Life memory")
        Caption("Your clone records moments from your phone & devices (messages, calls, tasks, places). Ask anything, or note things yourself. Secrets (OTP/PIN/card) are filtered automatically.")
        Gap(8.dp)
        GlassField(q, { q = it }, "Ask your memory", placeholder = "e.g. who did I meet last week?")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(if (busy) "Recalling…" else "Ask", Modifier.weight(1f), primary = true, enabled = !busy && q.isNotBlank()) {
                busy = true; answer = ""
                scope.launch { answer = LifeSurface.answer(app, q.trim()); busy = false }
            }
            PillButton("Note this", Modifier.weight(1f), enabled = q.isNotBlank()) {
                scope.launch { note = LifeSurface.handle(app, "note: ${q.trim()}") ?: "Not noted."; q = ""; tick++ }
            }
        }
        if (answer.isNotBlank()) { Gap(8.dp); Body(answer, color = Mono.Ink) }
        if (note.isNotBlank()) { Gap(6.dp); Caption(note) }

        Gap(10.dp)
        val days = app.lifelog.days()
        val total = app.lifelog.all().size
        Caption("$total moments stored" + if (days.isNotEmpty()) " • ${days.size} days" else "")
        days.take(14).forEach { d ->
            val moments = app.lifelog.day(d)
            GlassCard(corner = 16.dp, padding = 12.dp, onClick = { expandedDay = if (expandedDay == d) null else d }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Body(d.replace("-", "/") + (if (expandedDay == d) "  ▲" else "  ▼"), Modifier.weight(1f), color = Mono.Ink)
                    Caption("${moments.size}")
                }
                if (expandedDay == d) {
                    Gap(4.dp)
                    moments.takeLast(40).reversed().forEach { m -> Caption("• " + m.line()) }
                    Gap(6.dp)
                    ChipRow { GlassChip("Forget this day", false) { app.lifelog.forgetDay(d); app.markLifelog(); app.flushLifelog(); expandedDay = null; tick++ } }
                }
            }
        }
        if (total == 0) Body("No moments yet. Use your phone as usual, or type \"note: …\".")
        Gap(8.dp)
        var digest by remember { mutableStateOf(app.prefs().getBoolean("daily_digest", true)) }
        GlassToggle("Automatic daily summary", "Each night the clone summarizes your day", digest) { digest = it; app.prefs().edit().putBoolean("daily_digest", it).apply() }
    }
}

/** Perangkat & indra: Health Connect (semua merek wearable), Bluetooth, dan foto jadi ingatan. */
@Composable
fun SensesCard(app: NuckelaveeApp) {
    val activity = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var health by remember { mutableStateOf(app.prefs().getBoolean("sense_health", false)) }
    var bt by remember { mutableStateOf(app.prefs().getBoolean("sense_bt", true)) }
    var photos by remember { mutableStateOf(app.prefs().getBoolean("sense_photos", false)) }
    var caption by remember { mutableStateOf(app.prefs().getBoolean("sense_photo_caption", false)) }
    var hcGranted by remember { mutableStateOf(false) }
    var hcSummary by remember { mutableStateOf("") }
    @Suppress("UNUSED_EXPRESSION") tick
    val hcStatus = HealthSense.status(activity)
    val hcLauncher = rememberLauncherForActivityResult(HealthSense.permissionContract()) { granted ->
        hcGranted = granted.containsAll(HealthSense.PERMS)
        if (hcGranted) { health = true; app.prefs().edit().putBoolean("sense_health", true).apply()
            scope.launch { hcSummary = HealthSense.summaryToday(activity) ?: "No data for today yet." } }
    }
    LaunchedEffect(Unit) { hcGranted = HealthSense.granted(activity); if (hcGranted) hcSummary = HealthSense.summaryToday(activity) ?: "" }

    GlassCard {
        Title("Devices & senses")
        Caption("Connect extra senses to your clone. All data is your own; secret codes are filtered, and photos are never used to recognize people\u2019s faces.")

        // Health Connect
        Gap(10.dp)
        Body("Health & wearables", color = Mono.Ink)
        Caption("One connection for all brands (Samsung Health, Fitbit, Zepp/Amazfit, Mi, Google Fit, etc.) via Health Connect: steps, heart rate, sleep, exercise.")
        when (hcStatus) {
            HealthConnectClient.SDK_AVAILABLE -> {
                if (hcGranted) {
                    GlassToggle("Log health to memory", "Summary every hour", health) { health = it; app.prefs().edit().putBoolean("sense_health", it).apply() }
                    if (hcSummary.isNotBlank()) Caption("Today: $hcSummary")
                    ChipRow { GlassChip("Reload", false) { scope.launch { hcSummary = HealthSense.summaryToday(activity) ?: "No data yet." } } }
                } else {
                    PillButton("Connect Health Connect", Modifier.fillMaxWidth(), primary = true) { hcLauncher.launch(HealthSense.PERMS) }
                }
            }
            else -> {
                Caption(if (hcStatus == HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED) "Health Connect needs an update." else "Health Connect is not installed on this phone.")
                PillButton("Open/install Health Connect", Modifier.fillMaxWidth()) {
                    runCatching {
                        activity.startActivity(android.content.Intent("android.health.connect.action.HEALTH_HOME_SETTINGS").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    }.onFailure {
                        runCatching { activity.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse("market://details?id=com.google.android.apps.healthdata")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }
                }
            }
        }

        // Bluetooth
        Gap(12.dp)
        Body("Bluetooth", color = Mono.Ink)
        GlassToggle("Log connected devices", "Watch, earbuds, car, speaker — anything that connects becomes a moment", bt) { bt = it; app.prefs().edit().putBoolean("sense_bt", it).apply() }
        val devices = remember(tick) { BluetoothSense.bonded(activity) }
        if (devices.isNotEmpty()) Caption("Paired: " + devices.take(10).joinToString(", "))

        // Foto
        Gap(12.dp)
        Body("Vision (photos)", color = Mono.Ink)
        GlassToggle("New photos become memory", "Camera, glasses that sync to the gallery, screenshots. Only time & album, no copy of the photo.", photos) { photos = it; app.prefs().edit().putBoolean("sense_photos", it).apply() }
        if (photos) GlassToggle("Describe photo content (uses a vision model)", "The clone writes one sentence about the photo. No identifying people.", caption) { caption = it; app.prefs().edit().putBoolean("sense_photo_caption", it).apply() }
    }
}

/** Legacy edition: Identity Vault, authenticity, and the activation gate. */
@Composable
fun LegacyScreen(app: NuckelaveeApp) {
    var tick by remember { mutableIntStateOf(0) }
    var msg by remember { mutableStateOf("") }
    var rep by remember { mutableStateOf("") }
    @Suppress("UNUSED_EXPRESSION") tick
    val vault = LegacyManager.vault
    val gate = LegacyManager.gate
    val snaps = vault.snapshots()

    ScreenColumn {
        GlassCard(highlight = true) {
            Title("Huzro Legacy")
            Caption("Preserve your digital identity from your own data, with authenticity you (and later your family) can verify. A representation is always openly a representation — never a disguise of the living person.")
        }

        GlassCard {
            Title("Identity Vault")
            Caption("A versioned snapshot of who you are: profile, writing style, life memory, preferences. Built only from your own data; secrets are filtered.")
            Gap(6.dp)
            if (snaps.isEmpty()) Body("No snapshot yet.")
            else {
                val s = snaps.last()
                Body("Snapshot v${s.version} · ${hm(s.createdAt)}", color = Mono.Ink)
                Caption("Sources: ${s.sources.joinToString(", ")}")
                Caption("Moments: ${s.momentCount} · memories: ${s.memoryCount}")
                Caption("Authenticity: ${if (vault.verifyChain()) "chain verified ✓" else "FAILED ✗"} · hash ${s.contentHash().take(12)}…")
            }
            Gap(8.dp)
            PillButton("Capture snapshot now", Modifier.fillMaxWidth(), primary = true) {
                val s = LegacyManager.capture(); msg = "Captured v${s.version}."; tick++
            }
            if (msg.isNotBlank()) { Gap(4.dp); Caption(msg) }
        }

        GlassCard {
            Title("Authenticity")
            Caption("Every snapshot is bound to a signed record. Your family can verify a representation is genuinely built from your data — and detect a fake, because its hash won’t match.")
            Gap(6.dp)
            vault.representation()?.let { r ->
                Body(r.displayName, color = Mono.Ink)
                Caption(r.authenticityLine())
            } ?: Body("Capture a snapshot to create a representation.")
        }

        GlassCard {
            Title("Transparency")
            Caption("The successor always opens with this, and can never hide what it is:")
            Gap(6.dp)
            Body(vault.representation()?.disclosure() ?: "(available once a snapshot exists)", color = Mono.Ink)
        }

        GlassCard {
            Title("Existence")
            Caption("Digital activity uses real resources, so existence needs a sustainable resource system. It can come from created value, a personal fund, family support or community support.")
            Gap(6.dp)
            Body("Active → Limited → Basic → Dormant → Preserved", color = Mono.Ink)
            Caption("When resources run low the representation rests or is preserved. It is never erased for lack of funds.")
            Gap(6.dp)
            Caption("Life Existence Support: family and friends may support its existence, but support does not mean ownership. Supporters cannot change its identity, delete its memories or rewrite its personality.")
        }

        GlassCard {
            Title("Activation")
            Caption("A representation is NEVER activated just because you go inactive. It requires reported death, documents, and authorization. Each step is audited.")
            Gap(6.dp)
            Body("State: ${gate.state.label}", color = Mono.Ink)
            Gap(8.dp)
            when (gate.state) {
                ActivationState.ALIVE, ActivationState.SUSPENDED ->
                    Caption("While you are alive, Legacy only preserves and syncs. The steps below are for your authorized representative, after death.")
                else -> Unit
            }
            // Governance steps (post-death flow) — exposed for setup/testing; clearly labeled.
            var rpt by remember { mutableStateOf("") }
            when (gate.state) {
                ActivationState.ALIVE, ActivationState.SUSPENDED -> PillButton("Report death (representative)", Modifier.fillMaxWidth()) {
                    runCatching { gate.reportDeath("representative") }.onSuccess { tick++ }.onFailure { msg = it.message ?: "" }
                }
                ActivationState.DEATH_PENDING -> {
                    GlassField(rpt, { rpt = it }, "Authorized representative name")
                    PillButton("Submit death certificate", Modifier.fillMaxWidth(), enabled = rpt.isNotBlank()) {
                        runCatching { gate.submitDocuments(rpt.trim(), true) }.onSuccess { tick++ }.onFailure { msg = it.message ?: "" }
                    }
                }
                ActivationState.VERIFYING -> PillButton("Authorize (creator/authority)", Modifier.fillMaxWidth()) {
                    runCatching { gate.authorize("creator") }.onSuccess { tick++ }.onFailure { msg = it.message ?: "" }
                }
                ActivationState.AUTHORIZED -> PillButton("Activate successor", Modifier.fillMaxWidth(), primary = true) {
                    val s = vault.latest(); val r = vault.latestRecord()
                    if (s == null || r == null) msg = "No snapshot to activate."
                    else runCatching { gate.activate(r, s) }.onSuccess { tick++ }.onFailure { msg = it.message ?: "" }
                }
                ActivationState.ACTIVE -> Caption("Successor active as a verified digital representation.")
                else -> Unit
            }
            if (gate.log.isNotEmpty()) { Gap(8.dp); Caption("History:"); gate.log.takeLast(6).forEach { Caption("• ${hm(it.first)} ${it.second}") } }
        }
    }
}
