package com.rubeats.geofamily

import android.content.Context
import java.util.UUID

object Config {
    /** URL de Firebase Realtime Database (sin barra final). */
    const val DB_URL = "https://geofamily-3ca9b-default-rtdb.europe-west1.firebasedatabase.app"
}

/** El usuario ve "XXXX-XXXX"; internamente la clave es "GF-XXXX-XXXX". */
object Code {
    fun normalize(raw: String): String {
        val u = raw.trim().uppercase().replace(" ", "")
        if (u.isEmpty()) return ""
        if (u.startsWith("GF-")) return u
        val d = u.replace("-", "")
        return if (d.length == 8) "GF-" + d.substring(0, 4) + "-" + d.substring(4) else "GF-$u"
    }
    fun display(key: String) = key.removePrefix("GF-")
    fun valid(key: String) = key.length >= 12
}

class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("geofamily", Context.MODE_PRIVATE)

    var name: String
        get() = sp.getString("name", "") ?: ""
        set(v) = sp.edit().putString("name", v).apply()

    var code: String
        get() = sp.getString("code", "") ?: ""
        set(v) = sp.edit().putString("code", v).apply()

    var enabled: Boolean
        get() = sp.getBoolean("enabled", false)
        set(v) = sp.edit().putBoolean("enabled", v).apply()

    var lastSent: Long
        get() = sp.getLong("lastSent", 0L)
        set(v) = sp.edit().putLong("lastSent", v).apply()

    var lastError: String
        get() = sp.getString("lastError", "") ?: ""
        set(v) = sp.edit().putString("lastError", v).apply()

    val deviceId: String
        get() {
            var id = sp.getString("deviceId", null)
            if (id == null) {
                id = UUID.randomUUID().toString().replace("-", "").take(16)
                sp.edit().putString("deviceId", id).apply()
            }
            return id
        }

    val configured: Boolean get() = name.isNotBlank() && Code.valid(code)
}
