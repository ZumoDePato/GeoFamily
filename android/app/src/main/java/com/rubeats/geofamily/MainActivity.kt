package com.rubeats.geofamily

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateUtils
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var statusTitle: TextView
    private lateinit var statusDetail: TextView
    private lateinit var nameInput: EditText
    private lateinit var codeInput: EditText
    private lateinit var setupBox: View
    private lateinit var mainButton: Button
    private lateinit var permButton: Button
    private val ui = Handler(Looper.getMainLooper())

    private val REQ_FG = 1
    private val REQ_NOTIF = 2
    private val REQ_BG = 3

    private val ticker = object : Runnable {
        override fun run() {
            refresh()
            ui.postDelayed(this, 5000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)
        statusTitle = findViewById(R.id.statusTitle)
        statusDetail = findViewById(R.id.statusDetail)
        nameInput = findViewById(R.id.nameInput)
        codeInput = findViewById(R.id.codeInput)
        setupBox = findViewById(R.id.setupBox)
        mainButton = findViewById(R.id.mainButton)
        permButton = findViewById(R.id.permButton)

        nameInput.setText(prefs.name)
        codeInput.setText(prefs.code)

        mainButton.setOnClickListener {
            if (prefs.enabled) stopSharing() else startFlow()
        }
        permButton.setOnClickListener { startFlow(onlyPermissions = true) }
    }

    override fun onResume() {
        super.onResume()
        ui.post(ticker)
    }

    override fun onPause() {
        ui.removeCallbacks(ticker)
        super.onPause()
    }

    // ---------- Flujo de permisos ----------

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun hasFine() = granted(Manifest.permission.ACCESS_FINE_LOCATION)
    private fun hasBackground() = Build.VERSION.SDK_INT < 29 || granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    private fun hasNotif() = Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.POST_NOTIFICATIONS)
    private fun ignoringBattery(): Boolean {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private var onlyPerms = false

    private fun startFlow(onlyPermissions: Boolean = false) {
        onlyPerms = onlyPermissions
        if (!onlyPermissions) {
            val name = nameInput.text.toString().trim()
            val code = codeInput.text.toString().trim().uppercase()
            if (name.isEmpty()) { toast("Escribe tu nombre"); return }
            if (code.length < 12) { toast("Escribe el código de familia completo"); return }
            prefs.name = name
            prefs.code = code
        }
        nextStep()
    }

    /** Pide los permisos uno detrás de otro, explicando cada uno. */
    private fun nextStep() {
        when {
            !hasFine() -> explain(
                "Permiso de ubicación",
                "GeoFamily necesita tu ubicación para que tu familia pueda verte en su mapa. Elige \"Mientras se usa la app\" y ubicación precisa."
            ) {
                requestPermissions(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                    REQ_FG
                )
            }

            !hasNotif() -> requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)

            !hasBackground() -> explain(
                "Ubicación todo el tiempo",
                "Para que tu familia te vea aunque la app esté cerrada, en la siguiente pantalla elige \"Permitir todo el tiempo\"."
            ) {
                if (Build.VERSION.SDK_INT >= 30) {
                    requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_BG)
                } else {
                    requestPermissions(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_BACKGROUND_LOCATION
                        ), REQ_BG
                    )
                }
            }

            !ignoringBattery() && !askedBattery -> {
                askedBattery = true
                explain(
                    "Batería",
                    "Para que Android no corte GeoFamily en segundo plano, permite que funcione sin restricciones de batería."
                ) { requestBattery() }
            }

            else -> finishFlow()
        }
    }

    private var askedBattery = false

    @SuppressLint("BatteryLife")
    private fun requestBattery() {
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        } catch (_: Exception) {
            // Algunas capas de fabricante no lo admiten
        }
        ui.postDelayed({ finishFlow() }, 600)
    }

    private fun finishFlow() {
        if (!hasFine()) { refresh(); return }
        if (onlyPerms && !prefs.enabled) { refresh(); toast("Permisos revisados"); return }
        prefs.enabled = true
        LocationService.start(this)
        refresh()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, results)
        when (requestCode) {
            REQ_FG -> if (hasFine()) nextStep() else deniedDialog()
            REQ_NOTIF -> nextStep()
            REQ_BG -> {
                if (!hasBackground()) {
                    toast("Sin \"todo el tiempo\" solo se comparte con la app abierta")
                    finishOrBattery()
                } else nextStep()
            }
        }
    }

    private fun finishOrBattery() {
        if (!ignoringBattery() && !askedBattery) {
            askedBattery = true
            requestBattery()
        } else finishFlow()
    }

    private fun deniedDialog() {
        AlertDialog.Builder(this)
            .setTitle("Ubicación denegada")
            .setMessage("Sin el permiso de ubicación GeoFamily no puede funcionar. Puedes activarlo en Ajustes > Aplicaciones > GeoFamily > Permisos.")
            .setPositiveButton("Abrir ajustes") { _, _ -> openAppSettings() }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private fun explain(title: String, msg: String, onOk: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(msg)
            .setCancelable(false)
            .setPositiveButton("Continuar") { _, _ -> onOk() }
            .show()
    }

    private fun stopSharing() {
        AlertDialog.Builder(this)
            .setTitle("Dejar de compartir")
            .setMessage("Tu familia dejará de ver tu ubicación. ¿Seguro?")
            .setPositiveButton("Dejar de compartir") { _, _ ->
                prefs.enabled = false
                LocationService.stop(this)
                refresh()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    // ---------- Estado ----------

    private fun refresh() {
        val on = prefs.enabled
        setupBox.visibility = if (on) View.GONE else View.VISIBLE
        mainButton.text = if (on) "Dejar de compartir" else "Empezar a compartir"

        if (on) {
            statusTitle.text = "● Compartiendo ubicación"
            statusTitle.setTextColor(0xFF3DDC97.toInt())
        } else {
            statusTitle.text = "● Sin compartir"
            statusTitle.setTextColor(0xFF8A97AD.toInt())
        }

        val lines = mutableListOf<String>()
        if (prefs.configured) lines += "${prefs.name} · ${prefs.code}"
        if (on) {
            val last = prefs.lastSent
            lines += if (last > 0)
                "Último envío: " + DateUtils.getRelativeTimeSpanString(last, System.currentTimeMillis(), DateUtils.SECOND_IN_MILLIS)
            else "Buscando señal GPS…"
            if (prefs.lastError.isNotEmpty()) lines += prefs.lastError
        }
        if (!hasFine()) lines += "⚠ Falta permiso de ubicación"
        else if (!hasBackground()) lines += "⚠ Ubicación solo con la app abierta (falta \"todo el tiempo\")"
        if (!ignoringBattery()) lines += "⚠ Ahorro de batería activo: puede pausar el envío"
        statusDetail.text = lines.joinToString("\n")
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
