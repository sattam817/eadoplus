private fun reloadOfflineMapStyle() {
        val map = mapLibreMap ?: return
        if (!isValidSaudiCoordinate(prefs.lastLat, prefs.lastLng)) {
            prefs.lastLat = DEFAULT_LAT
            prefs.lastLng = DEFAULT_LNG
        }
        val mapFile = OfflineMapStyleHelper.getOfflineMapFile(this)
        val styleJson = OfflineMapStyleHelper.buildStyleJson(mapFile)

        map.setStyle(Style.Builder().fromJson(styleJson)) { style ->
            addEadoCarMarkerLayer(style)

            val targetZoom = prefs.mapZoom.coerceIn(15.0, 17.5)
            val savedPos = CameraPosition.Builder()
                .target(LatLng(prefs.lastLat, prefs.lastLng))
                .zoom(targetZoom)
                .tilt(prefs.mapPitch)
                .bearing(prefs.mapBearing)
                .build()
            map.cameraPosition = savedPos
            startGpsUpdates()
        }
    }

    private fun importMbtilesFromUri(uri: Uri) {
        Toast.makeText(this, "جاري استيراد ملف الخريطة...", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val rawName = contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    val nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (nameIndex >= 0 && cursor.moveToFirst()) cursor.getString(nameIndex) else null
                } ?: uri.lastPathSegment ?: "saudi.pmtiles"

                val isPmtiles = rawName.endsWith(".pmtiles", ignoreCase = true)
                val destFile = if (isPmtiles) {
                    File(filesDir, "saudi.pmtiles")
                } else {
                    File(filesDir, "saudi_offline.mbtiles")
                }

                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(destFile).use { output ->
                        input.copyTo(output)
                    }
                }

                if (isPmtiles) {
                    val oldMbtiles = File(filesDir, "saudi_offline.mbtiles")
                    if (oldMbtiles.exists()) oldMbtiles.delete()
                } else {
                    val oldPmtiles = File(filesDir, "saudi.pmtiles")
                    if (oldPmtiles.exists()) oldPmtiles.delete()
                }

                val info = OfflineMapStyleHelper.inspectMapFile(destFile)
                runOnUiThread {
                    val modeText = when {
                        info.isPmtiles -> "خريطة PMTiles محدثة"
                        info.isRaster -> "خريطة صور"
                        else -> "خريطة طرق"
                    }
                    Toast.makeText(this, "تم تفعيل ($modeText) بنجاح", Toast.LENGTH_SHORT).show()
                    reloadOfflineMapStyle()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "تعذر استيراد الخريطة: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }