package com.stealthpilot

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import rikka.shizuku.Shizuku
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : Activity(), SharedPreferences.OnSharedPreferenceChangeListener {
    private lateinit var store: Store
    private lateinit var col: LinearLayout
    private var renderQueued = false

    private val shizukuResult = Shizuku.OnRequestPermissionResultListener { _, _ -> runOnUiThread { render() } }
    private val shizukuBinder = Shizuku.OnBinderReceivedListener { runOnUiThread { render() } }
    private val shizukuDead = Shizuku.OnBinderDeadListener { runOnUiThread { render() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store.get(this)
        Notify.channels(this)
        col = page()
        try {
            Shizuku.addRequestPermissionResultListener(shizukuResult)
            Shizuku.addBinderReceivedListenerSticky(shizukuBinder)
            Shizuku.addBinderDeadListener(shizukuDead)
        } catch (_: Throwable) {
        }
        Geofences.sync(this)
        StealthService.kick(this, "app opened")
        if (savedInstanceState == null) handleAction(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleAction(intent)
    }

    /** The Quick Settings tile falls back to opening the app with its action. */
    private fun handleAction(intent: Intent?) {
        val a = intent?.action ?: return
        if (a.startsWith("com.stealthpilot.")) StealthService.send(this, a, "tile")
    }

    override fun onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuResult)
            Shizuku.removeBinderReceivedListener(shizukuBinder)
            Shizuku.removeBinderDeadListener(shizukuDead)
        } catch (_: Throwable) {
        }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        store.sp.registerOnSharedPreferenceChangeListener(this)
        render()
    }

    override fun onPause() {
        store.sp.unregisterOnSharedPreferenceChangeListener(this)
        super.onPause()
    }

    override fun onSharedPreferenceChanged(sp: SharedPreferences?, key: String?) {
        if (renderQueued) return
        renderQueued = true
        col.postDelayed({ renderQueued = false; render() }, 150)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        Geofences.sync(this)
        render()
    }

    // ------------------------------------------------------------------ screen

    private fun render() {
        val scrollY = (col.parent as? android.widget.ScrollView)?.scrollY ?: 0
        col.removeAllViews()
        val ui = Ui(this, col)
        status(ui)
        setup(ui)
        zones(ui)
        ui.header("More")
        ui.button("Call divert & emergency settings") { startActivity(Intent(this, SettingsActivity::class.java)) }
        log(ui)
        (col.parent as? android.widget.ScrollView)?.post { (col.parent as android.widget.ScrollView).scrollTo(0, scrollY) }
    }

    private fun status(ui: Ui) {
        val now = System.currentTimeMillis()
        val (title, colour) = when {
            store.stealthOn -> "Stealth is ON" to 0xFF4FC3F7.toInt()
            store.overridden(now) -> "Back online (emergency)" to 0xFFFFB74D.toInt()
            store.changed.isNotEmpty() -> "Restoring your settings…" to 0xFFFFB74D.toInt()
            else -> "Stealth is off" to null
        }
        ui.text(title, 26f).apply {
            setTypeface(typeface, Typeface.BOLD)
            colour?.let { setTextColor(it) }
            setPadding(0, dp(8), 0, dp(4))
        }
        val where = if (store.inside.isEmpty() && !store.manual) "You're not in any zone." else "In: ${Notify.zoneNames(this, store)}"
        ui.text(where, alpha = 0.8f)
        if (store.overridden(now)) {
            ui.text(
                if (store.overrideUntil == Long.MAX_VALUE) "Stays online until you leave."
                else "Stealth resumes at " + SimpleDateFormat("HH:mm", Locale.UK).format(Date(store.overrideUntil)) + ".",
                alpha = 0.8f,
            )
        }
        if (store.divertActive.isNotEmpty()) {
            ui.text("Calls diverting to ${store.divertNumber} (${Divert.typeLabel(store.divertActive)})", alpha = 0.8f)
        }
        if (store.changed.isNotEmpty() && !store.stealthOn) {
            ui.text("Still to switch back: " + store.changed.joinToString(", ") { Radios.label(it) }, alpha = 0.8f)
        }
        ui.space(8)
        when {
            store.stealthOn ->
                ui.button("Back online now (${Notify.overrideLabel(this)})") { StealthService.send(this, StealthService.A_OVERRIDE, "button") }
            store.overridden(now) ->
                ui.button("Resume stealth") { StealthService.send(this, StealthService.A_RESUME, "button") }
            !store.manual ->
                ui.button("Start stealth now (by hand)") { StealthService.send(this, StealthService.A_MANUAL_ON, "button") }
        }
        if (store.manual) {
            ui.button("End stealth") { StealthService.send(this, StealthService.A_MANUAL_OFF, "button") }
        }
        ui.button("Power off phone") { confirmPowerOff() }
    }

    private fun confirmPowerOff() {
        val divert = if (store.divertReady()) "Call divert to ${store.divertNumber} is turned on first. " else ""
        AlertDialog.Builder(this)
            .setTitle("Power off the phone?")
            .setMessage(
                divert + "While it's off you can't make any calls, including 999 / 112, and it won't " +
                    "turn itself back on. After switching it on, start Shizuku again so Stealth Pilot can " +
                    "restore your settings."
            )
            .setPositiveButton("Power off") { _, _ -> StealthService.send(this, StealthService.A_POWER_OFF, "power off") }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun setup(ui: Ui) {
        ui.header("Setup")
        val location = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        val background = Geofences.hasBackground(this)
        val notifications = getSystemService(NotificationManager::class.java).areNotificationsEnabled()
        val shizuku = Shell.status(this)
        val dnd = getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
        val phone = granted(Manifest.permission.CALL_PHONE) && granted(Manifest.permission.READ_PHONE_STATE)
        val battery = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

        item(ui, "Location: Allow all the time", location && background,
            if (!location) "Needed to know when you enter a zone." else "Choose \"Allow all the time\" so zones work in the background.",
            if (!location) "Allow location" else "Allow all the time") {
            if (!location) requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1)
            else requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2)
        }
        item(ui, "Notifications", notifications, "Shows the Back online button while you're in a zone.", "Allow") {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 3)
        }
        when (shizuku) {
            Shell.Status.READY -> item(ui, "Shizuku", true, "", "") {}
            Shell.Status.NO_PERMISSION -> item(ui, "Shizuku", false, "Running. Allow Stealth Pilot to use it.", "Allow") {
                try { Shizuku.requestPermission(1) } catch (_: Throwable) {}
            }
            Shell.Status.NOT_RUNNING -> item(ui, "Shizuku", false,
                "Installed but not running. Open it and tap Start (Wireless debugging). Needed again after each restart.", "Open Shizuku") {
                packageManager.getLaunchIntentForPackage(Shell.SHIZUKU_PACKAGE)?.let { startActivity(it) }
            }
            Shell.Status.NOT_INSTALLED -> item(ui, "Shizuku", false,
                "Needed to switch airplane mode, Wi-Fi, Bluetooth and data. Free on the Play Store.", "Get Shizuku") {
                openUrl("market://details?id=${Shell.SHIZUKU_PACKAGE}", "https://shizuku.rikka.app/download/")
            }
        }
        item(ui, "Do Not Disturb access", dnd, "Lets Stealth silence calls and notifications.", "Allow") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        }
        item(ui, "Phone (for call divert)", phone, "Only needed if you use call divert.", "Allow") {
            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE), 4)
        }
        item(ui, "Battery: unrestricted", battery, "Stops Android delaying zone alerts.", "Allow") {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }

        val missing = !(location && background && notifications && dnd && phone && battery)
        if (shizuku == Shell.Status.READY && missing) {
            ui.button("Allow everything at once using Shizuku") { grantAllWithShizuku() }
        }
    }

    private fun item(ui: Ui, label: String, ok: Boolean, detail: String, button: String, action: () -> Unit) {
        ui.text((if (ok) "✅  " else "⚠️  ") + label, 16f).setPadding(0, dp(8), 0, 0)
        if (!ok) {
            if (detail.isNotEmpty()) ui.text(detail, 13f, 0.75f)
            ui.button(button, action)
        }
    }

    private fun grantAllWithShizuku() {
        val p = packageName
        val cmds = listOf(
            "pm grant $p android.permission.ACCESS_FINE_LOCATION",
            "pm grant $p android.permission.ACCESS_COARSE_LOCATION",
            "pm grant $p android.permission.ACCESS_BACKGROUND_LOCATION",
            "pm grant $p android.permission.POST_NOTIFICATIONS",
            "pm grant $p android.permission.CALL_PHONE",
            "pm grant $p android.permission.READ_PHONE_STATE",
            "cmd notification allow_dnd $p",
            "dumpsys deviceidle whitelist +$p",
        )
        thread {
            val failed = cmds.filter { Shell.exec(it)?.ok != true }
            runOnUiThread {
                if (failed.isNotEmpty()) store.log("Shizuku couldn't grant: ${failed.joinToString("; ")}")
                Toast.makeText(this, if (failed.isEmpty()) "All allowed" else "Some couldn't be allowed: see the log", Toast.LENGTH_SHORT).show()
                Geofences.sync(this)
                render()
            }
        }
    }

    private fun zones(ui: Ui) {
        ui.header("Zones")
        val zones = store.zones
        if (zones.isEmpty()) ui.text("No zones yet. Add one and draw it on the map.", alpha = 0.75f)
        val inside = store.inside
        for (z in zones) {
            ui.row {
                val sw = Switch(ctx).apply {
                    isChecked = z.enabled
                    setOnCheckedChangeListener { _, c ->
                        store.saveZone(z.copy(enabled = c))
                        Geofences.sync(this@MainActivity)
                        StealthService.kick(this@MainActivity, "zone switched")
                    }
                }
                val label = TextView(ctx).apply {
                    val here = if (z.id in inside) "  •  you're here" else ""
                    text = "${z.name}$here\n${z.radius} m · ${z.actions.summary()}"
                    textSize = 15f
                    setPadding(0, dp(10), dp(8), dp(10))
                    setOnClickListener { editZone(z.id) }
                }
                root.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                root.addView(sw)
            }
        }
        ui.button("+ Add zone") { editZone(null) }
    }

    private fun editZone(id: String?) {
        startActivity(Intent(this, ZoneEditActivity::class.java).putExtra("id", id))
    }

    private fun log(ui: Ui) {
        ui.header("Activity")
        val lines = store.logLines().take(25)
        ui.text(if (lines.isEmpty()) "Nothing yet." else lines.joinToString("\n"), 12f, 0.75f)
    }

    private fun openUrl(vararg urls: String) {
        for (u in urls) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
                return
            } catch (_: ActivityNotFoundException) {
            }
        }
    }
}
