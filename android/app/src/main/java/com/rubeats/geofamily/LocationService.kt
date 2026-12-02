package com.rubeats.geofamily

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.BatteryManager
import android.os.Build
import android.os.HandlerThread
import android.os.IBinder
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import org.json.JSONObject
import java.util.concurrent.Executors

class LocationService : Service() {

    companion object {
        const val CHANNEL = "geofamily_sharing"
        const val NOTIF_ID = 42
        const val ACTION_STOP = "com.rubeats.geofamily.STOP"
        const val INTERVAL_MS = 60_000L          // una posición por minuto
        const val HISTORY_MAX_GAP_MS = 5 * 60_000L

        fun start(ctx: Context) {
            val i = Intent(ctx, LocationService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, LocationService::class.java))
        }

        fun hasLocation(ctx: Context) =
            ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private lateinit var fused: FusedLocationProviderClient
    private lateinit var prefs: Prefs
    private val io = Executors.newSingleThreadExecutor()
    private var thread: HandlerThread? = null
    private var anchor: Location? = null
    private var lastHistoryTime = 0L
    @Volatile private var announced = false

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.lastLocation?.let { onLocation(it) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        fused = LocationServices.getFusedLocationProviderClient(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            prefs.enabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        val notif = buildNotification("Compartiendo tu ubicación con tu familia")
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(NOTIF_ID, notif)
        }
        if (!hasLocation(this) || !prefs.configured) {
            stopSelf()
            return START_NOT_STICKY
        }
        startUpdates()
        return START_STICKY
    }

    private fun startUpdates() {
        if (thread != null) return
        val t = HandlerThread("geofamily-loc").also { it.start() }
        thread = t
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, INTERVAL_MS)
            .setMinUpdateIntervalMillis(INTERVAL_MS / 2)
            .setWaitForAccurateLocation(false)
            .build()
        try {
            fused.requestLocationUpdates(req, callback, t.looper)
            fused.lastLocation.addOnSuccessListener { it?.let { loc -> onLocation(loc) } }
        } catch (e: SecurityException) {
            prefs.lastError = "Falta el permiso de ubicación"
            stopSelf()
        }
    }

    private fun batteryInfo(): Pair<Int, Boolean> {
        // El aviso "pegajoso" del sistema da siempre el valor actual.
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (i != null) {
            val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
            if (level >= 0 && scale > 0) {
                val charging = plugged != 0 ||
                    status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL
                return (level * 100 / scale) to charging
            }
        }
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = if (Build.VERSION.SDK_INT >= 23) bm.isCharging else false
        return level to charging
    }

    private fun onLocation(loc: Location) {
        val now = System.currentTimeMillis()
        val a = anchor
        // Quieto = dentro del margen de error del GPS y sin velocidad: no mover el punto.
        val still = a != null &&
            loc.distanceTo(a) < maxOf(30f, loc.accuracy) &&
            (!loc.hasSpeed() || loc.speed < 1.0f)
        var moved = false
        if (!still) {
            anchor = loc
            moved = true
        }
        // Se envía siempre (batería y "última vez" al día); si está quieto, con las coordenadas ancladas.
        val use = anchor ?: loc

        val (bat, charging) = batteryInfo()
        val live = JSONObject().apply {
            put("lat", use.latitude)
            put("lng", use.longitude)
            put("acc", loc.accuracy.toDouble())
            if (moved && loc.hasSpeed()) put("speed", loc.speed.toDouble())
            if (moved && loc.hasBearing()) put("bearing", loc.bearing.toDouble())
            put("bat", bat)
            put("charging", charging)
            put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("ts", now)
            put("t", JSONObject().put(".sv", "timestamp"))
        }
        val saveHistory = moved || now - lastHistoryTime >= HISTORY_MAX_GAP_MS
        if (saveHistory) lastHistoryTime = now

        val code = prefs.code
        val id = prefs.deviceId
        val name = prefs.name
        io.execute {
            try {
                if (!announced) {
                    Api.putName(code, id, name)
                    Api.putSharing(code, id, true)
                    announced = true
                }
                Api.putLive(code, id, live)
                if (saveHistory) {
                    Api.pushHistory(
                        code, id,
                        JSONObject().put("lat", use.latitude).put("lng", use.longitude).put("ts", now)
                    )
                }
                prefs.lastSent = now
                prefs.lastError = ""
            } catch (e: Exception) {
                prefs.lastError = "Sin conexión: se reintentará"
            }
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(CHANNEL, "Ubicación compartida", NotificationManager.IMPORTANCE_LOW)
            ch.description = "Aviso permanente mientras GeoRu comparte tu ubicación"
            ch.setShowBadge(false)
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
        else Notification.Builder(this)
        return b.setContentTitle("GeoRu")
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        try { fused.removeLocationUpdates(callback) } catch (_: Exception) {}
        thread?.quitSafely()
        thread = null
        io.shutdown()
        super.onDestroy()
    }
}
