package com.custom.eado.cockpit

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File

object OfflineMapStyleHelper {

    data class MbtilesInfo(
        val file: File,
        val isRaster: Boolean,
        val sourceLayers: Set<String>,
        val minZoom: Int,
        val maxZoom: Int,
        val bounds: List<Double>?
    )

    fun getOfflineMbtilesFile(context: Context): File? {
        val internalFile = File(context.filesDir, "saudi_offline.mbtiles")
        if (internalFile.exists() && internalFile.length() > 1024) return internalFile

        val extDir = context.getExternalFilesDir(null)
        if (extDir != null) {
            val extDefault = File(extDir, "saudi_offline.mbtiles")
            if (extDefault.exists() && extDefault.length() > 1024) {
                return try {
                    extDefault.copyTo(internalFile, overwrite = true)
                    internalFile
                } catch (_: Exception) {
                    extDefault
                }
            }
            val anyExt = extDir.listFiles()
                ?.filter { it.extension.equals("mbtiles", ignoreCase = true) && it.length() > 1024 }
                ?.maxByOrNull { it.length() }
            if (anyExt != null) {
                return try {
                    anyExt.copyTo(internalFile, overwrite = true)
                    internalFile
                } catch (_: Exception) {
                    anyExt
                }
            }
        }
        return null
    }

    fun inspectMbtiles(file: File): MbtilesInfo {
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

        if (layers.isEmpty()) {
            layers.addAll(listOf("water", "landcover", "landuse", "transportation", "building", "place"))
        }
        return MbtilesInfo(file, isRaster, layers, minZoom, maxZoom, bounds)
    }

    fun buildStyleJson(mbtilesFile: File?): String {
        val onlineRasterSource = """
            "riyadh_tiles": {
              "type": "raster",
              "tiles": [
                "https://a.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}.png",
                "https://b.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}.png",
                "https://c.basemaps.cartocdn.com/dark_all/{z}/{x}/{y}.png",
                "https://tile.openstreetmap.org/{z}/{x}/{y}.png"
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
                "raster-opacity": 1.0,
                "raster-brightness-min": 0.06,
                "raster-brightness-max": 0.88,
                "raster-contrast": 0.14,
                "raster-saturation": -0.20
              }
            }
        """.trimIndent()

        if (mbtilesFile == null) {
            return """
            {
              "version": 8,
              "name": "EadoRiyadhMap",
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

        val info = inspectMbtiles(mbtilesFile)
        val escapedPath = mbtilesFile.absolutePath.replace("\\", "\\\\")

        if (info.isRaster) {
            return """
            {
              "version": 8,
              "name": "EadoRiyadhOfflineRaster",
              "sources": {
                $onlineRasterSource,
                "offline_raster": {
                  "type": "raster",
                  "url": "mbtiles://$escapedPath",
                  "tileSize": 256
                }
              },
              "layers": [
                {
                  "id": "background",
                  "type": "background",
                  "paint": { "background-color": "#0A0F11" }
                },
                $onlineRasterLayer,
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

        val hasWater = info.sourceLayers.contains("water")
        val hasTrans = info.sourceLayers.contains("transportation")
        val hasBuilding = info.sourceLayers.contains("building")
        val hasPlace = info.sourceLayers.contains("place")

        val vectorLayers = buildList {
            if (hasWater) {
                add("""
                {
                  "id": "vec-water",
                  "type": "fill",
                  "source": "openmaptiles",
                  "source-layer": "water",
                  "paint": { "fill-color": "#061014" }
                }
                """.trimIndent())
            }
            if (hasBuilding) {
                add("""
                {
                  "id": "vec-buildings",
                  "type": "fill",
                  "source": "openmaptiles",
                  "source-layer": "building",
                  "minzoom": 13.0,
                  "paint": {
                    "fill-color": "#132024",
                    "fill-opacity": 0.75
                  }
                }
                """.trimIndent())
            }
            if (hasTrans) {
                add("""
                {
                  "id": "vec-roads-all",
                  "type": "line",
                  "source": "openmaptiles",
                  "source-layer": "transportation",
                  "minzoom": 9.0,
                  "paint": {
                    "line-color": "#248A7E",
                    "line-width": ["interpolate", ["linear"], ["zoom"], 9, 1.2, 13, 3.0, 16, 5.5],
                    "line-opacity": 0.85
                  }
                }
                """.trimIndent())
            }
            if (hasPlace) {
                add("""
                {
                  "id": "vec-places",
                  "type": "symbol",
                  "source": "openmaptiles",
                  "source-layer": "place",
                  "minzoom": 10.0,
                  "layout": {
                    "text-field": ["coalesce", ["get", "name:ar"], ["get", "name"]],
                    "text-size": ["interpolate", ["linear"], ["zoom"], 10, 12, 15, 16],
                    "text-allow-overlap": false
                  },
                  "paint": {
                    "text-color": "#D4E4E0",
                    "text-halo-color": "#080B0C",
                    "text-halo-width": 1.8
                  }
                }
                """.trimIndent())
            }
        }

        val layersJoined = if (vectorLayers.isEmpty()) "" else ",\n" + vectorLayers.joinToString(",\n")

        return """
        {
          "version": 8,
          "name": "EadoRiyadhVectorHybrid",
          "sources": {
            $onlineRasterSource,
            "openmaptiles": {
              "type": "vector",
              "url": "mbtiles://$escapedPath"
            }
          },
          "layers": [
            {
              "id": "background",
              "type": "background",
              "paint": { "background-color": "#0A0F11" }
            },
            $onlineRasterLayer$layersJoined
          ]
        }
        """.trimIndent()
    }
}
