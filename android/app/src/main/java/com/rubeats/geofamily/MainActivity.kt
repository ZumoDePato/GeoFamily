package com.rubeats.geofamily

import android.Manifest
import android.animation.ValueAnimator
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
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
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
    private lateinit var familyBox: View
    private lateinit var familyCode: TextView
    private lateinit var familyWho: TextView
    private lateinit var mainButton: Button
    private lateinit var changeButton: Button
    private lateinit var permButton: Button
    private lateinit var ring: View
    private lateinit var logo: View
    private val ui = Handler(Looper.getMainLooper())

    private val REQ_FG = 1
    private val REQ_NOTIF = 2
    private val REQ_BG = 3

    private var editing = false
    private var onlyPerms = false
    private var askedBattery = false
    private var autoPrompted = false
    private var ringAnim: ValueAnimator? = null
    private var lastOn: Boolean? = null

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
        familyBox = findViewById(R.id.familyBox)
        familyCode = findViewById(R.id.familyCode)
        familyWho = findViewById(R.id.familyWho)
        mainButton = findViewById(R.id.mainButton)
        changeButton = findViewById(R.id.changeButton)
        permButton = findViewById(R.id.permButton)
        ring = findViewById(R.id.ring)
        logo = findViewById(R.id.logo)

        nameInput.setText(prefs.name)
        codeInput.setText(Code.display(prefs.code))

        mainButton.setOnClickListener {
            if (prefs.enabled) stopSharing() else startFlow()
        }
        changeButton.setOnClickListener {
            if (editing) {
                editing = false
            } else {
                if (prefs.enabled) stopQuiet()
                nameInput.setText(prefs.name)
                codeInput.setText(Code.display(prefs.code))
                editing = true
            }
            refresh()
        }
        permButton.setOnClickListener { startFlow(onlyPermissions = true) }

        listOf<View>(mainButton, changeButton, permButton).forEach { pressable(it) }
        animateIn()
    }

    override fun onResume() {
        super.onResume()
        // Si estaba compartiendo y el sistema cerró el servicio, lo reactiva.
        if (prefs.enabled && prefs.configured && LocationService.hasLocation(this)) {
            try { LocationService.start(this) } catch (_: Exception) {}
        }
        ui.post(ticker)
        autoPromptIfNeeded()
    }

    /** Si se está compartiendo y falta algún permiso, abre solo la ventana para activarlo (una vez por apertura). */
    private fun autoPromptIfNeeded() {
        if (autoPrompted || !prefs.enabled || !prefs.configured) return
        val missing = !hasFine() || !hasNotif() || !hasBackground() || !ignoringBattery()
        if (!missing) return
        autoPrompted = true
        onlyPerms = false
        ui.postDelayed({ if (!isFinishing) nextStep() }, 600)
    }

    override fun onPause() {
        ui.removeCallbacks(ticker)
        super.onPause()
    }

    override fun onDestroy() {
        ringAnim?.cancel()
        super.onDestroy()
    }

    // ---------- Animaciones ----------

    /** Las tarjetas y botones entran una a una desde abajo. */
    private fun animateIn() {
        val root = findViewById<ViewGroup>(R.id.root)
        for (i in 0 until root.childCount) {
            val v = root.getChildAt(i)
            v.alpha = 0f
            v.translationY = 36f
            v.animate().alpha(1f).translationY(0f)
                .setStartDelay(70L * i).setDuration(420)
                .setInterpolator(DecelerateInterpolator(1.6f)).start()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun pressable(v: View) {
        v.setOnTouchListener { view, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN ->
                    view.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
            }
            false
        }
    }

    /** Onda verde alrededor del logo mientras se comparte. */
    private fun setRing(on: Boolean) {
        if (lastOn == on) return
        lastOn = on
        ringAnim?.cancel()
        if (!on) {
            ring.alpha = 0f
            logo.animate().scaleX(1f).scaleY(1f).setDuration(200).start()
            return
        }
        val anim = ValueAnimator.ofFloat(0f, 1f)
        anim.duration = 1800
        anim.repeatCount = ValueAnimator.INFINITE
        anim.interpolator = DecelerateInterpolator()
        anim.addUpdateListener {
            val f = it.animatedValue as Float
            ring.scaleX = 0.72f + 0.35f * f
            ring.scaleY = 0.72f + 0.35f * f
            ring.alpha = 0.9f * (1f - f)
            val b = 1f + 0.04f * (1f - f)
            logo.scaleX = b
            logo.scaleY = b
        }
        ringAnim = anim
        anim.start()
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

    private fun setupVisible() = !prefs.configured || editing

    private fun startFlow(onlyPermissions: Boolean = false) {
        onlyPerms = onlyPermissions
        if (!onlyPermissions) {
            if (setupVisible()) {
                val name = nameInput.text.toString().trim()
                val code = Code.normalize(codeInput.text.toString())
                if (name.isEmpty()) { toast("Escribe tu nombre"); return }
                if (!Code.valid(code)) { toast("Escribe el código de 8 letras o números"); return }
                prefs.name = name
                prefs.code = code
                editing = false
            } else if (!prefs.configured) {
                toast("Faltan el nombre y el código")
                return
            }
        }
        nextStep()
    }

    /** Pide los permisos uno detrás de otro, explicando cada uno. */
    private fun nextStep() {
        when {
            !hasFine() -> explain(
                "Permiso de ubicación",
                "GeoRu necesita tu ubicación para que tu familia pueda verte en su mapa. Elige ubicación precisa."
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
                    "Para que Android no corte GeoRu en segundo plano, permite que funcione sin restricciones de batería."
                ) { requestBattery() }
            }

            else -> finishFlow()
        }
    }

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
                    if (!ignoringBattery() && !askedBattery) {
                        askedBattery = true
                        requestBattery()
                    } else finishFlow()
                } else nextStep()
            }
        }
    }

    private fun deniedDialog() {
        AlertDialog.Builder(this)
            .setTitle("Ubicación denegada")
            .setMessage("Sin el permiso de ubicación GeoRu no puede funcionar. Puedes activarlo en Ajustes > Aplicaciones > GeoRu > Permisos.")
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

    // ---------- Dejar de compartir ----------

    private fun stopSharing() {
        AlertDialog.Builder(this)
            .setTitle("Dejar de compartir")
            .setMessage("Tu familia verá que has desactivado la ubicación. Podrás volver a compartir con un toque: el código se queda guardado.")
            .setPositiveButton("Dejar de compartir") { _, _ ->
                stopQuiet()
                refresh()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    /** Para el servicio y avisa al panel de que ya no se comparte. */
    private fun stopQuiet() {
        prefs.enabled = false
        LocationService.stop(this)
        val code = prefs.code
        val id = prefs.deviceId
        if (Code.valid(code)) {
            Thread {
                try { Api.putSharing(code, id, false) } catch (_: Exception) {}
            }.start()
        }
    }

    // ---------- Estado ----------

    private fun refresh() {
        val on = prefs.enabled
        val showSetup = setupVisible()

        setupBox.visibility = if (showSetup) View.VISIBLE else View.GONE
        familyBox.visibility = if (!showSetup) View.VISIBLE else View.GONE
        changeButton.visibility = if (prefs.configured) View.VISIBLE else View.GONE
        changeButton.text = if (editing) "Cancelar" else "Cambiar código o nombre"

        if (prefs.configured) {
            familyCode.text = Code.display(prefs.code)
            familyWho.text = "Compartes como ${prefs.name}"
        }

        mainButton.text = when {
            on -> "Dejar de compartir"
            showSetup -> "Empezar a compartir"
            else -> "Volver a compartir"
        }

        if (on) {
            statusTitle.text = "● Compartiendo ubicación"
            statusTitle.setTextColor(0xFF3DDC97.toInt())
        } else {
            statusTitle.text = "● Compartir desactivado"
            statusTitle.setTextColor(0xFF8A97AD.toInt())
        }
        setRing(on)

        val lines = mutableListOf<String>()
        if (on) {
            val last = prefs.lastSent
            lines += if (last > 0)
                "Último envío: " + DateUtils.getRelativeTimeSpanString(last, System.currentTimeMillis(), DateUtils.SECOND_IN_MILLIS)
            else "Buscando señal GPS…"
            if (prefs.lastError.isNotEmpty()) lines += prefs.lastError
        } else if (prefs.configured) {
            lines += "Tu familia ve que está desactivado."
        } else {
            lines += "Escribe tu nombre y el código que ves en el panel."
        }
        if (!hasFine()) lines += "⚠ Falta permiso de ubicación"
        else if (!hasBackground()) lines += "⚠ Ubicación solo con la app abierta (falta \"todo el tiempo\")"
        if (on && !ignoringBattery()) lines += "⚠ Ahorro de batería activo: puede pausar el envío"
        statusDetail.text = lines.joinToString("\n")
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
