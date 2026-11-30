package com.custom.eado.cockpit

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.GridLayoutManager
import com.custom.eado.cockpit.databinding.ActivityMainBinding
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), LocationListener {

    companion object {
        private const val DEFAULT_LAT = 24.7136
        private const val DEFAULT_LNG = 46.6753
        private const val CAR_ICON_SCALE = 0.82f
        private const val CAR_MIN_SIZE_PX = 64
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: CockpitPrefs
    private var mapLibreMap: MapLibreMap? = null
    private var locationManager: LocationManager? = null

    private var isFollowingGps = true
    private var lastCarBearing: Double = 0.0
    private var currentCarPoint: Point = Point.fromLngLat(DEFAULT_LNG, DEFAULT_LAT)

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        if (permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        ) {
            startGpsUpdates()
        }
    }

    private val importMbtilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            importMbtilesFromUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        MapLibre.getInstance(this)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        AppUpdater.checkForUpdates(
            context = this,
            versionJsonUrl = "https://raw.githubusercontent.com/sattam817/eadoplus/main/version.json",
            silentIfUpToDate = true
        )
        prefs = CockpitPrefs(this)

        enableFullBleedImmersiveMode()
        applySavedSplitRatio()
        setupMapView(savedInstanceState)
        setupCarMotionAndGestures()
        setupDockButtons()
        setupBackNavigation()
        checkAndRequestLocation()
    }

    private fun enableFullBleedImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.hide(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun applySavedSplitRatio() {
        val params = binding.mapContainer.layoutParams as ConstraintLayout.LayoutParams
        params.matchConstraintPercentHeight = prefs.splitTopPercent / 100f
        binding.mapContainer.layoutParams = params
    }

    private fun setupMapView(savedInstanceState: Bundle?) {
        binding.mapView.onCreate(savedInstanceState)
        binding.mapView.getMapAsync { map ->
            mapLibreMap = map
            map.uiSettings.apply {
                isCompassEnabled = false
                isLogoEnabled = false
                isAttributionEnabled = false
                isZoomGesturesEnabled = true
                isScrollGesturesEnabled = true
                isTiltGesturesEnabled = true
                isRotateGesturesEnabled = true
            }

            reloadOfflineMapStyle()

            map.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    isFollowingGps = false
                }
            }

            map.addOnCameraIdleListener {
                val pos = map.cameraPosition
                prefs.mapZoom = pos.zoom
                prefs.mapPitch = pos.tilt
                prefs.mapBearing = pos.bearing
            }
        }

        binding.btnRecenter.setOnClickListener {
            isFollowingGps = true
            startGpsUpdates()
            val lat = if (isValidSaudiCoordinate(currentCarPoint.latitude(), currentCarPoint.longitude())) {
                currentCarPoint.latitude()
            } else {
                DEFAULT_LAT
            }
            val lng = if (isValidSaudiCoordinate(currentCarPoint.latitude(), currentCarPoint.longitude())) {
                currentCarPoint.longitude()
            } else {
                DEFAULT_LNG
            }
            val latLng = LatLng(lat, lng)
            mapLibreMap?.animateCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder()
                        .target(latLng)
                        .zoom(prefs.mapZoom.coerceIn(15.0, 17.5))
                        .tilt(prefs.mapPitch)
                        .build()
                ),
                600
            )
        }

        binding.btnImportMap.setOnClickListener {
            importMbtilesLauncher.launch(arrayOf("*/*"))
        }
    }

    private fun isValidSaudiCoordinate(lat: Double, lng: Double): Boolean {
        return lat in 16.0..32.5 && lng in 34.0..56.0
    }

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

    private fun addEadoCarMarkerLayer(style: Style) {
        val markerBitmap = drawableToBitmap(R.drawable.eado_map_car)
            ?: drawableToBitmap(R.drawable.ic_map_car_marker)
        if (markerBitmap != null) {
            style.addImage("eado-mini-car", markerBitmap)
        }
        currentCarPoint = Point.fromLngLat(prefs.lastLng, prefs.lastLat)
        val initialFeature = Feature.fromGeometry(currentCarPoint).apply {
            addNumberProperty("bearing", lastCarBearing)
        }
        val source = GeoJsonSource("eado-car-source", initialFeature)
        style.addSource(source)

        val layer = SymbolLayer("eado-car-layer", "eado-car-source").withProperties(
            PropertyFactory.iconImage("eado-mini-car"),
            PropertyFactory.iconSize(CAR_ICON_SCALE),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconRotationAlignment("map"),
            PropertyFactory.iconPitchAlignment("map"),
            PropertyFactory.iconRotate(Expression.get("bearing"))
        )
        val topLayerId = style.layers.lastOrNull()?.id
        if (topLayerId != null && topLayerId != "eado-car-layer") {
            style.addLayerAbove(layer, topLayerId)
        } else {
            style.addLayer(layer)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupCarMotionAndGestures() {
        binding.ivEadoCar.translationX = 0f
        binding.ivEadoCar.translationY = 0f
        binding.ivEadoCar.rotation = 0f

        var accumulatedShift = 0f

        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                openOriginalCarSystem()
                return true
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                accumulatedShift = (accumulatedShift - distanceX * 0.65f).coerceIn(-85f, 85f)
                binding.laneCanvasView.setRoadSteeringShift(accumulatedShift)
                return true
            }
        })

        binding.carStageContainer.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP || event.action == MotionEvent.ACTION_CANCEL) {
                accumulatedShift = 0f
                binding.laneCanvasView.setRoadSteeringShift(0f)
            }
            gestureDetector.onTouchEvent(event)
            true
        }
    }

    private fun setupDockButtons() {
        refreshDockIcons()

        binding.btnDockEado.setOnClickListener {
            openOriginalCarSystem()
        }

        binding.btnDockSlot2.setOnClickListener {
            launchAppCleanly(prefs.slot2Package, splitMode = false)
        }
        binding.btnDockSlot2.setOnLongClickListener {
            showSlotCustomizationDialog(slotNumber = 2)
            true
        }

        binding.btnDockSlot3.setOnClickListener {
            launchAppCleanly(prefs.slot3Package, splitMode = false)
        }
        binding.btnDockSlot3.setOnLongClickListener {
            showSlotCustomizationDialog(slotNumber = 3)
            true
        }

        binding.btnDockApps.setOnClickListener {
            openAppDrawer()
        }

        binding.btnCloseDrawer.setOnClickListener {
            binding.appDrawerOverlay.visibility = View.GONE
        }

        binding.btnOpenSettings.setOnClickListener {
            showCockpitSettingsDialog()
        }
    }

    private fun refreshDockIcons() {
        try {
            binding.ivDockSlot2.setImageDrawable(packageManager.getApplicationIcon(prefs.slot2Package))
        } catch (_: Exception) {
            binding.ivDockSlot2.setImageResource(R.drawable.ic_youtube_dock)
        }
        try {
            binding.ivDockSlot3.setImageDrawable(packageManager.getApplicationIcon(prefs.slot3Package))
        } catch (_: Exception) {
            binding.ivDockSlot3.setImageResource(R.drawable.ic_hudhud_dock)
        }
    }

    private fun launchAppCleanly(packageName: String, splitMode: Boolean) {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent == null) {
            Toast.makeText(this, "التطبيق غير مثبت: $packageName", Toast.LENGTH_SHORT).show()
            return
        }

        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (splitMode) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }

        try {
            if (splitMode && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                val options = ActivityOptions.makeBasic()
                startActivity(launchIntent, options.toBundle())
            } else {
                startActivity(launchIntent)
            }
        } catch (_: Exception) {
            val fallback = packageManager.getLaunchIntentForPackage(packageName)
            fallback?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (fallback != null) startActivity(fallback)
        }
    }

    private fun openOriginalCarSystem() {
        val pm = packageManager

        val savedOem = prefs.oemLauncherPackage
        if (savedOem.isNotEmpty() && savedOem != packageName) {
            val savedIntent = pm.getLaunchIntentForPackage(savedOem)
            if (savedIntent != null) {
                savedIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(savedIntent)
                return
            }
        }

        val installedApps = pm.getInstalledApplications(0)
        for (app in installedApps) {
            if (app.packageName == packageName) continue
            val label = pm.getApplicationLabel(app).toString().trim()
            if (label.equals("Car", ignoreCase = true) ||
                label.equals("السيارة", ignoreCase = true) ||
                label.equals("Eado", ignoreCase = true)
            ) {
                val launchIntent = pm.getLaunchIntentForPackage(app.packageName)
                if (launchIntent != null) {
                    prefs.oemLauncherPackage = app.packageName
                    launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(launchIntent)
                    return
                }
            }
        }

        val knownOemPackages = listOf(
            "com.autokit.car",
            "com.carlinkit.car",
            "com.autokit.carplay",
            "com.carlinkit.carplay",
            "com.ts.MainUI"
        )
        for (pkg in knownOemPackages) {
            val intent = pm.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                prefs.oemLauncherPackage = pkg
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(intent)
                return
            }
        }

        Toast.makeText(this, "لم يتم العثور على تطبيق Car للعودة لنظام السيارة", Toast.LENGTH_SHORT).show()
    }

    private fun openAppDrawer() {
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolved = packageManager.queryIntentActivities(mainIntent, 0)
        val apps = resolved
            .filter { it.activityInfo.packageName != packageName }
            .map {
                AppItem(
                    label = it.loadLabel(packageManager).toString(),
                    packageName = it.activityInfo.packageName,
                    icon = it.loadIcon(packageManager)
                )
            }
            .sortedBy { it.label.lowercase() }

        binding.rvAppsGrid.layoutManager = GridLayoutManager(this, 3)
        binding.rvAppsGrid.adapter = AppsAdapter(
            items = apps,
            onAppClick = { app ->
                binding.appDrawerOverlay.visibility = View.GONE
                launchAppCleanly(app.packageName, splitMode = false)
            },
            onAppLongClick = { app ->
                binding.appDrawerOverlay.visibility = View.GONE
                launchAppCleanly(app.packageName, splitMode = true)
            }
        )
        binding.appDrawerOverlay.visibility = View.VISIBLE
    }

    private fun showSlotCustomizationDialog(slotNumber: Int) {
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val apps = packageManager.queryIntentActivities(mainIntent, 0)
            .filter { it.activityInfo.packageName != packageName }
            .map { it.loadLabel(packageManager).toString() to it.activityInfo.packageName }
            .sortedBy { it.first.lowercase() }

        val labels = apps.map { it.first }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("تخصيص الزر رقم $slotNumber")
            .setItems(labels) { _, which ->
                val selected = apps[which]
                if (slotNumber == 2) {
                    prefs.slot2Label = selected.first
                    prefs.slot2Package = selected.second
                } else {
                    prefs.slot3Label = selected.first
                    prefs.slot3Package = selected.second
                }
                refreshDockIcons()
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun showCockpitSettingsDialog() {
        val seekBar = SeekBar(this).apply {
            max = 40
            progress = (prefs.splitTopPercent - 30).coerceIn(0, 40)
            setPadding(48, 36, 48, 36)
        }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                prefs.splitTopPercent = progress + 30
                applySavedSplitRatio()
            }
            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        AlertDialog.Builder(this)
            .setTitle(R.string.settings_title)
            .setMessage("اسحب لتعديل نسبة مساحة الخريطة العلوية مقابل قسم السيارة والمسارات:")
            .setView(seekBar)
            .setPositiveButton("حفظ وإغلاق", null)
            .setNeutralButton(R.string.reset_defaults) { _, _ ->
                prefs.resetAll()
                applySavedSplitRatio()
                refreshDockIcons()
                Toast.makeText(this, "تمت استعادة الإعدادات الافتراضية", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.appDrawerOverlay.visibility == View.VISIBLE) {
                    binding.appDrawerOverlay.visibility = View.GONE
                }
            }
        })
    }

    private fun checkAndRequestLocation() {
        val fineGranted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (fineGranted) {
            startGpsUpdates()
        } else {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun startGpsUpdates() {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        locationManager = lm
        val providers = listOfNotNull(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) LocationManager.FUSED_PROVIDER else null
        )

        var bestLast: Location? = null
        for (provider in providers) {
            try {
                if (provider == LocationManager.PASSIVE_PROVIDER || lm.allProviders.contains(provider)) {
                    lm.requestLocationUpdates(provider, 700L, 0.5f, this)
                }
                val lastLoc = lm.getLastKnownLocation(provider)
                if (lastLoc != null && isValidSaudiCoordinate(lastLoc.latitude, lastLoc.longitude)) {
                    if (bestLast == null || isBetterLocation(lastLoc, bestLast!!)) {
                        bestLast = lastLoc
                    }
                }
            } catch (_: Exception) {
            }
        }

        if (bestLast != null) {
            onLocationChanged(bestLast!!)
        }
    }

    private fun isBetterLocation(candidate: Location, currentBest: Location): Boolean {
        val timeDelta = candidate.time - currentBest.time
        if (timeDelta > 3000L) return true
        if (timeDelta < -3000L) return false
        val accuracyDelta = (candidate.accuracy - currentBest.accuracy).toInt()
        val isMoreAccurate = accuracyDelta < 0
        val isSignificantlyLessAccurate = accuracyDelta > 200
        val isFromSameProvider = candidate.provider == currentBest.provider
        if (isMoreAccurate) return true
        if (timeDelta >= 0 && !isSignificantlyLessAccurate) return true
        return isFromSameProvider && timeDelta >= 0
    }

    override fun onLocationChanged(location: Location) {
        val lat = location.latitude
        val lng = location.longitude
        if (!isValidSaudiCoordinate(lat, lng)) {
            return
        }
        prefs.lastLat = lat
        prefs.lastLng = lng

        val kmh = if (location.hasSpeed()) (location.speed * 3.6f).roundToInt() else 0
        binding.tvSpeedValue.text = kmh.toString()
        binding.laneCanvasView.updateSpeed(kmh)

        if (location.hasBearing() && kmh > 2) {
            lastCarBearing = location.bearing.toDouble()
        }

        currentCarPoint = Point.fromLngLat(lng, lat)
        mapLibreMap?.getStyle { style ->
            val source = style.getSourceAs<GeoJsonSource>("eado-car-source")
            val carFeature = Feature.fromGeometry(currentCarPoint).apply {
                addNumberProperty("bearing", lastCarBearing)
            }
            source?.setGeoJson(carFeature)
        }

        if (isFollowingGps) {
            val builder = CameraPosition.Builder()
                .target(LatLng(lat, lng))
                .zoom(prefs.mapZoom.coerceAtLeast(15.5))
                .tilt(prefs.mapPitch)
            if (location.hasBearing() && kmh > 3) {
                builder.bearing(lastCarBearing)
            }
            mapLibreMap?.easeCamera(CameraUpdateFactory.newCameraPosition(builder.build()), 750)
        }
    }

    private fun drawableToBitmap(drawableRes: Int): Bitmap? {
        val drawable = ContextCompat.getDrawable(this, drawableRes) ?: return null
        val bitmap = Bitmap.createBitmap(
            drawable.intrinsicWidth.coerceAtLeast(CAR_MIN_SIZE_PX),
            drawable.intrinsicHeight.coerceAtLeast(CAR_MIN_SIZE_PX),
            Bitmap.Config.ARGB_8888
        )
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }

    override fun onStart() {
        super.onStart()
        binding.mapView.onStart()
    }

    override fun onResume() {
        super.onResume()
        enableFullBleedImmersiveMode()
        binding.mapView.onResume()
        startGpsUpdates()
    }

    override fun onPause() {
        binding.mapView.onPause()
        super.onPause()
    }

    override fun onStop() {
        binding.mapView.onStop()
        super.onStop()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        binding.mapView.onLowMemory()
    }

    override fun onDestroy() {
        locationManager?.removeUpdates(this)
        binding.mapView.onDestroy()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        binding.mapView.onSaveInstanceState(outState)
    }
}
