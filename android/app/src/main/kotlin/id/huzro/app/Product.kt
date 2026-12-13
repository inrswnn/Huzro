package id.huzro.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Anti-ban: rate-limit sending/posting per app so it is not detected as a bot. */
object RateLimiter {
    private val hist = HashMap<String, ArrayDeque<Long>>()

    private fun key(env: String) = env.lowercase().let { if (it.contains("whatsapp")) "whatsapp" else it }

    /** 0 = allowed now; >0 = wait that many ms. */
    @Synchronized
    fun waitMs(app: HuzroApp, env: String, now: Long = System.currentTimeMillis()): Long {
        val p = app.prefs()
        val perMin = p.getString("rate_send_min", "8")?.toIntOrNull()?.coerceAtLeast(1) ?: 8
        val perHour = p.getString("rate_send_hour", "120")?.toIntOrNull()?.coerceAtLeast(1) ?: 120
        val gap = (p.getString("rate_gap_s", "2")?.toLongOrNull()?.coerceAtLeast(0) ?: 2) * 1000
        val q = hist.getOrPut(key(env)) { ArrayDeque() }
        while (q.isNotEmpty() && now - q.first() > 3_600_000) q.removeFirst()
        var wait = 0L
        q.lastOrNull()?.let { wait = maxOf(wait, it + gap - now) }
        val lastMin = q.filter { now - it < 60_000 }
        if (lastMin.size >= perMin) wait = maxOf(wait, lastMin.first() + 60_000 - now)
        if (q.size >= perHour) wait = maxOf(wait, q.first() + 3_600_000 - now)
        return wait.coerceAtLeast(0)
    }

    @Synchronized fun mark(env: String, now: Long = System.currentTimeMillis()) { hist.getOrPut(key(env)) { ArrayDeque() }.addLast(now) }
}

/** Crash reports: saved when the app dies suddenly, reported on the next launch (and to Telegram). */
object CrashLog {
    private fun dir(ctx: Context) = File(ctx.filesDir, "crashes").apply { mkdirs() }

    fun install(app: HuzroApp) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val v = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrDefault("?")
                File(dir(app), "crash-${System.currentTimeMillis()}.txt").writeText(
                    "Versi $v • ${java.util.Date()} • thread ${t.name}\n" + android.util.Log.getStackTraceString(e).take(12_000))
                dir(app).listFiles()?.sortedByDescending { it.name }?.drop(10)?.forEach { it.delete() }
            }
            prev?.uncaughtException(t, e)
        }
    }

    fun all(ctx: Context): List<File> = dir(ctx).listFiles()?.sortedByDescending { it.name }.orEmpty()

    /** Call after Telegram is set up: report crashes not yet reported. */
    fun reportPending(app: HuzroApp) {
        val seen = app.prefs().getString("crash_seen", "").orEmpty()
        val fresh = all(app).filter { it.name > seen }
        if (fresh.isEmpty()) return
        app.prefs().edit().putString("crash_seen", fresh.first().name).apply()
        val first = fresh.first().readText().lines().take(8).joinToString("\n")
        AppLog.e("The app crashed (${fresh.size}×). Latest:\n$first")
        TaskQueue.report("Huzro stopped unexpectedly (${fresh.size}×). Summary:\n${first.take(800)}")
    }

    fun clear(ctx: Context) { dir(ctx).listFiles()?.forEach { it.delete() } }
}

/** Back up and restore all Huzro data (memory, settings, macros, goals, audit, skills, journal) to a single file. */
object Backup {
    private val FILES = listOf("memory.json", "macros.json", "audit.json", "idem.json", "goals.json", "graph.json", "skills.json",
        "skills_meta.json", "skill_drafts.json", "trades.json")
    private const val MAGIC = "NUCKBAK1"

    fun write(app: HuzroApp, uri: Uri, password: String): String {
        val bytes = java.io.ByteArrayOutputStream().also { bos ->
            ZipOutputStream(bos).use { zip ->
                for (n in FILES) { val f = File(app.filesDir, n); if (f.exists()) { zip.putNextEntry(ZipEntry(n)); zip.write(f.readBytes()); zip.closeEntry() } }
                val prefs = JSONObject()
                app.prefs().all.forEach { (k, v0) ->
                    // AI keys are Keystore-encrypted on this phone; the backup carries them in plain form inside its own encryption.
                    val v = if (k == "providers_v2" && v0 is String && SecretBox.isSealed(v0)) ProviderCatalog.plainForBackup(app) ?: return@forEach else v0
                    when (v) {
                        is Set<*> -> prefs.put(k, JSONObject().put("set", org.json.JSONArray(v.map { it.toString() })))
                        else -> prefs.put(k, JSONObject().put(v?.javaClass?.simpleName ?: "String", v))
                    }
                }
                zip.putNextEntry(ZipEntry("prefs.json")); zip.write(prefs.toString().toByteArray()); zip.closeEntry()
            }
        }.toByteArray()
        val out = if (password.isNotBlank()) encrypt(bytes, password) else bytes
        app.contentResolver.openOutputStream(uri)!!.use { it.write(out) }
        return "Backup saved (${out.size / 1024} KB)" + if (password.isBlank()) ". No password: this file contains your API keys, keep it safe." else ", encrypted."
    }

    fun restore(app: HuzroApp, uri: Uri, password: String): String {
        val raw = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val data = if (raw.size > 8 && String(raw, 0, 8) == MAGIC) decrypt(raw, password) else raw
        var n = 0
        ZipInputStream(data.inputStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val b = zip.readBytes()
                when {
                    e.name == "prefs.json" -> restorePrefs(app, JSONObject(String(b)))
                    e.name in FILES -> { File(app.filesDir, e.name).writeBytes(b); n++ }
                }
            }
        }
        return "Restored $n data files + settings. The app will restart."
    }

    private fun restorePrefs(app: HuzroApp, o: JSONObject) {
        val ed = app.prefs().edit()
        o.keys().forEach { k ->
            val v = o.getJSONObject(k)
            when {
                v.has("set") -> ed.putStringSet(k, (0 until v.getJSONArray("set").length()).map { v.getJSONArray("set").getString(it) }.toSet())
                v.has("Boolean") -> ed.putBoolean(k, v.getBoolean("Boolean"))
                v.has("Integer") -> ed.putInt(k, v.getInt("Integer"))
                v.has("Long") -> ed.putLong(k, v.getLong("Long"))
                v.has("Float") -> ed.putFloat(k, v.getDouble("Float").toFloat())
                v.has("String") -> ed.putString(k, v.getString("String"))
            }
        }
        ed.commit()
    }

    private fun key(password: String, salt: ByteArray) = SecretKeySpec(
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(password.toCharArray(), salt, 120_000, 256)).encoded, "AES")

    private fun encrypt(plain: ByteArray, password: String): ByteArray {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }; val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv)) }
        return MAGIC.toByteArray() + salt + iv + c.doFinal(plain)
    }

    private fun decrypt(blob: ByteArray, password: String): ByteArray {
        require(password.isNotBlank()) { "This backup is encrypted — enter its password" }
        val salt = blob.copyOfRange(8, 24); val iv = blob.copyOfRange(24, 36)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv)) }
        return runCatching { c.doFinal(blob.copyOfRange(36, blob.size)) }.getOrElse { throw IllegalArgumentException("Wrong password or damaged file") }
    }

    fun restartApp(ctx: Context) {
        val i = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        ctx.startActivity(i); android.os.Process.killProcess(android.os.Process.myPid())
    }
}

/**
 * App updates from your own address (VPS/GitHub Release/direct Drive link), not the Play Store.
 * Manifest JSON: {"versionCode":8,"versionName":"0.6.1","url":"https://…/huzro.apk","sha256":"<hex>","notes":"…"}
 */
object Updater {
    data class Info(val code: Long, val name: String, val url: String, val notes: String, val sha256: String = "")

    /** Updates travel only over HTTPS, so nobody on the network can swap the file. */
    private fun requireHttps(url: String) = require(url.startsWith("https://", ignoreCase = true)) { "Update address must start with https://" }
    private val http by lazy { OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS).followRedirects(true).followSslRedirects(false).build() }

    fun currentCode(ctx: Context) = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode

    suspend fun check(app: HuzroApp): Info? = withContext(Dispatchers.IO) {
        val url = app.prefs().getString("update_url", "").orEmpty().trim()
        if (url.isBlank()) return@withContext null
        requireHttps(url)
        val body = http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("HTTP ${r.code}"); r.body!!.string()
        }
        val o = JSONObject(body)
        val info = Info(o.getLong("versionCode"), o.optString("versionName"), o.getString("url"), o.optString("notes"),
            o.optString("sha256").trim().lowercase())
        requireHttps(info.url)
        app.prefs().edit().putLong("update_checked_at", System.currentTimeMillis()).apply()
        if (info.code > currentCode(app)) info else null
    }

    /** Download, then open the Android installer (installs over the old version; the signature must match). */
    suspend fun downloadAndInstall(app: HuzroApp, info: Info, onProgress: (String) -> Unit): String = withContext(Dispatchers.IO) {
        val f = File(app.cacheDir, "update-${info.code}.apk")
        http.newCall(Request.Builder().url(info.url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("Download failed: HTTP ${r.code}")
            val total = r.body!!.contentLength(); var got = 0L
            r.body!!.byteStream().use { inp -> f.outputStream().use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = inp.read(buf); if (n < 0) break; out.write(buf, 0, n); got += n
                    if (total > 0 && got % (512 * 1024) < buf.size) onProgress("Downloading ${got * 100 / total}%") }
            } }
        }
        // If the manifest names the file's SHA-256, the download must match it exactly (Android also checks the signing key).
        if (info.sha256.isNotBlank()) {
            val got = f.inputStream().use { inp ->
                val md = java.security.MessageDigest.getInstance("SHA-256"); val buf = ByteArray(64 * 1024)
                while (true) { val n = inp.read(buf); if (n < 0) break; md.update(buf, 0, n) }
                md.digest().joinToString("") { "%02x".format(it) }
            }
            if (got != info.sha256) { f.delete(); throw IllegalStateException("Downloaded file does not match the published checksum; not installed.") }
        }
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.files", f)
        withContext(Dispatchers.Main) {
            app.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        "Installer opened — tap Update."
    }
}
