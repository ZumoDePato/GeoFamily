package com.rubeats.geofamily

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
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
        const val HISTORY_MIN_METERS = 30f       // guarda rastro si se mueve 30 m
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
    private var lastHistory: Location? = null
    private var lastHistoryTime = 0L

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
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = if (Build.VERSION.SDK_INT >= 23) bm.isCharging else false
        return level to charging
    }

    private fun onLocation(loc: Location) {
        val now = System.currentTimeMillis()
        val (bat, charging) = batteryInfo()
        val live = JSONObject().apply {
            put("lat", loc.latitude)
            put("lng", loc.longitude)
            put("acc", loc.accuracy.toDouble())
            if (loc.hasSpeed()) put("speed", loc.speed.toDouble())
            if (loc.hasBearing()) put("bearing", loc.bearing.toDouble())
            put("bat", bat)
            put("charging", charging)
            put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            put("ts", now)
            put("t", JSONObject().put(".sv", "timestamp"))
        }
        val saveHistory = lastHistory == null ||
            loc.distanceTo(lastHistory!!) >= HISTORY_MIN_METERS ||
            now - lastHistoryTime >= HISTORY_MAX_GAP_MS
        if (saveHistory) {
            lastHistory = loc
            lastHistoryTime = now
        }
        val code = prefs.code
        val id = prefs.deviceId
        val name = prefs.name
        io.execute {
            try {
                Api.putName(code, id, name)
                Api.putLive(code, id, live)
                if (saveHistory) {
                    Api.pushHistory(
                        code, id,
                        JSONObject().put("lat", loc.latitude).put("lng", loc.longitude).put("ts", now)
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
            ch.description = "Aviso permanente mientras GeoFamily comparte tu ubicación"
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
        return b.setContentTitle("GeoFamily")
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
