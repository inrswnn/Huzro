package id.nuckelavee.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * Cadangan tangkapan layar via MediaProjection (untuk Android 10 atau bila takeScreenshot gagal).
 * Memerlukan persetujuan pengguna (dialog sistem) dan menampilkan indikator rekam layar.
 */
class ProjectionService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("proj", "Screen capture", NotificationManager.IMPORTANCE_LOW))
        startForeground(3, Notification.Builder(this, "proj").setContentTitle("Huzro can see the screen")
            .setSmallIcon(android.R.drawable.ic_menu_view).build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION") val data = intent?.getParcelableExtra<Intent>("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }
        runCatching { setup(code, data) }.onFailure { stopSelf() }
        return START_NOT_STICKY
    }

    private fun setup(code: Int, data: Intent) {
        val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
        p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { release() } }, Handler(Looper.getMainLooper()))
        val dm = resources.displayMetrics
        val r = ImageReader.newInstance(dm.widthPixels, dm.heightPixels, PixelFormat.RGBA_8888, 2)
        display = p.createVirtualDisplay("nuck", dm.widthPixels, dm.heightPixels, dm.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null)
        projection = p; reader = r
    }

    private fun release() { display?.release(); reader?.close(); reader = null; projection = null; last = null }

    override fun onDestroy() { runCatching { projection?.stop() }; release(); super.onDestroy() }

    companion object {
        @Volatile private var reader: ImageReader? = null
        @Volatile private var last: Bitmap? = null
        fun active() = reader != null

        /** Bingkai terbaru; bila belum ada bingkai baru, memakai bingkai terakhir. */
        fun grab(): Bitmap? {
            val r = reader ?: return null
            val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: return last
            try {
                val plane = img.planes[0]
                val rowPad = plane.rowStride - plane.pixelStride * img.width
                val full = Bitmap.createBitmap(img.width + rowPad / plane.pixelStride, img.height, Bitmap.Config.ARGB_8888)
                full.copyPixelsFromBuffer(plane.buffer)
                last = Bitmap.createBitmap(full, 0, 0, img.width, img.height)
            } finally { img.close() }
            return last
        }
    }
}
