package id.huzro.app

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
 * Device-bound licence with a digital signature (ECDSA P-256).
 *
 *  - Only the creator can issue licences: licence key = the creator's signature over "NUCK1|<device ID>".
 *    The APK contains only the PUBLIC KEY, so unpacking the APK does not allow creating new licences.
 *  - Cannot be duplicated: the signature only matches the device ID it was signed for.
 *
 * Licence key = base64url of the raw r||s signature (64 bytes), produced by
 * tools/license-generator.html (the creator's, contains the private key; never share it).
 */
object License {
    private const val PREF_KEY = "license_key"
    private const val PAYLOAD_PREFIX = "NUCK1|"

    private const val CREATOR_PUBLIC_KEY =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEUL6stnJ9gAteGdLaSJqZ8iPETj6mEhlRIblmBRtPoKz/O60kOThy5TZZf7op27FUmp/xvLpH4l0d5bvUsidGHQ=="

    /** Short, stable device ID (12 hex, grouped 4-4-4) derived from ANDROID_ID. */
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

    /** Re-verified against the device every time (not just a stored flag). */
    fun isLicensed(ctx: Context): Boolean = verify(ctx, prefs(ctx).getString(PREF_KEY, "").orEmpty())

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("nuckelavee", Context.MODE_PRIVATE)

    /** WebCrypto memberi r||s; Java butuh DER SEQUENCE{INTEGER r, INTEGER s}. */
    private fun rawToDer(raw: ByteArray): ByteArray {
        fun int(b: ByteArray): ByteArray {
            val v = BigInteger(1, b).toByteArray() // add 0x00 when the high bit is set
            return byteArrayOf(0x02, v.size.toByte()) + v
        }
        val body = int(raw.copyOfRange(0, 32)) + int(raw.copyOfRange(32, 64))
        val out = ByteArrayOutputStream()
        out.write(0x30); out.write(body.size); out.write(body)
        return out.toByteArray()
    }
}
