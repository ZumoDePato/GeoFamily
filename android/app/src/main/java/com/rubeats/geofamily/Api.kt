package com.rubeats.geofamily

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Cliente REST mínimo para Firebase Realtime Database. */
object Api {

    private fun path(code: String, sub: String): String {
        val fam = URLEncoder.encode(code, "UTF-8")
        return "${Config.DB_URL}/families/$fam/$sub.json"
    }

    private fun send(method: String, url: String, body: String) {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val err = conn.errorStream?.bufferedReader()?.readText() ?: ""
                throw RuntimeException("HTTP $code $err")
            }
            conn.inputStream.close()
        } finally {
            conn.disconnect()
        }
    }

    fun putName(code: String, deviceId: String, name: String) {
        send("PUT", path(code, "members/$deviceId/name"), JSONObject.quote(name))
    }

    fun putSharing(code: String, deviceId: String, sharing: Boolean) {
        send("PUT", path(code, "members/$deviceId/sharing"), sharing.toString())
    }

    fun putLive(code: String, deviceId: String, live: JSONObject) {
        send("PUT", path(code, "members/$deviceId/live"), live.toString())
    }

    fun pushHistory(code: String, deviceId: String, point: JSONObject) {
        send("POST", path(code, "history/$deviceId"), point.toString())
    }
}
