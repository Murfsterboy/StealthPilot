package com.stealthpilot

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

/**
 * Runs while you're in a zone (or Stealth was started by hand, or something still has to be put back).
 * Every change of state goes through [evaluate], one at a time on a worker thread:
 *   in a zone, no emergency override  -> make sure Stealth is applied
 *   otherwise                         -> put back everything this app changed
 * While in a zone it also checks GPS itself, so leaving is noticed even if a geofence event is late.
 */
class StealthService : Service() {
    companion object {
        const val A_EVAL = "com.stealthpilot.EVAL"
        const val A_OVERRIDE = "com.stealthpilot.OVERRIDE"
        const val A_RESUME = "com.stealthpilot.RESUME"
        const val A_MANUAL_ON = "com.stealthpilot.MANUAL_ON"
        const val A_MANUAL_OFF = "com.stealthpilot.MANUAL_OFF"
        const val A_POWER_OFF = "com.stealthpilot.POWER_OFF"

        /** Extra distance past the zone edge before GPS alone counts you as gone (stops flapping). */
        private const val EXIT_MARGIN_M = 30f

        fun needed(s: Store) = s.inside.isNotEmpty() || s.manual || s.stealthOn ||
            s.changed.isNotEmpty() || s.divertActive.isNotEmpty() || s.overrideUntil != 0L

        /** Starts the service with [action]. Returns false if Android refused. */
        fun send(ctx: Context, action: String, reason: String): Boolean = try {
            ctx.startForegroundService(
                Intent(ctx, StealthService::class.java).setAction(action).putExtra("reason", reason)
            )
            true
        } catch (e: Exception) {
            Store.get(ctx).log("Couldn't start the Stealth service: ${e.message}")
            false
        }

        /** Re-checks the state, but only starts the service if there's something to do. */
        fun kick(ctx: Context, reason: String) {
            if (needed(Store.get(ctx))) send(ctx, A_EVAL, reason)
        }
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var store: Store
    private var tracking = false
    private var lastStartId = 0

    // Only touched on the worker thread.
    private var retryRadios = false
    private var restoreAlerted = false
    private var lastDivertOffAttempt = 0L
    private var poweringOffUntil = 0L

    private val fused by lazy { LocationServices.getFusedLocationProviderClient(this) }

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            post("gps") { onLocation(loc) }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            post("tick") {}
            main.postDelayed(this, 60_000)
        }
    }

    private val binderListener = Shizuku.OnBinderReceivedListener { post("shizuku") {} }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        store = Store.get(this)
        Notify.channels(this)
        goForeground()
        try {
            Shizuku.addBinderReceivedListener(binderListener)
        } catch (_: Throwable) {
        }
        main.postDelayed(tick, 60_000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        goForeground()
        val reason = intent?.getStringExtra("reason") ?: "restart"
        when (intent?.action) {
            A_OVERRIDE -> post(reason) {
                val mins = store.overrideMinutes
                store.overrideUntil = if (mins == 0) Long.MAX_VALUE else System.currentTimeMillis() + mins * 60_000L
                store.log("BACK ONLINE (emergency) " + if (mins == 0) "until you leave the zone" else "for $mins min")
            }
            A_RESUME -> post(reason) {
                store.overrideUntil = 0
                store.log("Stealth resumed")
            }
            A_MANUAL_ON -> post(reason) {
                store.manual = true
                store.overrideUntil = 0
                store.log("Manual stealth started")
            }
            A_MANUAL_OFF -> post(reason) {
                store.manual = false
                store.log("Manual stealth ended")
            }
            A_POWER_OFF -> post(reason) { powerOff() }
            else -> post(reason) {}
        }
        return START_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacks(tick)
        try {
            Shizuku.removeBinderReceivedListener(binderListener)
        } catch (_: Throwable) {
        }
        if (tracking) fused.removeLocationUpdates(locationCallback)
        tracking = false
        worker.shutdown()
        super.onDestroy()
    }

    private fun goForeground() {
        try {
            startForeground(Notify.STATUS_ID, Notify.status(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: Exception) {
            // Usually: location permission missing. Keep going so settings still get put back.
            store.log("Couldn't show the Stealth notification: ${e.message}")
        }
    }

    private fun post(reason: String, block: () -> Unit) {
        if (worker.isShutdown) return
        worker.execute {
            try {
                block()
                evaluate(reason)
            } catch (e: Throwable) {
                store.log("Error ($reason): $e")
            } finally {
                main.post { afterEvaluate() }
            }
        }
    }

    // ---------------------------------------------------------------- worker thread

    private fun onLocation(loc: Location) {
        val d = FloatArray(1)
        store.editInside { current ->
            val inside = current.toMutableSet()
            for (z in store.zones.filter { it.enabled }) {
                Location.distanceBetween(loc.latitude, loc.longitude, z.lat, z.lng, d)
                val dist = d[0]
                if (z.id !in inside && dist + loc.accuracy <= z.radius) {
                    inside += z.id
                    store.log("GPS: inside ${z.name}")
                } else if (z.id in inside && dist - loc.accuracy > z.radius + EXIT_MARGIN_M) {
                    inside -= z.id
                    store.log("GPS: left ${z.name} (${dist.toInt()} m from centre)")
                }
            }
            inside
        }
    }

    /** Turns the call divert on while there's still signal, then shuts the phone down. */
    private fun powerOff() {
        if (!Shell.available()) {
            val why = Shell.problem(this)
            store.log("Couldn't power off ($why)")
            Notify.alert(this, "Phone not powered off", "$why. ${Shell.fix(this)}, then try again.")
            return
        }
        store.log("POWER OFF requested")
        if (store.divertReady() && store.divertActive.isEmpty() && !Radios.airplaneOn(this)) {
            val type = store.divertType
            if (!Divert.send(this, Divert.onCode(type, store.divertNumber), "on:$type")) {
                Notify.alert(this, "Phone not powered off", "The call divert couldn't be turned on. See the Activity list.")
                return
            }
            Thread.sleep(store.divertDelaySec * 1000L)
        }
        // Holds off evaluate(), which would otherwise cancel the divert while the phone is shutting down.
        poweringOffUntil = System.currentTimeMillis() + 60_000
        val r = Shell.exec("svc power shutdown || reboot -p")
        if (r != null && !r.ok) {
            poweringOffUntil = 0
            store.log("Couldn't power off: ${r.out.take(200)}")
            Notify.alert(this, "Phone not powered off", "Android refused to shut down.")
        }
    }

    private fun evaluate(reason: String) {
        val now = System.currentTimeMillis()
        if (now < poweringOffUntil) return
        val enabled = store.zones.filter { it.enabled }.associateBy { it.id }
        val inside = store.editInside { it.filter { id -> id in enabled }.toSet() }
        val anyInside = inside.isNotEmpty() || store.manual

        if (store.overrideUntil != 0L && (!anyInside || store.overrideUntil <= now)) {
            if (anyInside) store.log("Back-online time is up: stealth resumes")
            store.overrideUntil = 0
        }
        val overridden = store.overridden(now)

        var actions = inside.mapNotNull { enabled[it]?.actions }.fold(Actions.NONE) { a, b -> a + b }
        if (store.manual) actions += Actions()
        if (!store.divertReady()) actions = actions.copy(divert = false)

        if (anyInside && !overridden) {
            if (!store.stealthOn || store.applied != actions || (retryRadios && Shell.permitted())) enter(actions)
        } else if (store.stealthOn || store.changed.isNotEmpty()) {
            restore(overridden)
        }

        // Cancel the divert once you've left every zone, or on Back online if it diverts all calls.
        val divert = store.divertActive
        if (divert.isNotEmpty() && (!anyInside || (overridden && divert == Divert.ALWAYS)) &&
            !Radios.airplaneOn(this) && now - lastDivertOffAttempt > 10 * 60_000L
        ) {
            main.post { refreshNotification() }
            if (Radios.waitForSignal(this)) {
                lastDivertOffAttempt = System.currentTimeMillis()
                Divert.send(this, Divert.offCode(divert), "off")
                Thread.sleep(5_000)
            } else {
                store.log("No mobile signal yet: will try cancelling the divert again")
            }
        }
    }

    private fun enter(actions: Actions) {
        val first = !store.stealthOn
        val before = if (first) Actions.NONE else store.applied
        store.stealthOn = true
        store.applied = actions
        if (first) {
            store.log("STEALTH ON in ${Notify.zoneNames(this, store)}: ${actions.summary()}")
            main.post { refreshNotification() }
        }

        // 1. Divert first, while there's still signal, and give the network time to accept it.
        if (actions.divert && !before.divert && store.divertActive.isEmpty() && !Radios.airplaneOn(this)) {
            val type = store.divertType
            if (Divert.send(this, Divert.onCode(type, store.divertNumber), "on:$type")) {
                Thread.sleep(store.divertDelaySec * 1000L)
            }
        }

        // 2. Then switch everything off, airplane mode last.
        val wanted = mapOf(
            Radios.DND to actions.dnd, Radios.SCANNING to actions.scanning, Radios.DATA to actions.mobileData,
            Radios.WIFI to actions.wifi, Radios.BLUETOOTH to actions.bluetooth, Radios.AIRPLANE to actions.airplane,
        )
        val shell = Shell.available()
        val failed = mutableListOf<String>()
        for (item in Radios.ORDER) {
            if (wanted[item] != true || item in store.changed) continue
            if (!Radios.needsChange(this, item, store)) continue
            if (Radios.needsShell(item) && !shell) {
                failed += item
                continue
            }
            if (Radios.turnOff(this, item, store)) store.changed = store.changed + item else failed += item
        }

        if (failed.isNotEmpty()) {
            val why = if (!shell) Shell.problem(this) else "Android refused"
            val list = failed.joinToString(", ") { Radios.label(it) }
            store.log("Couldn't switch off: $list ($why)")
            if (!retryRadios) {
                Notify.alert(
                    this, "Stealth is only partly on",
                    "$why, so these weren't switched off: $list. " +
                        if (!shell) "${Shell.fix(this)}; Stealth Pilot will finish the job." else ""
                )
            }
        } else if (retryRadios) {
            store.log("Stealth now fully on")
        }
        retryRadios = failed.isNotEmpty()
    }

    private fun restore(overridden: Boolean) {
        if (store.stealthOn) {
            store.stealthOn = false
            store.applied = Actions.NONE
            retryRadios = false
            store.log(if (overridden) "Restoring your settings (Back online)" else "STEALTH OFF: restoring your settings")
            main.post { refreshNotification() }
        }
        var shell: Boolean? = null
        val left = mutableListOf<String>()
        for (item in Radios.ORDER.reversed()) {
            if (item !in store.changed) continue
            if (Radios.isRestored(this, item)) {
                store.changed = store.changed - item
                continue
            }
            if (Radios.needsShell(item)) {
                if (shell == null) shell = Shell.available()
                if (shell != true) {
                    left += item
                    continue
                }
            }
            if (Radios.restore(this, item, store)) store.changed = store.changed - item else left += item
        }
        if (left.isNotEmpty()) {
            if (!restoreAlerted) {
                val list = left.joinToString(", ") { Radios.label(it) }
                store.log("Couldn't switch back: $list")
                Notify.alert(
                    this, "Turn your phone back on",
                    "Stealth Pilot couldn't switch back: $list. " +
                        (if (shell == false) "${Shell.problem(this)}. ${Shell.fix(this)} (it'll then finish by itself), " else "Android refused; ") +
                        "or switch them back yourself from Quick Settings."
                )
                restoreAlerted = true
            }
        } else {
            if (restoreAlerted) store.log("All settings restored")
            restoreAlerted = false
        }
    }

    // ---------------------------------------------------------------- main thread

    private fun refreshNotification() {
        getSystemService(NotificationManager::class.java).notify(Notify.STATUS_ID, Notify.status(this))
    }

    private fun afterEvaluate() {
        updateTracking()
        StealthTile.refresh(this)
        if (needed(store)) {
            refreshNotification()
        } else {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelfResult(lastStartId)
        }
    }

    @SuppressLint("MissingPermission")
    private fun updateTracking() {
        val want = store.inside.isNotEmpty() && Geofences.hasLocation(this)
        if (want && !tracking) {
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 60_000)
                .setMinUpdateIntervalMillis(30_000)
                .build()
            try {
                fused.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
                tracking = true
            } catch (e: Exception) {
                store.log("Couldn't start GPS: ${e.message}")
            }
        } else if (!want && tracking) {
            fused.removeLocationUpdates(locationCallback)
            tracking = false
        }
    }
}
