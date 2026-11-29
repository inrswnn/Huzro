package id.nuckelavee.app

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Verifikasi sidik jari/wajah/PIN perangkat sebelum aksi sensitif (diadaptasi dari BiometricGate CellClaw). */
object BioGate {
    private const val AUTH = BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL

    fun available(a: Activity) = a.getSystemService(BiometricManager::class.java).canAuthenticate(AUTH) == BiometricManager.BIOMETRIC_SUCCESS

    fun confirm(a: Activity, title: String, onResult: (Boolean) -> Unit) {
        if (!available(a)) { onResult(false); AppLog.w("Biometrics/screen PIN not set up on the phone"); return }
        BiometricPrompt.Builder(a)
            .setTitle("Huzro confirmation")
            .setSubtitle(title.take(120))
            .setAllowedAuthenticators(AUTH)
            .build()
            .authenticate(CancellationSignal(), a.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onResult(true)
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = onResult(false)
            })
    }
}

/**
 * Tile Quick Settings (dari CellClawTileService): ketuk = tampilkan/sembunyikan Huzro mengambang;
 * saat agen bekerja, ketuk = STOP darurat.
 */
class NuckTileService : TileService() {
    override fun onStartListening() { refresh() }

    override fun onClick() {
        when {
            TaskQueue.busy() -> TaskQueue.stop()
            OverlayService.running -> OverlayService.stop(this)
            android.provider.Settings.canDrawOverlays(this) -> {
                if (!KeepAliveService.running) runCatching { KeepAliveService.start(this) }
                OverlayService.start(this)
            }
            else -> {
                val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (android.os.Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE))
                else @Suppress("DEPRECATION") startActivityAndCollapse(i)
            }
        }
        refresh()
    }

    private fun refresh() {
        val t = qsTile ?: return
        val busy = TaskQueue.busy()
        t.state = if (busy || OverlayService.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "Huzro"
        t.subtitle = when { busy -> "Tap = STOP"; OverlayService.running -> "On"; else -> "Off" }
        t.updateTile()
    }
}
