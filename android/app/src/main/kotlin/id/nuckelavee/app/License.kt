package id.nuckelavee.app

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/**
 * Lisensi terikat-perangkat dengan tanda tangan digital (ECDSA P-256).
 *
 *  - Hanya kreator yang bisa menerbitkan: kunci lisensi = tanda tangan kreator atas "NUCK1|<ID perangkat>".
 *    APK hanya berisi KUNCI PUBLIK, jadi membongkar APK tidak memungkinkan membuat lisensi baru.
 *  - Tidak dapat digandakan: tanda tangan hanya cocok dengan ID perangkat yang ditandatangani.
 *
 * Kunci lisensi = base64url dari tanda tangan mentah r||s (64 byte), dibuat oleh
 * tools/license-generator.html (milik kreator, berisi kunci privat — jangan dibagikan).
 */
object License {
    private const val PREF_KEY = "license_key"
    private const val PAYLOAD_PREFIX = "NUCK1|"

    private const val CREATOR_PUBLIC_KEY =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEUL6stnJ9gAteGdLaSJqZ8iPETj6mEhlRIblmBRtPoKz/O60kOThy5TZZf7op27FUmp/xvLpH4l0d5bvUsidGHQ=="

    /** ID perangkat ringkas & stabil (12 hex, dikelompokkan 4-4-4) dari ANDROID_ID. */
    @SuppressLint("HardwareIds")
    fun deviceId(ctx: Context): String {
        val aid = runCatching { Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) }
            .getOrNull().orEmpty().ifBlank { "unknown" }
        val h = MessageDigest.getInstance("SHA-256").digest("nuckelavee:$aid".toByteArray())
        return h.take(6).joinToString("") { "%02X".format(it) }.chunked(4).joinToString("-")
    }

    fun verify(ctx: Context, key: String): Boolean = runCatching {
        val raw = Base64.decode(key.trim().filterNot { it.isWhitespace() }, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        if (raw.size != 64) return false
        val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.decode(CREATOR_PUBLIC_KEY, Base64.DEFAULT)))
        val sig = Signature.getInstance("SHA256withECDSA")
        sig.initVerify(pub)
        sig.update((PAYLOAD_PREFIX + deviceId(ctx)).toByteArray())
        sig.verify(rawToDer(raw))
    }.getOrDefault(false)

    fun activate(ctx: Context, key: String): Boolean {
        if (!verify(ctx, key)) return false
        prefs(ctx).edit().putString(PREF_KEY, key.trim()).apply()
        return true
    }

    /** Diverifikasi ulang terhadap perangkat setiap kali (bukan sekadar bendera tersimpan). */
    fun isLicensed(ctx: Context): Boolean = verify(ctx, prefs(ctx).getString(PREF_KEY, "").orEmpty())

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("nuckelavee", Context.MODE_PRIVATE)

    /** WebCrypto memberi r||s; Java butuh DER SEQUENCE{INTEGER r, INTEGER s}. */
    private fun rawToDer(raw: ByteArray): ByteArray {
        fun int(b: ByteArray): ByteArray {
            val v = BigInteger(1, b).toByteArray() // tambah 0x00 bila bit tinggi menyala
            return byteArrayOf(0x02, v.size.toByte()) + v
        }
        val body = int(raw.copyOfRange(0, 32)) + int(raw.copyOfRange(32, 64))
        val out = ByteArrayOutputStream()
        out.write(0x30); out.write(body.size); out.write(body)
        return out.toByteArray()
    }
}
