package com.stealthpilot

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.telecom.TelecomManager
import android.widget.Toast

/**
 * Call divert using the standard GSM network codes (the same ones you could type into the dialler):
 *   **62*number#  divert when unreachable    ##62#  cancel
 *   **21*number#  divert all calls           ##21#  cancel
 *   ##002#        cancel every divert
 */
object Divert {
    const val UNREACHABLE = "unreachable"
    const val ALWAYS = "always"
    const val CANCEL_ALL = "##002#"

    fun clean(number: String) = number.filterIndexed { i, c -> c.isDigit() || (c == '+' && i == 0) }

    fun onCode(type: String, number: String) = (if (type == ALWAYS) "**21*" else "**62*") + clean(number) + "#"

    fun offCode(type: String) = if (type == ALWAYS) "##21#" else "##62#"

    fun typeLabel(type: String) = if (type == ALWAYS) "all calls" else "when unreachable"

    /**
     * Turns the divert on ([kind] = "on:<type>") or off ("off") from anywhere, including the background.
     * Uses Shizuku to open [DivertActivity], because Android stops background apps from opening screens.
     * Without Shizuku it posts a notification to tap instead. Blocking.
     */
    fun send(ctx: Context, code: String, kind: String): Boolean {
        val store = Store.get(ctx)
        if (Shell.available()) {
            val r = Shell.exec(
                "am start -W -n ${ctx.packageName}/${DivertActivity::class.java.name} " +
                    "--es code '$code' --es kind '$kind' --es token '${store.token}'"
            )
            if (r != null && r.ok && !r.out.contains("Error")) return true
            store.log("Couldn't open the divert screen through Shizuku: ${r?.out?.take(200)}")
        }
        Notify.divertTap(ctx, code, kind)
        store.log("Shizuku not available: posted a notification to tap for call divert")
        return false
    }

    fun intent(ctx: Context, code: String, kind: String): Intent =
        Intent(ctx, DivertActivity::class.java)
            .putExtra("code", code)
            .putExtra("kind", kind)
            .putExtra("token", Store.get(ctx).token)
}

/** Invisible screen that hands a divert code to the phone app, then closes. */
class DivertActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        val store = Store.get(this)
        val code = intent.getStringExtra("code") ?: ""
        val kind = intent.getStringExtra("kind") ?: ""
        if (intent.getStringExtra("token") != store.token || !Regex("[*#0-9+]+").matches(code)) {
            finish()
            return
        }
        Notify.cancelDivertTap(this)
        if (checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            store.log("Call divert needs the Phone permission: open Stealth Pilot to allow it")
            Toast.makeText(this, "Stealth Pilot needs the Phone permission to divert calls", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        try {
            val extras = Bundle()
            store.simHandle()?.let { extras.putParcelable(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, it) }
            getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", code, null), extras)
            when {
                kind == "off" -> store.divertActive = ""
                kind.startsWith("on:") -> store.divertActive = kind.removePrefix("on:")
            }
            store.log(
                when {
                    kind.startsWith("on:") -> "Call divert ON (${Divert.typeLabel(kind.removePrefix("on:"))}) sent to the network"
                    code == Divert.CANCEL_ALL -> "Cancel all diverts sent to the network"
                    else -> "Call divert OFF sent to the network"
                }
            )
        } catch (e: Exception) {
            store.log("Call divert failed: ${e.message}")
        }
        finish()
    }
}
