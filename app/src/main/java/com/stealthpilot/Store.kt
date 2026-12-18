package com.stealthpilot

import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.telecom.PhoneAccountHandle
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/** What Stealth mode does in a zone. */
data class Actions(
    val airplane: Boolean = true,
    val wifi: Boolean = true,
    val bluetooth: Boolean = true,
    val mobileData: Boolean = false,
    val scanning: Boolean = true,
    val dnd: Boolean = true,
    val divert: Boolean = true,
) {
    operator fun plus(o: Actions) = Actions(
        airplane || o.airplane, wifi || o.wifi, bluetooth || o.bluetooth,
        mobileData || o.mobileData, scanning || o.scanning, dnd || o.dnd, divert || o.divert,
    )

    fun toJson(): JSONObject = JSONObject()
        .put("airplane", airplane).put("wifi", wifi).put("bluetooth", bluetooth)
        .put("mobileData", mobileData).put("scanning", scanning).put("dnd", dnd).put("divert", divert)

    fun summary(): String = buildList {
        if (airplane) add("Airplane")
        if (wifi) add("Wi-Fi off")
        if (bluetooth) add("Bluetooth off")
        if (mobileData) add("Data off")
        if (scanning) add("Scanning off")
        if (dnd) add("Do Not Disturb")
        if (divert) add("Divert calls")
    }.joinToString(" · ").ifEmpty { "Nothing" }

    companion object {
        val NONE = Actions(false, false, false, false, false, false, false)
        fun fromJson(j: JSONObject?): Actions = if (j == null) Actions() else Actions(
            j.optBoolean("airplane", true), j.optBoolean("wifi", true), j.optBoolean("bluetooth", true),
            j.optBoolean("mobileData", false), j.optBoolean("scanning", true), j.optBoolean("dnd", true),
            j.optBoolean("divert", true),
        )
    }
}

data class Zone(
    val id: String,
    val name: String,
    val lat: Double,
    val lng: Double,
    val radius: Int,
    val enabled: Boolean = true,
    val actions: Actions = Actions(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("lat", lat).put("lng", lng)
        .put("radius", radius).put("enabled", enabled).put("actions", actions.toJson())

    companion object {
        fun fromJson(j: JSONObject) = Zone(
            j.getString("id"), j.optString("name", "Zone"), j.getDouble("lat"), j.getDouble("lng"),
            j.optInt("radius", 200), j.optBoolean("enabled", true), Actions.fromJson(j.optJSONObject("actions")),
        )
    }
}

/** Everything the app keeps: zones, settings and the live Stealth state (so it survives restarts). */
class Store private constructor(ctx: Context) {
    val sp: SharedPreferences = ctx.getSharedPreferences("stealth", Context.MODE_PRIVATE)

    // ---- Zones ----
    var zones: List<Zone>
        get() = try {
            val a = JSONArray(sp.getString("zones", "[]"))
            (0 until a.length()).map { Zone.fromJson(a.getJSONObject(it)) }
        } catch (e: Exception) {
            emptyList()
        }
        set(v) {
            sp.edit().putString("zones", JSONArray(v.map { it.toJson() }).toString()).commit()
        }

    fun zone(id: String?) = zones.find { it.id == id }

    fun saveZone(z: Zone) {
        val list = zones
        zones = if (list.any { it.id == z.id }) list.map { if (it.id == z.id) z else it } else list + z
    }

    fun deleteZone(id: String) {
        zones = zones.filter { it.id != id }
        editInside { it - id }
    }

    /** Changes [inside] atomically (geofence events and GPS checks arrive on different threads). */
    @Synchronized
    fun editInside(change: (Set<String>) -> Set<String>): Set<String> {
        val before = inside
        val after = change(before)
        if (after != before) inside = after
        return after
    }

    // ---- Settings ----
    var divertEnabled by bool("divert_enabled", false)
    var divertNumber by string("divert_number", "")
    var divertType by string("divert_type", Divert.UNREACHABLE)
    var divertDelaySec by int("divert_delay", 10)
    var simComponent by string("sim_component", "")
    var simId by string("sim_id", "")
    var overrideMinutes by int("override_minutes", 30) // 0 = until I leave the zone
    var dndAllowAlarms by bool("dnd_alarms", false)

    fun simHandle(): PhoneAccountHandle? {
        val c = ComponentName.unflattenFromString(simComponent) ?: return null
        return if (simId.isEmpty()) null else PhoneAccountHandle(c, simId)
    }

    fun divertReady() = divertEnabled && Divert.clean(divertNumber).length >= 3

    /** Private token so only this app (and its Shizuku shell) can trigger DivertActivity. */
    val token: String
        get() = sp.getString("token", null) ?: run {
            val t = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            sp.edit().putString("token", t).commit()
            t
        }

    // ---- Live state ----
    /** Zone ids we're currently inside. */
    var inside by stringSet("inside")
    /** Stealth started by hand (button or Quick Settings tile). */
    var manual by bool("manual", false)
    /** Stealth settings are applied right now. */
    var stealthOn by bool("stealth_on", false)
    /** What's applied, so a change of zones can add to it. */
    var applied: Actions
        get() = sp.getString("applied", null)?.let { Actions.fromJson(JSONObject(it)) } ?: Actions.NONE
        set(v) {
            sp.edit().putString("applied", v.toJson().toString()).commit()
        }
    /** Settings this app changed and still has to put back: airplane, wifi, bluetooth, data, scanning, dnd. */
    var changed by stringSet("changed")
    /** "Back online" (emergency) ends at this time; Long.MAX_VALUE = when you leave the zone; 0 = not active. */
    var overrideUntil by long("override_until", 0L)
    /** Divert type currently set on the network by this app ("" = none). */
    var divertActive by string("divert_active", "")
    var prevDnd by int("prev_dnd", 1)
    var prevWifiScan by string("prev_wifi_scan", "1")
    var prevBleScan by string("prev_ble_scan", "1")

    fun overridden(now: Long = System.currentTimeMillis()) = overrideUntil > now

    // ---- Activity log ----
    fun log(msg: String) {
        val line = SimpleDateFormat("dd MMM HH:mm:ss", Locale.UK).format(Date()) + "  " + msg
        android.util.Log.i("StealthPilot", msg)
        synchronized(this) {
            val lines = (listOf(line) + logLines()).take(100)
            sp.edit().putString("log", lines.joinToString("\n")).commit()
        }
    }

    fun logLines(): List<String> = sp.getString("log", "")!!.split("\n").filter { it.isNotBlank() }

    // ---- Helpers ----
    private fun bool(key: String, def: Boolean) = object : ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getBoolean(key, def)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) {
            sp.edit().putBoolean(key, value).commit()
        }
    }

    private fun int(key: String, def: Int) = object : ReadWriteProperty<Any?, Int> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getInt(key, def)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) {
            sp.edit().putInt(key, value).commit()
        }
    }

    private fun long(key: String, def: Long) = object : ReadWriteProperty<Any?, Long> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getLong(key, def)
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Long) {
            sp.edit().putLong(key, value).commit()
        }
    }

    private fun string(key: String, def: String) = object : ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: KProperty<*>) = sp.getString(key, def) ?: def
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) {
            sp.edit().putString(key, value).commit()
        }
    }

    private fun stringSet(key: String) = object : ReadWriteProperty<Any?, Set<String>> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): Set<String> =
            HashSet(sp.getStringSet(key, emptySet()) ?: emptySet())
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Set<String>) {
            sp.edit().putStringSet(key, HashSet(value)).commit()
        }
    }

    companion object {
        const val MANUAL = "manual"

        @Volatile private var instance: Store? = null

        /** Logs from code that has no Context to hand (only if the store is already loaded). */
        fun instanceLog(msg: String) {
            instance?.log(msg)
        }
        fun get(ctx: Context): Store = instance ?: synchronized(this) {
            instance ?: Store(ctx.applicationContext).also { instance = it }
        }
    }
}
