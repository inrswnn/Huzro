package id.huzro.legacy

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import id.huzro.shared.*

class LegacyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        LegacyStore.init(this)
        I18n.load(this)
        I18n.addIndonesian(LegacyIndonesian)
    }
}

/** Light theme: green and white, the same as Huzro. */
val LegacyColors = lightColorScheme(
    primary = Color(0xFF0F8A45), onPrimary = Color.White,
    primaryContainer = Color(0xFFD7F2E2), onPrimaryContainer = Color(0xFF0E2A1C),
    secondary = Color(0xFF3D5A4A), onSecondary = Color.White,
    background = Color(0xFFF2F8F4), onBackground = Color(0xFF0E2A1C),
    surface = Color.White, onSurface = Color(0xFF0E2A1C),
    surfaceVariant = Color(0xFFE6EFE9), onSurfaceVariant = Color(0xFF3D5A4A),
    outline = Color(0xFF9DB3A6), outlineVariant = Color(0xFFD3E0D8),
    error = Color(0xFFC62828), onError = Color.White,
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        setContent {
            @Suppress("UNUSED_EXPRESSION") I18n.version // changing the language redraws the whole UI
            MaterialTheme(colorScheme = LegacyColors) {
                CompositionLocalProvider(LocalContentColor provides LegacyColors.onBackground) {
                    LiquidBackground {
                        Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) { Root() }
                    }
                }
            }
        }
    }
}

@Composable
private fun Root() {
    var unlocked by rememberSaveable { mutableStateOf(false) }
    var named by rememberSaveable { mutableStateOf(LegacyStore.ownerName.isNotBlank()) }
    when {
        !unlocked -> UnlockScreen { unlocked = true }
        !named -> WelcomeScreen { named = true }
        else -> Tabs()
    }
}

/** Legacy holds the owner's identity, so it opens only after the phone's own screen lock. */
@Composable
private fun UnlockScreen(onUnlocked: () -> Unit) {
    val ctx = LocalContext.current
    val km = ctx.getSystemService(KeyguardManager::class.java)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) onUnlocked()
    }
    ScreenColumn {
        GuideBuddy(GuideMood.HAPPY, 110.dp, Modifier.align(Alignment.CenterHorizontally))
        GlassCard(highlight = true) {
            Title("Huzro Legacy")
            if (!km.isDeviceSecure) {
                Caption("Set a screen lock (PIN, pattern or fingerprint) on this phone first. Legacy holds your identity and cannot be opened without it.")
            } else {
                Caption("Legacy holds your identity. Confirm it is you.")
                Gap(8.dp)
                PillButton("Unlock with screen lock", Modifier.fillMaxWidth(), primary = true) {
                    @Suppress("DEPRECATION")
                    km.createConfirmDeviceCredentialIntent("Huzro Legacy", tx("Confirm it is you"))?.let { launcher.launch(it) } ?: onUnlocked()
                }
            }
        }
    }
}

@Composable
private fun WelcomeScreen(onDone: () -> Unit) {
    val ctx = LocalContext.current
    var name by rememberSaveable { mutableStateOf("") }
    ScreenColumn {
        GuideBuddy(GuideMood.CHEER, 120.dp, Modifier.align(Alignment.CenterHorizontally))
        GlassCard(highlight = true) {
            Title("Welcome to Huzro Legacy")
            Caption("Keep your memories and your way of speaking safe on this phone, and talk with your digital self. Nothing leaves this phone except the questions you send to the AI brain you choose.")
        }
        GlassCard {
            Title("Language")
            ChipRow { I18n.LANGS.forEach { (code, label) -> GlassChip(label, I18n.lang == code) { I18n.set(ctx, code) } } }
        }
        GlassCard {
            Title("What is your name?")
            GlassField(name, { name = it }, "Your name")
            Gap(6.dp)
            PillButton("Start", Modifier.fillMaxWidth(), primary = true, enabled = name.isNotBlank()) {
                LegacyStore.ownerName = name
                if (LegacyStore.chatNames.isEmpty()) LegacyStore.chatNames = setOf(name.trim())
                onDone()
            }
        }
    }
}

@Composable
private fun Tabs() {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var tick by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf(
        Icons.Filled.Home to tx("Home"), Icons.Filled.Edit to tx("Memories"), Icons.Filled.Face to tx("Talk"),
        Icons.Filled.Lock to tx("Legacy"), Icons.Filled.Settings to tx("Settings"),
    )
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().padding(bottom = 78.dp)) {
            TabSwitch(tab, Modifier.fillMaxSize()) { t ->
                when (t) {
                    0 -> HomeScreen(tick) { tab = it }
                    1 -> MemoriesScreen(tick) { tick++ }
                    2 -> TalkScreen { tab = it }
                    3 -> LegacyScreen()
                    else -> SettingsScreen { tick++ }
                }
            }
        }
        GlassTabBar(tabs, tab, Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) { tab = it }
    }
}
