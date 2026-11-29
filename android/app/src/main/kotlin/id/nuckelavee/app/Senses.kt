package id.nuckelavee.app

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import id.nuckelavee.core.MomentKind
import id.nuckelavee.core.ModelRequest
import id.nuckelavee.core.ModelTask
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/** Memasang semua indra (data milik pemilik sendiri). */
object Senses {
    fun install(app: NuckelaveeApp) {
        runCatching { BluetoothSense.register(app) }.onFailure { AppLog.e("Bluetooth sense failed", it) }
        runCatching { MediaSense.register(app) }.onFailure { AppLog.e("Photo sense failed", it) }
    }
}

/** Indra Bluetooth generik: perangkat apa pun yang tersambung/terputus jadi momen (jam, earbuds, mobil, speaker). */
object BluetoothSense {
    private var receiver: BroadcastReceiver? = null

    fun register(app: NuckelaveeApp) {
        if (receiver != null) return
        receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (!app.prefs().getBoolean("sense_bt", true)) return
                val dev = runCatching { intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) }.getOrNull() ?: return
                val name = runCatching { dev.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: dev.address ?: "device"
                when (intent.action) {
                    BluetoothDevice.ACTION_ACL_CONNECTED ->
                        app.lifelog.add(MomentKind.DEVICE, "Connected: $name", source = "bluetooth")?.also { app.markLifelog() }
                    BluetoothDevice.ACTION_ACL_DISCONNECTED ->
                        app.lifelog.add(MomentKind.DEVICE, "Disconnected: $name", source = "bluetooth")?.also { app.markLifelog() }
                }
            }
        }
        app.registerReceiver(receiver, IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED); addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        })
    }

    /** Perangkat yang sudah dipasangkan (bonded) untuk ditampilkan di UI. */
    fun bonded(ctx: Context): List<String> = runCatching {
        if (ctx.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED) return emptyList()
        val mgr = ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        (mgr?.adapter ?: BluetoothAdapter.getDefaultAdapter())?.bondedDevices?.mapNotNull { runCatching { it.name }.getOrNull() }.orEmpty()
    }.getOrDefault(emptyList())
}

/** Indra penglihatan: foto baru (kamera, kacamata yang sync ke galeri, screenshot) jadi momen. Tanpa pengenalan wajah. */
object MediaSense {
    private var observer: ContentObserver? = null
    @Volatile private var lastSeen = 0L

    fun register(app: NuckelaveeApp) {
        if (observer != null) return
        lastSeen = app.prefs().getLong("media_last", System.currentTimeMillis() / 1000)
        observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                if (!app.prefs().getBoolean("sense_photos", false)) return
                Thread { runCatching { scan(app) } }.start()
            }
        }
        runCatching { app.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer!!) }
    }

    private fun scan(app: NuckelaveeApp) {
        val col = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.BUCKET_DISPLAY_NAME, MediaStore.Images.Media.DISPLAY_NAME)
        val sel = "${MediaStore.Images.Media.DATE_ADDED} > ?"
        app.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, col, sel, arrayOf(lastSeen.toString()),
            "${MediaStore.Images.Media.DATE_ADDED} ASC")?.use { c ->
            val idI = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val dI = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val bI = c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
            var count = 0
            while (c.moveToNext() && count < 20) {
                val id = c.getLong(idI); val added = c.getLong(dI); val bucket = runCatching { c.getString(bI) }.getOrNull().orEmpty()
                lastSeen = maxOf(lastSeen, added)
                val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
                val where = if (bucket.isNotBlank()) " ($bucket)" else ""
                val m = app.lifelog.add(MomentKind.SEEN, "New photo$where", source = bucket.ifBlank { "galeri" }, ref = uri.toString(), at = added * 1000)
                if (m != null) { app.markLifelog(); count++
                    if (app.prefs().getBoolean("sense_photo_caption", false)) caption(app, uri, m.id)
                }
            }
            if (count > 0) app.flushLifelog()
            app.prefs().edit().putLong("media_last", lastSeen).apply()
        }
    }

    /** Deskripsi isi foto milik pemilik dengan model vision (opsional). Tidak mengenali identitas orang. */
    private fun caption(app: NuckelaveeApp, uri: Uri, momentId: String) {
        if (!ProviderCatalog.hasUsable(app) { it.vision }) return
        Thread {
            runCatching {
                val jpeg = downscale(app, uri) ?: return@runCatching
                kotlinx.coroutines.runBlocking {
                    val router = ProviderCatalog.router(app)
                    val sys = "Describe this photo in 1 short English sentence (place/object/scene). DO NOT guess the identity or name of any person. If people are present, just say 'people present' without guessing who."
                    val desc = router.complete(ModelRequest(sys, "The owner\u2019s photo.", image = jpeg, task = ModelTask.VISION)).trim().take(200)
                    if (desc.isNotBlank()) { app.lifelog.updateText(momentId, desc); app.markLifelog(); app.flushLifelog() }
                }
            }.onFailure { AppLog.e("Photo description failed", it) }
        }.start()
    }

    private fun downscale(ctx: Context, uri: Uri, max: Int = 768): ByteArray? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (bounds.outWidth / sample > max || bounds.outHeight / sample > max) sample *= 2
        val opt = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp: Bitmap = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opt) } ?: return null
        ByteArrayOutputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it); it.toByteArray() }
    }.getOrNull()
}

/** Indra kesehatan universal via Health Connect: semua merek wearable yang sync ke Health Connect. */
object HealthSense {
    val PERMS = setOf(
        HealthPermission.getReadPermission(StepsRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(SleepSessionRecord::class),
        HealthPermission.getReadPermission(ExerciseSessionRecord::class),
        HealthPermission.getReadPermission(DistanceRecord::class),
        HealthPermission.getReadPermission(TotalCaloriesBurnedRecord::class),
    )

    fun status(ctx: Context): Int = runCatching { HealthConnectClient.getSdkStatus(ctx) }.getOrDefault(HealthConnectClient.SDK_UNAVAILABLE)
    fun available(ctx: Context) = status(ctx) == HealthConnectClient.SDK_AVAILABLE
    fun client(ctx: Context): HealthConnectClient? = runCatching { HealthConnectClient.getOrCreate(ctx) }.getOrNull()
    fun permissionContract() = PermissionController.createRequestPermissionResultContract()

    suspend fun granted(ctx: Context): Boolean = runCatching {
        client(ctx)?.permissionController?.getGrantedPermissions()?.containsAll(PERMS) == true
    }.getOrDefault(false)

    private fun startOfDay(): Instant = ZonedDateTime.now(ZoneId.systemDefault()).toLocalDate().atStartOfDay(ZoneId.systemDefault()).toInstant()

    /** Ringkasan kesehatan hari ini; null bila belum siap/diizinkan. */
    suspend fun summaryToday(ctx: Context): String? {
        val c = client(ctx) ?: return null
        if (!granted(ctx)) return null
        val range = TimeRangeFilter.between(startOfDay(), Instant.now())
        val parts = mutableListOf<String>()
        runCatching {
            val agg = c.aggregate(AggregateRequest(setOf(StepsRecord.COUNT_TOTAL, DistanceRecord.DISTANCE_TOTAL, TotalCaloriesBurnedRecord.ENERGY_TOTAL), range))
            agg[StepsRecord.COUNT_TOTAL]?.let { parts += "$it steps" }
            agg[DistanceRecord.DISTANCE_TOTAL]?.let { parts += String.format(java.util.Locale.US, "%.2f km", it.inKilometers) }
            agg[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.let { parts += "${it.inKilocalories.toInt()} kkal" }
        }
        runCatching {
            val hr = c.readRecords(ReadRecordsRequest(HeartRateRecord::class, range)).records
            hr.flatMap { it.samples }.lastOrNull()?.let { parts += "heart rate ${it.beatsPerMinute} bpm" }
        }
        runCatching {
            val sleep = c.readRecords(ReadRecordsRequest(SleepSessionRecord::class, TimeRangeFilter.between(startOfDay().minusSeconds(43200), Instant.now()))).records
            sleep.lastOrNull()?.let { s ->
                val mins = java.time.Duration.between(s.startTime, s.endTime).toMinutes()
                parts += "sleep ${mins / 60}h ${mins % 60}m"
            }
        }
        runCatching {
            val ex = c.readRecords(ReadRecordsRequest(ExerciseSessionRecord::class, range)).records
            ex.lastOrNull()?.let { parts += "exercise: ${it.title ?: "session"}" }
        }
        return if (parts.isEmpty()) null else parts.joinToString(" • ")
    }

    /** Poll harian: catat ringkasan kesehatan sebagai momen (sekali per jam, hemat). */
    suspend fun poll(app: NuckelaveeApp) {
        if (!app.prefs().getBoolean("sense_health", false) || !available(app)) return
        val last = app.prefs().getLong("health_poll", 0)
        if (System.currentTimeMillis() - last < 3_600_000) return
        app.prefs().edit().putLong("health_poll", System.currentTimeMillis()).apply()
        val s = summaryToday(app) ?: return
        app.lifelog.add(MomentKind.HEALTH, "Today\u2019s health", s, source = "health connect")?.also { app.markLifelog(); app.flushLifelog() }
    }
}
