package id.nuckelavee.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private const val PREF_ONBOARDED = "onboarded"

fun needsOnboarding(ctx: Context): Boolean {
    val p = ctx.getSharedPreferences("nuckelavee", Context.MODE_PRIVATE)
    return !p.getBoolean(PREF_ONBOARDED, false) || !License.isLicensed(ctx)
}

/** Satu baris izin dengan status & tombol. */
@Composable
private fun PermRow(label: String, why: String, granted: Boolean, action: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Dot(granted); Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = Mono.Ink, fontSize = 15.sp)
            Text(why, color = Mono.Dim, fontSize = 12.sp, lineHeight = 15.sp)
        }
        if (!granted) Box(
            Modifier.clip(RoundedCornerShape(50)).background(Mono.Ink).clickable { onClick() }.padding(horizontal = 14.dp, vertical = 7.dp),
        ) { Text(action, color = Mono.Bg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
        else Text("✓", color = Mono.Ink, fontSize = 16.sp)
    }
}

/**
 * Alur awal wajib: bahasa → izin → nama → S&K + lisensi. Lisensi device-bound (hanya kreator bisa terbitkan).
 * Bahasa diletakkan pertama supaya seluruh teks berikutnya tampil dalam bahasa pilihan.
 */
@Composable
fun Onboarding(activity: Activity, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val app = activity.application as NuckelaveeApp
    var step by rememberSaveable { mutableIntStateOf(0) }
    var langTick by remember { mutableIntStateOf(0) }
    var permTick by remember { mutableIntStateOf(0) }
    var name by rememberSaveable { mutableStateOf(app.prefs().getString("owner_name", "") ?: "") }
    var licKey by rememberSaveable { mutableStateOf("") }
    var licMsg by remember { mutableStateOf("") }
    var agree by rememberSaveable { mutableStateOf(false) }
    var agreeMsg by remember { mutableStateOf("") }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permTick++ }
    val genericLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { permTick++ }
    fun granted(p: String) = ctx.checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED

    @Suppress("UNUSED_EXPRESSION") langTick; @Suppress("UNUSED_EXPRESSION") permTick

    LiquidBackground {
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(20.dp)) {
            // progress
            Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(3) { i ->
                    val seg by androidx.compose.animation.animateColorAsState(if (i <= step) Mono.Ink else Color.White.copy(alpha = 0.12f), androidx.compose.animation.core.tween(400), label = "seg")
                    Box(Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(50)).background(seg))
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
              TabSwitch(step) { st -> Column {
                when (st) {
                    0 -> { // permissions
                        Text("Huzro", color = Mono.Ink, fontSize = 30.sp, fontWeight = FontWeight.Light)
                        Text(tr("appTagline"), color = Mono.Sub, fontSize = 14.sp)
                        Gap(16.dp)
                        Title(tr("obPermTitle")); Caption(tr("obPermBody")); Gap(12.dp)
                        PermRow(tr("permNotif"), tr("permNotifWhy"), granted(Manifest.permission.POST_NOTIFICATIONS), tr("permGrant")) {
                            permLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                        }
                        PermRow(tr("permOverlay"), tr("permOverlayWhy"), Settings.canDrawOverlays(ctx), tr("permGrant")) {
                            genericLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
                        }
                        PermRow(tr("permAccess"), tr("permAccessWhy"), NuckelaveeAccessibilityService.isEnabled(), tr("permOpen")) {
                            genericLauncher.launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                        PermRow(tr("permNotifListen"), tr("permNotifListenWhy"), NuckelaveeNotificationListener.isEnabled(ctx), tr("permOpen")) {
                            genericLauncher.launch(NuckelaveeNotificationListener.settingsIntent())
                        }
                        PermRow(tr("permPhone"), tr("permPhoneWhy"),
                            granted(Manifest.permission.READ_PHONE_STATE) && granted(Manifest.permission.READ_CONTACTS), tr("permGrant")) {
                            permLauncher.launch(arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CONTACTS,
                                Manifest.permission.SEND_SMS, Manifest.permission.READ_SMS, Manifest.permission.CALL_PHONE,
                                Manifest.permission.READ_CALL_LOG, Manifest.permission.ANSWER_PHONE_CALLS))
                        }
                        PermRow(tr("permCalendar"), tr("permCalendarWhy"), granted(Manifest.permission.READ_CALENDAR), tr("permGrant")) {
                            permLauncher.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
                        }
                        PermRow(tr("permLocation"), tr("permLocationWhy"), granted(Manifest.permission.ACCESS_COARSE_LOCATION), tr("permGrant")) {
                            permLauncher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                        }
                        PermRow(tr("permMic"), tr("permMicWhy"), granted(Manifest.permission.RECORD_AUDIO), tr("permGrant")) {
                            permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                        }
                        PermRow(tr("permCamera"), tr("permCameraWhy"), granted(Manifest.permission.CAMERA), tr("permGrant")) {
                            permLauncher.launch(arrayOf(Manifest.permission.CAMERA))
                        }
                        PermRow(tr("permBattery"), tr("permBatteryWhy"),
                            ctx.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName), tr("permGrant")) {
                            runCatching { genericLauncher.launch(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))) }
                        }
                        Gap(8.dp); Caption(tr("obPermNote"))
                    }
                    1 -> { // name
                        Title(tr("obNameTitle")); Gap(16.dp)
                        GlassField(name, { name = it }, tr("obNameHint"))
                    }
                    else -> { // terms + license
                        Title(tr("obTermsTitle")); Gap(10.dp)
                        GlassCard {
                            (1..6).forEach { i -> Text(tr("clause$i"), color = Mono.Sub, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(bottom = 8.dp)) }
                        }
                        Gap(12.dp)
                        Title(tr("licTitle")); Caption(tr("licBody")); Gap(10.dp)
                        GlassCard {
                            Caption(tr("licDeviceId"))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(License.deviceId(ctx), color = Mono.Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                PillButton(tr("licCopy")) {
                                    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("device", License.deviceId(ctx)))
                                    licMsg = tr("licCopied")
                                }
                            }
                            Gap(8.dp)
                            GlassField(licKey, { licKey = it; licMsg = "" }, tr("licKeyHint"))
                            Gap(6.dp)
                            PillButton(tr("licActivate"), primary = true, enabled = licKey.isNotBlank()) {
                                licMsg = if (License.activate(ctx, licKey)) tr("licOk") else tr("licInvalid")
                            }
                            if (licMsg.isNotBlank()) { Gap(4.dp); Caption(licMsg) }
                        }
                        Gap(12.dp)
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { agree = !agree; agreeMsg = "" }) {
                            Checkbox(agree, { agree = it; agreeMsg = "" }, colors = CheckboxDefaults.colors(checkedColor = Mono.Ink, checkmarkColor = Mono.Bg, uncheckedColor = Mono.Sub))
                            Text(tr("obAgree"), color = Mono.Ink, fontSize = 13.sp, modifier = Modifier.padding(start = 4.dp))
                        }
                        if (agreeMsg.isNotBlank()) Caption(agreeMsg)
                    }
                }
              } }
            }
            // tombol bawah
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (step > 0) PillButton(tr("back"), Modifier.weight(1f)) { step-- }
                val lastStep = step == 2
                val canNext = when (step) {
                    2 -> License.isLicensed(ctx) && agree
                    else -> true
                }
                PillButton(if (lastStep) tr("obAgreeBtn") else tr("next"), Modifier.weight(2f), primary = true) {
                    when {
                        step < 2 -> { if (step == 1) app.prefs().edit().putString("owner_name", name.trim()).apply(); step++ }
                        !License.isLicensed(ctx) -> licMsg = tr("licNeeded")
                        !agree -> agreeMsg = tr("obMustAgree")
                        else -> {
                            app.prefs().edit().putString("owner_name", name.trim()).putBoolean(PREF_ONBOARDED, true).apply()
                            onDone()
                        }
                    }
                    @Suppress("UNUSED_EXPRESSION") canNext
                }
            }
        }
    }
}
