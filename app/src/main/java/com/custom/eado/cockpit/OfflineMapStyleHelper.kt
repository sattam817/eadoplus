package com.custom.eado.cockpit

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File

object OfflineMapStyleHelper {

    data class MapFileInfo(
        val file: File,
        val isPmtiles: Boolean,
        val isRaster: Boolean,
        val isShortbread: Boolean,
        val sourceLayers: Set<String>,
        val minZoom: Int,
        val maxZoom: Int,
        val bounds: List<Double>?
    )

    fun getOfflineMapFile(context: Context): File? {
        // 1. الأولوية لملف PMTiles المحدث
        val internalPmtiles = File(context.filesDir, "saudi.pmtiles")
        if (internalPmtiles.exists() && internalPmtiles.length() > 1024) return internalPmtiles

        // 2. ثم ملف MBTiles إن وُجد
        val internalMbtiles = File(context.filesDir, "saudi_offline.mbtiles")
        if (internalMbtiles.exists() && internalMbtiles.length() > 1024) return internalMbtiles

        // 3. البحث في مجلد التطبيق الخارجي إن وضع المستخدم الملف يدوياً
        val extDir = context.getExternalFilesDir(null)
        if (extDir != null) {
            val anyExt = extDir.listFiles()
                ?.filter {
                    (it.extension.equals("pmtiles", ignoreCase = true) ||
                        it.extension.equals("mbtiles", ignoreCase = true)) &&
                        it.length() > 1024
                }
                ?.maxByOrNull { it.length() }

            if (anyExt != null) {
                val targetName = if (anyExt.extension.equals("pmtiles", ignoreCase = true)) {
                    "saudi.pmtiles"
                } else {
                    "saudi_offline.mbtiles"
                }
                val dest = File(context.filesDir, targetName)
                return try {
                    anyExt.copyTo(dest, overwrite = true)
                    dest
                } catch (_: Exception) {
                    anyExt
                }
            }
        }
        return null
    }

    fun inspectMapFile(file: File): MapFileInfo {
        if (file.extension.equals("pmtiles", ignoreCase = true)) {
            return MapFileInfo(
                file = file,
                isPmtiles = true,
                isRaster = false,
                isShortbread = false,
                sourceLayers = setOf("water", "landuse", "roads", "buildings", "places"),
                minZoom = 0,
                maxZoom = 15,
                bounds = listOf(34.4, 16.2, 55.7, 32.2)
            )
        }

        var isRaster = false
        val layers = mutableSetOf<String>()
        var minZoom = 0
        var maxZoom = 18
        var bounds: List<Double>? = null
        var db: SQLiteDatabase? = null

        try {
            db = SQLiteDatabase.openDatabase(
                file.absolutePath,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
            )
            db.rawQuery("SELECT name, value FROM metadata", null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val key = cursor.getString(0) ?: continue
                    val valStr = cursor.getString(1) ?: continue
                    when (key) {
                        "format" -> {
                            if (valStr.contains("png", true) ||
                                valStr.contains("jpg", true) ||
                                valStr.contains("jpeg", true) ||
                                valStr.contains("webp", true)
                            ) {
                                isRaster = true
                            }
                        }
                        "minzoom" -> minZoom = valStr.toIntOrNull() ?: minZoom
                        "maxzoom" -> maxZoom = valStr.toIntOrNull() ?: maxZoom
                        "bounds" -> {
                            val parts = valStr.split(",").mapNotNull { it.trim().toDoubleOrNull() }
                            if (parts.size == 4) bounds = parts
                        }
                        "json" -> {
                            val regex = Regex("\"id\"\\s*:\\s*\"([^\"]+)\"")
                            regex.findAll(valStr).forEach { m ->
                                layers.add(m.groupValues[1])
                            }
                        }
                    }
                }
            }
            db.rawQuery("SELECT zoom_level, tile_data FROM tiles LIMIT 1", null)?.use { c ->
                if (c.moveToFirst()) {
                    val blob = c.getBlob(1)
                    if (blob != null && blob.size >= 4) {
                        val isPng = blob[0] == 0x89.toByte() && blob[1] == 0x50.toByte()
                        val isJpg = blob[0] == 0xFF.toByte() && blob[1] == 0xD8.toByte()
                        val isWebp = blob[0] == 0x52.toByte() && blob[1] == 0x49.toByte()
                        if (isPng || isJpg || isWebp) isRaster = true
                    }
                }
            }
            db.rawQuery("SELECT MIN(zoom_level), MAX(zoom_level) FROM tiles", null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0) && !c.isNull(1)) {
                    minZoom = c.getInt(0)
                    maxZoom = c.getInt(1)
                }
            }
        } catch (_: Exception) {
        } finally {
            try { db?.close() } catch (_: Exception) {}
        }

        val isShortbread = layers.contains("streets") ||
            layers.contains("street_labels") ||
            layers.contains("water_polygons")

        if (layers.isEmpty()) {
            layers.addAll(
                listOf(
                    "water",
                    "landcover",
                    "landuse",
                    "park",
                    "transportation",
                    "transportation_name",
                    "building",
                    "place"
                )
            )
        }

        return MapFileInfo(file, false, isRaster, isShortbread, layers, minZoom, maxZoom, bounds)
    }

    fun buildStyleJson(mapFile: File?): String {
        val onlineRasterSource = """
            "riyadh_tiles": {
              "type": "raster",
              "tiles": [
                "https://a.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}.png",
                "https://b.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}.png"
              ],
              "tileSize": 256,
              "minzoom": 0,
              "maxzoom": 19
            }
        """.trimIndent()

        val onlineRasterLayer = """
            {
              "id": "riyadh-base-layer",
              "type": "raster",
              "source": "riyadh_tiles",
              "paint": {
                "raster-opacity": 0.45,
                "raster-brightness-min": 0.05,
                "raster-brightness-max": 0.85,
                "raster-contrast": 0.15,
                "raster-saturation": -0.25
              }
            }
        """.trimIndent()

        if (mapFile == null) {
            return """
            {
              "version": 8,
              "name": "EadoRiyadhMap",
              "glyphs": "asset://fonts/{fontstack}/{range}.pbf",
              "sources": {
                $onlineRasterSource
              },
              "layers": [
                {
                  "id": "background",
                  "type": "background",
                  "paint": { "background-color": "#0A0F11" }
                },
                $onlineRasterLayer
              ]
            }
            """.trimIndent()
        }

        val info = inspectMapFile(mapFile)
        val escapedPath = mapFile.absolutePath.replace("\\", "\\\\")
        val sourceUrl = if (info.isPmtiles) "pmtiles://$escapedPath" else "mbtiles://$escapedPath"

        if (info.isRaster) {
            return """
            {
              "version": 8,
              "name": "EadoRiyadhOfflineRaster",
              "glyphs": "asset://fonts/{fontstack}/{range}.pbf",
              "sources": {
                "offline_raster": {
                  "type": "raster",
                  "url": "$sourceUrl",
                  "tileSize": 256
                }
              },
              "layers": [
                {
                  "id": "background",
                  "type": "background",
                  "paint": { "background-color": "#0A0F11" }
                },
                {
                  "id": "offline-raster-layer",
                  "type": "raster",
                  "source": "offline_raster",
                  "paint": {
                    "raster-opacity": 1.0,
                    "raster-brightness-min": 0.08,
                    "raster-brightness-max": 0.92,
                    "raster-contrast": 0.12
                  }
                }
              ]
            }
            """.trimIndent()
        }

        // تحديد أسماء الطبقات والخصائص حسب Schema (Protomaps v4 أو Shortbread أو OpenMapTiles)
        val waterLayer = when {
            info.isPmtiles -> "water"
            info.sourceLayers.contains("water_polygons") -> "water_polygons"
            else -> "water"
        }
        val parkLayer = when {
            info.isPmtiles -> "landuse"
            info.sourceLayers.contains("park") -> "park"
            info.sourceLayers.contains("land") -> "land"
            else -> "landuse"
        }
        val roadLayer = when {
            info.isPmtiles -> "roads"
            info.sourceLayers.contains("streets") -> "streets"
            else -> "transportation"
        }
        val roadLabelLayer = when {
            info.isPmtiles -> "roads"
            info.sourceLayers.contains("street_labels") -> "street_labels"
            info.sourceLayers.contains("transportation_name") -> "transportation_name"
            else -> roadLayer
        }
        val buildingLayer = when {
            info.isPmtiles -> "buildings"
            info.sourceLayers.contains("buildings") -> "buildings"
            else -> "building"
        }
        val placeLayer = when {
            info.isPmtiles -> "places"
            info.sourceLayers.contains("places") -> "places"
            else -> "place"
        }

        val roadClassProp = if (info.isPmtiles || info.isShortbread) "kind" else "class"
        val minorFilter = if (info.isPmtiles) {
            """["in", "kind", "minor_road", "other", "service", "path"]"""
        } else {
            """["!", ["in", "$roadClassProp", "motorway", "trunk", "primary", "secondary"]]"""
        }
        val secondaryFilter = if (info.isPmtiles) {
            """["in", "kind", "medium_road", "secondary", "tertiary"]"""
        } else {
            """["in", "$roadClassProp", "secondary", "tertiary"]"""
        }
        val majorFilter = if (info.isPmtiles) {
            """["in", "kind", "highway", "major_road", "motorway", "trunk", "primary"]"""
        } else {
            """["in", "$roadClassProp", "motorway", "trunk", "primary"]"""
        }

        val vectorLayers = buildList {
            // 1. الحدائق والمساحات الخضراء
            add("""
            {
              "id": "vec-parks",
              "type": "fill",
              "source": "openmaptiles",
              "source-layer": "$parkLayer",
              "paint": {
                "fill-color": "#0E221D",
                "fill-opacity": 0.65
              }
            }
            """.trimIndent())

            // 2. المسطحات المائية
            add("""
            {
              "id": "vec-water",
              "type": "fill",
              "source": "openmaptiles",
              "source-layer": "$waterLayer",
              "paint": { "fill-color": "#061318" }
            }
            """.trimIndent())

            // 3. الشوارع الفرعية والسكنية
            add("""
            {
              "id": "vec-roads-minor",
              "type": "line",
              "source": "openmaptiles",
              "source-layer": "$roadLayer",
              "filter": $minorFilter,
              "minzoom": 13.0,
              "layout": {
                "line-cap": "round",
                "line-join": "round"
              },
              "paint": {
                "line-color": "#19524B",
                "line-width": ["interpolate", ["linear"], ["zoom"], 13, 1.3, 16, 4.2],
                "line-opacity": 0.88
              }
            }
            """.trimIndent())

            // 4. الطرق الثانوية والشريانية
            add("""
            {
              "id": "vec-roads-secondary",
              "type": "line",
              "source": "openmaptiles",
              "source-layer": "$roadLayer",
              "filter": $secondaryFilter,
              "minzoom": 10.5,
              "layout": {
                "line-cap": "round",
                "line-join": "round"
              },
              "paint": {
                "line-color": "#217A70",
                "line-width": ["interpolate", ["linear"], ["zoom"], 10.5, 1.8, 14, 4.8, 17, 8.5],
                "line-opacity": 0.92
              }
            }
            """.trimIndent())

            // 5. إطار الطرق السريعة والرئيسية
            add("""
            {
              "id": "vec-roads-major-casing",
              "type": "line",
              "source": "openmaptiles",
              "source-layer": "$roadLayer",
              "filter": $majorFilter,
              "minzoom": 7.5,
              "layout": {
                "line-cap": "round",
                "line-join": "round"
              },
              "paint": {
                "line-color": "#08211E",
                "line-width": ["interpolate", ["linear"], ["zoom"], 7.5, 2.8, 13, 7.0, 17, 13.5]
              }
            }
            """.trimIndent())

            // 6. قلب الطرق السريعة والرئيسية
            add("""
            {
              "id": "vec-roads-major",
              "type": "line",
              "source": "openmaptiles",
              "source-layer": "$roadLayer",
              "filter": $majorFilter,
              "minzoom": 7.5,
              "layout": {
                "line-cap": "round",
                "line-join": "round"
              },
              "paint": {
                "line-color": "#2DB3A3",
                "line-width": ["interpolate", ["linear"], ["zoom"], 7.5, 1.6, 13, 4.8, 17, 10.5],
                "line-opacity": 0.96
              }
            }
            """.trimIndent())

            // 7. المباني ثلاثية الأبعاد
            add("""
            {
              "id": "vec-buildings-3d",
              "type": "fill-extrusion",
              "source": "openmaptiles",
              "source-layer": "$buildingLayer",
              "minzoom": 14.5,
              "paint": {
                "fill-extrusion-color": "#16282E",
                "fill-extrusion-height": ["coalesce", ["get", "height"], ["get", "render_height"], 8],
                "fill-extrusion-base": ["coalesce", ["get", "min_height"], ["get", "render_min_height"], 0],
                "fill-extrusion-opacity": 0.82
              }
            }
            """.trimIndent())

            // 8. أسماء الشوارع بالعربية
            add("""
            {
              "id": "vec-road-labels",
              "type": "symbol",
              "source": "openmaptiles",
              "source-layer": "$roadLabelLayer",
              "minzoom": 12.0,
              "layout": {
                "symbol-placement": "line",
                "text-font": ["Noto Sans Regular"],
                "text-field": ["coalesce", ["get", "name:ar"], ["get", "name_ar"], ["get", "name"]],
                "text-size": ["interpolate", ["linear"], ["zoom"], 12, 11.5, 16, 14.5],
                "text-max-angle": 30,
                "text-padding": 4
              },
              "paint": {
                "text-color": "#E5F5F1",
                "text-halo-color": "#080D0F",
                "text-halo-width": 2.0
              }
            }
            """.trimIndent())

            // 9. أسماء الأحياء والمدن بالعربية
            add("""
            {
              "id": "vec-places",
              "type": "symbol",
              "source": "openmaptiles",
              "source-layer": "$placeLayer",
              "minzoom": 9.5,
              "layout": {
                "text-font": ["Noto Sans Regular"],
                "text-field": ["coalesce", ["get", "name:ar"], ["get", "name_ar"], ["get", "name"]],
                "text-size": ["interpolate", ["linear"], ["zoom"], 9.5, 13.5, 15, 17.5],
                "text-allow-overlap": false
              },
              "paint": {
                "text-color": "#FFFFFF",
                "text-halo-color": "#080B0C",
                "text-halo-width": 2.2
              }
            }
            """.trimIndent())
        }

        val layersJoined = vectorLayers.joinToString(",\n")

        return """
        {
          "version": 8,
          "name": "EadoRiyadhVectorOffline",
          "glyphs": "asset://fonts/{fontstack}/{range}.pbf",
          "sources": {
            "openmaptiles": {
              "type": "vector",
              "url": "$sourceUrl"
            }
          },
          "layers": [
            {
              "id": "background",
              "type": "background",
              "paint": { "background-color": "#0A0F11" }
            },
            $layersJoined
          ]
        }
        """.trimIndent()
    }
}
