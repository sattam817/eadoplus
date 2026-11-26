package com.custom.eado.cockpit

import android.content.Context
import org.json.JSONObject
import java.io.File

object OfflineMapStyleHelper {

    const val DEFAULT_FILE_NAME = "saudi_offline.mbtiles"

    /**
     * Checks external app directory for offline Riyadh/Qassim/Saudi .mbtiles file.
     * Path: /sdcard/Android/data/com.custom.eado.cockpit/files/saudi_offline.mbtiles
     */
    fun getOfflineMbtilesFile(context: Context): File? {
        val dir = context.getExternalFilesDir(null) ?: return null
        val defaultFile = File(dir, DEFAULT_FILE_NAME)
        if (defaultFile.exists() && defaultFile.length() > 0) return defaultFile

        // Fallback: pick any .mbtiles file placed inside the app's files folder
        return dir.listFiles()?.firstOrNull { it.extension.equals("mbtiles", ignoreCase = true) }
    }

    /**
     * Generates a 100% offline MapLibre JSON style tailored to #080B0C & #165B53 / #1E756B.
     */
    fun buildStyleJson(mbtilesFile: File?): String {
        val mbtilesSourceBlock = if (mbtilesFile != null) {
            """
            "openmaptiles": {
              "type": "vector",
              "url": ${JSONObject.quote("mbtiles://" + mbtilesFile.absolutePath)}
            }
            """
        } else {
            ""
        }

        val vectorLayersBlock = if (mbtilesFile != null) {
            """
            ,{
              "id": "water-dark",
              "type": "fill",
              "source": "openmaptiles",
              "source-layer": "water",
              "paint": { "fill-color": "#050708" }
            },
            {
              "id": "roads-minor",
              "type": "line",
              "source": "openmaptiles",
              "source-layer": "transportation",
              "filter": ["in", "class", "secondary", "tertiary", "minor", "service", "residential", "unclassified"],
              "paint": {
                "line-color": "#132926",
                "line-width": 1.3
              }
            },
            {
              "id": "roads-major-glow",
              "type": "line",
              "source": "openmaptiles",
              "source-layer": "transportation",
              "filter": ["in", "class", "motorway", "trunk", "primary"],
              "paint": {
                "line-color": "#165B53",
                "line-width": 5.5,
                "line-opacity": 0.45
              }
            },
            {
              "id": "roads-major-core",
              "type": "line",
              "source": "openmaptiles",
              "source-layer": "transportation",
              "filter": ["in", "class", "motorway", "trunk", "primary"],
              "paint": {
                "line-color": "#1E756B",
                "line-width": 2.4
              }
            }
            """
        } else {
            ""
        }

        return """
        {
          "version": 8,
          "name": "EadoEmeraldNightOffline",
          "sources": {
            $mbtilesSourceBlock
          },
          "layers": [
            {
              "id": "background",
              "type": "background",
              "paint": {
                "background-color": "#080B0C"
              }
            }
            $vectorLayersBlock
          ]
        }
        """.trimIndent()
    }
}
