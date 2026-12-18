package com.stealthpilot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Notify {
    const val STATUS_ID = 1
    private const val ALERT_ID = 2
    private const val DIVERT_ID = 3
    private const val STATUS = "status"
    private const val ALERTS = "alerts"

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(STATUS, "Stealth status", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows while you're in a zone, with the Back online button"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(ALERTS, "Problems", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "When something couldn't be switched, e.g. Shizuku isn't running"
            }
        )
    }

    private fun openApp(ctx: Context) = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun serviceAction(ctx: Context, action: String, req: Int) = PendingIntent.getForegroundService(
        ctx, req, Intent(ctx, StealthService::class.java).setAction(action).putExtra("reason", "notification"),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun action(text: String, pi: PendingIntent) =
        Notification.Action.Builder(null, text, pi).build()

    fun zoneNames(ctx: Context, store: Store): String {
        val ids = store.inside
        val names = store.zones.filter { it.id in ids && it.enabled }.map { it.name }.toMutableList()
        if (store.manual) names += "manual"
        return names.joinToString(", ").ifEmpty { "no zone" }
    }

    fun overrideLabel(ctx: Context): String = when (val m = Store.get(ctx).overrideMinutes) {
        0 -> "until I leave"
        else -> "$m min"
    }

    /** The ongoing notification shown while the service runs. */
    fun status(ctx: Context): Notification {
        val store = Store.get(ctx)
        val b = Notification.Builder(ctx, STATUS)
            .setSmallIcon(R.drawable.ic_stealth)
            .setOngoing(true)
            .setContentIntent(openApp(ctx))
            .setOnlyAlertOnce(true)
        val where = zoneNames(ctx, store)
        when {
            store.stealthOn -> {
                val divert = if (store.divertActive.isNotEmpty()) " Calls diverted to ${store.divertNumber}." else ""
                b.setContentTitle("Stealth on · $where")
                    .setContentText("Tap Back online in an emergency.$divert")
                    .addAction(action("Back online (${overrideLabel(ctx)})", serviceAction(ctx, StealthService.A_OVERRIDE, 1)))
                if (store.manual) b.addAction(action("End stealth", serviceAction(ctx, StealthService.A_MANUAL_OFF, 3)))
            }
            store.overridden() -> {
                val until = if (store.overrideUntil == Long.MAX_VALUE) "until you leave"
                else "until " + SimpleDateFormat("HH:mm", Locale.UK).format(Date(store.overrideUntil))
                b.setContentTitle("Back online $until")
                    .setContentText("In $where. Stealth resumes automatically.")
                    .addAction(action("Resume stealth", serviceAction(ctx, StealthService.A_RESUME, 2)))
            }
            store.changed.isNotEmpty() -> {
                b.setContentTitle("Waiting to restore your settings")
                    .setContentText(
                        "Couldn't switch back: " + store.changed.joinToString(", ") { Radios.label(it) } +
                            ". Start Shizuku, or switch them back yourself."
                    )
                    .setStyle(Notification.BigTextStyle())
            }
            store.divertActive.isNotEmpty() -> {
                b.setContentTitle("Cancelling call divert")
                    .setContentText("Waiting for mobile signal…")
            }
            else -> b.setContentTitle("Watching your zones").setContentText("In $where")
        }
        return b.build()
    }

    fun alert(ctx: Context, title: String, text: String) {
        val n = Notification.Builder(ctx, ALERTS)
            .setSmallIcon(R.drawable.ic_stealth)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(ALERT_ID, n)
    }

    /** Fallback when Shizuku is off: tapping it opens [DivertActivity] in the foreground. */
    fun divertTap(ctx: Context, code: String, kind: String) {
        val pi = PendingIntent.getActivity(
            ctx, 10, Divert.intent(ctx, code, kind).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = if (kind == "off") "Tap to cancel call divert" else "Tap to turn on call divert"
        val n = Notification.Builder(ctx, ALERTS)
            .setSmallIcon(R.drawable.ic_stealth)
            .setContentTitle(title)
            .setContentText("Shizuku isn't running, so Stealth Pilot can't do this by itself.")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(DIVERT_ID, n)
    }

    fun cancelDivertTap(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java).cancel(DIVERT_ID)
    }
}
