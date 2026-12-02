package com.rubeats.geofamily

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Vuelve a compartir la ubicación al reiniciar el móvil o actualizar la app. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val prefs = Prefs(ctx)
        if (prefs.enabled && prefs.configured && LocationService.hasLocation(ctx)) {
            try { LocationService.start(ctx) } catch (_: Exception) {}
        }
    }
}
