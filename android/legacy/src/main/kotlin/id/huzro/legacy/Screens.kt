package id.huzro.legacy

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.huzro.core.*
import id.huzro.shared.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun hm(t: Long) = SimpleDateFormat("dd/MM/yy HH:mm", Locale.getDefault()).format(Date(t))

private fun copy(ctx: Context, text: String) {
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Huzro Legacy", text))
}

private fun fileName(ctx: Context, uri: Uri): String =
    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    } ?: "import.txt"

private val KIND_LABELS = listOf(
    RecordKind.MEMORY to "Memory", RecordKind.PREFERENCE to "Something I like or dislike", RecordKind.VALUE to "What I believe",
    RecordKind.DECISION to "A decision and why", RecordKind.RELATIONSHIP to "Someone in my life", RecordKind.BOUNDARY to "Never do this for me",
    RecordKind.PROFILE to "About me",
)

private fun kindLabel(k: RecordKind) = KIND_LABELS.firstOrNull { it.first == k }?.second ?: when (k) {
    RecordKind.UTTERANCE -> "My message"
    else -> k.name.lowercase()
}

// =====================================================================================
// HOME
// =====================================================================================
@Composable
fun HomeScreen(tick: Int, onNavigate: (Int) -> Unit) {
    @Suppress("UNUSED_EXPRESSION") tick
    val v = LegacyStore.vault
    val all = v.all()
    val words = all.count { it.kind == RecordKind.UTTERANCE }
    val written = all.count { it.kind != RecordKind.UTTERANCE }
    val snap = LegacyStore.snapshots.latest()
    val ctx = LocalContext.current
    ScreenColumn {
        GlassCard(highlight = true) {
            Title(tx("Hi") + ", " + LegacyStore.ownerName)
            Caption("Your memories stay encrypted on this phone. You decide what goes in, and you can delete anything.")
        }
        val tip = when {
            all.isEmpty() -> "Start by writing one memory, or import a chat you exported from WhatsApp."
            words < 20 -> "Import a chat export so your digital self learns how you write."
            snap == null -> "When you have a few memories, capture a snapshot in the Legacy tab."
            !ProviderCatalog.hasUsable(ctx) -> "Add an AI brain in Settings to talk with your digital self."
            else -> "Ask your digital self something in the Talk tab."
        }
        GuideTip(tx(tip))
        GlassCard {
            Title("Your vault")
            Body("${tx("Memories you wrote")}: $written", color = Mono.Ink)
            Body("${tx("Your messages")}: $words", color = Mono.Ink)
            Body("${tx("People")}: ${v.people().size}", color = Mono.Ink)
            Caption(snap?.let { tx("Latest snapshot") + ": v${it.version} · ${hm(it.createdAt)}" } ?: tx("No snapshot yet."))
            Gap(8.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Add memory", Modifier.weight(1f), primary = true) { onNavigate(1) }
                PillButton("Talk", Modifier.weight(1f)) { onNavigate(2) }
            }
        }
        GlassCard {
            Title("What Huzro Legacy does not do")
            Caption("It does not read your screen, your notifications or other apps, and it never acts for you. It only keeps what you give it.")
        }
    }
}

// =====================================================================================
// MEMORIES
// =====================================================================================
@Composable
fun MemoriesScreen(tick: Int, changed: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var ver by remember { mutableIntStateOf(0) }
    @Suppress("UNUSED_EXPRESSION") tick
    @Suppress("UNUSED_EXPRESSION") ver
    var kind by remember { mutableStateOf(RecordKind.MEMORY) }
    var text by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var format by remember { mutableStateOf("whatsapp") }
    var busy by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true; msg = tx("Reading the file…")
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val name = fileName(ctx, uri)
                    val body = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
                    LegacyStore.importChat(body, name, format)
                }
            }
            result.onSuccess { r ->
                msg = "${tx("Imported")}: ${r.ownerMessages} ${tx("of your messages")}, ${r.people} ${tx("people")}, ${r.preferences} ${tx("likes or dislikes to check")}." +
                    if (r.duplicates > 0) " ${r.duplicates} ${tx("duplicates skipped")}." else ""
                ver++; changed()
            }.onFailure { msg = tx(it.message ?: "Import failed") }
            busy = false
        }
    }

    ScreenColumn {
        GlassCard(highlight = true) {
            Title("Write a memory")
            Caption("In your own words. What you write here is kept as your own word.")
            Gap(6.dp)
            ChipRow { KIND_LABELS.forEach { (k, label) -> GlassChip(label, kind == k) { kind = k } } }
            GlassField(text, { text = it }, "What do you want to keep?", singleLine = false, minLines = 3)
            PillButton("Save", Modifier.fillMaxWidth(), primary = true, enabled = text.isNotBlank()) {
                runCatching { LegacyStore.write(kind, text) }
                    .onSuccess { text = ""; msg = tx("Saved."); ver++; changed() }
                    .onFailure { msg = it.message ?: "" }
            }
        }
        GlassCard {
            Title("Import a chat")
            Caption("Export a chat from WhatsApp (Export chat, without media), Telegram (JSON) or Discord, then choose the file. Only your own messages are kept as your words; the other person's messages are only used to know who you talked with.")
            Gap(6.dp)
            ChipRow {
                listOf("whatsapp" to "WhatsApp", "telegram" to "Telegram", "discord" to "Discord", "plain" to "Plain text").forEach { (f, label) ->
                    GlassChip(label, format == f) { format = f }
                }
            }
            Caption(tx("Your name in chats") + ": " + LegacyStore.chatNames.ifEmpty { setOf(LegacyStore.ownerName) }.joinToString(", "))
            PillButton("Choose file", Modifier.fillMaxWidth(), enabled = !busy) { picker.launch(arrayOf("text/*", "application/json", "application/octet-stream")) }
        }
        if (msg.isNotBlank()) GlassCard { Caption(msg) }

        val recs = LegacyStore.vault.all().filter { it.kind != RecordKind.UTTERANCE }.sortedByDescending { it.ingestedAt }.take(40)
        GlassCard {
            Title("Your memories")
            if (recs.isEmpty()) Caption("Nothing here yet.")
            recs.forEach { r -> RecordRow(r) { ver++; changed() } }
        }
    }
}

@Composable
private fun RecordRow(r: IdentityRecord, changed: () -> Unit) {
    var confirmDelete by remember(r.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(r.text, color = Mono.Ink, fontSize = 15.sp)
        Caption("${tx(kindLabel(r.kind))} · ${tx(if (r.confirmedByOwner) "your own word" else r.evidence.label)} · ${hm(r.at)}")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!r.confirmedByOwner && r.evidence != Evidence.RECORDED)
                PillButton("This is right", Modifier.weight(1f)) { runCatching { LegacyStore.confirm(r.id) }; changed() }
            if (!confirmDelete) PillButton("Delete", Modifier.weight(1f)) { confirmDelete = true }
            else PillButton("Delete for good", Modifier.weight(1f), primary = true) { runCatching { LegacyStore.delete(r.id) }; changed() }
        }
    }
}

// =====================================================================================
// TALK
// =====================================================================================
@Composable
fun TalkScreen(onNavigate: (Int) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val turns = remember { mutableStateListOf<Pair<String, String>>() }
    var q by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf("") }
    val ready = ProviderCatalog.hasUsable(ctx)
    ScreenColumn {
        GlassCard(highlight = true) {
            Title("Talk with your digital self")
            Caption("It answers only from what you kept, in your way of writing, and always says it is a representation, not you.")
        }
        if (!ready) {
            GuideTip(tx("Add an AI brain first (Settings). Your key stays encrypted on this phone."), mood = GuideMood.THINKING)
            PillButton("Open Settings", Modifier.fillMaxWidth(), primary = true) { onNavigate(4) }
            return@ScreenColumn
        }
        turns.forEach { (question, answer) ->
            GlassCard(corner = 18.dp, padding = 14.dp) {
                Text(question, color = Mono.Accent, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Gap(6.dp)
                Text(answer, color = Mono.Ink, fontSize = 15.sp, lineHeight = 21.sp)
            }
        }
        GlassCard {
            GlassField(q, { q = it }, "Ask something", singleLine = false)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(if (busy) "Thinking…" else "Send", Modifier.weight(1f), primary = true, enabled = !busy && q.isNotBlank()) {
                    val question = q.trim(); busy = true; err = ""
                    scope.launch {
                        runCatching { LegacyStore.ask(question, turns.toList()) }
                            .onSuccess { turns += question to it; q = "" }
                            .onFailure { err = tx("The AI brain did not answer") + ": " + (it.message ?: "") }
                        busy = false
                    }
                }
                if (turns.isNotEmpty()) PillButton("New talk", Modifier.weight(1f)) { turns.clear() }
            }
            if (err.isNotBlank()) Caption(err)
        }
    }
}

// =====================================================================================
// LEGACY (snapshots, authenticity, guardians, activation)
// =====================================================================================
@Composable
fun LegacyScreen() {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var msg by remember { mutableStateOf("") }
    @Suppress("UNUSED_EXPRESSION") tick
    val vault = LegacyStore.snapshots
    val gate = LegacyStore.gate
    val plan = LegacyStore.plan
    val snaps = vault.snapshots()
    val check = vault.check()

    ScreenColumn {
        GlassCard(highlight = true) {
            Title("Huzro Legacy")
            Caption("Preserve your digital identity from your own data, with authenticity you (and later your family) can verify. A representation is always openly a representation, never a disguise of the living person.")
        }

        GlassCard {
            Title("Identity snapshot")
            Caption("A versioned snapshot of who you are: profile, writing style, memories, preferences. Built only from your own records. Passwords, codes, numbers, addresses, health, money and other people's private matters are left out.")
            Gap(6.dp)
            if (snaps.isEmpty()) Body("No snapshot yet.")
            else {
                val s = snaps.last()
                Body("Snapshot v${s.version} · ${hm(s.createdAt)}", color = Mono.Ink)
                Caption(tx("Sources") + ": ${s.sources.joinToString(", ")}")
                Caption(tx("Authenticity") + ": " + if (check.ok) tx("signed and verified") + " ✓" else tx("FAILED") + " ✗ (${check.reason})")
            }
            Gap(8.dp)
            PillButton("Capture snapshot now", Modifier.fillMaxWidth(), primary = true) {
                runCatching { LegacyStore.capture() }.onSuccess { msg = tx("Captured") + " v${it.version}."; tick++ }.onFailure { msg = it.message ?: "" }
            }
            if (msg.isNotBlank()) { Gap(4.dp); Caption(msg) }
        }

        GlassCard {
            Title("Authenticity")
            Caption("Every snapshot is bound to a record signed with a key that never leaves this phone. Give your guardians this fingerprint: with it they can check that a representation was built from your data, and spot a fake.")
            Gap(6.dp)
            Body(tx("Your key") + ": ${Signatures.fingerprint(LegacyStore.ownerSigner.publicKey)}", color = Mono.Ink)
            vault.representation()?.let { r -> Caption(r.authenticityLine()) }
            Gap(6.dp)
            PillButton("Copy my public key", Modifier.fillMaxWidth()) { copy(ctx, LegacyStore.ownerSigner.publicKey); msg = tx("Public key copied.") }
        }

        GlassCard {
            Title("Transparency")
            Caption("Your digital self always opens with this, and can never claim to be the living person:")
            Gap(6.dp)
            Body(LegacyStore.disclosure(), color = Mono.Ink)
        }

        GuardiansCard(plan) { tick++ }

        GlassCard {
            Title("Activation")
            Caption("A representation is NEVER activated because you go inactive. Your guardians must report your death, submit evidence and approve with their own keys; then a waiting period runs, during which you are notified and can cancel everything.")
            Gap(6.dp)
            Body(tx("State") + ": ${tx(gate.state.label)}", color = Mono.Ink)
            if (plan == null) { Caption("Name your guardians above to enable activation."); return@GlassCard }
            if (gate.approvals.isNotEmpty()) Caption(tx("Approved by") + ": ${gate.approvals.joinToString(", ")} (${gate.approvals.size} / ${plan.threshold})")
            Gap(8.dp)
            var who by remember { mutableStateOf("") }
            var sig by remember { mutableStateOf("") }
            var evidence by remember { mutableStateOf("") }
            val action = when (gate.state) {
                ActivationState.ALIVE, ActivationState.SUSPENDED -> "report"
                ActivationState.DEATH_PENDING -> "documents:" + if (evidence.isBlank()) "" else "sha256:" + sha256(evidence.trim())
                ActivationState.VERIFYING -> "authorize:${gate.evidenceHash}"
                ActivationState.DISPUTED -> "resolve"
                else -> ""
            }
            if (action.isNotEmpty()) {
                if (gate.state == ActivationState.DEATH_PENDING) GlassField(evidence, { evidence = it }, "Evidence of death (e.g. certificate number and issuer)")
                Caption("A guardian signs this text in their own Huzro Legacy app (Legacy, Sign as guardian):")
                Body(gate.challenge(action), color = Mono.Ink)
                PillButton("Copy text to sign", Modifier.fillMaxWidth()) { copy(ctx, gate.challenge(action)); msg = tx("Copied.") }
                GlassField(who, { who = it }, "Guardian name")
                GlassField(sig, { sig = it }, "Guardian's signature", singleLine = false)
                PillButton("Submit", Modifier.fillMaxWidth(), enabled = who.isNotBlank() && sig.isNotBlank()) {
                    runCatching {
                        when (gate.state) {
                            ActivationState.ALIVE, ActivationState.SUSPENDED -> gate.reportDeath(who.trim(), sig.trim())
                            ActivationState.DEATH_PENDING -> gate.submitDocuments(who.trim(), "sha256:" + sha256(evidence.trim()), sig.trim())
                            ActivationState.VERIFYING -> gate.authorize(who.trim(), sig.trim())
                            ActivationState.DISPUTED -> gate.resolveDispute(who.trim(), sig.trim())
                            else -> Unit
                        }
                    }.onSuccess { sig = ""; tick++ }.onFailure { msg = it.message ?: "" }
                }
            }
            if (gate.state == ActivationState.DEATH_PENDING || gate.state == ActivationState.VERIFYING || gate.state == ActivationState.AUTHORIZED)
                PillButton("I am alive, cancel everything", Modifier.fillMaxWidth(), primary = true) { LegacyStore.signOfLife(); tick++ }
            if (gate.state == ActivationState.AUTHORIZED) PillButton("Activate successor", Modifier.fillMaxWidth(), primary = true) {
                val s = vault.latest(); val r = vault.latestRecord()
                if (s == null || r == null) msg = tx("No snapshot to activate.")
                else runCatching { gate.activate(r, s) }.onSuccess { tick++ }.onFailure { msg = it.message ?: "" }
            }
            if (gate.state != ActivationState.ALIVE && gate.state != ActivationState.ACTIVE && gate.state != ActivationState.DISPUTED)
                PillButton("Raise a dispute (put on hold)", Modifier.fillMaxWidth()) { gate.dispute("phone user", "raised in app"); tick++ }
            if (gate.log.isNotEmpty()) { Gap(8.dp); Caption(tx("History") + ":"); gate.log.takeLast(6).forEach { Caption("• ${hm(it.first)} ${it.second}") } }
        }

        GlassCard {
            Title("Sign as guardian")
            Caption("If someone named you their guardian, give them your guardian key once. Later, paste here the text their app shows, and send back the signature.")
            Gap(6.dp)
            Body(tx("Guardian key") + ": ${Signatures.fingerprint(LegacyStore.guardianSigner.publicKey)}", color = Mono.Ink)
            PillButton("Copy my guardian key", Modifier.fillMaxWidth()) { copy(ctx, LegacyStore.guardianSigner.publicKey); msg = tx("Guardian key copied.") }
            var text by remember { mutableStateOf("") }
            var out by remember { mutableStateOf("") }
            GlassField(text, { text = it; out = "" }, "Text to sign", singleLine = false)
            PillButton("Sign", Modifier.fillMaxWidth(), enabled = text.isNotBlank()) { out = LegacyStore.guardianSigner.sign(text.trim().toByteArray()) }
            if (out.isNotBlank()) { Caption(out); PillButton("Copy signature", Modifier.fillMaxWidth()) { copy(ctx, out); msg = tx("Signature copied.") } }
        }
    }
}

/** Guardians: people (each with their own key) who must agree before activation; at least two, chosen while alive. */
@Composable
private fun GuardiansCard(plan: LegacyPlan?, changed: () -> Unit) {
    GlassCard {
        Title("Guardians")
        Caption("At least two people you trust. Each installs Huzro Legacy, copies their guardian key and sends it to you. Activation needs the number of guardians you choose; you cannot be a guardian yourself.")
        Gap(6.dp)
        plan?.let { p ->
            p.guardians.forEach { Body("${it.name} · ${Signatures.fingerprint(it.publicKey)}", color = Mono.Ink) }
            Caption("${p.threshold} / ${p.guardians.size} · ${tx("waiting period")} ${p.waitMs / 86_400_000L} ${tx("days")}")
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
                LegacyPlan(gs, k.trim().toInt(), LegacyStore.ownerSigner.publicKey, days.trim().toLong().coerceAtLeast(1) * 86_400_000L)
            }.onSuccess { LegacyStore.plan = it; err = tx("Saved."); changed() }.onFailure { err = tx(it.message ?: "Invalid") }
        }
        if (err.isNotBlank()) Caption(err)
    }
}

// =====================================================================================
// SETTINGS
// =====================================================================================
@Composable
fun SettingsScreen(changed: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(LegacyStore.ownerName) }
    var chatNames by remember { mutableStateOf(LegacyStore.chatNames.joinToString(", ")) }
    var pass by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    var confirmErase by remember { mutableStateOf(false) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val pw = pass.toCharArray()
        scope.launch {
            msg = withContext(Dispatchers.IO) {
                runCatching {
                    val data = LegacyStore.backup(pw)
                    ctx.contentResolver.openOutputStream(uri)!!.use { it.write(data.toByteArray()) }
                }.fold({ tx("Backup saved. Keep the password: without it the backup cannot be opened.") }, { tx("Backup failed") + ": ${it.message}" })
            }
            pw.fill(' ')
        }
    }
    val opener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val pw = pass.toCharArray()
        scope.launch {
            msg = withContext(Dispatchers.IO) {
                runCatching {
                    val text = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
                    LegacyStore.restore(text, pw)
                }.fold({ n -> tx("Restored") + ": $n" }, { tx(it.message ?: "Restore failed") })
            }
            pw.fill(' ')
            name = LegacyStore.ownerName; chatNames = LegacyStore.chatNames.joinToString(", "); changed()
        }
    }

    ScreenColumn {
        GlassCard {
            Title("You")
            GlassField(name, { name = it }, "Your name")
            GlassField(chatNames, { chatNames = it }, "Your name(s) in chat exports, separated by commas")
            PillButton("Save", Modifier.fillMaxWidth()) {
                if (name.isNotBlank()) LegacyStore.ownerName = name
                LegacyStore.chatNames = chatNames.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                msg = tx("Saved."); changed()
            }
        }
        GlassCard {
            Title("Language")
            ChipRow { I18n.LANGS.forEach { (code, label) -> GlassChip(label, I18n.lang == code) { I18n.set(ctx, code) } } }
        }
        AiBrainCards(ctx, tx("Your digital self needs an AI brain to talk. Choose any provider and enter your own API key; it is stored encrypted on this phone. Only your question and the few memories that match it are sent."))
        GlassCard {
            Title("Backup")
            Caption("Your memories in one file, locked with a password you choose. Use it to move to a new phone. Snapshot keys stay bound to this phone.")
            GlassField(pass, { pass = it }, "Backup password (at least 8 characters)", secret = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton("Save backup", Modifier.weight(1f), enabled = pass.length >= 8) { saver.launch("huzro-legacy-backup.hzl") }
                PillButton("Restore", Modifier.weight(1f), enabled = pass.length >= 8) { opener.launch(arrayOf("*/*")) }
            }
        }
        if (msg.isNotBlank()) GlassCard { Caption(msg) }
        GlassCard {
            Title("Erase memories")
            Caption("Deletes every memory and imported message from this phone. Snapshots stay so guardians can still check them.")
            if (!confirmErase) PillButton("Erase memories", Modifier.fillMaxWidth()) { confirmErase = true }
            else PillButton("Yes, erase everything", Modifier.fillMaxWidth(), primary = true) {
                LegacyStore.eraseMemories(); confirmErase = false; msg = tx("Erased."); changed()
            }
        }
        GlassCard {
            Title("About")
            Caption("Huzro Legacy ${BuildConfig.VERSION_NAME} is open source under the GNU AGPL-3.0. Source code: github.com/inrswnn/Huzro")
        }
    }
}
