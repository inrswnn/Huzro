package id.huzro.app

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * Kill-proof accessibility: if the system turns the service off (e.g. a RAM cleaner), Huzro turns it back on.
 * Requires the WRITE_SECURE_SETTINGS permission granted ONCE, automatically via Shizuku or manually via ADB:
 *   adb shell pm grant id.huzro.app android.permission.WRITE_SECURE_SETTINGS
 */
object A11yGuard {
    const val PERM = "android.permission.WRITE_SECURE_SETTINGS"
    fun grantCommand(ctx: Context) = "pm grant ${ctx.packageName} $PERM"

    fun canWrite(ctx: Context) = ctx.checkSelfPermission(PERM) == PackageManager.PERMISSION_GRANTED

    private fun me(ctx: Context) = ComponentName(ctx, HuzroAccessibilityService::class.java)

    private fun entries(ctx: Context): List<String> =
        (Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
            .split(':').filter { it.isNotBlank() }

    fun enabledInSettings(ctx: Context) = entries(ctx).any { ComponentName.unflattenFromString(it) == me(ctx) }

    /** Turn on (or force reconnect). true if the setting was written successfully. */
    fun ensure(ctx: Context, forceRebind: Boolean = false): Boolean {
        if (!canWrite(ctx)) return false
        return try {
            val cr = ctx.contentResolver
            val others = entries(ctx).filter { ComponentName.unflattenFromString(it) != me(ctx) }
            if (forceRebind) Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others.joinToString(":"))
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (others + me(ctx).flattenToString()).joinToString(":"))
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            true
        } catch (e: Exception) { AppLog.e("Failed to auto-enable accessibility", e); false }
    }
}

/**
 * Shizuku = ADB-level access without a PC (pairing via the "Wireless debugging" notification, no split screen).
 * Used to: grant the kill-proof permission to itself, as a fallback executor (tap/swipe/type/buttons) and for screencap.
 */
object ShizukuBridge {
    const val REQUEST_CODE = 4242
    const val PKG = "moe.shizuku.privileged.api"

    fun installed(ctx: Context) = runCatching { ctx.packageManager.getPackageInfo(PKG, 0); true }.getOrDefault(false)
    fun running(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
    fun granted(): Boolean = running() && runCatching {
        !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun request() { runCatching { Shizuku.requestPermission(REQUEST_CODE) } }

    fun status(ctx: Context): String = when {
        !installed(ctx) -> "Shizuku not installed"
        !running() -> "Shizuku not running"
        !granted() -> "Shizuku needs permission"
        else -> "Shizuku ready"
    }

    private val newProcess by lazy {
        Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
            .apply { isAccessible = true }
    }

    private fun process(cmd: String): Process = newProcess.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process

    /** Run a shell command with ADB rights. Returns (exitCode, combined output). */
    suspend fun exec(cmd: String, timeoutSec: Long = 20): Pair<Int, String> = withContext(Dispatchers.IO) {
        if (!granted()) return@withContext -1 to "Shizuku not ready"
        try {
            val p = process(cmd)
            val out = p.inputStream.bufferedReader().readText() + p.errorStream.bufferedReader().readText()
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) { p.destroy(); return@withContext -2 to "timeout" }
            p.exitValue() to out.trim()
        } catch (e: Exception) { -3 to (e.message ?: e.javaClass.simpleName) }
    }

    suspend fun execBytes(cmd: String, timeoutSec: Long = 20): ByteArray? = withContext(Dispatchers.IO) {
        if (!granted()) return@withContext null
        try {
            val p = process(cmd)
            val bos = ByteArrayOutputStream(); p.inputStream.copyTo(bos)
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) { p.destroy(); null } else bos.toByteArray()
        } catch (e: Exception) { null }
    }

    /** Grant the kill-proof permission to Huzro via Shizuku. */
    suspend fun grantSelfSecureSettings(ctx: Context): Boolean {
        val (code, out) = exec(A11yGuard.grantCommand(ctx))
        if (code != 0) AppLog.w("pm grant failed: $out")
        return A11yGuard.canWrite(ctx)
    }

    // ---------------- fallback executor (used when accessibility is unavailable) ----------------
    suspend fun tap(x: Int, y: Int) = exec("input tap $x $y").first == 0
    suspend fun longPress(x: Int, y: Int) = exec("input swipe $x $y $x $y 900").first == 0
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int = 350) = exec("input swipe $x1 $y1 $x2 $y2 $ms").first == 0
    suspend fun key(code: Int) = exec("input keyevent $code").first == 0

    /** `input text` is ASCII only; spaces are replaced with %s. */
    suspend fun text(t: String): Boolean {
        val ascii = t.filter { it.code in 32..126 }
        if (ascii.isEmpty()) return false
        val esc = ascii.replace("\\", "\\\\").replace("'", "'\\''").replace(" ", "%s")
        return exec("input text '$esc'").first == 0
    }

    suspend fun launch(pkg: String) = exec("monkey -p $pkg -c android.intent.category.LAUNCHER 1").first == 0
    suspend fun screencapPng(): ByteArray? = execBytes("screencap -p")?.takeIf { it.size > 1000 }
}
