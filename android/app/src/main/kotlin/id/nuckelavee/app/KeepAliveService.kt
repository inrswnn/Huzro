package id.nuckelavee.app

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import id.nuckelavee.core.ModelRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * Layanan yang selalu berjalan supaya Huzro tetap hidup & online 24 jam:
 * CPU dijaga (wake lock), WiFi tidak tidur, Telegram & VPS tersambung, watchdog (internet, baterai, charger, suhu,
 * aksesibilitas), penjadwal rutinitas, belajar otomatis tiap malam, autopilot, dan tangkapan layar berkala.
 */
class KeepAliveService : Service() {

    companion object {
        @Volatile var running = false
            private set

        fun start(ctx: Context) {
            NuckelaveeApp.instance.prefs().edit().putBoolean("service_wanted", true).apply()
            ctx.startForegroundService(Intent(ctx, KeepAliveService::class.java))
        }

        fun stop(ctx: Context) {
            NuckelaveeApp.instance.prefs().edit().putBoolean("service_wanted", false).apply()
            ctx.stopService(Intent(ctx, KeepAliveService::class.java))
        }

        fun command(ctx: Context, cmd: String) {
            if (running) ctx.startService(Intent(ctx, KeepAliveService::class.java).putExtra("cmd", cmd))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        startForeground(Notify.ID_SERVICE, Notify.service(this, "Preparing…"), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        val app = NuckelaveeApp.instance
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "nuck:cpu")
            .apply { setReferenceCounted(false); acquire() }
        @Suppress("DEPRECATION")
        wifiLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "nuck:wifi")
            .apply { setReferenceCounted(false); acquire() }
        TaskQueue.start()
        TelegramBot.start(app)
        VpsLink.start(app)
        AppLog.i("Always-on service running (CPU & WiFi kept awake)")
        scope.launch { watchdog(app) }
        scope.launch { guard(app) }
        scope.launch { scheduler(app) }
        scope.launch { warmup(app) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.getStringExtra("cmd")) {
            "restart_bot" -> TelegramBot.restart(NuckelaveeApp.instance)
            "vps_reconnect" -> VpsLink.reconnect()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        scope.cancel()
        runCatching { wakeLock?.release() }; runCatching { wifiLock?.release() }
        AppLog.w("Always-on service stopped")
        super.onDestroy()
    }

    // ------------------------------------------------------------ watchdog
    private suspend fun watchdog(app: NuckelaveeApp) {
        var offlineSince = 0L
        var lowWarned = false; var hotWarned = false; var a11yWarned = false
        var ticks = 0; var wasOnline: Boolean? = null
        var wasCharging: Boolean? = null
        while (scope.isActive) {
            try {
                val online = app.online()
                if (!online && offlineSince == 0L) { offlineSince = System.currentTimeMillis(); AppLog.w("Internet putus") }
                else if (online && offlineSince != 0L) {
                    val mins = (System.currentTimeMillis() - offlineSince) / 60_000
                    offlineSince = 0L
                    TelegramBot.restart(app); VpsLink.reconnect()
                    delay(3000)
                    TaskQueue.report("Back online after ~$mins min offline (${app.networkType()})")
                }
                val (level, charging) = app.battery() ?: (100 to true)
                if (level <= 20 && !charging && !lowWarned) { Engines.onSystem(id.nuckelavee.core.EventType.BATTERY_CHANGE, "Battery $level%", "lemah"); lowWarned = true; TaskQueue.report("Battery $level% and not charging!") }
                if (level > 30 || charging) lowWarned = false
                if (wasCharging == true && !charging) TaskQueue.report("Charger unplugged (battery $level%)")
                wasCharging = charging
                val temp = app.batteryTemp()
                if (temp >= 45f && !hotWarned) { hotWarned = true; TaskQueue.report("Battery hot $temp°C — check the phone's ventilation") }
                if (temp < 42f) hotWarned = false
                val a11y = NuckelaveeAccessibilityService.isEnabled()
                runCatching { Engines.healthTick(online, a11y) }
                if (++ticks % 20 == 0) runCatching { Engines.proactiveTick() }
                if (ticks % 720 == 1 && app.prefs().getString("update_url", "").orEmpty().isNotBlank()) scope.launch {
                    runCatching { Updater.check(app) }.getOrNull()?.let { u -> Notify.info(app, "New Huzro version ${u.name}", "Open Settings → Updates to install. ${u.notes.take(150)}") }
                }
                if (wasOnline != null && wasOnline != online) Engines.onSystem(id.nuckelavee.core.EventType.NETWORK_CHANGE, if (online) "Online" else "Offline", app.networkType())
                wasOnline = online
                if (!a11y && !a11yWarned) { a11yWarned = true; TaskQueue.report("Huzro accessibility is off." + if (A11yGuard.canWrite(app)) " Trying to turn it back on…" else" Turn it back on in Settings → Accessibility.") }
                if (a11y) a11yWarned = false
                Notify.updateService(this, buildString {
                    append(if (online) "Online" else "OFFLINE").append(" · ").append(level).append('%')
                    append(" · ").append(TaskQueue.current.value?.let { "kerja #${it.id}" } ?: "siaga")
                    if (TwinRecorder.recording.value) append(" · ● rec")
                    if (VpsLink.connected.value) append(" · Home")
                })
            } catch (e: Exception) { AppLog.e("Watchdog error", e) }
            delay(30_000)
        }
    }

    /** Aksesibilitas anti-mati: cek tiap 3 detik, nyalakan lagi bila punya izin WRITE_SECURE_SETTINGS. */
    private suspend fun guard(app: NuckelaveeApp) {
        var down = 0
        while (scope.isActive) {
            if (!NuckelaveeAccessibilityService.isEnabled()) {
                down++
                if (!A11yGuard.canWrite(app) && down == 2 && ShizukuBridge.granted()) ShizukuBridge.grantSelfSecureSettings(app)
                if (A11yGuard.canWrite(app)) {
                    if (down == 2) { A11yGuard.ensure(app); AppLog.w("Accessibility off → turned back on automatically") }
                    if (down == 8) { A11yGuard.ensure(app, forceRebind = true); AppLog.w("Accessibility not connected → forcing reconnect") }
                }
            } else {
                if (down >= 2) AppLog.i("Aksesibilitas pulih")
                down = 0
            }
            delay(3000)
        }
    }

    /** Penjadwal: rutinitas otomatis, belajar tiap malam, autopilot, tangkapan layar berkala. */
    private suspend fun scheduler(app: NuckelaveeApp) {
        var lastMinute = -1
        while (scope.isActive) {
            try {
                val cal = Calendar.getInstance()
                val minute = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
                if (minute != lastMinute) {
                    lastMinute = minute
                    TwinBrain.dueRoutines(app, cal).forEach { r ->
                        TwinBrain.markRan(app, r)
                        TaskQueue.submit(r.meta["task"].orEmpty().ifBlank { r.text }, "routine")
                    }
                    val hour = app.prefs().getString("twin_learn_hour", "2")?.toIntOrNull()?.coerceIn(0, 23) ?: 2
                    val today = app.twin.dayOf(cal.timeInMillis)
                    if (app.prefs().getBoolean("twin_learn_nightly", true) && cal.get(Calendar.HOUR_OF_DAY) == hour &&
                        app.prefs().getString("twin_learned_day", "") != today && !TaskQueue.busy()) {
                        app.prefs().edit().putString("twin_learned_day", today).apply()
                        scope.launch { TaskQueue.report("Night learning: " + TwinBrain.learn(app)) }
                    }
                }
                LocalSchedules.tick(app)
                Autopilot.tick(app)
                app.flushLifelog()
                DailyDigest.tick(app)
                runCatching { HealthSense.poll(app) }
                val pm = getSystemService(POWER_SERVICE) as PowerManager
                if (TwinRecorder.shotDue() && pm.isInteractive) TwinRecorder.captureScreen(app)
            } catch (e: Exception) { AppLog.e("Penjadwal error", e) }
            delay(15_000)
        }
    }

    /** Muat model lokal (Ollama di HP) ke RAM lebih dulu supaya tugas pertama tidak lama. */
    private suspend fun warmup(app: NuckelaveeApp) {
        delay(5_000)
        while (scope.isActive) {
            val local = ProviderCatalog.load(app).filter { it.usable && it.place == Place.PHONE }
            if (local.isNotEmpty() && !TaskQueue.busy()) {
                runCatching {
                    val t0 = System.currentTimeMillis()
                    ProviderCatalog.router(app) { it.place == Place.PHONE }.complete(ModelRequest("Balas: OK", "OK"))
                    AppLog.i("On-phone AI brain ready in RAM (${(System.currentTimeMillis() - t0) / 1000} s)")
                }.onFailure { AppLog.w("Can't reach Ollama on the phone yet — is it running in Termux? (${it.message})") }
            }
            delay(60 * 60_000L)
        }
    }
}

/** Nyalakan Huzro otomatis setelah HP restart / app diperbarui. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val p = NuckelaveeApp.instance.prefs()
        if (p.getBoolean("autostart", true) && p.getBoolean("service_wanted", true)) {
            runCatching { KeepAliveService.start(context) }.onFailure { AppLog.e("Autostart failed", it) }
        }
    }
}
