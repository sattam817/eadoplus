package com.custom.eado.cockpit

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.custom.eado.cockpit.databinding.ActivityMainBinding
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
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
    private val handler = Handler(Looper.getMainLooper())

    // ---- Map state (kept in memory; flushed to prefs rarely, see persistStateIfDue) ----------
    private var mapLibreMap: MapLibreMap? = null
    private var loadedMbtilesPath: String? = null
    private var isStarted = false
    private var isFollowingGps = true
    private lateinit var currentCarPoint: Point
    private var carBearing = 0.0
    private var headingKnown = false
    private var camZoom = CockpitPrefs.DEFAULT_ZOOM
    private var camPitch = CockpitPrefs.DEFAULT_PITCH
    private var camBearing = 0.0
    private var stateDirty = false
    private var lastPersistElapsed = 0L

    // ---- Location state ---------------------------------------------------------------------
    private var locationManager: LocationManager? = null
    private var locationUpdatesRequested = false
    private var hasGpsProvider = false
    private var lastGpsFixElapsed = 0L // 0 = no live GPS fix yet

    // ---- Apps cache -------------------------------------------------------------------------
    @Volatile
    private var appsCache: List<AppItem>? = null
    private var appsAdapter: AppsAdapter? = null
    private var packageReceiver: BroadcastReceiver? = null

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasAnyLocationPermission()) startLocationUpdates()
        updateStatus()
    }

    private val importMapLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) importMbtiles(uri)
    }

    private val resumeFollowRunnable = Runnable {
        if (!isFollowingGps) recenter()
    }

    private val staleCheckRunnable = object : Runnable {
        override fun run() {
            if (isGpsStale()) {
                binding.tvSpeedValue.text = getString(R.string.speed_none)
                binding.laneCanvasView.updateSpeed(0)
            }
            updateStatus()
            handler.postDelayed(this, STALE_CHECK_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Initialize MapLibre before inflating MapView
        MapLibre.getInstance(this)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        prefs = CockpitPrefs(this)

        camZoom = prefs.mapZoom
        camPitch = prefs.mapPitch
        camBearing = prefs.mapBearing
        currentCarPoint = Point.fromLngLat(prefs.lastLng, prefs.lastLat)
        lastPersistElapsed = SystemClock.elapsedRealtime()

        enableFullBleedImmersiveMode()
        applySavedSplitRatio()
        setupMapView(savedInstanceState)
        setupCarGestures()
        setupDockButtons()
        setupBackNavigation()
        requestLocationIfNeeded()
        updateStatus()
    }

    // ---------------------------------------------------------------------------------------
    // Window / immersive
    // ---------------------------------------------------------------------------------------

    private fun enableFullBleedImmersiveMode() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.hide(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars())
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enableFullBleedImmersiveMode()
    }

    /** Shows a dialog without letting the system bars pop back in. */
    private fun AlertDialog.Builder.showImmersive(): AlertDialog {
        val dialog = create()
        dialog.window?.setFlags(
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        )
        dialog.show()
        dialog.window?.let { w ->
            WindowInsetsControllerCompat(w, w.decorView)
                .hide(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars())
            w.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        }
        return dialog
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    private fun toast(resId: Int, vararg args: Any) {
        Toast.makeText(this, getString(resId, *args), Toast.LENGTH_SHORT).show()
    }

    private fun applySavedSplitRatio(percent: Int = prefs.splitTopPercent) {
        val params = binding.mapContainer.layoutParams as ConstraintLayout.LayoutParams
        params.matchConstraintPercentHeight = percent / 100f
        binding.mapContainer.layoutParams = params
    }

    // ---------------------------------------------------------------------------------------
    // Map
    // ---------------------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun setupMapView(savedInstanceState: Bundle?) {
        binding.mapView.onCreate(savedInstanceState)
        binding.mapView.getMapAsync { map ->
            mapLibreMap = map
            map.uiSettings.apply {
                isCompassEnabled = false
                isLogoEnabled = false
                isAttributionEnabled = false // replaced by our own small text (see tvAttribution)
                isZoomGesturesEnabled = true
                isScrollGesturesEnabled = true
                isTiltGesturesEnabled = true
                isRotateGesturesEnabled = true
            }

            // Restore the camera right away so the world map never flashes before the style loads.
            map.cameraPosition = CameraPosition.Builder()
                .target(LatLng(currentCarPoint.latitude(), currentCarPoint.longitude()))
                .zoom(camZoom)
                .tilt(camPitch)
                .bearing(camBearing)
                .build()

            loadMapStyle()

            // A manual pan/zoom pauses GPS following; it resumes by itself after a few seconds.
            map.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    isFollowingGps = false
                    handler.removeCallbacks(resumeFollowRunnable)
                }
            }

            map.addOnCameraIdleListener {
                val pos = map.cameraPosition
                camZoom = pos.zoom
                camPitch = pos.tilt
                camBearing = pos.bearing
                stateDirty = true
                persistStateIfDue(force = false)
                scheduleFollowResume()
            }
        }

        binding.mapView.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> handler.removeCallbacks(resumeFollowRunnable)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> scheduleFollowResume()
            }
            false // never consume: the map still handles the gesture
        }

        // Re-center button snaps back to the live GPS Eado marker
        binding.btnRecenter.setOnClickListener { recenter() }
    }

    private fun scheduleFollowResume() {
        handler.removeCallbacks(resumeFollowRunnable)
        if (!isFollowingGps) handler.postDelayed(resumeFollowRunnable, FOLLOW_RESUME_DELAY_MS)
    }

    private fun recenter() {
        val map = mapLibreMap ?: return
        isFollowingGps = true
        handler.removeCallbacks(resumeFollowRunnable)
        val bearing = if (headingKnown) carBearing else map.cameraPosition.bearing
        map.animateCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder()
                    .target(LatLng(currentCarPoint.latitude(), currentCarPoint.longitude()))
                    .zoom(camZoom)
                    .tilt(camPitch)
                    .bearing(bearing)
                    .build()
            ),
            600
        )
    }

    /** (Re)loads the offline style. Called at start, when the .mbtiles file appears, and after import. */
    private fun loadMapStyle() {
        val map = mapLibreMap ?: return
        val mbtiles = OfflineMapStyleHelper.getOfflineMbtilesFile(this)
        loadedMbtilesPath = mbtiles?.absolutePath
        val styleJson = OfflineMapStyleHelper.buildStyleJson(mbtiles)
        map.setStyle(Style.Builder().fromJson(styleJson)) { style ->
            addEadoCarMarkerLayer(style)
        }
        updateStatus()
    }

    private fun carFeature(): Feature =
        Feature.fromGeometry(currentCarPoint).also { it.addNumberProperty("bearing", carBearing) }

    private fun addEadoCarMarkerLayer(style: Style) {
        val markerBitmap = drawableToBitmap(R.drawable.ic_map_car_marker)
        if (markerBitmap != null) {
            style.addImage("eado-mini-car", markerBitmap)
        }
        style.addSource(GeoJsonSource("eado-car-source", carFeature()))

        // The icon is aligned to the MAP and rotated by the GPS heading, so it always points where
        // the car is travelling, whatever the map rotation is. It also lies flat when the map is tilted.
        val layer = SymbolLayer("eado-car-layer", "eado-car-source").withProperties(
            PropertyFactory.iconImage("eado-mini-car"),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
            PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            PropertyFactory.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
            PropertyFactory.iconRotate(Expression.get("bearing"))
        )
        style.addLayer(layer)
    }

    private fun updateCarMarker() {
        mapLibreMap?.getStyle { style ->
            style.getSourceAs<GeoJsonSource>("eado-car-source")?.setGeoJson(carFeature())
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

    /** Writes the map/camera state to disk in one batch, at most every 30 s (or when forced). */
    private fun persistStateIfDue(force: Boolean) {
        if (!stateDirty) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastPersistElapsed < PERSIST_INTERVAL_MS) return
        prefs.saveMapState(
            currentCarPoint.latitude(), currentCarPoint.longitude(),
            camZoom, camPitch, camBearing
        )
        lastPersistElapsed = now
        stateDirty = false
    }

    // ---------------------------------------------------------------------------------------
    // Car image gestures
    // ---------------------------------------------------------------------------------------

    @SuppressLint("ClickableViewAccessibility")
    private fun setupCarGestures() {
        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                returnToOemSystem()
                return true
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                binding.laneCanvasView.setTiltOffset(-distanceX * 0.08f)
                return true
            }
        })

        binding.ivEadoCar.setOnTouchListener { v, event ->
            if (event.action == MotionEvent.ACTION_UP || event.action == MotionEvent.ACTION_CANCEL) {
                binding.laneCanvasView.setTiltOffset(0f)
                if (event.action == MotionEvent.ACTION_UP) v.performClick()
            }
            gestureDetector.onTouchEvent(event)
            true
        }
    }

    // ---------------------------------------------------------------------------------------
    // Dock
    // ---------------------------------------------------------------------------------------

    private fun setupDockButtons() {
        refreshDockLabels()

        // Slot 1: return to the original (OEM) launcher of the box. Long-press = choose which one.
        binding.btnDockEado.setOnClickListener { returnToOemSystem() }
        binding.btnDockEado.setOnLongClickListener {
            showOemChooser(onPicked = null)
            true
        }

        // Slot 2 / 3: tap = launch (split if enabled), long-press = pick another app
        binding.btnDockSlot2.setOnClickListener { launchApp(prefs.slot2Package, preferSplit = true) }
        binding.btnDockSlot2.setOnLongClickListener {
            showSlotCustomizationDialog(slotNumber = 2)
            true
        }
        binding.btnDockSlot3.setOnClickListener { launchApp(prefs.slot3Package, preferSplit = true) }
        binding.btnDockSlot3.setOnLongClickListener {
            showSlotCustomizationDialog(slotNumber = 3)
            true
        }

        // Slot 4: app drawer
        binding.btnDockApps.setOnClickListener { openAppDrawer() }

        binding.btnCloseDrawer.setOnClickListener {
            binding.appDrawerOverlay.visibility = View.GONE
        }
        binding.btnOpenSettings.setOnClickListener { showCockpitSettingsDialog() }
    }

    private fun refreshDockLabels() {
        bindDockSlot(prefs.slot2Package, prefs.slot2Label, binding.ivDockSlot2, binding.tvDockSlot2, R.drawable.ic_youtube_dock)
        bindDockSlot(prefs.slot3Package, prefs.slot3Label, binding.ivDockSlot3, binding.tvDockSlot3, R.drawable.ic_hudhud_dock)
    }

    private fun bindDockSlot(
        pkg: String,
        savedLabel: String,
        icon: android.widget.ImageView,
        label: TextView,
        fallbackIcon: Int
    ) {
        try {
            icon.setImageDrawable(packageManager.getApplicationIcon(pkg))
            label.text = packageManager
                .getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
                .loadLabel(packageManager)
        } catch (ignored: PackageManager.NameNotFoundException) {
            icon.setImageResource(fallbackIcon)
            label.text = savedLabel
        }
    }

    // ---------------------------------------------------------------------------------------
    // Launching apps
    // ---------------------------------------------------------------------------------------

    private fun launchApp(packageName: String, preferSplit: Boolean) {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent == null) {
            toast(R.string.toast_not_installed, packageName)
            return
        }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        // Split-screen is best effort: many head-unit ROMs ignore FLAG_ACTIVITY_LAUNCH_ADJACENT.
        // MULTIPLE_TASK is deliberately NOT used, so repeated taps do not pile up copies of the app.
        if (preferSplit && prefs.splitEnabled) {
            try {
                val splitIntent = Intent(launchIntent).addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
                startActivity(splitIntent, ActivityOptions.makeBasic().toBundle())
                return
            } catch (ignored: Exception) {
                // fall through to a normal full-screen launch
            }
        }
        try {
            startActivity(launchIntent)
        } catch (ignored: Exception) {
            toast(R.string.toast_launch_failed)
        }
    }

    // ---------------------------------------------------------------------------------------
    // Return to the OEM / original launcher
    // ---------------------------------------------------------------------------------------

    private fun otherHomeActivities(): List<ResolveInfo> {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return packageManager
            .queryIntentActivities(homeIntent, PackageManager.ResolveInfoFlags.of(0))
            .filter { it.activityInfo.packageName != packageName }
    }

    private fun launchHomeComponent(component: ComponentName): Boolean {
        return try {
            startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .setComponent(component)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        } catch (ignored: Exception) {
            false
        }
    }

    private fun returnToOemSystem() {
        val saved = prefs.oemComponent
        if (saved.isNotEmpty()) {
            val component = ComponentName.unflattenFromString(saved)
            if (component != null && launchHomeComponent(component)) return
        }

        val homes = otherHomeActivities()
        if (homes.size == 1) {
            // Exactly one other launcher is installed: it can only be the original one.
            val info = homes[0].activityInfo
            val component = ComponentName(info.packageName, info.name)
            prefs.oemComponent = component.flattenToString()
            if (launchHomeComponent(component)) return
        }
        showOemChooser(onPicked = { launchHomeComponent(it) })
    }

    private fun showOemChooser(onPicked: ((ComponentName) -> Unit)?) {
        val homes = otherHomeActivities()
        if (homes.isEmpty()) {
            toast(R.string.oem_none_found)
            return
        }
        val entries = homes.map {
            val info = it.activityInfo
            ChoiceEntry(
                label = "${it.loadLabel(packageManager)}  (${info.packageName})",
                key = ComponentName(info.packageName, info.name).flattenToString(),
                icon = it.loadIcon(packageManager)
            )
        }
        showChoiceDialog(getString(R.string.oem_dialog_title), entries) { entry ->
            prefs.oemComponent = entry.key
            toast(R.string.oem_saved)
            ComponentName.unflattenFromString(entry.key)?.let { onPicked?.invoke(it) }
        }
    }

    // ---------------------------------------------------------------------------------------
    // App drawer + pickers (icons are loaded OFF the main thread and cached)
    // ---------------------------------------------------------------------------------------

    private data class ChoiceEntry(val label: String, val key: String, val icon: Drawable?)

    private class ChoiceAdapter(
        context: Context,
        entries: List<ChoiceEntry>,
        private val iconPx: Int
    ) : ArrayAdapter<ChoiceEntry>(context, android.R.layout.select_dialog_item, entries) {
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = super.getView(position, convertView, parent) as TextView
            val entry = getItem(position)
            view.text = entry?.label
            // Copy the drawable so changing its bounds does not affect the cached drawer icons.
            val icon = entry?.icon?.constantState?.newDrawable()?.mutate() ?: entry?.icon
            icon?.setBounds(0, 0, iconPx, iconPx)
            view.setCompoundDrawablesRelative(icon, null, null, null)
            view.compoundDrawablePadding = iconPx / 3
            return view
        }
    }

    private fun showChoiceDialog(title: String, entries: List<ChoiceEntry>, onPick: (ChoiceEntry) -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setAdapter(ChoiceAdapter(this, entries, dp(40))) { _, which -> onPick(entries[which]) }
            .setNegativeButton(R.string.cancel, null)
            .showImmersive()
    }

    private suspend fun loadApps(): List<AppItem> {
        appsCache?.let { return it }
        val apps = withContext(Dispatchers.IO) {
            val mainIntent = Intent(Intent.ACTION_MAIN, null).addCategory(Intent.CATEGORY_LAUNCHER)
            packageManager
                .queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0))
                .filter { it.activityInfo.packageName != packageName }
                .distinctBy { it.activityInfo.packageName }
                .map {
                    AppItem(
                        label = it.loadLabel(packageManager).toString(),
                        packageName = it.activityInfo.packageName,
                        icon = it.loadIcon(packageManager)
                    )
                }
                .sortedBy { it.label.lowercase() }
        }
        appsCache = apps
        return apps
    }

    private fun invalidateApps() {
        appsCache = null
        refreshDockLabels()
        if (binding.appDrawerOverlay.visibility == View.VISIBLE) populateDrawer()
    }

    private fun openAppDrawer() {
        binding.rvAppsGrid.layoutManager = GridLayoutManager(this, computeGridSpan())
        if (appsAdapter == null) {
            appsAdapter = AppsAdapter(
                items = emptyList(),
                onAppClick = { app ->
                    binding.appDrawerOverlay.visibility = View.GONE
                    launchApp(app.packageName, preferSplit = false)
                },
                onAppLongClick = { app ->
                    binding.appDrawerOverlay.visibility = View.GONE
                    launchApp(app.packageName, preferSplit = true)
                }
            )
        }
        binding.rvAppsGrid.adapter = appsAdapter
        binding.appDrawerOverlay.visibility = View.VISIBLE
        populateDrawer()
    }

    private fun populateDrawer() {
        val cached = appsCache
        if (cached != null) {
            binding.tvDrawerLoading.visibility = View.GONE
            appsAdapter?.submit(cached)
            return
        }
        binding.tvDrawerLoading.visibility = View.VISIBLE
        lifecycleScope.launch {
            val apps = loadApps()
            appsAdapter?.submit(apps)
            binding.tvDrawerLoading.visibility = View.GONE
        }
    }

    private fun computeGridSpan(): Int {
        val dm = resources.displayMetrics
        return (dm.widthPixels / dm.density / 130f).toInt().coerceIn(3, 8)
    }

    private fun showSlotCustomizationDialog(slotNumber: Int) {
        lifecycleScope.launch {
            val apps = loadApps()
            val entries = apps.map { ChoiceEntry(it.label, it.packageName, it.icon) }
            showChoiceDialog(getString(R.string.slot_dialog_title, slotNumber), entries) { entry ->
                if (slotNumber == 2) {
                    prefs.slot2Label = entry.label
                    prefs.slot2Package = entry.key
                } else {
                    prefs.slot3Label = entry.label
                    prefs.slot3Package = entry.key
                }
                refreshDockLabels()
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Settings
    // ---------------------------------------------------------------------------------------

    private fun showCockpitSettingsDialog() {
        var dialog: AlertDialog? = null

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        fun add(view: View, marginTop: Int = 12) {
            content.addView(
                view,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(marginTop) }
            )
        }

        add(TextView(this).apply { setText(R.string.settings_message) }, marginTop = 0)

        val seekBar = SeekBar(this).apply {
            max = 40 // maps 30% .. 70%
            progress = (prefs.splitTopPercent - 30).coerceIn(0, 40)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) applySavedSplitRatio(progress + 30) // live preview, no disk write
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}

            override fun onStopTrackingTouch(sb: SeekBar?) {
                prefs.splitTopPercent = (sb?.progress ?: 20) + 30 // saved once, when released
            }
        })
        add(seekBar, marginTop = 4)

        add(SwitchCompat(this).apply {
            setText(R.string.settings_split_switch)
            isChecked = prefs.splitEnabled
            setOnCheckedChangeListener { _, checked -> prefs.splitEnabled = checked }
        })

        add(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            setText(R.string.settings_choose_oem)
            setOnClickListener {
                dialog?.dismiss()
                showOemChooser(onPicked = null)
            }
        }, marginTop = 16)

        add(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            setText(R.string.settings_import_map)
            setOnClickListener {
                dialog?.dismiss()
                pickMapFile()
            }
        })

        add(TextView(this).apply {
            text = getString(R.string.settings_map_hint, getExternalFilesDir(null)?.absolutePath ?: "-")
            textSize = 12f
            alpha = 0.7f
        })

        dialog = AlertDialog.Builder(this)
            .setTitle(R.string.settings_title)
            .setView(content)
            .setPositiveButton(R.string.close, null)
            .setNeutralButton(R.string.reset_defaults) { _, _ -> resetToDefaults() }
            .showImmersive()
    }

    private fun resetToDefaults() {
        prefs.resetAll()
        applySavedSplitRatio()
        refreshDockLabels()
        camZoom = CockpitPrefs.DEFAULT_ZOOM
        camPitch = CockpitPrefs.DEFAULT_PITCH
        camBearing = 0.0
        stateDirty = false
        isFollowingGps = true
        mapLibreMap?.animateCamera(
            CameraUpdateFactory.newCameraPosition(
                CameraPosition.Builder()
                    .target(LatLng(currentCarPoint.latitude(), currentCarPoint.longitude()))
                    .zoom(camZoom)
                    .tilt(camPitch)
                    .bearing(camBearing)
                    .build()
            ),
            600
        )
        toast(R.string.settings_reset_done)
    }

    // ---------------------------------------------------------------------------------------
    // Offline map import (works on Android 13 without touching Android/data by hand)
    // ---------------------------------------------------------------------------------------

    private enum class ImportResult { OK, INVALID, FAILED }

    private fun pickMapFile() {
        try {
            importMapLauncher.launch(arrayOf("*/*"))
        } catch (ignored: ActivityNotFoundException) {
            toast(R.string.import_no_picker)
        }
    }

    private fun querySize(uri: Uri): Long = try {
        contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1L
        } ?: -1L
    } catch (ignored: Exception) {
        -1L
    }

    private fun importMbtiles(uri: Uri) {
        val dir = getExternalFilesDir(null)
        if (dir == null) {
            toast(R.string.import_failed)
            return
        }
        val total = querySize(uri)
        if (total > 0 && total + 50L * 1024 * 1024 > dir.usableSpace) {
            toast(R.string.import_no_space)
            return
        }

        val progressText = TextView(this).apply {
            setPadding(dp(24), dp(20), dp(24), dp(20))
            text = getString(R.string.import_progress, 0L)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.import_title)
            .setView(progressText)
            .setCancelable(false)
            .showImmersive()

        lifecycleScope.launch {
            val result = copyMbtiles(uri, dir) { copiedMb ->
                runOnUiThread { progressText.text = getString(R.string.import_progress, copiedMb) }
            }
            dialog.dismiss()
            when (result) {
                ImportResult.OK -> {
                    toast(R.string.import_done)
                    loadMapStyle()
                }
                ImportResult.INVALID -> toast(R.string.import_invalid)
                ImportResult.FAILED -> toast(R.string.import_failed)
            }
        }
    }

    private suspend fun copyMbtiles(uri: Uri, dir: File, onProgressMb: (Long) -> Unit): ImportResult =
        withContext(Dispatchers.IO) {
            val tmp = File(dir, "import.part")
            val target = File(dir, OfflineMapStyleHelper.DEFAULT_FILE_NAME)
            try {
                val input = contentResolver.openInputStream(uri) ?: return@withContext ImportResult.FAILED
                input.use { source ->
                    FileOutputStream(tmp).use { out ->
                        val buffer = ByteArray(1 shl 20)
                        var copied = 0L
                        var lastReport = 0L
                        while (true) {
                            ensureActive()
                            val n = source.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            copied += n
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastReport > 500) {
                                lastReport = now
                                onProgressMb(copied / (1024 * 1024))
                            }
                        }
                    }
                }

                // An .mbtiles file is a SQLite database: reject anything else.
                val header = ByteArray(15)
                val read = tmp.inputStream().use { it.read(header) }
                if (read < header.size || String(header, Charsets.ISO_8859_1) != "SQLite format 3") {
                    return@withContext ImportResult.INVALID
                }

                if (target.exists() && !target.delete()) return@withContext ImportResult.FAILED
                if (!tmp.renameTo(target)) return@withContext ImportResult.FAILED
                ImportResult.OK
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                ImportResult.FAILED
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        }

    // ---------------------------------------------------------------------------------------
    // Back / new intent
    // ---------------------------------------------------------------------------------------

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // A Home screen never exits: Back only closes the drawer.
                if (binding.appDrawerOverlay.visibility == View.VISIBLE) {
                    binding.appDrawerOverlay.visibility = View.GONE
                }
            }
        })
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Pressing Home while on the launcher: close the drawer and return to the follow view.
        binding.appDrawerOverlay.visibility = View.GONE
        if (!isFollowingGps) recenter()
    }

    // ---------------------------------------------------------------------------------------
    // Location (GPS first, network as a fallback, clear status when nothing works)
    // ---------------------------------------------------------------------------------------

    private fun hasFineLocation() = ContextCompat.checkSelfPermission(
        this, Manifest.permission.ACCESS_FINE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED

    private fun hasAnyLocationPermission() = hasFineLocation() || ContextCompat.checkSelfPermission(
        this, Manifest.permission.ACCESS_COARSE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED

    private fun requestLocationIfNeeded() {
        if (hasFineLocation()) {
            startLocationUpdates()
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
    private fun startLocationUpdates() {
        if (locationUpdatesRequested) return
        val lm = getSystemService(LocationManager::class.java) ?: return
        locationManager = lm
        val providers = lm.allProviders
        hasGpsProvider = LocationManager.GPS_PROVIDER in providers
        try {
            if (hasFineLocation() && hasGpsProvider) {
                // minDistance = 0 so updates keep coming while stopped (otherwise speed would freeze).
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this)
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { handleLocation(it, live = false) }
                locationUpdatesRequested = true
            }
            if (LocationManager.NETWORK_PROVIDER in providers) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 5000L, 0f, this)
                locationUpdatesRequested = true
            }
        } catch (ignored: SecurityException) {
        } catch (ignored: IllegalArgumentException) {
        }
        updateStatus()
    }

    override fun onLocationChanged(location: Location) {
        handleLocation(location, live = true)
    }

    override fun onProviderEnabled(provider: String) {
        updateStatus()
    }

    override fun onProviderDisabled(provider: String) {
        updateStatus()
    }

    private fun isGpsStale(): Boolean =
        lastGpsFixElapsed == 0L || SystemClock.elapsedRealtime() - lastGpsFixElapsed > GPS_STALE_MS

    private fun handleLocation(location: Location, live: Boolean) {
        val isGps = location.provider == LocationManager.GPS_PROVIDER
        val now = SystemClock.elapsedRealtime()

        if (live) {
            if (isGps) {
                lastGpsFixElapsed = now
            } else if (!isGpsStale()) {
                return // a healthy GPS fix beats a coarse network fix
            }
        }

        currentCarPoint = Point.fromLngLat(location.longitude, location.latitude)
        stateDirty = true

        if (live && isGps) {
            val metersPerSecond = if (location.hasSpeed()) location.speed else 0f
            val kmh = if (metersPerSecond < 0.8f) 0 else (metersPerSecond * 3.6f).roundToInt()
            binding.tvSpeedValue.text = kmh.toString()
            binding.laneCanvasView.updateSpeed(kmh)

            if (location.hasBearing() && kmh > 4) {
                carBearing = location.bearing.toDouble()
                headingKnown = true
            }
        }

        updateCarMarker()

        if (isFollowingGps && isStarted) {
            val bearing = if (headingKnown) carBearing else (mapLibreMap?.cameraPosition?.bearing ?: 0.0)
            mapLibreMap?.animateCamera(
                CameraUpdateFactory.newCameraPosition(
                    CameraPosition.Builder()
                        .target(LatLng(location.latitude, location.longitude))
                        .zoom(camZoom)
                        .tilt(camPitch)
                        .bearing(bearing)
                        .build()
                ),
                800
            )
        }
        updateStatus()
    }

    /** One small status line on the map: only shown when something needs the driver's attention. */
    private fun updateStatus() {
        val lines = ArrayList<String>(2)
        when {
            !hasAnyLocationPermission() -> lines += getString(R.string.status_perm_denied)
            locationUpdatesRequested && !hasGpsProvider -> lines += getString(R.string.status_no_gps)
            locationManager?.isProviderEnabled(LocationManager.GPS_PROVIDER) == false ->
                lines += getString(R.string.status_gps_disabled)
            locationUpdatesRequested && isGpsStale() -> lines += getString(R.string.status_waiting_fix)
        }
        if (mapLibreMap != null && loadedMbtilesPath == null) {
            lines += getString(R.string.status_map_missing)
        }
        val text = lines.joinToString("\n")
        if (binding.tvStatus.text.toString() != text) binding.tvStatus.text = text
        val visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        if (binding.tvStatus.visibility != visibility) binding.tvStatus.visibility = visibility
    }

    // ---------------------------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------------------------

    override fun onStart() {
        super.onStart()
        isStarted = true
        binding.mapView.onStart()

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                invalidateApps()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        packageReceiver = receiver
    }

    override fun onResume() {
        super.onResume()
        enableFullBleedImmersiveMode()
        binding.mapView.onResume()

        // The user may have copied the .mbtiles file (or granted location) while we were away.
        val currentFile = OfflineMapStyleHelper.getOfflineMbtilesFile(this)
        if (mapLibreMap != null && currentFile?.absolutePath != loadedMbtilesPath) loadMapStyle()
        if (!locationUpdatesRequested && hasAnyLocationPermission()) startLocationUpdates()

        handler.removeCallbacks(staleCheckRunnable)
        handler.post(staleCheckRunnable)
    }

    override fun onPause() {
        handler.removeCallbacks(staleCheckRunnable)
        persistStateIfDue(force = true)
        binding.mapView.onPause()
        super.onPause()
    }

    override fun onStop() {
        isStarted = false
        packageReceiver?.let {
            try {
                unregisterReceiver(it)
            } catch (ignored: IllegalArgumentException) {
            }
        }
        packageReceiver = null
        binding.mapView.onStop()
        super.onStop()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        binding.mapView.onLowMemory()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        locationManager?.removeUpdates(this)
        binding.mapView.onDestroy()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        binding.mapView.onSaveInstanceState(outState)
    }

    private companion object {
        const val PERSIST_INTERVAL_MS = 30_000L
        const val FOLLOW_RESUME_DELAY_MS = 10_000L
        const val GPS_STALE_MS = 6_000L
        const val STALE_CHECK_INTERVAL_MS = 2_000L
    }
}
