package id.huzro.core

/**
 * Privacy filter for what leaves the owner's private memory and enters a preserved identity snapshot.
 * A snapshot may outlive the owner and be read by others, so it keeps who the owner is (style, preferences, work,
 * relationships) and drops anything that could harm the owner or other people if read: credentials, identifiers,
 * contact and location details, health, money, and other people's private matters.
 * Works sentence by sentence (Indonesian and English): a sentence with a sensitive item is dropped as a whole.
 */
object PrivacyFilter {
    enum class Category { CREDENTIAL, SEED_PHRASE, FINANCIAL_ID, NATIONAL_ID, CONTACT, LOCATION, SECURITY_ANSWER, BIRTH_DATE, HEALTH, MONEY, THIRD_PARTY }

    private fun rx(vararg words: String) = Regex("(?i)(?<![\\p{L}])(" + words.joinToString("|") + ")(?![\\p{L}])")

    private val rules: List<Pair<Category, Regex>> = listOf(
        Category.CREDENTIAL to rx("password", "passwd", "passcode", "kata ?sandi", "sandi", "pin", "otp", "cvv", "cvc",
            "kode (?:verifikasi|keamanan|otp|akses)", "verification code", "security code", "login", "username"),
        Category.SEED_PHRASE to rx("seed(?: phrase)?", "mnemonic", "recovery phrase", "frasa (?:pemulihan|rahasia)", "private key", "kunci privat", "secret key"),
        Category.FINANCIAL_ID to rx("rekening", "no\\.? ?rek", "account number", "nomor akun", "iban", "swift", "kartu kredit", "kartu debit",
            "credit card", "debit card", "nomor kartu", "card number", "virtual account"),
        Category.NATIONAL_ID to rx("nik", "ktp", "npwp", "paspor", "passport", "kk", "kartu keluarga", "sim", "ssn", "social security", "nomor induk"),
        Category.CONTACT to rx("nomor (?:hp|wa|telepon|telp)", "no\\.? ?(?:hp|wa|telp)", "phone number", "whatsapp", "e-?mail", "surel"),
        Category.LOCATION to rx("alamat", "address", "jl\\.?", "jalan", "rt\\s*\\d+", "rw\\s*\\d+", "kode pos", "postal code", "zip code",
            "koordinat", "coordinates", "tinggal di", "i live at", "rumah saya di"),
        Category.SECURITY_ANSWER to rx("ibu kandung", "maiden name", "nama gadis ibu", "hewan peliharaan pertama", "first pet", "security question", "pertanyaan keamanan"),
        Category.BIRTH_DATE to rx("tanggal lahir", "tgl lahir", "lahir (?:pada|tanggal|tgl)", "date of birth", "born on", "dob", "ulang tahun saya"),
        Category.HEALTH to rx("diagnos\\w*", "didiagnosis", "penyakit", "sakit \\w+", "terapi", "therapy", "therapist", "psikiater", "psikolog",
            "psychiatr\\w*", "depresi", "depression", "anxiety", "kecemasan", "gangguan \\w+", "obat \\w+", "medication", "resep dokter",
            "rumah sakit", "hospital\\w*", "operasi", "surgery", "hamil", "pregnan\\w*", "hiv", "kanker", "cancer", "diabetes",
            "tumor", "stroke", "rehab\\w*", "kesehatan mental", "mental health"),
        Category.MONEY to rx("gaji", "salary", "income", "penghasilan", "pendapatan saya", "utang", "hutang", "debt", "pinjol", "pinjaman", "loan",
            "cicilan", "kredit macet", "saldo", "balance", "tabungan saya", "my savings", "net worth"),
        Category.THIRD_PARTY to rx("selingkuh", "affair", "cerai", "divorc\\w*", "cheat\\w* on", "hamil di luar", "rahasia (?:dia|nya|mereka)",
            "secret of", "told me (?:that|about)", "cerita (?:dia|kalau|bahwa)", "katanya dia", "jangan bilang siapa", "don'?t tell anyone"),
    )

    private val phone = Regex("(?:\\+62|\\b0)8\\d[\\d\\s-]{6,}\\d|\\+\\d{1,3}[\\s-]?\\d[\\d\\s-]{6,}\\d")
    private val email = Regex("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+")
    private val coordinates = Regex("-?\\d{1,3}\\.\\d{3,},\\s*-?\\d{1,3}\\.\\d{3,}")
    private val digitsLong = Regex("\\d[\\d\\s.-]{6,}\\d")
    private val dateNumeric = Regex("\\b\\d{1,2}[/.-]\\d{1,2}[/.-](?:19|20)\\d{2}\\b")
    // 12 or more plain lowercase words in a row looks like a wallet recovery phrase
    private val wordRun = Regex("(?:\\b[a-z]{3,8}\\b[ ,]+){11,}\\b[a-z]{3,8}\\b")

    /** The category of the first sensitive item in [text], or null. */
    fun category(text: String): Category? {
        if (SecretFilter.containsSecret(text)) return Category.CREDENTIAL
        if (wordRun.containsMatchIn(text)) return Category.SEED_PHRASE
        for ((c, r) in rules) if (r.containsMatchIn(text)) return c
        if (email.containsMatchIn(text) || phone.containsMatchIn(text)) return Category.CONTACT
        if (coordinates.containsMatchIn(text)) return Category.LOCATION
        if (dateNumeric.containsMatchIn(text)) return Category.BIRTH_DATE
        if (digitsLong.containsMatchIn(text)) return Category.FINANCIAL_ID
        return null
    }

    fun isSensitive(text: String) = category(text) != null

    // sentence ends: ! ? ; or a newline, or a full stop after a word of 3+ letters (so "Jl." and "No." do not split)
    private val split = Regex("(?<=\\p{L}{3}[.!?])\\s+|(?<=[!?;])\\s+|\\n")

    /** [text] without its sensitive sentences; remaining text is also redacted for keys, numbers and addresses. */
    fun clean(text: String): String =
        text.split(split).map { it.trim() }.filter { it.isNotEmpty() && !isSensitive(it) }
            .joinToString(" ") { SecretFilter.redact(it) }.trim()
}

/** What a snapshot is built from, assembled in one place so the app and the evaluation use the same code. */
object SnapshotComposer {
    data class Parts(val profile: String, val style: String, val memoryDigest: String, val preferences: String)

    /**
     * [styleText] is a written description of how the owner writes, [styleExamples] a few sample lines,
     * [preferences] short statements of what the owner prefers. All of them are cleaned before use.
     */
    fun compose(
        ownerName: String, memories: List<MemoryItem>, moments: List<Moment>,
        styleText: String?, styleExamples: String = "", preferences: List<String> = emptyList(),
    ): Parts {
        val style = styleText
            ?.let { it + "\n" + PrivacyFilter.clean(styleExamples) }
            ?.let { PrivacyFilter.clean(it) }?.take(1500).orEmpty().ifBlank { "Not enough samples yet." }
        val prefs = preferences.map { PrivacyFilter.clean(it) }.filter { it.isNotBlank() }
            .joinToString("; ").take(1000)
        val profile = memories.filter { (it.source == "chat" || it.certainty == Certainty.CONFIRMED) && it.privacy != Privacy.SENSITIVE }
            .sortedByDescending { it.importance }.map { PrivacyFilter.clean(it.text) }.filter { it.isNotBlank() }.take(8)
            .joinToString("; ").take(1500).ifBlank { ownerName }
        val digest = moments.mapNotNull { m ->
            val c = m.copy(title = PrivacyFilter.clean(m.title), text = PrivacyFilter.clean(m.text), place = PrivacyFilter.clean(m.place))
            if (c.title.isBlank() && c.text.isBlank()) null else c.line()
        }.joinToString("\n").take(2000)
        return Parts(profile, style, digest, prefs)
    }
}
