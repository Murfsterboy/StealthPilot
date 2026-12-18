package com.stealthpilot

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.location.Geocoder
import android.os.Bundle
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.concurrent.thread

/** Add or edit a zone: tap the map (OpenStreetMap, no account needed) to set its centre, then pick a radius. */
class ZoneEditActivity : Activity() {
    private lateinit var store: Store
    private lateinit var map: MapView
    private lateinit var marker: Marker
    private lateinit var circle: Polygon
    private lateinit var radiusLabel: TextView
    private var existing: Zone? = null
    private var centre: GeoPoint? = null
    private var radius = 200
    private var actions = Actions()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store.get(this)
        Configuration.getInstance().apply {
            userAgentValue = packageName
            osmdroidBasePath = File(cacheDir, "osmdroid")
            osmdroidTileCache = File(cacheDir, "osmdroid/tiles")
        }
        existing = store.zone(intent.getStringExtra("id"))
        existing?.let {
            centre = GeoPoint(it.lat, it.lng)
            radius = it.radius
            actions = it.actions
        }
        title = if (existing == null) "New zone" else "Edit zone"

        val ui = Ui(this, page())
        val name = EditText(this).apply {
            hint = "Name, e.g. Office"
            setText(existing?.name ?: "")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        ui.add(name)

        // Address search
        ui.row {
            val query = EditText(ctx).apply {
                hint = "Search for a place or postcode"
                isSingleLine = true
                imeOptions = EditorInfo.IME_ACTION_SEARCH
            }
            val go = Button(ctx).apply { text = "Find"; isAllCaps = false }
            val search = { find(query.text.toString()) }
            go.setOnClickListener { search() }
            query.setOnEditorActionListener { _, _, _ -> search(); true }
            root.addView(query, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            root.addView(go)
        }

        ui.text("Tap the map to set the middle of the zone.", 13f, 0.75f)
        map = MapView(this).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            controller.setZoom(if (centre != null) 16.0 else 6.0)
            controller.setCenter(centre ?: GeoPoint(54.0, -2.5))
            // Let the map, not the page, take drags.
            setOnTouchListener { v, _ -> v.parent.requestDisallowInterceptTouchEvent(true); false }
        }
        circle = Polygon(map).apply {
            fillPaint.color = 0x334FC3F7
            outlinePaint.color = 0xFF0288D1.toInt()
            outlinePaint.strokeWidth = dp(2).toFloat()
            setOnClickListener { _, _, _ -> false }
        }
        marker = Marker(map).apply {
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            setOnMarkerClickListener { _, _ -> true }
        }
        map.overlays.add(MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint): Boolean {
                setCentre(p, animate = false)
                return true
            }

            override fun longPressHelper(p: GeoPoint) = false
        }))
        map.overlays.add(circle)
        map.overlays.add(marker)
        ui.add(map, dp(340))
        ui.button("Use where I am now") { useMyLocation() }

        radiusLabel = ui.text("", 16f)
        val seek = SeekBar(this).apply {
            max = (MAX_RADIUS - MIN_RADIUS) / 10
            progress = (radius - MIN_RADIUS) / 10
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    radius = MIN_RADIUS + p * 10
                    updateCircle()
                }

                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        ui.add(seek)
        ui.text("100 m is the smallest that works reliably; 150–300 m suits most buildings.", 13f, 0.75f)

        ui.header("In this zone")
        ui.check("Airplane mode (no calls, texts or mobile data)", actions.airplane) { actions = actions.copy(airplane = it) }
        ui.check("Wi-Fi off", actions.wifi) { actions = actions.copy(wifi = it) }
        ui.check("Bluetooth off", actions.bluetooth) { actions = actions.copy(bluetooth = it) }
        ui.check("Wi-Fi & Bluetooth scanning off (stops the phone sending out signals)", actions.scanning) { actions = actions.copy(scanning = it) }
        ui.check("Mobile data off (only matters without airplane mode)", actions.mobileData) { actions = actions.copy(mobileData = it) }
        ui.check("Do Not Disturb", actions.dnd) { actions = actions.copy(dnd = it) }
        ui.check("Divert calls", actions.divert) { actions = actions.copy(divert = it) }
        if (!store.divertReady()) ui.text("Call divert is off or has no number yet: set it in Settings.", 13f, 0.75f)
        else if (store.divertType == Divert.UNREACHABLE) {
            ui.text("\"When unreachable\" divert only kicks in with airplane mode on.", 13f, 0.75f)
        }

        ui.space(16)
        ui.button("Save") {
            val c = centre
            if (c == null) {
                Toast.makeText(this, "Tap the map to place the zone first", Toast.LENGTH_SHORT).show()
                return@button
            }
            val zone = Zone(
                id = existing?.id ?: UUID.randomUUID().toString(),
                name = name.text.toString().trim().ifEmpty { "Zone ${store.zones.size + 1}" },
                lat = c.latitude, lng = c.longitude, radius = radius,
                enabled = existing?.enabled ?: true, actions = actions,
            )
            store.saveZone(zone)
            store.log("Saved zone ${zone.name} (${zone.radius} m)")
            Geofences.sync(this)
            StealthService.kick(this, "zone saved")
            finish()
        }
        existing?.let { z ->
            ui.button("Delete zone") {
                AlertDialog.Builder(this)
                    .setMessage("Delete ${z.name}?")
                    .setPositiveButton("Delete") { _, _ ->
                        store.deleteZone(z.id)
                        store.log("Deleted zone ${z.name}")
                        Geofences.sync(this)
                        StealthService.kick(this, "zone deleted")
                        finish()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }

        centre?.let { setCentre(it, animate = false) } ?: run {
            updateCircle()
            if (Geofences.hasLocation(this)) useMyLocation(quiet = true)
        }
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
    }

    override fun onPause() {
        map.onPause()
        super.onPause()
    }

    private fun setCentre(p: GeoPoint, animate: Boolean) {
        centre = p
        if (animate) map.controller.animateTo(p, 16.0, 600L) else map.controller.setCenter(p)
        updateCircle()
    }

    private fun updateCircle() {
        radiusLabel.text = "Radius: $radius m"
        val c = centre
        if (c == null) {
            circle.isVisible = false
            marker.isEnabled = false
        } else {
            circle.points = Polygon.pointsAsCircle(c, radius.toDouble())
            circle.isVisible = true
            marker.position = c
            marker.isEnabled = true
        }
        map.invalidate()
    }

    @SuppressLint("MissingPermission")
    private fun useMyLocation(quiet: Boolean = false) {
        if (!Geofences.hasLocation(this)) {
            Toast.makeText(this, "Allow location on the main screen first", Toast.LENGTH_SHORT).show()
            return
        }
        LocationServices.getFusedLocationProviderClient(this)
            .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
            .addOnSuccessListener { loc ->
                if (loc != null && !isFinishing) setCentre(GeoPoint(loc.latitude, loc.longitude), animate = true)
                else if (!quiet) Toast.makeText(this, "Couldn't get your location yet", Toast.LENGTH_SHORT).show()
            }
    }

    private fun find(query: String) {
        if (query.isBlank()) return
        thread {
            val result = try {
                @Suppress("DEPRECATION")
                Geocoder(this, Locale.UK).getFromLocationName(query, 1)?.firstOrNull()
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                if (result == null) Toast.makeText(this, "Couldn't find \"$query\"", Toast.LENGTH_SHORT).show()
                else setCentre(GeoPoint(result.latitude, result.longitude), animate = true)
            }
        }
    }

    companion object {
        const val MIN_RADIUS = 100
        const val MAX_RADIUS = 2000
    }
}
