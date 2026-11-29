package id.nuckelavee.core

/** Tingkat persepsi layar; urutan = kekayaan data (dan biaya/privasi). */
enum class Perception {
    /** Struktur UI dari aksesibilitas: teks, posisi, status. Murah, tanpa gambar. */
    TREE,
    /** + OCR di HP pada tangkapan layar (gambar tidak keluar dari perangkat). */
    OCR,
    /** + tangkapan layar dikirim ke model visi (cloud atau lokal self-hosted). */
    VISION;

    fun next(): Perception = values()[minOf(ordinal + 1, values().size - 1)]
    fun coerceAtMost(max: Perception): Perception = if (ordinal > max.ordinal) max else this
}

enum class PerceptionMode { AUTO, TREE_ONLY, OCR_ONLY, VISION_ALWAYS }

/** OFF: tidak ada gambar ke model; LOCAL_ONLY: hanya ke model lokal; ANY: cloud boleh. */
enum class VisionPolicy { OFF, LOCAL_ONLY, ANY }

data class OcrBlock(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int)

/** Apakah struktur UI cukup untuk memutuskan aksi? Bila tidak, naik ke OCR/visi. */
object ScreenSufficiency {
    private val opaqueViews = Regex("(?i)(WebView|SurfaceView|GLSurface|TextureView|FlutterView|Canvas|UnityPlayer|Game)")

    fun ok(s: ScreenSnapshot): Boolean {
        if (s.hasPasswordField) return true // tidak naik tingkat pada layar sensitif
        val els = s.elements
        if (els.size < 3) return false
        val interactive = els.filter { it.clickable || it.editable }
        if (interactive.size >= 3 && interactive.count { it.label.isBlank() && it.idName.isBlank() }.toDouble() / interactive.size > 0.5) return false
        val screenArea = s.width.toLong() * s.height
        if (screenArea > 0) {
            for (big in els.filter { opaqueViews.containsMatchIn(it.cls) && it.area >= screenArea * 0.4 }) {
                val inside = els.count { it !== big && it.label.isNotBlank() && it.centerX in big.left..big.right && it.centerY in big.top..big.bottom }
                if (inside < 5) return false
            }
        }
        return true
    }
}

/** Menggabungkan hasil OCR ke elemen layar; blok yang sudah terwakili struktur UI diabaikan. */
fun ScreenSnapshot.mergeOcr(blocks: List<OcrBlock>): ScreenSnapshot {
    if (hasPasswordField) return this
    fun norm(t: String) = t.lowercase().filter { it.isLetterOrDigit() }
    val known = elements.filter { it.label.isNotBlank() }
    val out = elements.toMutableList()
    for (b in blocks) {
        val t = b.text.trim(); if (t.length < 2 || SecretFilter.containsSecret(t)) continue
        val cx = (b.left + b.right) / 2; val cy = (b.top + b.bottom) / 2
        val dup = known.any { e -> cx in e.left..e.right && cy in e.top..e.bottom && (norm(e.label).contains(norm(t)) || norm(t).contains(norm(e.label))) }
        if (dup || out.size >= 160) continue
        out += ScreenElement(out.size + 1, t.take(80), "ocr", "", true, false, false, false, b.left, b.top, b.right, b.bottom, fromOcr = true)
    }
    return copy(elements = out)
}
