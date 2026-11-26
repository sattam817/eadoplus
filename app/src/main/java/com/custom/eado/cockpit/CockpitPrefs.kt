package com.custom.eado.cockpit

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

class CockpitPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("eado_cockpit_prefs", Context.MODE_PRIVATE)

    // ---- Map camera / last position -------------------------------------------------------
    // Written in ONE batch (see saveMapState) and only occasionally, to spare the head unit's flash.

    val mapZoom: Double
        get() = prefs.getFloat("map_zoom", DEFAULT_ZOOM.toFloat()).toDouble()

    val mapPitch: Double
        get() = prefs.getFloat("map_pitch", DEFAULT_PITCH.toFloat()).toDouble()

    val mapBearing: Double
        get() = prefs.getFloat("map_bearing", 0f).toDouble()

    // Stored as raw double bits so no precision is lost (Float is only ~0.5 m at this longitude).
    val lastLat: Double
        get() = Double.fromBits(prefs.getLong("last_lat_bits", DEFAULT_LAT.toRawBits()))

    val lastLng: Double
        get() = Double.fromBits(prefs.getLong("last_lng_bits", DEFAULT_LNG.toRawBits()))

    fun saveMapState(lat: Double, lng: Double, zoom: Double, pitch: Double, bearing: Double) {
        prefs.edit {
            putLong("last_lat_bits", lat.toRawBits())
            putLong("last_lng_bits", lng.toRawBits())
            putFloat("map_zoom", zoom.toFloat())
            putFloat("map_pitch", pitch.toFloat())
            putFloat("map_bearing", bearing.toFloat())
        }
    }

    // ---- Layout ---------------------------------------------------------------------------

    // Percentage of the screen height given to the map (30% .. 70%, default 50%)
    var splitTopPercent: Int
        get() = prefs.getInt("split_top_percent", 50).coerceIn(30, 70)
        set(value) = prefs.edit { putInt("split_top_percent", value.coerceIn(30, 70)) }

    // Whether dock buttons try to open apps in split-screen (some ROMs do not support it).
    var splitEnabled: Boolean
        get() = prefs.getBoolean("split_enabled", true)
        set(value) = prefs.edit { putBoolean("split_enabled", value) }

    // ---- Dock slots (slot 1 is always the "return to OEM system" button) ---------------------

    var slot2Package: String
        get() = prefs.getString("slot_2_pkg", "com.google.android.youtube") ?: "com.google.android.youtube"
        set(value) = prefs.edit { putString("slot_2_pkg", value) }

    var slot2Label: String
        get() = prefs.getString("slot_2_label", "يوتيوب") ?: "يوتيوب"
        set(value) = prefs.edit { putString("slot_2_label", value) }

    var slot3Package: String
        get() = prefs.getString("slot_3_pkg", "sa.hudhud.maps") ?: "sa.hudhud.maps"
        set(value) = prefs.edit { putString("slot_3_pkg", value) }

    var slot3Label: String
        get() = prefs.getString("slot_3_label", "هدهد") ?: "هدهد"
        set(value) = prefs.edit { putString("slot_3_label", value) }

    // The OEM / original launcher of the Carlinkit box, stored as a flattened ComponentName
    // ("pkg/.Activity"). Empty = not chosen yet.
    var oemComponent: String
        get() = prefs.getString("oem_component", "") ?: ""
        set(value) = prefs.edit { putString("oem_component", value) }

    fun resetAll() {
        prefs.edit { clear() }
    }

    companion object {
        const val DEFAULT_ZOOM = 14.5
        const val DEFAULT_PITCH = 48.0
        const val DEFAULT_LAT = 24.7136 // Riyadh
        const val DEFAULT_LNG = 46.6753
    }
}
