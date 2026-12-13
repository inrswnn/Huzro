package id.huzro.app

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
    return !p.getBoolean(PREF_ONBOARDED, false)
}

/** One permission row with status and button. */
@Composable
private fun PermRow(label: String, why: String, granted: Boolean, action: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Dot(granted); Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(label, color = Mono.Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(why, color = Mono.Dim, fontSize = 13.sp, lineHeight = 17.sp)
        }
        if (!granted) Box(
            Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(50)).background(Mono.Accent).clickable { onClick() }.padding(horizontal = 16.dp, vertical = 9.dp),
            contentAlignment = Alignment.Center,
        ) { Text(action, color = Mono.OnAccent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
        else Text("✓", color = Mono.Accent, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
}

private const val STEPS = 4

/**
 * First-run flow, guided by Zuro: welcome + language -> name -> permissions -> terms.
 * Language comes first so every following text appears in the chosen language.
 * The APK is installed from a file (not a store), so the permission step explains Android's
 * "Allow restricted settings" switch, which must be on before Accessibility can be enabled.
 */
@Composable
fun Onboarding(activity: Activity, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val app = activity.application as HuzroApp
    var step by rememberSaveable { mutableIntStateOf(0) }
    var permTick by remember { mutableIntStateOf(0) }
    var name by rememberSaveable { mutableStateOf(app.prefs().getString("owner_name", "") ?: "") }
    var agree by rememberSaveable { mutableStateOf(false) }
    var agreeMsg by remember { mutableStateOf("") }
    val lang = I18n.version // re-read texts when the language changes

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permTick++ }
    val genericLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { permTick++ }
    fun granted(p: String) = ctx.checkSelfPermission(p) == android.content.pm.PackageManager.PERMISSION_GRANTED
    fun appInfo() = runCatching {
        genericLauncher.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
    }

    @Suppress("UNUSED_EXPRESSION") permTick; @Suppress("UNUSED_EXPRESSION") lang
    val legacy = BuildConfig.LEGACY

    LiquidBackground {
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(20.dp)) {
            // progress
            Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(STEPS) { i ->
                    val seg by androidx.compose.animation.animateColorAsState(if (i <= step) Mono.Accent else Mono.tint(0.12f), androidx.compose.animation.core.tween(300), label = "seg")
                    Box(Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(50)).background(seg))
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
              TabSwitch(step) { st -> Column {
                when (st) {
                    0 -> { // welcome + language
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { GuideBuddy(GuideMood.CHEER, 132.dp) }
                        Gap(8.dp)
                        Text(if (legacy) "Huzro Legacy" else "Huzro", color = Mono.Ink, fontSize = 30.sp, fontWeight = FontWeight.SemiBold)
                        Gap(4.dp)
                        Body(if (legacy) "Hi, I'm Zuro. Huzro Legacy keeps your memories, stories and way of thinking safe, so your family can still hear from you, clearly marked as a digital representation."
                             else "Hi, I'm Zuro. Huzro runs your phone for you: replies to chats, follows up orders, sets reminders, and always asks before anything involving money.")
                        Gap(20.dp)
                        GlassCard {
                            Text(tx("Choose your language"), color = Mono.Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                            Gap(10.dp)
                            ChipRow { I18n.LANGS.forEach { (code, label) -> GlassChip(label, I18n.lang == code) { I18n.set(activity, code) } } }
                        }
                    }
                    1 -> { // name
                        GuideTip(if (legacy) "What should your family call you? I'll use this name in your memories." else "What should I call you? I'll use your name when I reply for you.")
                        Gap(16.dp)
                        GlassField(name, { name = it }, tr("obNameHint"))
                    }
                    2 -> { // permissions
                        GuideTip("Give me these permissions so I can work. Green means done. You can change them any time in Settings.", mood = GuideMood.THINKING)
                        Gap(12.dp)
                        GlassCard {
                            Text(tx("Needed"), color = Mono.Accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            PermRow(tr("permAccess"), tr("permAccessWhy"), HuzroAccessibilityService.isEnabled(), tr("permOpen")) {
                                genericLauncher.launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                            }
                            PermRow(tr("permNotif"), tr("permNotifWhy"), granted(Manifest.permission.POST_NOTIFICATIONS), tr("permGrant")) {
                                permLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                            }
                            PermRow(tr("permOverlay"), tr("permOverlayWhy"), Settings.canDrawOverlays(ctx), tr("permGrant")) {
                                genericLauncher.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
                            }
                            PermRow(tr("permBattery"), tr("permBatteryWhy"),
                                ctx.getSystemService(android.os.PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName), tr("permGrant")) {
                                runCatching { genericLauncher.launch(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))) }
                            }
                        }
                        if (!HuzroAccessibilityService.isEnabled()) {
                            Gap(10.dp)
                            GlassCard {
                                Text(tx("Accessibility switch greyed out?"), color = Mono.Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                Gap(4.dp)
                                Caption("Android locks this for apps installed from a file. Open App info, tap the ⋮ menu at the top right, choose \"Allow restricted settings\", confirm with your PIN, then come back and turn on Accessibility.")
                                Gap(10.dp)
                                PillButton("Open App info") { appInfo() }
                            }
                        }
                        Gap(10.dp)
                        GlassCard {
                            Text(tx("Optional"), color = Mono.Sub, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            PermRow(tr("permNotifListen"), tr("permNotifListenWhy"), HuzroNotificationListener.isEnabled(ctx), tr("permOpen")) {
                                genericLauncher.launch(HuzroNotificationListener.settingsIntent())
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
                        }
                        Gap(8.dp); Caption(tr("obPermNote"))
                    }
                    else -> { // terms (AGPL-3.0)
                        GuideTip("Last step. Please read how Huzro protects you and what you agree to.", mood = GuideMood.HAPPY)
                        Gap(12.dp)
                        Title(tr("obTermsTitle")); Gap(10.dp)
                        GlassCard {
                            (1..6).forEach { i -> Text(tr("clause$i"), color = Mono.Sub, fontSize = 14.sp, lineHeight = 20.sp, modifier = Modifier.padding(bottom = 8.dp)) }
                        }
                        Gap(16.dp)
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { agree = !agree; agreeMsg = "" }) {
                            Checkbox(agree, { agree = it; agreeMsg = "" }, colors = CheckboxDefaults.colors(checkedColor = Mono.Accent, checkmarkColor = Mono.OnAccent, uncheckedColor = Mono.Sub))
                            Text(tr("obAgree"), color = Mono.Ink, fontSize = 14.sp, modifier = Modifier.padding(start = 4.dp))
                        }
                        if (agreeMsg.isNotBlank()) Caption(agreeMsg)
                    }
                }
              } }
            }
            // bottom buttons
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (step > 0) PillButton(tr("back"), Modifier.weight(1f)) { step-- }
                val lastStep = step == STEPS - 1
                PillButton(if (lastStep) tr("obAgreeBtn") else tr("next"), Modifier.weight(2f), primary = true) {
                    when {
                        step < STEPS - 1 -> { if (step == 1) app.prefs().edit().putString("owner_name", name.trim()).apply(); step++ }
                        !agree -> agreeMsg = tr("obMustAgree")
                        else -> {
                            app.prefs().edit().putString("owner_name", name.trim()).putBoolean(PREF_ONBOARDED, true).apply()
                            onDone()
                        }
                    }
                }
            }
        }
    }
}
