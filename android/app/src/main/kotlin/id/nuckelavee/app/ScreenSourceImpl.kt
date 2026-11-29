package id.nuckelavee.app

import android.graphics.Bitmap
import id.nuckelavee.core.*
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/** OCR di perangkat (ML Kit, model bawaan): gambar TIDAK dikirim ke mana pun. */
object OcrEngine {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    suspend fun read(bmp: Bitmap): List<OcrBlock> = suspendCancellableCoroutine { cont ->
        recognizer.process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { t ->
                cont.resume(t.textBlocks.flatMap { it.lines }.mapNotNull { l ->
                    l.boundingBox?.let { OcrBlock(l.text, it.left, it.top, it.right, it.bottom) }
                })
            }
            .addOnFailureListener { cont.resume(emptyList()) }
    }
}

/**
 * Sumber layar bertingkat:
 *  TREE   = struktur aksesibilitas saja
 *  OCR    = + tangkapan layar diproses OCR di HP (gambar dibuang)
 *  VISION = + gambar JPEG dilampirkan untuk model visi
 * Tangkapan: takeScreenshot (Android 11+), cadangan MediaProjection bila sudah diizinkan.
 */
class AccessibilityScreenSource(private val app: NuckelaveeApp) : ScreenSource {
    override suspend fun capture(level: Perception): ScreenSnapshot? {
        val svc = NuckelaveeAccessibilityService.instance ?: return null
        val tree = svc.snapshotTree() ?: return null
        if (level == Perception.TREE || tree.hasPasswordField || tree.packageName in app.blockedPackages()) return tree
        val bmp = OverlayService.hiddenWhile { svc.captureBitmap() } ?: ProjectionService.grab()
            ?: ShizukuBridge.screencapPng()?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
            ?: return tree // gagal -> tetap pakai struktur UI

        val ocr = OcrEngine.read(downscale(bmp, 1600))
        val ref = downscale(bmp, 1600)
        val sx = tree.width.toDouble() / ref.width; val sy = tree.height.toDouble() / ref.height
        val blocks = ocr.map { OcrBlock(it.text, (it.left * sx).toInt(), (it.top * sy).toInt(), (it.right * sx).toInt(), (it.bottom * sy).toInt()) }
        val merged = tree.mergeOcr(blocks).copy(level = level)
        if (level != Perception.VISION) return merged

        val small = downscale(bmp, 1024)
        val out = ByteArrayOutputStream(); small.compress(Bitmap.CompressFormat.JPEG, 70, out)
        return merged.copy(screenshotJpeg = out.toByteArray(), shotWidth = small.width, shotHeight = small.height)
    }

    private fun downscale(b: Bitmap, maxSide: Int): Bitmap {
        val s = maxSide.toFloat() / maxOf(b.width, b.height)
        return if (s >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * s).toInt(), (b.height * s).toInt(), true)
    }
}
