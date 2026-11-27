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
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.Point
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), LocationListener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: CockpitPrefs
    private var mapLibreMap: MapLibreMap? = null
    private var locationManager: LocationManager? = null

    private var isFollowingGps = true
    private var currentCarPoint: Point = Point.fromLngLat(46.6753, 24.7136)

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
            val latLng = LatLng(currentCarPoint.latitude(), currentCarPoint.longitude())
            mapLibreMap?.animateCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder()
                        .target(latLng)
                        .zoom(prefs.mapZoom)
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

    private fun reloadOfflineMapStyle() {
        val map = mapLibreMap ?: return
        val mbtilesFile = OfflineMapStyleHelper.getOfflineMbtilesFile(this)
        val styleJson = OfflineMapStyleHelper.buildStyleJson(mbtilesFile)

        map.setStyle(Style.Builder().fromJson(styleJson)) { style ->
            addEadoCarMarkerLayer(style)

            val savedPos = CameraPosition.Builder()
                .target(LatLng(prefs.lastLat, prefs.lastLng))
                .zoom(prefs.mapZoom)
                .tilt(prefs.mapPitch)
                .bearing(prefs.mapBearing)
                .build()
            map.cameraPosition = savedPos
        }
    }

    private fun importMbtilesFromUri(uri: Uri) {
        Toast.makeText(this, "جاري استيراد ملف الخريطة...", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val dir = getExternalFilesDir(null) ?: filesDir
                val destFile = File(dir, "saudi_offline.mbtiles")
                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(destFile).use { output ->
                        input.copyTo(output)
                    }
                }
                runOnUiThread {
                    Toast.makeText(this, "تم تفعيل الخريطة بنجاح", Toast.LENGTH_SHORT).show()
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
        val markerBitmap = drawableToBitmap(R.drawable.ic_map_car_marker)
        if (markerBitmap != null) {
            style.addImage("eado-mini-car", markerBitmap)
        }
        currentCarPoint = Point.fromLngLat(prefs.lastLng, prefs.lastLat)
        val source = GeoJsonSource("eado-car-source", Feature.fromGeometry(currentCarPoint))
        style.addSource(source)

        val layer = SymbolLayer("eado-car-layer", "eado-car-source").withProperties(
            PropertyFactory.iconImage("eado-mini-car"),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconRotationAlignment("map")
        )
        style.addLayer(layer)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupCarMotionAndGestures() {
        // Subtle 3D floating & steering motion synchronized with animated road lanes
        binding.laneCanvasView.onCarMotionTick = { swayX, bobY ->
            binding.ivEadoCar.translationX = swayX
            binding.ivEadoCar.translationY = bobY
        }

        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                // Double-tap on car returns directly to EDO PLUS main system
                openOriginalCarSystem()
                return true
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                val tilt = (-distanceX * 0.08f).coerceIn(-15f, 15f)
                binding.laneCanvasView.setTiltOffset(tilt)
                binding.ivEadoCar.rotation = tilt * 0.25f
                return true
            }
        })

        binding.ivEadoCar.setOnTouchListener { _, event ->
            if (event.action == MotionEvent.ACTION_UP || event.action == MotionEvent.ACTION_CANCEL) {
                binding.laneCanvasView.setTiltOffset(0f)
                binding.ivEadoCar.animate().rotation(0f).setDuration(250).start()
            }
            gestureDetector.onTouchEvent(event)
            true
        }
    }

    private fun setupDockButtons() {
        refreshDockIcons()

        // Slot 1 (Left): Direct launch of Carlinkit 'Car' app to exit back to EDO PLUS system
        binding.btnDockEado.setOnClickListener {
            openOriginalCarSystem()
        }

        // Slot 2: YouTube (Tap = Launch cleanly, Long-Press = Customize)
        binding.btnDockSlot2.setOnClickListener {
            launchAppCleanly(prefs.slot2Package, splitMode = false)
        }
        binding.btnDockSlot2.setOnLongClickListener {
            showSlotCustomizationDialog(slotNumber = 2)
            true
        }

        // Slot 3: Hudhud Navigation (Tap = Launch cleanly, Long-Press = Customize)
        binding.btnDockSlot3.setOnClickListener {
            launchAppCleanly(prefs.slot3Package, splitMode = false)
        }
        binding.btnDockSlot3.setOnLongClickListener {
            showSlotCustomizationDialog(slotNumber = 3)
            true
        }

        // Slot 4 (Right): Apps Drawer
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

    /**
     * Finds and launches the Carlinkit OEM 'Car' app directly by label ("Car") so it exits
     * Carlinkit straight back to the Changan EDO PLUS main screen without showing launcher pickers.
     */
    private fun openOriginalCarSystem() {
        val pm = packageManager

        // 1. Check saved OEM package first
        val savedOem = prefs.oemLauncherPackage
        if (savedOem.isNotEmpty() && savedOem != packageName) {
            val savedIntent = pm.getLaunchIntentForPackage(savedOem)
            if (savedIntent != null) {
                savedIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(savedIntent)
                return
            }
        }

        // 2. Scan installed apps for the exact "Car" app visible in Carlinkit app drawer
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

        // 3. Fallback known Carlinkit exit-to-OEM package names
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
        locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
        try {
            locationManager?.requestLocationUpdates(
                LocationManager.GPS_PROVIDER,
                1000L,
                1f,
                this
            )
            val lastKnown = locationManager?.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            if (lastKnown != null) {
                onLocationChanged(lastKnown)
            }
        } catch (_: Exception) {
        }
    }

    override fun onLocationChanged(location: Location) {
        val lat = location.latitude
        val lng = location.longitude
        prefs.lastLat = lat
        prefs.lastLng = lng

        val kmh = if (location.hasSpeed()) (location.speed * 3.6f).roundToInt() else 0
        binding.tvSpeedValue.text = kmh.toString()
        binding.laneCanvasView.updateSpeed(kmh)

        currentCarPoint = Point.fromLngLat(lng, lat)
        mapLibreMap?.getStyle { style ->
            val source = style.getSourceAs<GeoJsonSource>("eado-car-source")
            source?.setGeoJson(Feature.fromGeometry(currentCarPoint))
        }

        if (isFollowingGps) {
            val builder = CameraPosition.Builder()
                .target(LatLng(lat, lng))
                .zoom(prefs.mapZoom)
                .tilt(prefs.mapPitch)
            if (location.hasBearing() && kmh > 4) {
                builder.bearing(location.bearing.toDouble())
            }
            mapLibreMap?.animateCamera(CameraUpdateFactory.newCameraPosition(builder.build()), 800)
        }
    }

    private fun drawableToBitmap(drawableRes: Int): Bitmap? {
        val drawable = ContextCompat.getDrawable(this, drawableRes) ?: return null
        val bitmap = Bitmap.createBitmap(
            drawable.intrinsicWidth.coerceAtLeast(48),
            drawable.intrinsicHeight.coerceAtLeast(48),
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
