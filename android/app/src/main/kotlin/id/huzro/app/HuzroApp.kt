package id.huzro.app

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.os.BatteryManager
import id.huzro.core.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

data class AgentState(val phase: String = "IDLE", val detail: String = "")

/** Simple object graph (no DI framework). */
class HuzroApp : Application() {
    val ledger = EvidenceLedger()
    val control = RunControl()
    val bus = InterruptionBus()
    val checkpoints = CheckpointStore()
    val memory = MemoryEngine()
    val recorder by lazy { LearningRecorder(memory) }
    val voiceProfiles = VoiceProfileStore(deleteSample = { runCatching { File(it).delete() } })
    val agentState = MutableStateFlow(AgentState())
    /** Approval rate per action kind (digital twin). */
    val approvals = ApprovalLearner()
    /** Encrypted activity log. */
    val twin by lazy { TwinStore(this) }

    override fun onCreate() {
        val t0 = android.os.SystemClock.uptimeMillis()
        super.onCreate()
        instance = this
        if (BuildConfig.DEBUG) {
            // Debug builds log any disk or network work on the main thread, the usual cause of stutter.
            android.os.StrictMode.setThreadPolicy(android.os.StrictMode.ThreadPolicy.Builder().detectDiskReads().detectDiskWrites().detectNetwork().penaltyLog().build())
        }
        CrashLog.install(this)
        // Memory can hold tens of thousands of items: loaded and attached on a background thread so the app does not freeze on launch.
        memWriter.execute {
            runCatching {
                val f = File(filesDir, "memory.json")
                memory.load(if (f.exists()) f.readText() else prefs().getString("memory_json", "[]")!!)
            }.onFailure { AppLog.e("Failed to load memory", it) }
            runCatching { memory.loadTombstones(prefs().getStringSet("memory_tomb", emptySet())!!) }
            installSeedMemory()
            memoryReady.value = true
        }
        runCatching { approvals.load(prefs().getString("approval_learner", "{}")!!) }
        loadProfiles(); loadLedger(); registerSystemEvents()
        Notify.ensureChannels(this)
        TwinRecorder.reload(this)
        Engines.install(this)
        Senses.install(this)
        LegacyManager.init(this)
        TaskQueue.start()
        TelegramBot.install(this)
        runCatching { CrashLog.reportPending(this) }
        VpsLink.install(this)
        if (prefs().getBoolean("service_wanted", true)) runCatching { KeepAliveService.start(this) }
        AppLog.i("App start took ${android.os.SystemClock.uptimeMillis() - t0} ms")
    }

    fun saveApprovals() { prefs().edit().putString("approval_learner", approvals.export()).apply() }

    fun autoApproveSettings(): AutoApproveSettings {
        val p = prefs()
        return AutoApproveSettings(
            enabled = p.getBoolean("auto_approve", true),
            minSamples = p.getString("auto_min_samples", "10")?.toIntOrNull()?.coerceIn(3, 1000) ?: 10,
            threshold = (p.getString("auto_threshold", "90")?.toIntOrNull()?.coerceIn(50, 100) ?: 90) / 100.0,
            // Money is never auto-approved unless the owner sets a limit (safe default for launch).
            maxFinancial = p.getString("auto_max_rp", "0")?.filter { it.isDigit() }?.toLongOrNull() ?: 0,
            dailyFinancial = p.getString("auto_daily_rp", "2000000")?.filter { it.isDigit() }?.toLongOrNull() ?: 2_000_000,
            allowNewCounterparty = p.getBoolean("auto_new_cp", false),
        )
    }

    fun prefs() = getSharedPreferences("nuckelavee", Context.MODE_PRIVATE)

    var autonomy: Autonomy
        get() = runCatching { Autonomy.valueOf(prefs().getString("autonomy", "SEMI_AUTO")!!) }.getOrDefault(Autonomy.SEMI_AUTO)
        set(v) { prefs().edit().putString("autonomy", v.name).apply() }

    var situation: Situation
        get() = runCatching { Situation.valueOf(prefs().getString("situation", "NORMAL")!!) }.getOrDefault(Situation.NORMAL)
        set(v) { prefs().edit().putString("situation", v.name).apply() }

    /** Packages automation must never touch (e.g. banking apps). Comma-separated. */
    fun blockedPackages(): Set<String> =
        prefs().getString("blocked_packages", "").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    // ---------- call configuration ----------
    private fun yaml() = runCatching { assets.open("call-config.yaml").bufferedReader().use { it.readText() } }.getOrNull()

    fun callPolicy(): CallPolicy {
        val cfg = runCatching { yaml()?.let { CallConfigLoader.parse(it) } }.getOrNull() ?: CallConfig()
        val pref = prefs().getString("owner_name", null)?.trim().orEmpty()
        val owner = when {
            pref.isNotEmpty() -> pref
            cfg.ownerName != "NAMA_KAMU" -> cfg.ownerName
            else -> "the owner of this phone"
        }
        return CallPolicy(cfg.copy(ownerName = owner))
    }

    fun bridgeConfig(): BridgeConfig {
        val cfg = runCatching { yaml()?.let { BridgeConfigLoader.parse(it) } }.getOrNull() ?: BridgeConfig()
        return cfg.copy(enabled = prefs().getBoolean("bridge_enabled", false), port = prefs().getInt("bridge_port", cfg.port))
    }

    // ---------- limits (zones) ----------
    @Suppress("UNCHECKED_CAST")
    fun boundaries(): List<Boundary> = runCatching {
        (MiniJson.parse(prefs().getString("boundaries", "[]")!!) as List<Map<String, Any?>>).map {
            Boundary(
                action = (it["action"] as? String)?.takeIf { s -> s.isNotBlank() }?.let { s -> ActionKind.valueOf(s) },
                environment = (it["environment"] as? String)?.takeIf { s -> s.isNotBlank() },
                topic = (it["topic"] as? String)?.takeIf { s -> s.isNotBlank() },
                zone = Zone.valueOf(it["zone"].toString()),
            )
        }
    }.getOrDefault(emptyList())

    fun saveBoundaries(list: List<Boundary>) {
        prefs().edit().putString("boundaries", toJson(list.map {
            mapOf("action" to (it.action?.name ?: ""), "environment" to (it.environment ?: ""), "topic" to (it.topic ?: ""), "zone" to it.zone.name)
        })).apply()
    }

    // ---------- persistensi ----------
    /** Memory confirmation mode: true = every new memory is treated as correct immediately. */
    fun memoryAutoConfirm() = prefs().getBoolean("mem_auto_confirm", false)

    /** Simple mode: hides cards meant for advanced users (journal, graph, skills, etc.). */
    fun simpleMode() = prefs().getBoolean("simple_ui", true)

    private val memWriter = java.util.concurrent.Executors.newSingleThreadExecutor()
    val memoryReady = MutableStateFlow(false)
    /** Save memory to a file (can be tens of thousands of items, so not in SharedPreferences) on a background thread. */
    fun saveMemory() {
        memWriter.execute {
            if (memoryAutoConfirm()) memory.confirmAll()
            val json = memory.export()
            prefs().edit().putStringSet("memory_tomb", memory.tombstones()).remove("memory_json").apply()
            runCatching {
                val tmp = File(filesDir, "memory.json.tmp"); tmp.writeText(json); tmp.renameTo(File(filesDir, "memory.json"))
            }.onFailure { AppLog.e("Failed to save memory", it) }
        }
    }

    /** Install/upgrade the starter memory pack from assets (idempotent; the owner's edits and deletions are respected). */
    fun installSeedMemory(force: Boolean = false): SeedResult? = runCatching {
        val json = assets.open("seed_memory.json").bufferedReader().use { it.readText() }
        val ver = Regex("\"version\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toIntOrNull() ?: 1
        if (!force && prefs().getInt("seed_version", 0) >= ver && SeedMemory.count(memory) > 0) return@runCatching null
        val r = SeedMemory.apply(memory, json)
        saveMemory(); prefs().edit().putInt("seed_version", ver).apply()
        AppLog.i("Starter memory v$ver: +${r.added} new, ${r.updated} updated, ${r.kept} kept")
        r
    }.getOrNull()

    /** Living memory: moments from your phone and your own devices (your own data). */
    val lifelog by lazy {
        val f = File(filesDir, "lifelog.json")
        LifeLog({ if (f.exists()) f.readText() else null }, { j -> memWriter.execute { runCatching { f.writeText(j) } } })
    }
    @Volatile private var lifelogDirty = false
    fun markLifelog() { lifelogDirty = true }
    fun flushLifelog() { if (lifelogDirty) { lifelogDirty = false; memWriter.execute { runCatching { lifelog.save() } } } }

    /** Macros: step sequences that succeeded before (fast lane without AI). */
    val macros by lazy {
        val f = File(filesDir, "macros.json")
        MacroStore({ if (f.exists()) f.readText() else null }, { runCatching { f.writeText(it) } })
    }
    /** Activity timeline / audit (what, when, why, outcome). */
    val audit by lazy { AuditLog().also { a -> runCatching { File(filesDir, "audit.json").takeIf { it.exists() }?.let { a.load(it.readText()) } } } }
    /** Prevents duplicate actions across tasks and restarts. */
    val idempotency by lazy { IdempotencyGuard().also { g -> runCatching { File(filesDir, "idem.json").takeIf { it.exists() }?.let { g.load(it.readText()) } } } }
    fun saveAudit() {
        val a = audit.export(); val i = idempotency.export()
        memWriter.execute { runCatching { File(filesDir, "audit.json").writeText(a); File(filesDir, "idem.json").writeText(i) } }
    }

    /** Trading journal (paper/real) for learning strategies. */
    val trades by lazy {
        val f = File(filesDir, "trades.json")
        TradeJournal({ if (f.exists()) f.readText() else null }, { f.writeText(it) })
    }
    fun learnFromTrades() { runCatching { trades.learnInto(memory); saveMemory() } }

    fun saveProfiles() {
        prefs().edit().putString("voice_profiles", toJson(voiceProfiles.all().map {
            mapOf("id" to it.id, "label" to it.label, "consentAt" to it.consentAt, "uses" to it.allowedUses.map { u -> u.name },
                "samplePath" to it.samplePath, "revokedAt" to it.revokedAt, "ownerVerified" to it.ownerVerified)
        })).apply()
    }

    @Suppress("UNCHECKED_CAST")
    private fun loadProfiles() = runCatching {
        val list = MiniJson.parse(prefs().getString("voice_profiles", "[]")!!) as List<Map<String, Any?>>
        voiceProfiles.restore(list.map {
            VoiceProfile(it["id"].toString(), it["label"].toString(), (it["consentAt"] as Number).toLong(),
                (it["uses"] as List<*>).map { u -> VoiceUse.valueOf(u.toString()) }.toSet(),
                it["samplePath"] as? String, (it["revokedAt"] as? Number)?.toLong(), it["ownerVerified"] == true)
        })
    }

    fun saveLedger() {
        prefs().edit().putString("ledger", toJson(ledger.history().takeLast(300).map {
            mapOf("seq" to it.seq, "actionId" to it.actionId, "state" to it.state, "at" to it.at, "evidence" to it.evidence)
        })).apply()
    }

    @Suppress("UNCHECKED_CAST")
    private fun loadLedger() = runCatching {
        val list = MiniJson.parse(prefs().getString("ledger", "[]")!!) as List<Map<String, Any?>>
        ledger.restore(list.map {
            LedgerEntry((it["seq"] as Number).toLong(), it["actionId"].toString(), StepState.valueOf(it["state"].toString()),
                (it["at"] as Number).toLong(), it["evidence"] as? String)
        })
    }

    // ---------- call notes (retention is configurable) ----------
    /** NONE | SUMMARY | TRANSCRIPT */
    var retentionMode: String
        get() = prefs().getString("retention_mode", "SUMMARY")!!
        set(v) { prefs().edit().putString("retention_mode", v).apply() }
    var retentionDays: Int
        get() = prefs().getInt("retention_days", 30)
        set(v) { prefs().edit().putInt("retention_days", v).apply() }

    @Suppress("UNCHECKED_CAST")
    fun callRecords(): List<Map<String, Any?>> {
        val cutoff = System.currentTimeMillis() - retentionDays * 86_400_000L
        val all = runCatching { MiniJson.parse(prefs().getString("call_records", "[]")!!) as List<Map<String, Any?>> }.getOrDefault(emptyList())
        return all.filter { ((it["at"] as? Number)?.toLong() ?: 0L) >= cutoff }
    }

    fun addCallRecord(path: String, number: String, outcome: CallOutcome) {
        if (retentionMode == "NONE") return
        val s = outcome.summary
        val rec = mapOf(
            "at" to System.currentTimeMillis(), "path" to path, "number" to SecretFilter.redact(number).ifBlank { "unknown" },
            "status" to outcome.status.name, "goalAchieved" to s.goalAchieved, "requested" to s.requested, "followUps" to s.followUps,
            "escalated" to s.escalated, "reason" to (s.escalationReason ?: ""),
            "callerSaid" to if (retentionMode == "TRANSCRIPT") s.callerSaid else emptyList<String>(),
        )
        prefs().edit().putString("call_records", toJson((listOf(rec) + callRecords()).take(50))).apply()
    }

    fun clearCallRecords() { prefs().edit().remove("call_records").apply() }

    // ---------- device ----------
    fun battery(): Pair<Int, Boolean>? {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        if (level < 0) return null
        return (level * 100 / scale) to (status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL)
    }

    fun online(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }

    fun networkType(): String {
        val cm = getSystemService(ConnectivityManager::class.java)
        val c = cm.getNetworkCapabilities(cm.activeNetwork) ?: return "none"
        return when {
            c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "WiFi"
            c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "Data seluler"
            c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "lain"
        }
    }

    fun batteryTemp(): Float = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)?.div(10f) ?: 0f

    /** Status summary for Telegram / dashboard / notifications. */
    fun statusSummary(): String = buildString {
        val b = battery()
        append(if (HuzroAccessibilityService.isEnabled()) "Accessibility: on" else "Accessibility: OFF").append('\n')
        TaskQueue.current.value?.let { append("Running #${it.id}: ${it.goal.take(120)}\n   ${TaskQueue.status.value}\n") } ?: append("Status: siaga\n")
        append("Queue: ${TaskQueue.queueSize()}\n")
        if (control.paused) append("Paused\n")
        append(if (TwinRecorder.recording.value) "● Activity recording: ON\n" else "○ Activity recording: off\n")
        if (Autopilot.enabled(this@HuzroApp)) append("Chat autopilot: ON\n")
        append("Battery: ${b?.first ?: "?"}% ${if (b?.second == true) "(charging)" else ""} · ${batteryTemp()}°C\n")
        append("Network: ${if (online()) "Online" else "OFFLINE"} via ${networkType()}\n")
        append("VPS: ${if (VpsLink.connected.value) "terhubung" else "tidak terhubung"} · ${ShizukuBridge.status(this@HuzroApp)}")
    }

    private fun registerSystemEvents() {
        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { bus.post(Interruption(InterruptionType.DEVICE_LOCKED, "screen off")) }
        }, IntentFilter(Intent.ACTION_SCREEN_OFF))
        runCatching {
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onLost(network: Network) { bus.post(Interruption(InterruptionType.NETWORK_LOSS, "network lost")) }
            })
        }
    }

    companion object { lateinit var instance: HuzroApp private set }
}
