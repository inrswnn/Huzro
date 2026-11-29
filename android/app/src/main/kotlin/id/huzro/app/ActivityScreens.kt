package id.huzro.app

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Alignment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.health.connect.client.HealthConnectClient
import id.huzro.core.*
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

/** Activity tab: Goals, Timeline (audit), Fast lane, Log. */
@Composable
fun ActivityHub(activity: Activity, app: HuzroApp, tick: Int) {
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
private fun GoalsPane(app: HuzroApp, tick: Int) {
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
private fun AuditPane(app: HuzroApp, tick: Int) {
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
private fun MacrosPane(app: HuzroApp, tick: Int) {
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

// ============================================================== cards for the Agent tab
@Composable
fun RulesCard(app: HuzroApp) {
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
fun SkillsRegistryCard(app: HuzroApp) {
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

/** Living memory: ask your memory, record moments, view and delete moments per day. */
@Composable
fun LifeLogCard(app: HuzroApp) {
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

/** Devices and senses: Health Connect (every wearable brand), Bluetooth, and photos turned into memories. */
@Composable
fun SensesCard(app: HuzroApp) {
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

        // Photos
        Gap(12.dp)
        Body("Vision (photos)", color = Mono.Ink)
        GlassToggle("New photos become memory", "Camera, glasses that sync to the gallery, screenshots. Only time & album, no copy of the photo.", photos) { photos = it; app.prefs().edit().putBoolean("sense_photos", it).apply() }
        if (photos) GlassToggle("Describe photo content (uses a vision model)", "The clone writes one sentence about the photo. No identifying people.", caption) { caption = it; app.prefs().edit().putBoolean("sense_photo_caption", it).apply() }
    }
}

/** Legacy edition: Identity Vault, authenticity, guardians and the activation gate. Opens only after the screen lock. */
@Composable
fun LegacyScreen(app: HuzroApp) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val km = ctx.getSystemService(android.app.KeyguardManager::class.java)
    var unlocked by remember { mutableStateOf(false) }
    val unlock = rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) unlocked = true
    }
    if (!unlocked) {
        ScreenColumn {
            GlassCard(highlight = true) {
                Title("Huzro Legacy")
                if (!km.isDeviceSecure) Caption("Set a screen lock (PIN, pattern or fingerprint) on this phone first. Legacy holds your identity and cannot be opened without it.")
                else {
                    Caption("Legacy holds your identity. Confirm it is you.")
                    Gap(8.dp)
                    PillButton("Unlock with screen lock", Modifier.fillMaxWidth(), primary = true) {
                        @Suppress("DEPRECATION")
                        km.createConfirmDeviceCredentialIntent("Huzro Legacy", "Confirm it is you")?.let { unlock.launch(it) } ?: run { unlocked = true }
                    }
                }
            }
        }
        return
    }
    var tick by remember { mutableIntStateOf(0) }
    var msg by remember { mutableStateOf("") }
    @Suppress("UNUSED_EXPRESSION") tick
    val vault = LegacyManager.vault
    val gate = LegacyManager.gate
    val plan = LegacyManager.plan
    val snaps = vault.snapshots()
    val check = vault.check()

    ScreenColumn {
        GlassCard(highlight = true) {
            Title("Huzro Legacy")
            Caption("Preserve your digital identity from your own data, with authenticity you (and later your family) can verify. A representation is always openly a representation — never a disguise of the living person.")
        }

        GlassCard {
            Title("Identity Vault")
            Caption("A versioned snapshot of who you are: profile, writing style, life memory, preferences. Built only from your own data. Passwords, codes, numbers, addresses, health, money and other people's private matters are left out. The vault is encrypted on this phone.")
            Gap(6.dp)
            if (snaps.isEmpty()) Body("No snapshot yet.")
            else {
                val s = snaps.last()
                Body("Snapshot v${s.version} · ${hm(s.createdAt)}", color = Mono.Ink)
                Caption("Sources: ${s.sources.joinToString(", ")}")
                Caption("Moments: ${s.momentCount} · memories: ${s.memoryCount}")
                Caption("Authenticity: ${if (check.ok) "signed and verified ✓" else "FAILED ✗ (${check.reason})"}")
            }
            Gap(8.dp)
            PillButton("Capture snapshot now", Modifier.fillMaxWidth(), primary = true) {
                runCatching { LegacyManager.capture() }.onSuccess { msg = "Captured v${it.version}."; tick++ }.onFailure { msg = it.message ?: "" }
            }
            if (msg.isNotBlank()) { Gap(4.dp); Caption(msg) }
        }

        GlassCard {
            Title("Authenticity")
            Caption("Every snapshot is bound to a record signed with a key that never leaves this phone. Give your guardians this fingerprint: with it they can check that a representation was built from your data, and spot a fake.")
            Gap(6.dp)
            Body("Your key: ${Signatures.fingerprint(LegacyManager.ownerSigner.publicKey)}", color = Mono.Ink)
            vault.representation()?.let { r -> Caption(r.authenticityLine()) }
            Gap(6.dp)
            PillButton("Copy my public key", Modifier.fillMaxWidth()) { copy(ctx, LegacyManager.ownerSigner.publicKey); msg = "Public key copied." }
        }

        GlassCard {
            Title("Transparency")
            Caption("The successor always opens with this, and can never claim to be the living person:")
            Gap(6.dp)
            Body(vault.representation()?.disclosure() ?: "(available once a snapshot exists)", color = Mono.Ink)
        }

        GlassCard {
            Title("Existence")
            Caption("Digital activity uses real resources, so existence needs a sustainable resource system. When resources run low the representation rests or is preserved. It is never erased for lack of funds.")
        }

        GuardiansCard(ctx, plan) { tick++ }

        GlassCard {
            Title("Activation")
            Caption("A representation is NEVER activated because you go inactive. Your guardians must report your death, submit evidence and approve with their own keys; then a waiting period runs, during which you are notified and any use of this phone cancels everything.")
            Gap(6.dp)
            Body("State: ${gate.state.label}", color = Mono.Ink)
            if (plan == null) { Caption("Name your guardians above to enable activation."); return@GlassCard }
            if (gate.approvals.isNotEmpty()) Caption("Approved by: ${gate.approvals.joinToString(", ")} (${gate.approvals.size} of ${plan.threshold})")
            Gap(8.dp)
            var who by remember { mutableStateOf("") }
            var sig by remember { mutableStateOf("") }
            var evidence by remember { mutableStateOf("") }
            val action = when (gate.state) {
                ActivationState.ALIVE, ActivationState.SUSPENDED -> "report"
                ActivationState.DEATH_PENDING -> "documents:" + if (evidence.isBlank()) "" else "sha256:" + sha256Hex(evidence)
                ActivationState.VERIFYING -> "authorize:${gate.evidenceHash}"
                ActivationState.DISPUTED -> "resolve"
                else -> ""
            }
            if (action.isNotEmpty()) {
                if (gate.state == ActivationState.DEATH_PENDING) GlassField(evidence, { evidence = it }, "Evidence of death (e.g. certificate number and issuer)")
                Caption("A guardian signs this text in their own Huzro app (Legacy → Sign as guardian):")
                Body(gate.challenge(action), color = Mono.Ink)
                PillButton("Copy text to sign", Modifier.fillMaxWidth()) { copy(ctx, gate.challenge(action)); msg = "Copied." }
                GlassField(who, { who = it }, "Guardian name")
                GlassField(sig, { sig = it }, "Guardian's signature", singleLine = false)
                PillButton("Submit", Modifier.fillMaxWidth(), enabled = who.isNotBlank() && sig.isNotBlank()) {
                    runCatching {
                        when (gate.state) {
                            ActivationState.ALIVE, ActivationState.SUSPENDED -> gate.reportDeath(who.trim(), sig.trim())
                            ActivationState.DEATH_PENDING -> gate.submitDocuments(who.trim(), "sha256:" + sha256Hex(evidence), sig.trim())
                            ActivationState.VERIFYING -> gate.authorize(who.trim(), sig.trim())
                            ActivationState.DISPUTED -> gate.resolveDispute(who.trim(), sig.trim())
                            else -> Unit
                        }
                    }.onSuccess { sig = ""; tick++ }.onFailure { msg = it.message ?: "" }
                }
            }
            if (gate.state == ActivationState.DEATH_PENDING || gate.state == ActivationState.VERIFYING || gate.state == ActivationState.AUTHORIZED)
                PillButton("I am alive — cancel everything", Modifier.fillMaxWidth(), primary = true) { LegacyManager.signOfLife(); tick++ }
            if (gate.state == ActivationState.AUTHORIZED) PillButton("Activate successor", Modifier.fillMaxWidth(), primary = true) {
                val s = vault.latest(); val r = vault.latestRecord()
                if (s == null || r == null) msg = "No snapshot to activate."
                else runCatching { gate.activate(r, s) }.onSuccess { tick++ }.onFailure { msg = it.message ?: "" }
            }
            if (gate.state != ActivationState.ALIVE && gate.state != ActivationState.ACTIVE && gate.state != ActivationState.DISPUTED)
                PillButton("Raise a dispute (put on hold)", Modifier.fillMaxWidth()) { gate.dispute("phone user", "raised in app"); tick++ }
            if (gate.log.isNotEmpty()) { Gap(8.dp); Caption("History:"); gate.log.takeLast(6).forEach { Caption("• ${hm(it.first)} ${it.second}") } }
        }

        GlassCard {
            Title("Sign as guardian")
            Caption("If someone named you their guardian, give them your guardian key once. Later, paste here the text their Huzro shows, and send back the signature.")
            Gap(6.dp)
            Body("Guardian key: ${Signatures.fingerprint(LegacyManager.guardianSigner.publicKey)}", color = Mono.Ink)
            PillButton("Copy my guardian key", Modifier.fillMaxWidth()) { copy(ctx, LegacyManager.guardianSigner.publicKey); msg = "Guardian key copied." }
            var text by remember { mutableStateOf("") }
            var out by remember { mutableStateOf("") }
            GlassField(text, { text = it; out = "" }, "Text to sign", singleLine = false)
            PillButton("Sign", Modifier.fillMaxWidth(), enabled = text.isNotBlank()) { out = LegacyManager.guardianSigner.sign(text.trim().toByteArray()) }
            if (out.isNotBlank()) { Caption(out); PillButton("Copy signature", Modifier.fillMaxWidth()) { copy(ctx, out); msg = "Signature copied." } }
        }
    }
}

/** Guardians: people (each with their own key) who must agree before activation; at least two, chosen while alive. */
@Composable
private fun GuardiansCard(ctx: android.content.Context, plan: LegacyPlan?, changed: () -> Unit) {
    GlassCard {
        Title("Guardians")
        Caption("At least two people you trust. Each opens Huzro on their own phone, copies their guardian key and sends it to you. Activation needs the number of guardians you choose; you cannot be a guardian yourself.")
        Gap(6.dp)
        plan?.let { p ->
            p.guardians.forEach { Body("${it.name} · ${Signatures.fingerprint(it.publicKey)}", color = Mono.Ink) }
            Caption("${p.threshold} of ${p.guardians.size} must agree · waiting period ${p.waitMs / 86_400_000L} days")
        }
        var list by remember { mutableStateOf(plan?.guardians?.joinToString("\n") { it.name + " " + it.publicKey }.orEmpty()) }
        var k by remember { mutableStateOf((plan?.threshold ?: 2).toString()) }
        var days by remember { mutableStateOf(((plan?.waitMs ?: (30L * 86_400_000L)) / 86_400_000L).toString()) }
        var err by remember { mutableStateOf("") }
        GlassField(list, { list = it }, "One guardian per line: name, space, guardian key", singleLine = false, minLines = 3)
        GlassField(k, { k = it }, "How many must agree", number = true)
        GlassField(days, { days = it }, "Waiting period (days)", number = true)
        PillButton("Save guardians", Modifier.fillMaxWidth()) {
            runCatching {
                val gs = list.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { l ->
                    val i = l.lastIndexOf(' '); require(i > 0) { "Each line needs a name and a key" }
                    Guardian(l.substring(0, i).trim(), l.substring(i + 1).trim())
                }
                LegacyPlan(gs, k.trim().toInt(), LegacyManager.ownerSigner.publicKey, days.trim().toLong().coerceAtLeast(1) * 86_400_000L)
            }.onSuccess { LegacyManager.plan = it; err = "Saved."; changed() }.onFailure { err = it.message ?: "Invalid" }
        }
        if (err.isNotBlank()) Caption(err)
    }
}

private fun sha256Hex(s: String) = java.security.MessageDigest.getInstance("SHA-256").digest(s.trim().toByteArray()).joinToString("") { "%02x".format(it) }

private fun copy(ctx: android.content.Context, text: String) {
    ctx.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("Huzro", text))
}
