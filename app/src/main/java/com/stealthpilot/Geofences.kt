package com.stealthpilot

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices

/** Registers the zones with Android's battery-friendly geofencing, which wakes the app on entry/exit. */
object Geofences {
    fun hasLocation(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasBackground(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun pendingIntent(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 0, Intent(ctx, GeofenceReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    @SuppressLint("MissingPermission")
    fun sync(ctx: Context) {
        val app = ctx.applicationContext
        val store = Store.get(app)
        val client = LocationServices.getGeofencingClient(app)
        val pi = pendingIntent(app)
        val zones = store.zones.filter { it.enabled }
        client.removeGeofences(pi).addOnCompleteListener {
            if (zones.isEmpty() || !hasLocation(app) || !hasBackground(app)) return@addOnCompleteListener
            val request = GeofencingRequest.Builder()
                .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER)
                .addGeofences(zones.map { z ->
                    Geofence.Builder()
                        .setRequestId(z.id)
                        .setCircularRegion(z.lat, z.lng, z.radius.toFloat())
                        .setExpirationDuration(Geofence.NEVER_EXPIRE)
                        .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT)
                        .setNotificationResponsiveness(30_000)
                        .build()
                })
                .build()
            client.addGeofences(request, pi)
                .addOnSuccessListener { store.log("Watching ${zones.size} zone(s)") }
                .addOnFailureListener { e -> store.log("Couldn't register zones: ${e.message}") }
        }
    }
}

class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val store = Store.get(ctx)
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) {
            store.log("Zone watching error ${event.errorCode} (location may have been switched off)")
            return
        }
        val ids = event.triggeringGeofences?.map { it.requestId }.orEmpty()
        if (ids.isEmpty()) return
        val names = ids.mapNotNull { store.zone(it)?.name }.joinToString(", ")
        when (event.geofenceTransition) {
            Geofence.GEOFENCE_TRANSITION_ENTER -> {
                store.editInside { it + ids }
                store.log("Entered $names")
            }
            Geofence.GEOFENCE_TRANSITION_EXIT -> {
                store.editInside { it - ids.toSet() }
                store.log("Left $names")
            }
            else -> return
        }
        StealthService.kick(ctx, "zone")
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        // Geofences are cleared on restart and on app update: register them again.
        Geofences.sync(ctx)
        StealthService.kick(ctx, intent.action ?: "boot")
    }
}
