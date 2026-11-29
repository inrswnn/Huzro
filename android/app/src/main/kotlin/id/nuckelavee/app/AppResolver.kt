package id.nuckelavee.app

import android.content.Context
import android.content.Intent

/** Daftar aplikasi terpasang + pencarian nama ("wa", "shopee", "Instagram") ke paket. */
object AppResolver {
    data class AppInfo(val label: String, val pkg: String)

    @Volatile private var cache: List<AppInfo> = emptyList()
    @Volatile private var cacheAt = 0L

    private val aliases = mapOf(
        "wa" to "WhatsApp", "whatsapp" to "WhatsApp", "whatsap" to "WhatsApp",
        "wa bisnis" to "WhatsApp Business", "wa business" to "WhatsApp Business", "wab" to "WhatsApp Business",
        "ig" to "Instagram", "insta" to "Instagram", "fb" to "Facebook", "yt" to "YouTube", "youtube" to "YouTube",
        "tele" to "Telegram", "tg" to "Telegram", "tt" to "TikTok", "tiktok" to "TikTok", "tokped" to "Tokopedia",
        "gmaps" to "Maps", "maps" to "Maps", "setelan" to "Settings", "pengaturan" to "Settings", "kamera" to "Camera",
        "galeri" to "Gallery", "kalkulator" to "Calculator", "jam" to "Clock",
    )

    fun apps(ctx: Context): List<AppInfo> {
        val now = System.currentTimeMillis()
        if (cache.isNotEmpty() && now - cacheAt < 5 * 60_000) return cache
        val pm = ctx.packageManager
        val list = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { AppInfo(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.pkg }.sortedBy { it.label.lowercase() }
        cache = list; cacheAt = now
        return list
    }

    fun label(ctx: Context, pkg: String): String = apps(ctx).firstOrNull { it.pkg == pkg }?.label ?: pkg.substringAfterLast('.')

    fun resolve(ctx: Context, query: String): AppInfo? {
        val raw = query.trim()
        if (raw.isEmpty()) return null
        val q = aliases[raw.lowercase()] ?: raw
        val alt = if (q.equals("WhatsApp Business", true)) "WA Business" else q
        val apps = apps(ctx)
        return apps.firstOrNull { it.pkg.equals(raw, true) }
            ?: apps.firstOrNull { it.label.equals(q, true) || it.label.equals(alt, true) }
            ?: apps.firstOrNull { it.label.startsWith(q, true) }
            ?: apps.firstOrNull { it.label.contains(q, true) }
            ?: apps.firstOrNull { it.pkg.contains(q.lowercase().replace(" ", ""), true) }
    }

    /** Buka aplikasi. Dibuka dari konteks layanan aksesibilitas bila ada (lolos batasan buka-dari-latar-belakang). */
    fun launch(ctx: Context, query: String): AppInfo? {
        val info = resolve(ctx, query) ?: return null
        val starter: Context = NuckelaveeAccessibilityService.instance ?: ctx
        val i = ctx.packageManager.getLaunchIntentForPackage(info.pkg) ?: return null
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        starter.startActivity(i)
        return info
    }
}

/** Perintah sederhana yang dikerjakan langsung tanpa AI: "buka wa", "home", "kembali". */
object FastPath {
    private val OPEN = Regex(
        "(?i)^\\s*(?:tolong\\s+|coba\\s+)?(?:buka|bukain|open|jalankan|launch)\\s+(?:aplikasi\\s+|app\\s+|apk\\s+)?(.+?)(?:\\s+(?:aja|saja|dong|ya|yah|sekarang))*\\s*[.!]*\\s*$",
    )
    private val HOME = Regex("(?i)^\\s*(?:ke\\s+)?(?:home|beranda|layar utama)(?:\\s+aja)?\\s*$")
    private val BACK = Regex("(?i)^\\s*(?:back|kembali|balik)(?:\\s+aja)?\\s*$")
    private val MULTI = Regex("(?i)\\b(lalu|terus|kemudian|habis itu|setelah itu|sesudah itu|dan|trus|abis itu)\\b|[,;\\n]")

    /** Return pesan hasil bila tertangani, null bila perlu agen AI. */
    fun handle(ctx: Context, text: String): String? {
        val svc = NuckelaveeAccessibilityService.instance
        if (HOME.matches(text)) return if (svc?.home() == true) "Back to home screen" else null
        if (BACK.matches(text)) return if (svc?.back() == true) "Back button pressed" else null
        if (MULTI.containsMatchIn(text)) return null
        val m = OPEN.matchEntire(text) ?: return null
        return AppResolver.launch(ctx, m.groupValues[1])?.let { "Opening ${it.label}" }
    }

    /** Tugas satu langkah (tanpa kata sambung) tidak perlu dianalisis Intent Engine dulu. */
    fun isSimple(text: String) = text.length <= 80 && !MULTI.containsMatchIn(text)
}
