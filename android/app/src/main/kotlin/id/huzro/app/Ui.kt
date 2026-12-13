package id.huzro.app

import android.widget.Toast
import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.togetherWith
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Calendar
import androidx.compose.ui.window.Dialog
import androidx.core.content.FileProvider
import id.huzro.core.ActivityEvent
import id.huzro.core.ApprovalLearner
import id.huzro.core.Autonomy
import id.huzro.core.EventKind
import id.huzro.core.EventSource
import id.huzro.core.InsightKind
import id.huzro.core.InsightStatus
import id.huzro.core.Situation
import id.huzro.core.TwinInsight
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// =====================================================================================
// Preference helpers
// =====================================================================================
@Composable
fun PrefText(app: HuzroApp, key: String, label: String, default: String = "", secret: Boolean = false, number: Boolean = false,
             placeholder: String = "", singleLine: Boolean = true, onChange: ((String) -> Unit)? = null) {
    var v by remember(key) { mutableStateOf(app.prefs().getString(key, default) ?: default) }
    GlassField(v, { v = it; app.prefs().edit().putString(key, it).apply(); onChange?.invoke(it) }, label,
        secret = secret, number = number, placeholder = placeholder, singleLine = singleLine, minLines = if (singleLine) 1 else 3)
}

@Composable
fun PrefSwitch(app: HuzroApp, key: String, title: String, subtitle: String = "", default: Boolean = false, onChange: ((Boolean) -> Unit)? = null) {
    var v by remember(key) { mutableStateOf(app.prefs().getBoolean(key, default)) }
    GlassToggle(title, subtitle, v) { v = it; app.prefs().edit().putBoolean(key, it).apply(); onChange?.invoke(it) }
}

private fun granted(ctx: Context, p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

// =====================================================================================
// HOME
// =====================================================================================
@Composable
fun HomeScreen(activity: Activity, app: HuzroApp, tick: Int, onNavigate: (Int) -> Unit, bump: () -> Unit) {
    val scope = rememberCoroutineScope()
    val state by app.agentState.collectAsState()
    val current by TaskQueue.current.collectAsState()
    val status by TaskQueue.status.collectAsState()
    val history by TaskQueue.history.collectAsState()
    val rec by TwinRecorder.recording.collectAsState()
    val tg by TelegramBot.connected.collectAsState()
    val vps by VpsLink.connected.collectAsState()
    var goal by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(app.autonomy) }
    var situation by remember { mutableStateOf(app.situation) }
    var owner by remember { mutableStateOf(app.prefs().getString("owner_name", "") ?: "") }
    var note by remember { mutableStateOf("") }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { bump() }
    val roleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { bump() }
    @Suppress("UNUSED_EXPRESSION") tick
    val b = app.battery()

    val approval by ApprovalCenter.pending.collectAsState()
    val question by UserAsk.pending.collectAsState()
    val listening by VoiceBus.listening.collectAsState()
    val speaking by VoiceBus.speaking.collectAsState()
    val level by VoiceBus.level.collectAsState()
    val voice = remember { VoiceInput(app) }
    val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val coreState = coreStateOf(state.phase, approval != null, question != null, listening, speaking)
    fun submit() {
        if (goal.isBlank()) return
        if (!KeepAliveService.running) KeepAliveService.start(activity)
        TaskQueue.teach(goal.trim())?.let { Toast.makeText(activity, it, Toast.LENGTH_LONG).show(); goal = ""; return }
        TaskQueue.submit(goal.trim(), "app"); goal = ""
    }

    ScreenColumn {
        // ---------- Intelligence Core
        Box(Modifier.fillMaxWidth().appear(0, rise = 18.dp), contentAlignment = Alignment.Center) {
            IntelligenceCore(coreState, Modifier.size(250.dp), level)
        }
        Column(Modifier.fillMaxWidth().appear(1), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(greeting(app), color = Mono.Ink, fontSize = 24.sp, fontWeight = FontWeight.Light)
            Gap(2.dp)
            val statusText =
                when (coreState) {
                    CoreState.IDLE -> tr("homeReady"); CoreState.LISTENING -> tx("Listening…"); CoreState.THINKING -> tr("stateThinking") + "…"
                    CoreState.EXECUTING -> tr("stateWorking") + " · " + state.detail.take(60); CoreState.WAITING -> tr("stateWaiting")
                    CoreState.SPEAKING -> "…"; CoreState.DONE -> tr("stateDone") + " "; CoreState.ERROR -> tr("stateError") + " · " + state.detail.take(60)
                }
            androidx.compose.animation.AnimatedContent(
                statusText, label = "status",
                transitionSpec = {
                    (androidx.compose.animation.slideInVertically(androidx.compose.animation.core.spring(dampingRatio = 0.8f, stiffness = 400f)) { it / 2 } +
                        androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220)))
                        .togetherWith(androidx.compose.animation.slideOutVertically(androidx.compose.animation.core.tween(180)) { -it / 2 } +
                            androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(150)))
                },
            ) { st -> Text(st, color = Mono.Sub, fontSize = 13.sp, maxLines = 2) }
            Gap(2.dp)
            Caption(tx(if (app.online()) "online" else "offline") + " · ${b?.first ?: "?"}%" + (if (b?.second == true) tx(" (charging)") else "") + if (rec) " · ● rec" else "")
        }
        var tipSeen by remember { mutableStateOf(app.prefs().getBoolean("home_tip_seen", false)) }
        if (!tipSeen && current == null) {
            Gap(10.dp)
            GuideTip(
                "Tell me what you need, by typing or with the mic. For example: \"remind me to call Budi at 3 pm\" or \"reply to new WhatsApp orders\". I always ask before sending money.",
                Modifier.appear(2),
            ) { tipSeen = true; app.prefs().edit().putBoolean("home_tip_seen", true).apply() }
        }

        // ---------- floating glass command bar
        GlassCard(corner = 30.dp, padding = 10.dp, highlight = listening) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    GlassField(goal, { goal = it }, tr("homeAsk"), singleLine = false, minLines = 1)
                }
                Spacer(Modifier.width(6.dp))
                val micSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                val micBg by androidx.compose.animation.animateColorAsState(if (listening) Mono.Accent else Mono.tint(0.08f), androidx.compose.animation.core.tween(250), label = "mic")
                val micLevel by androidx.compose.animation.core.animateFloatAsState(if (listening) level.coerceIn(0f, 1f) else 0f, androidx.compose.animation.core.spring(stiffness = 300f), label = "micLevel")
                val micGlow = LocalGlow.current
                Box(
                    Modifier.size(46.dp)
                        .drawBehind {
                            if (listening) {
                                val p = (micGlow.value * 3f) % 1f
                                val r0 = size.minDimension / 2
                                drawCircle(Mono.tint(0.30f * (1f - p)), radius = r0 * (1f + p * 0.9f + micLevel * 0.5f))
                                drawCircle(Mono.tint(0.18f), radius = r0 * (1f + micLevel * 0.35f))
                            }
                        }
                        .pressScale(micSrc, 0.86f)
                        .clip(CircleShape)
                        .background(micBg)
                        .border(1.dp, Mono.tint(0.25f), CircleShape)
                        .clickable(micSrc, androidx.compose.foundation.LocalIndication.current) {
                            if (listening) { voice.stop(); return@clickable }
                            if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                micPerm.launch(Manifest.permission.RECORD_AUDIO); return@clickable
                            }
                            voice.listenOnce(onPartial = { goal = it }, onFinal = { t, err ->
                                if (t != null) { goal = t; submit() } else if (err != null) note = err
                            })
                        },
                    contentAlignment = Alignment.Center,
                ) { MicGlyph(if (listening) Mono.OnAccent else Mono.Ink) }
                Spacer(Modifier.width(6.dp))
                Box(
                    Modifier.size(46.dp).clip(CircleShape).background(if (goal.isNotBlank()) Mono.Accent else Mono.tint(0.06f))
                        .clickable(enabled = goal.isNotBlank()) { submit() },
                    contentAlignment = Alignment.Center,
                ) { Text("➤", fontSize = 18.sp, color = if (goal.isNotBlank()) Mono.OnAccent else Mono.Dim) }
            }
            ChipRow {
                listOf("Check last SMS", "Where am I?", "My schedule tomorrow", "Phone status", "Reply to last WA chat").forEach { q ->
                    GlassChip(q, false) { goal = q }
                }
            }
        }

        // ---------- live activity (relevant items only)
        if (current != null || approval != null || question != null || note.isNotBlank()) {
            GlassCard(highlight = true) {
                approval?.let { ap ->
                    Title(tr("stateWaiting"))
                    Body(ap.title, color = Mono.Ink); Caption(ap.reason)
                    Gap(6.dp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton("Reject", Modifier.weight(1f)) { ApprovalCenter.resolve(false) }
                        PillButton("Approve", Modifier.weight(1f), primary = true) {
                            if (ApprovalCenter.needsBiometric(ap.step)) BioGate.confirm(activity, ap.title) { ok -> if (ok) ApprovalCenter.resolve(true, verified = true) }
                            else ApprovalCenter.resolve(true)
                        }
                    }
                    Gap(8.dp)
                }
                current?.let { c ->
                    Text("Running #${c.id}: ${c.goal}", color = Mono.Ink, fontSize = 14.sp)
                    if (status.isNotBlank()) Caption(status)
                    Gap(6.dp)
                    LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(50)), color = Mono.Accent, trackColor = Mono.tint(0.08f))
                    Gap(8.dp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton(if (app.control.paused) "Resume" else "Pause", Modifier.weight(1f)) {
                            if (app.control.paused) app.control.resume() else app.control.pause(); bump()
                        }
                        PillButton("Take over", Modifier.weight(1f)) { app.control.pause(); app.control.requestTakeover(); bump() }
                        PillButton("Stop", Modifier.weight(1f)) { note = TaskQueue.stop() }
                    }
                }
                if (note.isNotBlank()) { Gap(6.dp); Caption(note) }
            }
        }
        if (history.isNotEmpty()) {
            GlassCard(onClick = { onNavigate(1) }) {
                Text(tr("navActivity"), color = Mono.Sub, fontSize = 13.sp)
                history.take(3).forEachIndexed { i, d -> androidx.compose.runtime.key(d.task.id) { Caption("${if (d.ok) "✓" else "✕"} #${d.task.id} ${d.message.take(120)}", Modifier.appear(i, rise = 12.dp)) } }
            }
        }

        FoundationsCard(app, vps) { onNavigate(4) }

        GlassCard {
            Title("Status & permissions")
            val pm = activity.getSystemService(PowerManager::class.java)
            StatusLine(HuzroAccessibilityService.isEnabled(), "Accessibility", "The agent\u2019s eyes & hands. Greyed out? App info → ⋮ → Allow restricted settings", "Enable") {
                activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            StatusLine(A11yGuard.canWrite(activity), "Keep accessibility alive", "Auto-restarts if the system disables it (via Shizuku)", "Set up") {
                if (ShizukuBridge.granted()) scope.launch { note = if (ShizukuBridge.grantSelfSecureSettings(activity)) "Keep-alive installed" else "Failed to install keep-alive"; bump() }
                else onNavigate(4)
            }
            StatusLine(KeepAliveService.running, "Always on", "Stays alive & online 24h", "Turn on") { KeepAliveService.start(activity); bump() }
            StatusLine(pm.isIgnoringBatteryOptimizations(activity.packageName), "Exempt from battery saver", "So the system / Phone Master doesn\u2019t kill it", "Set") {
                runCatching { activity.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${activity.packageName}"))) }
            }
            StatusLine(Settings.canDrawOverlays(activity) && OverlayService.running, "Floating Huzro", "An orb over other apps: commands, mic, answer questions", if (Settings.canDrawOverlays(activity)) "Show" else "Allow") {
                if (!Settings.canDrawOverlays(activity)) activity.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${activity.packageName}")))
                else { OverlayService.start(activity); scope.launch { delay(400); bump() } }
            }
            StatusLine(ProviderCatalog.hasUsable(app), "AI brain", "Claude, GPT, Gemini, Qwen, Ollama, VPS…", "Set") { onNavigate(2) }
            StatusLine(tg, "Telegram", if (TelegramBot.mode() == "VPS") "Via Digital Home" else "Control & reports from anywhere", "Set") { onNavigate(4) }
            StatusLine(vps, "Digital Home", "Where your representation lives beyond this phone. If it drops, the phone keeps going.", "Set") { onNavigate(4) }
            StatusLine(granted(activity, Manifest.permission.POST_NOTIFICATIONS), "Notifications", "For approval requests & alerts", "Allow") {
                permLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
            }
            val phonePerms = arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CONTACTS, Manifest.permission.SEND_SMS,
                Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.RECORD_AUDIO)
            StatusLine(phonePerms.all { granted(activity, it) }, "Phone, contacts, SMS, microphone", "For call & SMS screening", "Grant") {
                permLauncher.launch(phonePerms)
            }
            val rm = activity.getSystemService(Context.ROLE_SERVICE) as RoleManager
            StatusLine(rm.isRoleHeld(RoleManager.ROLE_CALL_SCREENING), "Call screening", "Auto-answer unknown calls", "Set") {
                roleLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING))
            }
            if (OverlayService.running) { Gap(6.dp); PillButton("Hide orb") { OverlayService.stop(activity); scope.launch { delay(300); bump() } } }
        }

        GlassCard {
            Title("Profile")
            GlassField(owner, { owner = it; app.prefs().edit().putString("owner_name", it).apply() }, "Your name (used in auto-replies)")
        }
        Spacer(Modifier.padding(bottom = 8.dp))
    }
}

// =====================================================================================
// TWIN
// =====================================================================================
@Composable
fun TwinScreen(app: HuzroApp, tick: Int, onNavigate: (Int) -> Unit) {
    val scope = rememberCoroutineScope()
    val rec by TwinRecorder.recording.collectAsState()
    val learning by TwinBrain.running.collectAsState()
    val progress by TwinBrain.progress.collectAsState()
    val ver by TwinBrain.version.collectAsState()
    var place by remember { mutableStateOf(TwinBrain.place(app)) }
    var learnMsg by remember { mutableStateOf("") }
    var statTick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick

    ScreenColumn {
        GlassCard(highlight = rec) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Title("Record activity")
                    Caption(if (rec) "● Recording — all your activity becomes learning material" else "Off. Turn on so Huzro learns to be you.")
                }
                Box(
                    Modifier.size(64.dp).clip(CircleShape)
                        .background(if (rec) Mono.Accent else Mono.tint(0.06f))
                        .border(1.dp, Mono.tint(0.4f), CircleShape)
                        .clickable { TwinRecorder.setRecording(app, !rec); statTick++ },
                    contentAlignment = Alignment.Center,
                ) { Text(if (rec) "■" else "●", color = if (rec) Mono.OnAccent else Mono.Accent, fontSize = 24.sp) }
            }
            val days = remember(statTick, tick) { app.twin.days() }
            val today = app.twin.dayOf(System.currentTimeMillis())
            Gap(8.dp)
            Caption("${days.size} days saved · today ${remember(statTick, tick) { app.twin.countLines(today) }} events · " +
                "%.1f MB · encrypted, kept forever".format(remember(statTick, tick) { app.twin.sizeBytes() } / 1_048_576.0))
            Gap(6.dp)
            PrefSwitch(app, "twin_rec_apps", "Apps opened", default = true) { TwinRecorder.reload(app) }
            PrefSwitch(app, "twin_rec_taps", "Taps, buttons & swipes", default = true) { TwinRecorder.reload(app) }
            PrefSwitch(app, "twin_rec_text", "Text you type", "Writing-style material", default = true) { TwinRecorder.reload(app) }
            PrefSwitch(app, "twin_rec_notif", "Incoming notifications & chats", default = true) { TwinRecorder.reload(app) }
            PrefSwitch(app, "twin_rec_shots", "Periodic screenshots (+ OCR text)", default = true) { TwinRecorder.reload(app) }
            PrefText(app, "twin_shot_min", "Screenshot interval (minutes)", "5", number = true) { TwinRecorder.reload(app) }
            PrefText(app, "twin_excluded", "Exclude apps (package names, comma-separated)", placeholder = "com.example.app") { TwinRecorder.reload(app) }
            Caption("Never recorded: password fields, OTP/PIN/verification codes, banking apps, keyboards, and apps you exclude.")
        }

        GlassCard {
            Title("Learn to be you")
            Caption("From the logs, Huzro builds your routines, workflows, writing style, and preferences. Choose where the learning runs:")
            Gap(8.dp)
            LearnPlace.values().forEach { p ->
                val ready = ProviderCatalog.hasUsable(app) { it.place == when (p) { LearnPlace.PHONE -> Place.PHONE; LearnPlace.VPS -> Place.VPS; LearnPlace.API -> Place.CLOUD } }
                GlassCard(corner = 18.dp, padding = 14.dp, highlight = place == p, onClick = {
                    place = p; app.prefs().edit().putString("twin_learn_place", p.name).apply()
                }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Dot(place == p); Spacer(Modifier.width(10.dp))
                        Text(p.title, color = Mono.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                        if (!ready) Text(tx("not set"), color = Mono.Dim, fontSize = 11.sp)
                    }
                    Gap(6.dp)
                    p.pros.split(" • ").forEach { Caption("✓ $it") }
                    p.cons.split(" • ").forEach { Caption("✕ $it") }
                }
                Gap(8.dp)
            }
            if (!ProviderCatalog.hasUsable(app) { it.place == when (place) { LearnPlace.PHONE -> Place.PHONE; LearnPlace.VPS -> Place.VPS; LearnPlace.API -> Place.CLOUD } }) {
                Caption("No AI brain for \"${place.title}\".")
                PillButton("Set in AI models") { onNavigate(2) }
                Gap(8.dp)
            }
            PillButton(if (learning) "Learning…" else "Learn now", Modifier.fillMaxWidth(), primary = true, enabled = !learning) {
                scope.launch { learnMsg = TwinBrain.learn(app) }
            }
            if (learning) {
                Gap(8.dp)
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = Mono.Accent, trackColor = Mono.tint(0.1f))
                Caption(progress)
            }
            if (learnMsg.isNotBlank()) { Gap(6.dp); Body(learnMsg) }
            Gap(6.dp)
            PrefSwitch(app, "twin_learn_nightly", "Auto-learn every night", default = true)
            PrefText(app, "twin_learn_hour", "Learning hour (0–23)", "2", number = true)
            PrefSwitch(app, "twin_auto_accept", "Auto-accept learning results", "Turn off to review first", default = true)
        }

        InsightsCard(app, ver)
        ApprovalCard(app)

        AutopilotCard(app)
        Spacer(Modifier.padding(bottom = 8.dp))
    }
}

/** Three choices for one feature: follow the main setting, ask first, or automatic. */
@Composable
private fun AutoChoiceChips(choice: String, onPick: (String) -> Unit) {
    ChipRow {
        GlassChip("Follow main setting", choice == AutoSettings.GLOBAL) { onPick(AutoSettings.GLOBAL) }
        GlassChip("Ask me first", choice == AutoSettings.ASK) { onPick(AutoSettings.ASK) }
        GlassChip("Automatic", choice == AutoSettings.AUTO) { onPick(AutoSettings.AUTO) }
    }
}

/** One main switch for all of Huzro, a choice per feature, and the plain list of what always asks. */
@Composable
private fun AutoModeCard(app: HuzroApp, autonomy: Autonomy) {
    var t by remember { mutableIntStateOf(0) }
    val global = remember(t) { AutoSettings.global(app) }
    GlassCard {
        Title("Ask me first or automatic")
        Caption("Choose whether Huzro checks with you before it acts, or just does it. This covers customer replies, posting, your commands in other apps (like making a picture in Gemini) and schedules.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassChip("Ask me first", !global) { AutoSettings.setGlobal(app, false); t++ }
            GlassChip("Automatic (no asking)", global) { AutoSettings.setGlobal(app, true); t++ }
        }
        if (autonomy == Autonomy.PERMISSION) Caption("The governor is set to Permission, so Huzro asks before every action, whatever you choose here.")
        Gap(8.dp)
        AutoSettings.FEATURES.forEach { (f, label) ->
            Text(tx(label), color = Mono.Sub, fontSize = 13.sp)
            val choice = remember(t) { AutoSettings.override(app, f) }
            AutoChoiceChips(choice) { AutoSettings.setOverride(app, f, it); t++ }
            Gap(4.dp)
        }
        Gap(6.dp)
        Caption("Even in automatic, Huzro always asks you before it: pays, buys or moves money; deletes anything; touches passwords, personal data, permissions or account settings; sends text with a link, a long number, a code, OTP or PIN, or words about transfers and payments; or acts because of someone else\u2019s message (other than a plain customer reply). Customer replies also ask when they mention prices, discounts, refunds or shipping, or come from an app you didn\u2019t switch on.")
    }
}

/** 24/7 chat and customer replies: per-app switches, human-like pacing, battery and notification checks, stop. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AutopilotCard(app: HuzroApp) {
    var t by remember { mutableIntStateOf(0) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val on = remember(t) { Autopilot.apps(app) }
    val list = remember(t) { Autopilot.candidates(app) }
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
    GlassCard {
        Title("Auto-reply to customers 24/7")
        Caption("When a chat arrives in an app you switch on, Huzro opens that app, reads the conversation and replies in your style. It waits until you\u2019re not using the phone, pauses like a person before answering, and never promises prices, stock or refunds it doesn\u2019t know.")
        PrefSwitch(app, "autopilot", "Auto-reply to chats") { t++ }
        Gap(6.dp)
        Caption("How replies are sent")
        val choice = remember(t) { AutoSettings.override(app, id.huzro.core.AutoFeature.CS_REPLIES) }
        val auto = remember(t) { AutoSettings.isAuto(app, id.huzro.core.AutoFeature.CS_REPLIES) }
        AutoChoiceChips(choice) { AutoSettings.setOverride(app, id.huzro.core.AutoFeature.CS_REPLIES, it); t++ }
        Caption(if (auto) "Plain replies are sent right away. Huzro still asks you when a reply mentions money, prices, discounts, refunds, codes, links or long numbers."
            else "Each reply waits for your approval on the phone or in Telegram.")
        Gap(6.dp)
        Caption("Apps to answer")
        if (list.isEmpty()) Caption("No chat or shop apps found on this phone yet.")
        androidx.compose.foundation.layout.FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            list.forEach { a ->
                GlassChip(a.label, a.pkg in on) { Autopilot.setApp(app, a.pkg, a.pkg !in on); t++ }
            }
        }
        Gap(8.dp)
        StatusLine(HuzroNotificationListener.isEnabled(ctx), "Notification access", "Needed to notice chats that arrive at any time", "Allow") {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        StatusLine(pm.isIgnoringBatteryOptimizations(ctx.packageName), "Exempt from battery saver", "So the phone doesn\u2019t put Huzro to sleep at night", "Set") {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        Caption("Some phones (Xiaomi, Oppo, Vivo, Samsung) also need Huzro set to \u201cNo restrictions\u201d and locked in Recent apps.")
        Gap(6.dp)
        PrefText(app, "autopilot_idle", "Wait for phone idle (minutes)", "2", number = true)
        PrefText(app, "autopilot_cooldown", "Gap per sender (minutes)", "10", number = true)
        PrefText(app, "autopilot_pause_min", "Pause before replying, shortest (seconds)", "20", number = true)
        PrefText(app, "autopilot_pause_max", "Pause before replying, longest (seconds)", "90", number = true)
        Caption("Send limits per app still apply, and every reply is listed in Activity.")
        Gap(6.dp)
        val waiting = remember(t) { Autopilot.waiting() }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Caption(tx("Waiting to be answered") + ": $waiting", Modifier.weight(1f))
            PillButton("Stop all") { TaskQueue.stop(); t++ }
        }
    }
}

@Composable
private fun InsightsCard(app: HuzroApp, ver: Int) {
    var t by remember { mutableIntStateOf(0) }
    val list = remember(ver, t) { TwinBrain.insights(app).filter { it.status != InsightStatus.REJECTED } }
    GlassCard {
        Title("What has been learned")
        if (list.isEmpty()) Caption("None yet. Turn on Record, use your phone as usual, then tap Learn now.")
        listOf(
            InsightKind.ROUTINE to "Routines", InsightKind.PROCEDURE to "Workflows", InsightKind.STYLE to "Writing style",
            InsightKind.PREFERENCE to "Preferences", InsightKind.APPROVAL_NOTE to "Approval patterns",
        ).forEach { (kind, title) ->
            val items = list.filter { it.kind == kind }
            if (items.isNotEmpty()) {
                Gap(10.dp); Text(title.uppercase(), color = Mono.Dim, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                items.forEach { InsightRow(app, it) { t++ } }
            }
        }
    }
}

@Composable
private fun InsightRow(app: HuzroApp, i: TwinInsight, changed: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Body(i.text, color = if (i.status == InsightStatus.ACCEPTED) Mono.Ink else Mono.Sub)
        when (i.kind) {
            InsightKind.ROUTINE -> Caption("${i.meta["time"].orEmpty().ifBlank { "--:--" }} · ${i.meta["days"].orEmpty()} · task: ${i.meta["task"].orEmpty().take(120)}")
            InsightKind.PROCEDURE -> Caption(i.meta["steps"].orEmpty().replace("\n", " → ").take(240))
            InsightKind.STYLE -> Caption(i.meta["examples"].orEmpty().replace("\n", " / ").take(240))
            else -> Unit
        }
        Caption("found ${i.evidence}× · ${if (i.status == InsightStatus.ACCEPTED) "in use" else "awaiting review"}")
        if (i.kind == InsightKind.ROUTINE && i.status == InsightStatus.ACCEPTED && i.meta["time"].orEmpty().isNotBlank()) {
            GlassToggle("Run automatically at ${i.meta["time"]}", "", i.autoRun) { on -> TwinBrain.update(app, i.id) { it.copy(autoRun = on) }; changed() }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (i.status != InsightStatus.ACCEPTED) PillButton("Accept") { TwinBrain.update(app, i.id) { it.copy(status = InsightStatus.ACCEPTED) }; changed() }
            PillButton("Reject") { TwinBrain.update(app, i.id) { it.copy(status = InsightStatus.REJECTED) }; changed() }
            PillButton("Delete") { TwinBrain.update(app, i.id) { null }; changed() }
        }
    }
}

@Composable
private fun ApprovalCard(app: HuzroApp) {
    var t by remember { mutableIntStateOf(0) }
    val stats = remember(t) { app.approvals.all() }
    GlassCard {
        Title("Approval rate")
        Caption("Every approval you give is learned per action type. If unanswered for 2 minutes and that action type\u2019s rate is high, Huzro auto-approves — with the money safeguards below.")
        PrefSwitch(app, "auto_approve", "Auto-approve from habit", default = true)
        PrefText(app, "auto_threshold", "Approval-rate threshold (%)", "90", number = true)
        PrefText(app, "auto_min_samples", "Min samples per action type", "10", number = true)
        PrefText(app, "auto_max_rp", "Money limit per action (Rp, 0 = always ask)", "0", number = true)
        PrefText(app, "auto_daily_rp", "Money limit per day (Rp)", "2000000", number = true)
        PrefSwitch(app, "auto_new_cp", "Allow auto to new recipients/stores", "Not recommended", default = false)
        PrefSwitch(app, "bio_money", "Require fingerprint/PIN for money actions", "Money actions can only be approved after verification; no auto-approve", default = false)
        Caption("Money spent today (approved): ${ApprovalLearner.rupiah(app.approvals.spentToday())}. Instructions from other people\u2019s chats/notifications are never auto-approved for money.")
        Gap(8.dp)
        if (stats.isEmpty()) Caption("No approval data yet.")
        stats.take(20).forEach { (_, s) ->
            Column(Modifier.padding(vertical = 5.dp)) {
                Text(s.title.ifBlank { "action" }.take(90), color = Mono.Ink, fontSize = 13.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).padding(end = 8.dp).clip(RoundedCornerShape(50)).background(Mono.tint(0.08f))) {
                        Box(Modifier.fillMaxWidth(s.rate.toFloat().coerceIn(0.02f, 1f)).padding(vertical = 3.dp).clip(RoundedCornerShape(50)).background(Mono.Ink)) {}
                    }
                    Text("${ApprovalLearner.pct(s.rate)}", color = Mono.Sub, fontSize = 12.sp)
                }
                Caption("${s.approved} approved · ${s.denied} rejected · ${s.auto} auto · ${s.timeouts} unanswered")
            }
        }
        if (stats.isNotEmpty()) PillButton("Reset approval data") { app.approvals.reset(); app.saveApprovals(); t++ }
    }
}

// =====================================================================================
// LOG
// =====================================================================================
@Composable
fun LogScreen(activity: Activity, app: HuzroApp, tick: Int) {
    var refresh by remember { mutableIntStateOf(0) }
    val days = remember(refresh, tick) { app.twin.flush(); app.twin.days() }
    var day by remember { mutableStateOf<String?>(null) }
    val selDay = day ?: days.firstOrNull()
    var query by remember { mutableStateOf("") }
    var src by remember { mutableStateOf<EventSource?>(null) }
    var limit by remember { mutableIntStateOf(150) }
    var shot by remember { mutableStateOf<Bitmap?>(null) }
    var confirmAll by remember { mutableStateOf(false) }
    val history by TaskQueue.history.collectAsState()
    val events = remember(selDay, refresh, tick) { app.twin.flush(); selDay?.let { app.twin.read(it) }.orEmpty().reversed() }
    val shown = events.filter { e ->
        (src == null || e.source == src) &&
            (query.isBlank() || listOf(e.label, e.text, e.pkg, e.meta["ctx"].orEmpty(), AppResolver.label(app, e.pkg)).any { it.contains(query, true) })
    }

    fun share(daysToExport: List<String>) {
        val f = app.twin.exportJsonl(daysToExport)
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", f)
        activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/json")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Export Huzro log"))
    }

    ScreenColumn {
        GlassCard {
            Title("Activity log")
            Caption("${days.size} days stored · encrypted on phone")
            ChipRow { days.take(60).forEach { d -> GlassChip(d.substring(5).replace('-', '/'), d == selDay) { day = d; limit = 150 } } }
            GlassField(query, { query = it }, "Search (app, text, name)")
            ChipRow {
                GlassChip("All", src == null) { src = null }
                GlassChip("Me", src == EventSource.USER) { src = EventSource.USER }
                GlassChip("Agent", src == EventSource.AGENT) { src = EventSource.AGENT }
                GlassChip("System", src == EventSource.SYSTEM) { src = EventSource.SYSTEM }
            }
            Gap(6.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Export today", Modifier.weight(1f), enabled = selDay != null) { selDay?.let { share(listOf(it)) } }
                PillButton("Export all", Modifier.weight(1f), enabled = days.isNotEmpty()) { share(days) }
            }
            Gap(6.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Delete today", Modifier.weight(1f), enabled = selDay != null) { selDay?.let { app.twin.deleteDay(it); day = null; refresh++ } }
                PillButton("Delete all", Modifier.weight(1f), enabled = days.isNotEmpty()) { confirmAll = true }
            }
        }

        GlassCard(padding = 12.dp) {
            if (shown.isEmpty()) Caption(if (days.isEmpty()) "No logs yet. Turn on Record in the Twin tab." else "No matching events.")
            shown.take(limit).forEach { e ->
                EventRow(app, e, onShot = { id -> app.twin.loadShot(id)?.let { shot = BitmapFactory.decodeByteArray(it, 0, it.size) } }) {
                    selDay?.let { app.twin.deleteEvent(it, e.id) }; refresh++
                }
            }
            if (shown.size > limit) PillButton("Load more (${shown.size - limit})", Modifier.fillMaxWidth()) { limit += 150 }
        }

        GlassCard {
            Title("Task history")
            if (history.isEmpty()) Caption("None yet.")
            history.forEachIndexed { i, d -> androidx.compose.runtime.key(d.task.id) { Column(Modifier.appear(i, rise = 14.dp)) { Body("${if (d.ok) "✓" else "✕"} #${d.task.id} [${d.task.source}] ${d.task.goal.take(80)}", color = Mono.Ink); Caption(d.message.take(200)) } } }
        }

        GlassCard {
            Title("Call records")
            val recs = app.callRecords()
            if (recs.isEmpty()) Caption("None yet.")
            recs.forEach { r -> Caption("• ${r["path"]} ${r["number"]} → ${r["status"]}${if (r["goalAchieved"] == true) " " else ""}") }
            if (recs.isNotEmpty()) PillButton("Delete call records") { app.clearCallRecords(); refresh++ }
            Gap(10.dp)
            Title("Evidence ledger")
            app.ledger.history().takeLast(40).reversed().forEach { Caption("${it.state} ${it.actionId}${it.evidence?.let { e -> " — ${e.take(80)}" } ?: ""}") }
        }
        Spacer(Modifier.padding(bottom = 8.dp))
    }

    shot?.let { bmp ->
        Dialog(onDismissRequest = { shot = null }) {
            Box(Modifier.clip(RoundedCornerShape(26.dp)).background(Mono.Surface)) {
                GlassCard {
                    Image(bmp.asImageBitmap(), null, Modifier.fillMaxWidth().heightIn(max = 520.dp).clip(RoundedCornerShape(14.dp)), contentScale = ContentScale.Fit)
                    Gap(8.dp)
                    PillButton("Close", Modifier.fillMaxWidth()) { shot = null }
                }
            }
        }
    }
    if (confirmAll) {
        Dialog(onDismissRequest = { confirmAll = false }) {
            Box(Modifier.clip(RoundedCornerShape(26.dp)).background(Mono.Surface)) {
                GlassCard {
                    Title("Delete all logs?")
                    Body("All logs & screenshots are permanently deleted. Learned results (routines, writing style, etc.) stay.")
                    Gap(10.dp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton("Cancel", Modifier.weight(1f)) { confirmAll = false }
                        PillButton("Delete", Modifier.weight(1f), primary = true) { app.twin.deleteAll(); confirmAll = false; day = null; refresh++ }
                    }
                }
            }
        }
    }
}

@Composable
private fun EventRow(app: HuzroApp, e: ActivityEvent, onShot: (String) -> Unit, onDelete: () -> Unit) {
    val kind = when (e.kind) {
        EventKind.APP_OPEN -> "open app"; EventKind.TAP -> "tap"; EventKind.LONG_PRESS -> "long press"; EventKind.TYPE -> "type"
        EventKind.SCROLL -> "scroll"; EventKind.NOTIFICATION -> "notification"; EventKind.SCREEN -> "screen"; EventKind.TASK -> "task"
        EventKind.STEP -> "agent step"; EventKind.APPROVAL -> "approval"; EventKind.NOTE -> "note"
    }
    val who = when (e.source) { EventSource.USER -> "me"; EventSource.AGENT -> "agent"; EventSource.SYSTEM -> "system" }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Column(Modifier.width(62.dp)) {
            Text(timeFmt.format(Date(e.at)), color = Mono.Sub, fontSize = 11.sp)
            Text(who, color = if (e.source == EventSource.AGENT) Mono.Ink else Mono.Dim, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.weight(1f)) {
            Text("$kind · ${if (e.pkg.isBlank()) "-" else AppResolver.label(app, e.pkg)}", color = Mono.Ink, fontSize = 13.sp)
            if (e.label.isNotBlank()) Body(e.label.take(160))
            if (e.text.isNotBlank()) Caption(e.text.take(300))
            e.meta["ctx"]?.takeIf { it.isNotBlank() }?.let { Caption("↳ $it") }
            e.meta["shot"]?.let { id ->
                Text(tx("View screen"), color = Mono.Ink, fontSize = 12.sp, textDecoration = TextDecoration.Underline, modifier = Modifier.clickable { onShot(id) })
            }
        }
        Text("✕", color = Mono.Dim, fontSize = 14.sp, modifier = Modifier.clickable { onDelete() }.padding(start = 8.dp, top = 2.dp))
    }
}

// =====================================================================================
// MODEL AI
// =====================================================================================
@Composable
fun ModelScreen(app: HuzroApp) { ScreenColumn { ProvidersBlock(app) } }

/** AI brain (provider) management, used in the Agent tab. */
@Composable
fun ColumnScope.ProvidersBlock(app: HuzroApp) {
    var list by remember { mutableStateOf(ProviderCatalog.load(app)) }
    var adding by remember { mutableStateOf(false) }
    fun commit(l: List<ProviderConfig>) { list = l; ProviderCatalog.save(app, l) }

    run {
        GlassCard {
            Title("AI brain")
            Caption("Add several models, each with its own API key, then split their roles. Fastest setup: a small fast model (e.g. Groq llama-3.1-8b-instant, Gemini Flash) for \"Screen (fast)\", a smart model for \"Planning & analysis\", a vision model for \"Read images\". A model with no role = backup for all roles.")
        }
        GlassCard {
            var hedge by remember { mutableStateOf(app.prefs().getBoolean("model_hedge", true)) }
            Title("Speed")
            GlassToggle("Race fast models", "Each screen step is sent to 2 \"Screen (fast)\" models at once; the fastest answer wins. Faster, uses 2x quota.", hedge) {
                hedge = it; app.prefs().edit().putBoolean("model_hedge", it).apply()
            }
            PrefText(app, "model_timeout_s", "Timeout per model (seconds)", default = "60", number = true)
            PrefText(app, "llm_daily_limit", "Daily call limit per cloud model (0 = no limit)", default = "0", number = true)
            val perf = ProviderCatalog.perf
            if (perf.isNotEmpty()) {
                Gap(6.dp)
                Caption("This session\u2019s performance:")
                list.forEach { c -> perf[c.uid]?.let { p -> Caption("• ${c.name} (${c.model.take(28)}): avg ${p.avgMs} ms, ok ${p.ok}, failed ${p.fail}" + if (p.lastError.isNotBlank()) " — ${p.lastError.take(60)}" else "") } }
            }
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
                Caption("For a business, a paid API (Claude, ChatGPT or Gemini) is recommended: fast and reliable for replying to customers. Your key stays encrypted on this phone. Ollama is optional.")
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
        Spacer(Modifier.padding(bottom = 8.dp))
    }
}

/** AGENT tab (master prompt): autonomy mode, situation, device tools on/off, and the AI brain. */
@Composable
fun AgentsScreen(app: HuzroApp, tick: Int) {
    var mode by remember { mutableStateOf(app.autonomy) }
    var situation by remember { mutableStateOf(app.situation) }
    var toolTick by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick; @Suppress("UNUSED_EXPRESSION") toolTick
    ScreenColumn {
        GlassCard {
            Title("Autonomy Governor")
            Caption("Every decision passes the governor: allow, limit, or request your approval, based on risk, context, permissions and your values.")
            ChipRow {
                Autonomy.values().forEach { m ->
                    GlassChip(when (m) { Autonomy.AUTO -> "Auto"; Autonomy.SEMI_AUTO -> "Semi-auto"; Autonomy.PERMISSION -> "Permission" }, mode == m) { mode = m; app.autonomy = m }
                }
            }
            Caption(when (mode) {
                Autonomy.AUTO -> "Almost everything runs on its own; only high-risk & money actions ask you."
                Autonomy.SEMI_AUTO -> "Important actions (send, pay, delete, post) ask you — and your approvals are learned (approval rate)."
                Autonomy.PERMISSION -> "Every action asks you first."
            })
            Gap(8.dp)
            Text(tx("Situation"), color = Mono.Sub, fontSize = 13.sp)
            ChipRow { Situation.values().forEach { s -> GlassChip(s.name.lowercase(), situation == s) { situation = s; app.situation = s } } }
        }

        AutoModeCard(app, mode)

        if (!app.simpleMode()) GlassCard {
            Title("Device tools")
            Caption("Capabilities the agent can use without tapping the screen (faster & more reliable). Turn off what you don\u2019t want; some need permission/Shizuku/notification access.")
            Gap(6.dp)
            val off = DeviceTools.disabled(app)
            DeviceTools.ALL.forEach { t ->
                val blocker = DeviceTools.blocker(app, t)
                GlassToggle(t.spec.name, t.spec.description + (blocker?.let { " · $it" } ?: ""), checked = t.spec.name !in off) { on ->
                    DeviceTools.setEnabled(app, t.spec.name, on); toolTick++
                }
            }
        }
        ProvidersBlock(app)
        if (!app.simpleMode()) {
            RulesCard(app)
            SkillsRegistryCard(app)
            HealthCard()
        }
    }
}

fun placeLabel(p: Place) = when (p) { Place.CLOUD -> "Cloud API"; Place.PHONE -> "on phone"; Place.VPS -> "Digital Home" }

@Composable
private fun ProviderCard(c: ProviderConfig, onChange: (ProviderConfig) -> Unit, onPrimary: () -> Unit, onDelete: () -> Unit) {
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

// =====================================================================================
// SETTINGS
// =====================================================================================
@Composable
fun SettingsScreen(activity: Activity, app: HuzroApp, tick: Int, onNavigate: (Int) -> Unit = {}) {
    var sub by rememberSaveable { mutableIntStateOf(0) }
    // Simple mode: General + Memory only. Full mode: adds Limits & Voice.
    val tabs = (if (app.simpleMode()) listOf(tr("tabGeneral") to 0, tr("tabMemory") to 2)
        else listOf(tr("tabGeneral") to 0, tr("tabLimits") to 1, tr("tabMemory") to 2, tr("tabVoice") to 3)) +
        (if (BuildConfig.LEGACY) listOf("Legacy" to 4) else emptyList())
    if (tabs.none { it.second == sub }) sub = 0
    Column(Modifier.fillMaxSize()) {
        if (tabs.size > 1) Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            ChipRow { tabs.forEach { (label, idx) -> GlassChip(label, sub == idx) { sub = idx } } }
        }
        TabSwitch(sub, Modifier.weight(1f)) { s ->
            when (s) {
                0 -> ControlPage(activity, app, tick, onNavigate)
                1 -> LimitsTab(activity, app)
                2 -> MemoryTab(app)
                4 -> LegacyScreen(app)
                else -> VoiceTab(activity, app)
            }
        }
    }
}

@Composable
private fun ControlPage(activity: Activity, app: HuzroApp, tick: Int, onNavigate: (Int) -> Unit = {}) {
    val scope = rememberCoroutineScope()
    val tg by TelegramBot.connected.collectAsState()
    val vps by VpsLink.connected.collectAsState()
    var tgMode by remember { mutableStateOf(TelegramBot.mode()) }
    var vpsMsg by remember { mutableStateOf("") }
    var shizMsg by remember { mutableStateOf("") }
    var skillJson by remember { mutableStateOf(Skills.raw(app)) }
    var skillMsg by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    var t by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    @Suppress("UNUSED_EXPRESSION") t

    ScreenColumn {
        // The only required setup: the AI brain.
        val hasAi = ProviderCatalog.hasUsable(app)
        GlassCard(highlight = !hasAi) {
            Title(tr("aiBrain"))
            Caption(if (hasAi) tr("aiReady") else tr("aiNeeded"))
            if (!hasAi) { Gap(8.dp); PillButton(tr("aiSetup"), Modifier.fillMaxWidth(), primary = true) { onNavigate(2) } }
        }
        GlassCard {
            Title(tr("display"))
            Text(tr("language"), color = Mono.Sub, fontSize = 13.sp)
            ChipRow { I18n.LANGS.forEach { (code, name) -> GlassChip(name, I18n.lang == code) { I18n.set(activity, code) } } }
            Gap(4.dp)
            var simple by remember { mutableStateOf(app.simpleMode()) }
            GlassToggle(tr("simpleMode"), tr("simpleModeDesc"), simple) {
                simple = it; app.prefs().edit().putBoolean("simple_ui", it).apply()
            }
        }
        GlassCard {
            Title("Always on")
            GlassToggle("Always-on service", "Keeps CPU & WiFi awake, watchdog, schedules, Telegram", KeepAliveService.running) {
                if (it) KeepAliveService.start(activity) else KeepAliveService.stop(activity)
                scope.launch { delay(500); t++ }
            }
            PrefSwitch(app, "autostart", "Auto-start when the phone powers on", default = true)
            PrefSwitch(app, "keep_screen_on", "Keep screen on", "Even with no task", default = false) {
                HuzroAccessibilityService.instance?.setKeepScreenOn(it)
            }
            Caption("itel/Infinix/Tecno phones: turn off auto-cleaning in Phone Master and allow Huzro & Termux in 'Auto-start'. The lock screen should be 'Swipe'/'None' so the agent can work while the screen is off.")
        }

        GlassCard {
            Title("Huzro Digital Home")
            Caption("Your representation does not live on this phone. The phone is the interface; the Digital Home keeps identity and memory safe if the phone is lost, broken or off.")
            PrefSwitch(app, "vps_on", "Connect to Digital Home") { VpsLink.reconnect() }
            PrefText(app, "vps_url", "Digital Home address (empty = official)", placeholder = VpsLink.DEFAULT_HOME)
            PrefText(app, "vps_token", "Digital Home token", secret = true)
            PrefSwitch(app, "vps_sync_logs", "Send activity log to Digital Home", "For dashboard & backup")
            PrefSwitch(app, "vps_kb", "Use CS knowledge base from Digital Home", "Product/price answers when replying to customers")
            PrefSwitch(app, "mem_ai", "Preserve memory in Digital Home", "Every 6 hours and on connect, so memory survives a reinstall, a lost phone or a new phone")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Test", Modifier.weight(1f)) { scope.launch { vpsMsg = VpsLink.ping(app) } }
                PillButton("Reconnect", Modifier.weight(1f)) { VpsLink.reconnect(); scope.launch { delay(3000); t++ } }
            }
            PillButton("Preserve memory now", Modifier.fillMaxWidth()) {
                scope.launch { vpsMsg = VpsLink.pushMemory(app, app.memory.export()) }
            }
            Caption((if (vps) "Connected" else "Not connected") + if (vpsMsg.isNotBlank()) " · $vpsMsg" else "")
            Caption("AI brain in the Digital Home: add \"Huzro Digital Home\" in Agents → AI brain. If the Digital Home drops, the phone continues in local mode.")
        }

        if (!app.simpleMode()) {
        GlassCard {
            Title("Telegram")
            PrefText(app, "tg_token", "Bot token (from @BotFather)", secret = true)
            PrefText(app, "tg_chat", "Owner chat ID (filled in after pairing)")
            if (app.prefs().getString("tg_chat", "").isNullOrBlank())
                Caption("To link your Telegram, send this to your bot: /start " + TelegramPairing.code(app))
            Text(tx("Run the bot on:"), color = Mono.Sub, fontSize = 13.sp)
            ChipRow {
                listOf("PHONE" to "Phone", "VPS" to "Digital Home", "HYBRID" to "Hybrid").forEach { (k, l) ->
                    GlassChip(l, tgMode == k) { tgMode = k; app.prefs().edit().putString("tg_mode", k).apply(); TelegramBot.restart(app) }
                }
            }
            Caption(when (tgMode) {
                "VPS" -> "The bot runs in your Digital Home. The phone receives commands & sends reports through it."
                "HYBRID" -> "Digital Home first; if it drops, the phone takes over the bot automatically."
                else -> "The bot runs directly from the phone (no server)."
            })
            Gap(6.dp)
            PillButton("Save & connect", Modifier.fillMaxWidth(), primary = true) {
                if (!KeepAliveService.running) KeepAliveService.start(activity)
                TelegramBot.restart(app); scope.launch { delay(3000); t++ }
            }
            Caption(if (tg) "Connected" else "Not connected")
        }


        GlassCard {
            Title("Shizuku / wireless ADB")
            Body(ShizukuBridge.status(activity), color = Mono.Ink)
            Caption("Shizuku gives ADB-level access without a PC. Pair via the \"Wireless debugging\" notification (no split screen needed). Used for keep-alive accessibility and the backup executor.")
            Gap(6.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Install Shizuku", Modifier.weight(1f)) {
                    runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${ShizukuBridge.PKG}"))) }
                        .onFailure { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${ShizukuBridge.PKG}"))) }
                }
                PillButton("Request access", Modifier.weight(1f), enabled = ShizukuBridge.running()) { ShizukuBridge.request(); scope.launch { delay(1500); t++ } }
            }
            Gap(6.dp)
            PillButton(if (A11yGuard.canWrite(activity)) "Keep-alive installed" else "Install keep-alive accessibility", Modifier.fillMaxWidth(),
                primary = !A11yGuard.canWrite(activity), enabled = ShizukuBridge.granted() && !A11yGuard.canWrite(activity)) {
                scope.launch { shizMsg = if (ShizukuBridge.grantSelfSecureSettings(activity)) "Success. Accessibility will auto-restart if it turns off." else "Failed — check Shizuku is running & allowed."; t++ }
            }
            if (shizMsg.isNotBlank()) Caption(shizMsg)
            Caption("No Shizuku? From a PC: ${A11yGuard.grantCommand(activity).let { "adb shell $it" }}")
        }

        GlassCard {
            Title("Skill (RPA)")
            Caption("Deterministic automation without AI (open app, link, tap, type, HTTP API) + an \"agent\" step for parts that need thinking.")
            Skills.all(app).forEach { s ->
                var input by remember(s.optString("name")) { mutableStateOf("") }
                Gap(8.dp)
                Text(s.optString("name"), color = Mono.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Caption(s.optString("description"))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassField(input, { input = it }, "Input (optional)", modifier = Modifier.weight(1f))
                    PillButton("Run") { TaskQueue.submit("skill:${s.optString("name")}|$input", "app", fastPath = false); skillMsg = "Skill queued" }
                }
            }
            Gap(8.dp)
            PillButton(if (editing) "Close editor" else "Edit skills.json", Modifier.fillMaxWidth()) { editing = !editing }
            if (editing) {
                GlassField(skillJson, { skillJson = it }, "skills.json", singleLine = false, minLines = 10)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PillButton("Save", Modifier.weight(1f), primary = true) {
                        skillMsg = runCatching { Skills.save(app, skillJson); "Saved" }.getOrElse { "Bad format: ${it.message}" }; t++
                    }
                    PillButton("Default example", Modifier.weight(1f)) { skillJson = Skills.DEFAULT }
                }
            }
            if (skillMsg.isNotBlank()) Caption(skillMsg)
        }
        ProductCard(activity, app)
        } // !simpleMode
        Spacer(Modifier.padding(bottom = 8.dp))
    }
}

/** Backup and restore, app updates, crash reports. */
@Composable
private fun ProductCard(activity: Activity, app: HuzroApp) {
    val scope = rememberCoroutineScope()
    var pass by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var upd by remember { mutableStateOf<Updater.Info?>(null) }
    var crashes by remember { mutableStateOf(CrashLog.all(activity)) }
    val saveDoc = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) msg = runCatching { Backup.write(app, uri, pass) }.getOrElse { "Failed: ${it.message}" }
    }
    val openDoc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            msg = runCatching { Backup.restore(app, uri, pass) }.getOrElse { "Failed: ${it.message}" }
            if (msg.startsWith("Restored")) scope.launch { delay(1500); Backup.restartApp(activity) }
        }
    }
    GlassCard {
        Title("Backup & restore")
        Caption("Save all data (memory, settings & API keys, fast lane, goals, timeline, skills, journal) to one file, then restore on this phone or a new one.")
        GlassField(pass, { pass = it }, "Backup password (recommended)", secret = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton("Create backup", Modifier.weight(1f), primary = true) { saveDoc.launch("huzro-backup.nbak") }
            PillButton("Restore", Modifier.weight(1f)) { openDoc.launch(arrayOf("*/*")) }
        }
    }
    GlassCard {
        Title("App updates")
        Caption("Installed version: ${runCatching { activity.packageManager.getPackageInfo(activity.packageName, 0).versionName }.getOrDefault("?")}. Enter your own update manifest URL (JSON with versionCode, versionName, APK url).")
        PrefText(app, "update_url", "Update manifest URL", placeholder = "https://api.huzro.com/update.json")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton("Check for updates", Modifier.weight(1f)) {
                msg = "Checking…"
                scope.launch { msg = runCatching { Updater.check(app).also { upd = it }?.let { "Version ${it.name} available. ${it.notes.take(200)}" } ?: "Already up to date (or URL empty)." }.getOrElse { "Failed: ${it.message}" } }
            }
            upd?.let { u -> PillButton("Install ${u.name}", Modifier.weight(1f), primary = true) {
                if (!activity.packageManager.canRequestPackageInstalls()) {
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
                    msg = "Allow 'Install unknown apps' for Huzro, then tap Install again."
                } else scope.launch { msg = runCatching { Updater.downloadAndInstall(app, u) { p -> msg = p } }.getOrElse { "Failed: ${it.message}" } }
            } }
        }
    }
    GlassCard {
        Title("Crash reports")
        if (crashes.isEmpty()) Caption("No crashes recorded.")
        else {
            Caption("${crashes.size} crashes recorded (also sent to Telegram when the app reopens).")
            crashes.take(3).forEach { f -> Gap(4.dp); Caption(f.readText().lines().take(4).joinToString("\n").take(300)) }
            Gap(6.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Share", Modifier.weight(1f)) {
                    val txt = crashes.take(3).joinToString("\n\n---\n\n") { it.readText().take(6000) }
                    activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, txt), "Send crash report"))
                }
                PillButton("Delete", Modifier.weight(1f)) { CrashLog.clear(activity); crashes = emptyList() }
            }
        }
    }
    if (msg.isNotBlank()) GlassCard { Body(msg, color = Mono.Ink) }
    AboutHuzroCard()
}

// =====================================================================================
// GLOBAL DIALOG: approvals and questions
// =====================================================================================
@Composable
fun GlobalDialogs() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val ap by ApprovalCenter.pending.collectAsState()
    val q by UserAsk.pending.collectAsState()
    ap?.let { p ->
        var left by remember(p.id) { mutableLongStateOf(ApprovalCenter.TIMEOUT_MS / 1000) }
        LaunchedEffect(p.id) {
            while (true) { left = ((p.createdAt + ApprovalCenter.TIMEOUT_MS - System.currentTimeMillis()) / 1000).coerceAtLeast(0); delay(1000) }
        }
        Dialog(onDismissRequest = {}) {
            Box(Modifier.clip(RoundedCornerShape(26.dp)).background(Mono.Surface)) {
                GlassCard(highlight = true) {
                    Title("Needs approval")
                    Gap(6.dp)
                    val d = p.detail
                    Caption("WHAT"); Body(d.what, color = Mono.Ink)
                    if (d.why.isNotBlank()) { Gap(4.dp); Caption("WHY"); Body(d.why) }
                    if (d.data.isNotBlank()) { Gap(4.dp); Caption("DATA"); Body(d.data) }
                    Gap(4.dp); Caption("CONSEQUENCE"); Body(d.consequences, color = Mono.Ink)
                    Gap(4.dp); Caption("Risk: ${d.risk.name}" + (d.critical?.let { " — ${it.label} (never auto-approved)" } ?: ""))
                    Gap(6.dp)
                    Caption("$left s left. " + p.timeoutLine())
                    Gap(10.dp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PillButton("Reject", Modifier.weight(1f)) { ApprovalCenter.resolve(false) }
                        PillButton("Approve", Modifier.weight(1f), primary = true) {
                            val act = ctx as? Activity
                            if (ApprovalCenter.needsBiometric(p.step) && act != null) BioGate.confirm(act, p.title) { ok -> if (ok) ApprovalCenter.resolve(true, verified = true) }
                            else ApprovalCenter.resolve(true)
                        }
                    }
                    if (ApprovalCenter.needsBiometric(p.step)) Caption("Money action: fingerprint / PIN required")
                }
            }
        }
    }
    if (ap == null) q?.let { question ->
        var ans by remember(question.id) { mutableStateOf("") }
        Dialog(onDismissRequest = {}) {
            Box(Modifier.clip(RoundedCornerShape(26.dp)).background(Mono.Surface)) {
                GlassCard(highlight = true) {
                    Title("Huzro asks")
                    Gap(6.dp)
                    Body(question.text, color = Mono.Ink)
                    GlassField(ans, { ans = it }, "Your answer", singleLine = false, minLines = 2)
                    Gap(6.dp)
                    PillButton("Send", Modifier.fillMaxWidth(), primary = true, enabled = ans.isNotBlank()) { UserAsk.answer(ans) }
                }
            }
        }
    }
}

@Suppress("unused")
private fun hasPerm(activity: Activity, p: String) = activity.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED


/** Contextual greeting by local time and profile name. */
fun greeting(app: HuzroApp): String {
    val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
    val name = app.prefs().getString("owner_name", "").orEmpty().trim().substringBefore(' ')
    val g = when (I18n.lang) {
        "id" -> when (h) { in 4..10 -> "Selamat pagi"; in 11..14 -> "Selamat siang"; in 15..17 -> "Selamat sore"; else -> "Selamat malam" }
        else -> when (h) { in 4..11 -> "Good morning"; in 12..17 -> "Good afternoon"; else -> "Good evening" }
    }
    return if (name.isNotBlank()) "$g, $name" else g
}
