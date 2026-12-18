package com.stealthpilot

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.os.Bundle
import android.telecom.TelecomManager
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.widget.EditText
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Toast

class SettingsActivity : Activity() {
    private lateinit var store: Store

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store.get(this)
        val ui = Ui(this, page())

        // ---------------------------------------------------------- Call divert
        ui.header("Call divert")
        ui.text(
            "When Stealth starts, your calls are diverted to the number below. It's cancelled when you leave " +
                "the zone. Your network may charge diverted calls like a normal call from your phone.",
            13f, 0.75f,
        )
        ui.switch("Divert calls in Stealth mode", store.divertEnabled) {
            store.divertEnabled = it
            if (it && checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE), 1)
            }
        }
        val number = EditText(this).apply {
            hint = "Number to divert to, e.g. 07700 900123"
            inputType = InputType.TYPE_CLASS_PHONE
            setText(store.divertNumber)
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    store.divertNumber = s.toString().trim()
                }

                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        ui.add(number)

        ui.text("Divert", 15f).setPadding(0, dp(12), 0, 0)
        val type = RadioGroup(this)
        val unreachable = RadioButton(this).apply {
            text = "When unreachable (recommended): only while the phone is offline"
            id = 101
        }
        val always = RadioButton(this).apply {
            text = "All calls: use if your zone doesn't turn on airplane mode"
            id = 102
        }
        type.addView(unreachable)
        type.addView(always)
        type.check(if (store.divertType == Divert.ALWAYS) 102 else 101)
        type.setOnCheckedChangeListener { _, id -> store.divertType = if (id == 102) Divert.ALWAYS else Divert.UNREACHABLE }
        ui.add(type)

        simPicker(ui)

        ui.text("Wait before going offline: ${store.divertDelaySec} s", 15f).apply {
            setPadding(0, dp(12), 0, 0)
            setOnClickListener {
                val options = arrayOf(5, 10, 15, 20, 30)
                AlertDialog.Builder(this@SettingsActivity)
                    .setTitle("Seconds to let the network accept the divert")
                    .setItems(options.map { "$it seconds" }.toTypedArray()) { _, i ->
                        store.divertDelaySec = options[i]
                        text = "Wait before going offline: ${options[i]} s"
                    }
                    .show()
            }
        }
        ui.text("Tap to change. Gives the network time to confirm before airplane mode goes on.", 13f, 0.75f)

        ui.space(8)
        ui.button("Test: turn divert on now") {
            if (!store.divertReady()) {
                Toast.makeText(this, "Switch divert on and enter a number first", Toast.LENGTH_SHORT).show()
                return@button
            }
            val t = store.divertType
            startActivity(Divert.intent(this, Divert.onCode(t, store.divertNumber), "on:$t"))
        }
        ui.button("Cancel all diverts now (##002#)") {
            startActivity(Divert.intent(this, Divert.CANCEL_ALL, "off"))
        }
        ui.text("Your phone shows the network's reply after each test.", 13f, 0.75f)

        // ---------------------------------------------------------- Emergency
        ui.header("Back online (emergency)")
        ui.text(
            "The Back online button (in the notification, the Quick Settings tile and this app) switches everything back on. " +
                "Emergency calls (999 / 112) always work, even in Stealth.",
            13f, 0.75f,
        )
        val durations = listOf(15 to "15 minutes", 30 to "30 minutes", 60 to "1 hour", 0 to "Until I leave the zone")
        val dur = RadioGroup(this)
        durations.forEachIndexed { i, (mins, label) ->
            dur.addView(RadioButton(this).apply { text = label; id = 200 + i })
        }
        dur.check(200 + durations.indexOfFirst { it.first == store.overrideMinutes }.coerceAtLeast(0))
        dur.setOnCheckedChangeListener { _, id -> store.overrideMinutes = durations[id - 200].first }
        ui.add(dur)

        // ---------------------------------------------------------- DND
        ui.header("Do Not Disturb")
        ui.switch("Let alarms through", store.dndAllowAlarms) { store.dndAllowAlarms = it }
        ui.text("Off = total silence, as if the phone were off.", 13f, 0.75f)
    }

    private fun simPicker(ui: Ui) {
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return
        val tm = getSystemService(TelecomManager::class.java) ?: return
        val accounts = try { tm.callCapablePhoneAccounts } catch (e: SecurityException) { return }
        if (accounts.size < 2) return
        ui.text("SIM to divert", 15f).setPadding(0, dp(12), 0, 0)
        val group = RadioGroup(this)
        group.addView(RadioButton(this).apply { text = "Phone's default SIM"; id = 300 })
        accounts.forEachIndexed { i, h ->
            val label = tm.getPhoneAccount(h)?.label ?: "SIM ${i + 1}"
            group.addView(RadioButton(this).apply { text = label; id = 301 + i })
        }
        val current = accounts.indexOfFirst { it.componentName.flattenToString() == store.simComponent && it.id == store.simId }
        group.check(if (current >= 0) 301 + current else 300)
        group.setOnCheckedChangeListener { _, id ->
            if (id == 300) {
                store.simComponent = ""
                store.simId = ""
            } else {
                val h = accounts[id - 301]
                store.simComponent = h.componentName.flattenToString()
                store.simId = h.id
            }
        }
        ui.add(group)
    }
}
