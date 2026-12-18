package com.stealthpilot

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.provider.Settings
import android.telephony.ServiceState
import android.telephony.TelephonyManager

/**
 * Reads and changes the phone's radios. Airplane mode, Wi-Fi, Bluetooth, mobile data and background
 * scanning go through Shizuku (ordinary apps aren't allowed to change them); Do Not Disturb uses the
 * normal Android permission. Every function here blocks: call from a background thread.
 */
object Radios {
    const val AIRPLANE = "airplane"
    const val WIFI = "wifi"
    const val BLUETOOTH = "bluetooth"
    const val DATA = "data"
    const val SCANNING = "scanning"
    const val DND = "dnd"

    /** Order to turn things off; restoring runs in reverse. */
    val ORDER = listOf(DND, SCANNING, DATA, WIFI, BLUETOOTH, AIRPLANE)

    fun label(item: String) = when (item) {
        AIRPLANE -> "airplane mode"
        WIFI -> "Wi-Fi"
        BLUETOOTH -> "Bluetooth"
        DATA -> "mobile data"
        SCANNING -> "Wi-Fi/Bluetooth scanning"
        DND -> "Do Not Disturb"
        else -> item
    }

    fun airplaneOn(ctx: Context) =
        Settings.Global.getInt(ctx.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1

    fun wifiOn(ctx: Context) = ctx.getSystemService(WifiManager::class.java)?.isWifiEnabled == true

    fun bluetoothOn(ctx: Context) =
        Settings.Global.getInt(ctx.contentResolver, Settings.Global.BLUETOOTH_ON, 0) == 1

    fun dataOn(ctx: Context): Boolean = try {
        ctx.getSystemService(TelephonyManager::class.java)?.isDataEnabled == true
    } catch (e: SecurityException) {
        Shell.exec("settings get global mobile_data")?.out?.trim() == "1"
    }

    /** Is [item] currently in the "on" state that Stealth mode would change? */
    fun needsChange(ctx: Context, item: String, store: Store): Boolean = when (item) {
        AIRPLANE -> !airplaneOn(ctx)
        WIFI -> wifiOn(ctx)
        BLUETOOTH -> bluetoothOn(ctx)
        DATA -> dataOn(ctx)
        SCANNING -> true
        DND -> ctx.getSystemService(NotificationManager::class.java).currentInterruptionFilter != dndFilter(store)
        else -> false
    }

    fun needsShell(item: String) = item != DND

    /** True if [item] is already back to normal (e.g. you switched it back yourself). */
    fun isRestored(ctx: Context, item: String): Boolean = when (item) {
        AIRPLANE -> !airplaneOn(ctx)
        WIFI -> wifiOn(ctx)
        BLUETOOTH -> bluetoothOn(ctx)
        else -> false
    }

    private fun dndFilter(store: Store) =
        if (store.dndAllowAlarms) NotificationManager.INTERRUPTION_FILTER_ALARMS
        else NotificationManager.INTERRUPTION_FILTER_NONE

    /** Puts [item] into its Stealth state. Returns true if it worked. */
    fun turnOff(ctx: Context, item: String, store: Store): Boolean = when (item) {
        AIRPLANE -> sh("cmd connectivity airplane-mode enable") && airplaneOn(ctx)
        WIFI -> sh("svc wifi disable")
        BLUETOOTH -> sh("svc bluetooth disable || cmd bluetooth_manager disable")
        DATA -> sh("svc data disable")
        SCANNING -> {
            val r = Shell.exec("settings get global wifi_scan_always_enabled; settings get global ble_scan_always_enabled")
            val lines = r?.out?.lines()?.map { it.trim() }
            if (r == null || lines == null || lines.size < 2) false else {
                store.prevWifiScan = lines[0]
                store.prevBleScan = lines[1]
                sh("settings put global wifi_scan_always_enabled 0; settings put global ble_scan_always_enabled 0")
            }
        }
        DND -> {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (!nm.isNotificationPolicyAccessGranted) sh("cmd notification allow_dnd ${ctx.packageName}")
            if (nm.isNotificationPolicyAccessGranted) {
                store.prevDnd = nm.currentInterruptionFilter
                nm.setInterruptionFilter(dndFilter(store))
                true
            } else false
        }
        else -> false
    }

    /** Puts [item] back how it was. Returns true if it worked. */
    fun restore(ctx: Context, item: String, store: Store): Boolean = when (item) {
        AIRPLANE -> !airplaneOn(ctx) || (sh("cmd connectivity airplane-mode disable") && !airplaneOn(ctx))
        WIFI -> sh("svc wifi enable")
        BLUETOOTH -> sh("svc bluetooth enable || cmd bluetooth_manager enable")
        DATA -> sh("svc data enable")
        SCANNING -> sh(restoreSetting("wifi_scan_always_enabled", store.prevWifiScan) + "; " +
            restoreSetting("ble_scan_always_enabled", store.prevBleScan))
        DND -> {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.isNotificationPolicyAccessGranted) {
                val prev = store.prevDnd
                nm.setInterruptionFilter(
                    if (prev == NotificationManager.INTERRUPTION_FILTER_UNKNOWN) NotificationManager.INTERRUPTION_FILTER_ALL else prev
                )
                true
            } else false
        }
        else -> true
    }

    private fun restoreSetting(key: String, prev: String) =
        if (prev == "null" || prev.isBlank()) "settings delete global $key" else "settings put global $key $prev"

    private fun sh(cmd: String): Boolean {
        val r = Shell.exec(cmd) ?: return false
        if (!r.ok) Store.instanceLog("Command failed ($cmd): ${r.out.take(200)}")
        return r.ok
    }

    /** Waits until the phone is connected to the mobile network (or [timeoutMs] passes). */
    fun waitForSignal(ctx: Context, timeoutMs: Long = 90_000): Boolean {
        val tm = ctx.getSystemService(TelephonyManager::class.java) ?: return false
        if (ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            Thread.sleep(20_000)
            return true
        }
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val state = try { tm.serviceState?.state } catch (e: SecurityException) { null }
            if (state == ServiceState.STATE_IN_SERVICE) {
                Thread.sleep(3_000) // let registration settle before sending codes
                return true
            }
            Thread.sleep(2_000)
        }
        return false
    }
}
