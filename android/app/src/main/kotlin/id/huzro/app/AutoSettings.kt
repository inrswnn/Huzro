package id.huzro.app

import id.huzro.core.AutoFeature
import id.huzro.core.Autonomy

/** Owner's choice per feature: follow the main setting, always ask, or automatic (no asking). */
object AutoSettings {
    const val GLOBAL = "global"; const val ASK = "ask"; const val AUTO = "auto"

    val FEATURES = listOf(
        AutoFeature.CS_REPLIES to "Customer replies",
        AutoFeature.POSTING to "Posting",
        AutoFeature.APP_COMMANDS to "Your commands in apps",
        AutoFeature.SCHEDULED to "Schedules & routines",
    )

    private fun key(f: AutoFeature) = if (f == AutoFeature.CS_REPLIES) "autopilot_mode" else "auto_mode_" + f.name.lowercase()

    fun global(app: HuzroApp) = app.prefs().getString("auto_mode_global", ASK) == AUTO
    fun setGlobal(app: HuzroApp, auto: Boolean) {
        app.prefs().edit().putString("auto_mode_global", if (auto) AUTO else ASK).apply()
        AppLog.i("Main mode: ${if (auto) "automatic" else "ask first"}")
    }

    fun override(app: HuzroApp, f: AutoFeature): String =
        app.prefs().getString(key(f), GLOBAL)?.takeIf { it == ASK || it == AUTO || it == GLOBAL } ?: GLOBAL
    fun setOverride(app: HuzroApp, f: AutoFeature, v: String) {
        app.prefs().edit().putString(key(f), v).apply()
        AppLog.i("${f.name.lowercase()}: $v")
    }

    /** Effective choice. The "Permission" autonomy mode always asks. */
    fun isAuto(app: HuzroApp, f: AutoFeature): Boolean {
        if (app.autonomy == Autonomy.PERMISSION) return false
        return when (override(app, f)) { AUTO -> true; ASK -> false; else -> global(app) }
    }
}
