package id.nuckelavee.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import id.nuckelavee.core.ActivityEvent
import java.io.File
import java.security.KeyStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Log digital twin: satu berkas per hari, setiap baris dienkripsi AES-256-GCM dengan kunci di Android Keystore
 * (kunci tidak bisa diambil keluar dari HP). Disimpan selamanya sampai dihapus pemilik.
 */
class TwinStore(ctx: Context) {
    private val root = File(ctx.filesDir, "twin").apply { mkdirs() }
    private val eventsDir = File(root, "events").apply { mkdirs() }
    private val shotsDir = File(root, "shots").apply { mkdirs() }
    private val cacheDir = ctx.cacheDir
    private val io = Executors.newSingleThreadExecutor()
    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)

    // ------------------------------------------------------------ kripto
    private val key: SecretKey by lazy {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }
    }

    private fun encrypt(data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, key)
        return c.iv + c.doFinal(data)
    }

    private fun decrypt(data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
        return c.doFinal(data, 12, data.size - 12)
    }

    private fun encLine(s: String) = Base64.encodeToString(encrypt(s.toByteArray()), Base64.NO_WRAP)
    private fun decLine(s: String): String? = runCatching { String(decrypt(Base64.decode(s, Base64.NO_WRAP))) }.getOrNull()

    // ------------------------------------------------------------ kejadian
    fun dayOf(ms: Long): String = dayFmt.format(Date(ms))
    private fun file(day: String) = File(eventsDir, "$day.log")

    fun append(e: ActivityEvent) {
        io.execute { runCatching { file(dayOf(e.at)).appendText(encLine(e.toJsonLine()) + "\n") } }
    }

    /** Daftar hari yang punya log, terbaru dulu. */
    fun days(): List<String> = eventsDir.listFiles()?.map { it.name.removeSuffix(".log") }?.sortedDescending().orEmpty()

    fun read(day: String): List<ActivityEvent> {
        val f = file(day); if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { l -> decLine(l)?.let { ActivityEvent.fromJsonLine(it) } }
    }

    fun readRange(fromMs: Long, toMs: Long = System.currentTimeMillis()): List<ActivityEvent> {
        val from = dayOf(fromMs); val to = dayOf(toMs)
        return days().filter { it in from..to }.sorted().flatMap { read(it) }.filter { it.at in fromMs..toMs }
    }

    fun countLines(day: String): Int = runCatching { file(day).useLines { it.count() } }.getOrDefault(0)

    fun deleteEvent(day: String, id: String) {
        io.execute {
            val f = file(day); if (!f.exists()) return@execute
            val keep = f.readLines().filter { l -> decLine(l)?.let { ActivityEvent.fromJsonLine(it)?.id } != id }
            f.writeText(if (keep.isEmpty()) "" else keep.joinToString("\n", postfix = "\n"))
        }
    }

    fun deleteDay(day: String) {
        io.execute {
            read(day).mapNotNull { it.meta["shot"] }.forEach { File(shotsDir, "$it.bin").delete() }
            file(day).delete()
        }
    }

    fun deleteAll() {
        io.execute { eventsDir.listFiles()?.forEach { it.delete() }; shotsDir.listFiles()?.forEach { it.delete() } }
    }

    /** Tunggu semua tulisan tertunda selesai (dipakai sebelum membaca untuk belajar/ekspor). */
    fun flush() { runCatching { io.submit {}.get() } }

    fun sizeBytes(): Long = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    // ------------------------------------------------------------ tangkapan layar
    fun saveShot(jpeg: ByteArray): String {
        val id = "s" + System.currentTimeMillis().toString(36)
        io.execute { runCatching { File(shotsDir, "$id.bin").writeBytes(encrypt(jpeg)) } }
        return id
    }

    fun loadShot(id: String): ByteArray? = runCatching { decrypt(File(shotsDir, "$id.bin").readBytes()) }.getOrNull()

    // ------------------------------------------------------------ ekspor
    /** Ekspor (terdekripsi) ke berkas JSONL di cache untuk dibagikan pemilik. */
    fun exportJsonl(days: List<String>): File {
        flush()
        val out = File(cacheDir, "huzro-log-${System.currentTimeMillis()}.jsonl")
        out.bufferedWriter().use { w -> days.sorted().forEach { d -> read(d).forEach { w.write(it.toJsonLine()); w.newLine() } } }
        return out
    }

    companion object { private const val ALIAS = "nuck_twin_v1" }
}
