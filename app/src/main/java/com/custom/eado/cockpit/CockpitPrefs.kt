package com.custom.eado.cockpit

import android.content.Context
import android.content.SharedPreferences

class CockpitPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("eado_cockpit_prefs", Context.MODE_PRIVATE)

    var mapZoom: Double
        get() = prefs.getFloat("map_zoom", 14.5f).toDouble()
        set(value) = prefs.edit().putFloat("map_zoom", value.toFloat()).apply()

    var mapPitch: Double
        get() = prefs.getFloat("map_pitch", 48.0f).toDouble()
        set(value) = prefs.edit().putFloat("map_pitch", value.toFloat()).apply()

    var mapBearing: Double
        get() = prefs.getFloat("map_bearing", 0.0f).toDouble()
        set(value) = prefs.edit().putFloat("map_bearing", value.toFloat()).apply()

    var lastLat: Double
        get() = prefs.getFloat("last_lat", 24.7136f).toDouble() // Default: Riyadh
        set(value) = prefs.edit().putFloat("last_lat", value.toFloat()).apply()

    var lastLng: Double
        get() = prefs.getFloat("last_lng", 46.6753f).toDouble() // Default: Riyadh
        set(value) = prefs.edit().putFloat("last_lng", value.toFloat()).apply()

    // Split ratio (percentage of top map height: 35% to 70%, default 50%)
    var splitTopPercent: Int
        get() = prefs.getInt("split_top_percent", 48)
        set(value) = prefs.edit().putInt("split_top_percent", value.coerceIn(30, 72)).apply()

    // Customizable dock packages (Index 0 is always OEM Eado Plus return trigger)
    var slot2Package: String
        get() = prefs.getString("slot_2_pkg", "com.google.android.youtube") ?: "com.google.android.youtube"
        set(value) = prefs.edit().putString("slot_2_pkg", value).apply()

    var slot2Label: String
        get() = prefs.getString("slot_2_label", "يوتيوب") ?: "يوتيوب"
        set(value) = prefs.edit().putString("slot_2_label", value).apply()

    var slot3Package: String
        get() = prefs.getString("slot_3_pkg", "sa.hudhud.maps") ?: "sa.hudhud.maps"
        set(value) = prefs.edit().putString("slot_3_pkg", value).apply()

    var slot3Label: String
        get() = prefs.getString("slot_3_label", "هدهد") ?: "هدهد"
        set(value) = prefs.edit().putString("slot_3_label", value).apply()

    // OEM Return package candidates for Carlinkit / Changan Headunit
    var oemLauncherPackage: String
        get() = prefs.getString("oem_pkg", "") ?: ""
        set(value) = prefs.edit().putString("oem_pkg", value).apply()

    fun resetAll() {
        prefs.edit().clear().apply()
    }
}
