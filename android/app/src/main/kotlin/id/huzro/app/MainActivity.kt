package id.huzro.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import rikka.shizuku.Shizuku

/** Light theme: green and white. */
val MonoColors = lightColorScheme(
    primary = Color(0xFF0F8A45), onPrimary = Color.White,
    primaryContainer = Color(0xFFD7F2E2), onPrimaryContainer = Color(0xFF0E2A1C),
    secondary = Color(0xFF3D5A4A), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE3EFE8), onSecondaryContainer = Color(0xFF0E2A1C),
    tertiary = Color(0xFF587062), onTertiary = Color.White,
    background = Color(0xFFF2F8F4), onBackground = Color(0xFF0E2A1C),
    surface = Color.White, onSurface = Color(0xFF0E2A1C),
    surfaceVariant = Color(0xFFE6EFE9), onSurfaceVariant = Color(0xFF3D5A4A),
    outline = Color(0xFF9DB3A6), outlineVariant = Color(0xFFD3E0D8),
    error = Color(0xFFC62828), onError = Color.White,
)

class MainActivity : ComponentActivity() {
    private var refresh by mutableIntStateOf(0)
    private val shizukuListener = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh++ }

    override fun onResume() { super.onResume(); refresh++ }

    override fun onDestroy() {
        runCatching { Shizuku.removeRequestPermissionResultListener(shizukuListener) }
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val app = application as HuzroApp
        I18n.load(this)
        runCatching { Shizuku.addRequestPermissionResultListener(shizukuListener) }
        setContent {
            @Suppress("UNUSED_EXPRESSION") I18n.version // observe: changing the language recomposes the whole UI
            MaterialTheme(colorScheme = MonoColors) {
              CompositionLocalProvider(LocalContentColor provides MonoColors.onBackground) {
                var onboarded by rememberSaveable { mutableStateOf(!needsOnboarding(this@MainActivity)) }
                if (!onboarded) {
                    Onboarding(this@MainActivity) {
                        if (app.prefs().getBoolean("service_wanted", true) && !KeepAliveService.running) runCatching { KeepAliveService.start(this@MainActivity) }
                        onboarded = true; refresh++
                    }
                } else {
                    LaunchedEffect(Unit) {
                        if (app.prefs().getBoolean("service_wanted", true) && !KeepAliveService.running) runCatching { KeepAliveService.start(this@MainActivity) }
                    }
                    val tabs = listOf(
                        Icons.Filled.Home to tr("navHome"), Icons.Filled.DateRange to tr("navActivity"), Icons.Filled.Star to tr("navAgents"),
                        Icons.Filled.Face to tr("navMemory"), Icons.Filled.Settings to tr("navSettings"),
                    )
                    LiquidBackground {
                        var tab by rememberSaveable { mutableIntStateOf(0) }
                        Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                            Box(Modifier.fillMaxSize().padding(bottom = 78.dp)) {
                                TabSwitch(tab, Modifier.fillMaxSize()) { t ->
                                    when (t) {
                                        0 -> HomeScreen(this@MainActivity, app, refresh, onNavigate = { tab = it }) { refresh++ }
                                        1 -> ActivityHub(this@MainActivity, app, refresh)
                                        2 -> AgentsScreen(app, refresh)
                                        3 -> TwinScreen(app, refresh, onNavigate = { tab = it })
                                        else -> SettingsScreen(this@MainActivity, app, refresh, onNavigate = { tab = it })
                                    }
                                }
                            }
                            GlassTabBar(tabs, tab, Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) { tab = it }
                        }
                        GlobalDialogs()
                    }
                }
              }
            }
        }
    }
}
