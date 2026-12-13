package id.huzro.shared

import android.content.Context
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/**
 * Two languages: English and Bahasa Indonesia. Kotlin tables (not Android resources),
 * so the language can change at runtime without changing the phone's locale.
 *
 * - tr("key")  looks up a keyed string.
 * - tx("English text") translates a plain English UI string through [IdText]; unknown text stays English.
 *   The shared components (Title, Body, Caption, PillButton, GlassChip, GlassToggle, GlassField, StatusLine)
 *   already call tx(), so most screens are translated without touching each call site.
 */
object I18n {
    const val PREF = "app_lang"

    /** Code -> display name (in that language itself). */
    val LANGS = listOf("en" to "English", "id" to "Bahasa Indonesia")

    @Volatile var lang: String = "en"

    var version by mutableIntStateOf(0)
        private set

    /** Saved choice; on first run follow the phone (Indonesian phone -> Indonesian, otherwise English). */
    fun load(ctx: Context) {
        val saved = ctx.getSharedPreferences("nuckelavee", Context.MODE_PRIVATE).getString(PREF, null)
        lang = saved?.takeIf { s -> LANGS.any { it.first == s } } ?: if (Locale.getDefault().language in setOf("id", "in")) "id" else "en"
    }

    fun set(ctx: Context, code: String) {
        if (LANGS.none { it.first == code }) return
        lang = code
        ctx.getSharedPreferences("nuckelavee", Context.MODE_PRIVATE).edit().putString(PREF, code).apply()
        version++
    }

    fun t(key: String): String = M[lang]?.get(key) ?: EN[key] ?: key

    /** Translate plain English UI text; reading [version] makes Compose redraw when the language changes. */
    fun x(text: String): String {
        @Suppress("UNUSED_VARIABLE") val v = version
        return if (lang == "id") extraId[text] ?: IdText.map[text] ?: text else text
    }

    private val extraId = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** An app adds Indonesian text for its own English UI strings (checked before the shared table). */
    fun addIndonesian(map: Map<String, String>) { extraId.putAll(map) }

    // ---------------------------------------------------------------- keyed strings
    private val EN = mapOf(
        "tabGeneral" to "General",
        "tabMemory" to "Memory & senses",
        "tabLimits" to "Limits",
        "tabVoice" to "Voice",
        "language" to "Language",
        "aiBrain" to "AI brain",
        "aiReady" to "AI is ready.",
        "aiNeeded" to "Add an AI API key so the clone can work.",
        "aiSetup" to "Set up AI brain",
        "display" to "Display",
        "simpleMode" to "Simple mode",
        "simpleModeDesc" to "Hide advanced cards. Turn off for the full view.",
        "permPhone" to "Phone, SMS & contacts",
        "permPhoneWhy" to "Calls, messages and contact lookup on your command.",
        "permCalendar" to "Calendar",
        "permCalendarWhy" to "Read and create events.",
        "permLocation" to "Location",
        "permLocationWhy" to "Answer \"where am I\" and location-based tasks.",
        "permCamera" to "Camera & photos",
        "permCameraWhy" to "Take photos and read images you choose.",
        "licNeeded" to "A valid license is required to continue.",
        "appTagline" to "Beyond Biological Existence.",
        // onboarding — welcome
        "obWelcomeTitle" to "Welcome to Huzro",
        "obWelcomeBody" to "A digital representation built while you live, from your identity, memories and experiences. It acts on your behalf within the limits you set, and lives in your Digital Home. A few quick steps before we begin.",
        "obStart" to "Get started",
        // language
        "obLangTitle" to "Choose your language",
        "obLangBody" to "You can change this later in Settings.",
        // permissions
        "obPermTitle" to "Permissions",
        "obPermBody" to "Huzro needs these to see and operate your phone. Nothing runs without your command.",
        "permNotif" to "Notifications",
        "permNotifWhy" to "Show the running service, task status and approval requests.",
        "permNotifListen" to "Notification access",
        "permNotifListenWhy" to "Read and act on notifications (e.g. reply to a chat).",
        "permOverlay" to "Display over other apps",
        "permOverlayWhy" to "The floating assistant and on-screen controls.",
        "permAccess" to "Accessibility service",
        "permAccessWhy" to "Read the screen and perform taps, typing and swipes.",
        "permBattery" to "Ignore battery optimization",
        "permBatteryWhy" to "Keep running in the background 24/7.",
        "permMic" to "Microphone",
        "permMicWhy" to "Voice commands and wake word (optional).",
        "permGrant" to "Grant",
        "permGranted" to "Granted",
        "permOpen" to "Open",
        "obPermNote" to "You can grant the rest later; some features stay off until you do.",
        // name
        "obNameTitle" to "What should Huzro call you?",
        "obNameHint" to "Your name",
        // terms + license
        "obTermsTitle" to "Terms & License",
        "obAgree" to "I have read and agree to the terms above.",
        "obAgreeBtn" to "Agree & continue",
        "obMustAgree" to "You must agree to the terms to use the app.",
        "licTitle" to "License",
        "licBody" to "This app may only be owned and operated by a holder of a valid license. A license is issued by the creator only and cannot be duplicated, transferred or shared. Enter your license key to activate.",
        "licDeviceId" to "Your device ID (give this to the creator to get a key):",
        "licKeyHint" to "License key",
        "licActivate" to "Activate",
        "licCopy" to "Copy",
        "licInvalid" to "Invalid license key for this device.",
        "licOk" to "License activated.",
        "licCopied" to "Device ID copied.",
        "clause1" to "Open source. Huzro is free software under the GNU AGPL-3.0 licence. Source code: github.com/inrswnn/Huzro",
        "clause2" to "Lawful use. The creator does not build this app for surveillance/spying or any illegal act prohibited by law, and the user likewise may not use it for such purposes.",
        "clause3" to "Consent & privacy. Automation runs only on the user's command and approval. The user is fully responsible for the data and actions carried out on their device.",
        "clause4" to "Your rights. You may use, study, modify and share Huzro. If you distribute a modified version or run it as a service for others, you must publish its source under the same licence (AGPL-3.0).",
        "clause5" to "No warranty. The app is provided \"as is\" without warranty; the creator is not liable for any loss arising from misuse.",
        "clause6" to "Compliance. By continuing, you declare that you will comply with applicable law and accept all of the above terms.",
        // nav
        "navHome" to "Home", "navActivity" to "Activity", "navAgents" to "Agents", "navMemory" to "Memory", "navSettings" to "Settings",
        "subControl" to "Control", "subLimits" to "Limits", "subMemory" to "Memory", "subVoice" to "Voice",
        // common
        "save" to "Save", "cancel" to "Cancel", "delete" to "Delete", "add" to "Add", "start" to "Start",
        "stop" to "Stop", "test" to "Test", "back" to "Back", "next" to "Next", "skip" to "Skip", "done" to "Done",
        // home
        "homeHi" to "Hello", "homeReady" to "Your digital representation is ready.", "homeAsk" to "Give a command…",
        "homeSend" to "Run", "stateIdle" to "Idle", "stateThinking" to "Thinking", "stateWorking" to "Working",
        "stateWaiting" to "Waiting for approval", "stateDone" to "Done", "stateError" to "Error",
        // ---- new in 0.12: onboarding v2, guide, sideload help
        //NEWEN
    )

    private val ID = mapOf(
        "tabGeneral" to "Umum",
        "tabMemory" to "Ingatan & indra",
        "tabLimits" to "Batasan",
        "tabVoice" to "Suara",
        "language" to "Bahasa",
        "aiBrain" to "Otak AI",
        "aiReady" to "AI siap.",
        "aiNeeded" to "Tambahkan API key AI agar clone bisa bekerja.",
        "aiSetup" to "Atur otak AI",
        "display" to "Tampilan",
        "simpleMode" to "Mode sederhana",
        "simpleModeDesc" to "Sembunyikan kartu lanjutan. Matikan untuk tampilan lengkap.",
        "permPhone" to "Telepon, SMS & kontak",
        "permPhoneWhy" to "Panggilan, pesan, dan cari kontak atas perintah Anda.",
        "permCalendar" to "Kalender",
        "permCalendarWhy" to "Membaca dan membuat acara.",
        "permLocation" to "Lokasi",
        "permLocationWhy" to "Menjawab \"di mana saya\" dan tugas berbasis lokasi.",
        "permCamera" to "Kamera & foto",
        "permCameraWhy" to "Mengambil foto dan membaca gambar pilihan Anda.",
        "licNeeded" to "Lisensi sah wajib untuk melanjutkan.",
        "appTagline" to "Beyond Biological Existence.",
        "obWelcomeTitle" to "Selamat datang di Huzro",
        "obWelcomeBody" to "Representasi digital yang dibangun selama Anda hidup, dari identitas, memori, dan pengalaman Anda. Bertindak atas nama Anda dalam batas yang Anda tentukan, dan tinggal di Digital Home Anda. Beberapa langkah singkat sebelum mulai.",
        "obStart" to "Mulai",
        "obLangTitle" to "Pilih bahasa",
        "obLangBody" to "Bisa diubah nanti di Setelan.",
        "obPermTitle" to "Perizinan",
        "obPermBody" to "Huzro butuh izin ini untuk melihat dan mengoperasikan HP. Tidak ada yang berjalan tanpa perintah Anda.",
        "permNotif" to "Notifikasi",
        "permNotifWhy" to "Menampilkan layanan berjalan, status tugas, dan permintaan persetujuan.",
        "permNotifListen" to "Akses notifikasi",
        "permNotifListenWhy" to "Membaca & menindak notifikasi (mis. balas chat).",
        "permOverlay" to "Tampil di atas aplikasi lain",
        "permOverlayWhy" to "Asisten mengambang & kontrol di layar.",
        "permAccess" to "Layanan aksesibilitas",
        "permAccessWhy" to "Membaca layar dan melakukan ketuk, ketik, geser.",
        "permBattery" to "Abaikan optimasi baterai",
        "permBatteryWhy" to "Tetap berjalan di latar 24/7.",
        "permMic" to "Mikrofon",
        "permMicWhy" to "Perintah suara & wake word (opsional).",
        "permGrant" to "Izinkan",
        "permGranted" to "Diizinkan",
        "permOpen" to "Buka",
        "obPermNote" to "Sisanya bisa diberikan nanti; sebagian fitur mati sampai diizinkan.",
        "obNameTitle" to "Huzro memanggil Anda siapa?",
        "obNameHint" to "Nama Anda",
        "obTermsTitle" to "Syarat & Lisensi",
        "obAgree" to "Saya telah membaca dan menyetujui ketentuan di atas.",
        "obAgreeBtn" to "Setuju & lanjut",
        "obMustAgree" to "Anda harus menyetujui ketentuan untuk memakai aplikasi.",
        "licTitle" to "Lisensi",
        "licBody" to "Aplikasi ini hanya boleh dimiliki dan dioperasikan oleh pemegang lisensi sah. Lisensi hanya diterbitkan oleh kreator dan tidak dapat digandakan, dipindahtangankan, atau dibagikan. Masukkan kunci lisensi untuk mengaktifkan.",
        "licDeviceId" to "ID perangkat Anda (berikan ke kreator untuk memperoleh kunci):",
        "licKeyHint" to "Kunci lisensi",
        "licActivate" to "Aktifkan",
        "licCopy" to "Salin",
        "licInvalid" to "Kunci lisensi tidak sah untuk perangkat ini.",
        "licOk" to "Lisensi aktif.",
        "licCopied" to "ID perangkat disalin.",
        "clause1" to "Sumber terbuka. Huzro adalah perangkat lunak bebas dengan lisensi GNU AGPL-3.0. Kode sumber: github.com/inrswnn/Huzro",
        "clause2" to "Penggunaan sah. Kreator tidak membuat aplikasi ini untuk memata-matai atau tindakan ilegal apa pun yang dilarang peraturan perundang-undangan, dan pengguna pun dilarang memakainya untuk tujuan tersebut.",
        "clause3" to "Persetujuan & privasi. Otomasi hanya berjalan atas perintah dan persetujuan pengguna. Pengguna bertanggung jawab penuh atas data dan tindakan yang dijalankan di perangkatnya.",
        "clause4" to "Hak Anda. Anda boleh memakai, mempelajari, mengubah, dan membagikan Huzro. Jika Anda menyebarkan versi yang diubah atau menjalankannya sebagai layanan untuk orang lain, kode sumbernya wajib dibuka dengan lisensi yang sama (AGPL-3.0).",
        "clause5" to "Tanpa jaminan. Aplikasi disediakan \"apa adanya\" tanpa jaminan; kreator tidak bertanggung jawab atas kerugian akibat penyalahgunaan.",
        "clause6" to "Kepatuhan. Dengan melanjutkan, Anda menyatakan tunduk pada hukum yang berlaku dan menerima seluruh ketentuan di atas.",
        "navHome" to "Beranda", "navActivity" to "Aktivitas", "navAgents" to "Agen", "navMemory" to "Memori", "navSettings" to "Setelan",
        "subControl" to "Kontrol", "subLimits" to "Batasan", "subMemory" to "Memori", "subVoice" to "Suara",
        "save" to "Simpan", "cancel" to "Batal", "delete" to "Hapus", "add" to "Tambah", "start" to "Mulai",
        "stop" to "Stop", "test" to "Tes", "back" to "Kembali", "next" to "Lanjut", "skip" to "Lewati", "done" to "Selesai",
        "homeHi" to "Halo", "homeReady" to "Representasi digital Anda siap.", "homeAsk" to "Beri perintah…",
        "homeSend" to "Jalankan", "stateIdle" to "Siaga", "stateThinking" to "Berpikir", "stateWorking" to "Bekerja",
        "stateWaiting" to "Menunggu persetujuan", "stateDone" to "Selesai", "stateError" to "Galat",
        //NEWID
    )

    private val M = mapOf("en" to EN, "id" to ID)
}

/** Forces a recompose when the language changes. */
val LocalLang = compositionLocalOf { "en" }

/** Shortcut: tr("key"). */
fun tr(key: String): String = I18n.t(key)

/** Shortcut: tx("English text") -> current language. */
fun tx(text: String): String = I18n.x(text)
