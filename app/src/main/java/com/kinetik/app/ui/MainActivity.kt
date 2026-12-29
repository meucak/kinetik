package com.kinetik.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.DashPathEffect
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.kinetik.app.BuildConfig
import com.kinetik.app.R
import com.kinetik.app.data.AppPrefs
import com.kinetik.app.data.MapStyle
import com.kinetik.app.data.RecordStatus
import com.kinetik.app.data.SegmentMode
import com.kinetik.app.data.SignalSource
import com.kinetik.app.data.SmoothingProfile
import com.kinetik.app.data.TrackPoint
import com.kinetik.app.data.TrackingState
import com.kinetik.app.data.TripRepository
import com.kinetik.app.data.UsageMode
import com.kinetik.app.tracking.BatteryOptimizationHelper
import com.kinetik.app.tracking.RouteGapResolver
import com.kinetik.app.tracking.SpeedFilter
import com.kinetik.app.tracking.TrackingBus
import com.kinetik.app.tracking.TrackingService
import com.kinetik.app.nfc.NfcCardWriter
import com.kinetik.app.spicy.SpicyActivity
import com.kinetik.app.spicy.SpicyRouteRepository
import com.kinetik.app.update.AppUpdater
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: AppPrefs
    private lateinit var repo: TripRepository
    private lateinit var spicyRepo: SpicyRouteRepository

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var topBar: View
    private lateinit var topDivider: View
    private lateinit var tvMountBanner: TextView
    private lateinit var tvGpsStatus: TextView
    private lateinit var btnModeActive: Button
    private lateinit var btnModeBackground: Button
    private lateinit var btnToggleMap: Button
    private lateinit var btnMountMode: Button
    private lateinit var mapContainer: FrameLayout
    private lateinit var liveMapView: MapView
    private lateinit var btnRecenterMap: Button
    private lateinit var speedZone: View
    private lateinit var telemetryDivider: View
    private lateinit var telemetryStrip: View
    private lateinit var tvRecordStatus: TextView
    private lateinit var speedLedView: SevenSegmentSpeedView
    private lateinit var tvDistance: TextView
    private lateinit var tvDuration: TextView
    private lateinit var tvAvgSpeed: TextView
    private lateinit var tvMaxSpeed: TextView
    private lateinit var btnSecondaryAction: Button
    private lateinit var btnPrimaryAction: Button

    // Drawer views
    private lateinit var btnOpenSpicy: View
    private lateinit var tvSpicySavedCount: TextView
    private lateinit var btnDrawerModeActive: Button
    private lateinit var btnDrawerModeBackground: Button
    private lateinit var tvUsageModeDesc: TextView
    private lateinit var btnMapDark: Button
    private lateinit var btnMapLight: Button
    private lateinit var btnMapTopo: Button
    private lateinit var tvCalibrationSummary: TextView
    private lateinit var btnOpenCalibration: Button
    private lateinit var btnSmoothFast: Button
    private lateinit var btnSmoothBalanced: Button
    private lateinit var btnSmoothSmooth: Button
    private lateinit var rvRecentTrips: RecyclerView
    private lateinit var rvFlightReports: RecyclerView
    private lateinit var tvEmptyRecent: TextView
    private lateinit var tvEmptySaved: TextView
    private lateinit var tvFlightStorage: TextView
    private lateinit var btnLangTr: Button
    private lateinit var btnLangEn: Button
    private lateinit var btnSeg5: Button
    private lateinit var btnSeg2km: Button
    private lateinit var btnSeg1km: Button
    private lateinit var swAutoPause: SwitchCompat
    private lateinit var swKeepScreenOn: SwitchCompat
    private lateinit var swNfcMode: SwitchCompat
    private lateinit var swNfcAutoSave: SwitchCompat
    private lateinit var btnWriteNfcCard: Button
    private var nfcAdapter: NfcAdapter? = null
    private var nfcWriteDialog: AlertDialog? = null
    private var isNfcReaderActive = false
    @Volatile
    private var isNfcWriteBusy = false
    private lateinit var tvCacheUsage: TextView
    private lateinit var tvDrawerVersion: TextView
    private lateinit var tvBatteryStatus: TextView
    private lateinit var btnFixBattery: Button
    private lateinit var tvUpdateCurrentVersion: TextView
    private lateinit var btnCheckUpdate: Button
    private lateinit var btnOpenDrive: Button

    private lateinit var recentAdapter: TripListAdapter
    private lateinit var savedAdapter: TripListAdapter

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var previewSpeedFilter: SpeedFilter
    private var previewMonotonicOffsetMs: Long = 0L

    private var myLocationOverlay: MyLocationNewOverlay? = null
    private val liveTrackOverlays = ArrayList<Polyline>()
    private var mapResumed = false
    private var isMountMode = false
    private var lastPlottedCount = 0
    private var pendingStartAfterPermission = false
    private var previewGpsActive = false
    private var isResumedState = false
    private var hasInitialMapCenter = false
    private var lastPreviewGeoPoint: GeoPoint? = null
    private var pendingInstallApkFile: File? = null
    private var isUpdateBusy = false

    private val previewStaleRunnable = object : Runnable {
        override fun run() {
            if (isResumedState && TrackingBus.state.status == RecordStatus.IDLE && !isFinishing) {
                val decayed = previewSpeedFilter.onStaleTick(System.currentTimeMillis())
                speedLedView.speedKmh = decayed
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    private val previewLocationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (TrackingBus.state.status != RecordStatus.IDLE) return

            val pt = GeoPoint(location.latitude, location.longitude)
            lastPreviewGeoPoint = pt
            if (!hasInitialMapCenter && mapResumed) {
                hasInitialMapCenter = true
                liveMapView.controller.setCenter(pt)
            }

            if (location.hasAccuracy()) {
                tvGpsStatus.text = getString(R.string.gps_locked, location.accuracy.toInt())
                tvGpsStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.nominal_green))
            }

            syncPreviewFilterConfig()
            val doppler = if (location.hasSpeed()) location.speed else null
            val speedAcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasSpeedAccuracy()) {
                location.speedAccuracyMetersPerSecond
            } else {
                null
            }
            val fixMs = if (location.elapsedRealtimeNanos > 0L) {
                previewMonotonicOffsetMs + (location.elapsedRealtimeNanos / 1_000_000L)
            } else {
                System.currentTimeMillis()
            }
            val out = previewSpeedFilter.onSample(
                SpeedFilter.SampleInput(
                    timestampMs = fixMs,
                    lat = location.latitude,
                    lon = location.longitude,
                    accuracyM = if (location.hasAccuracy()) location.accuracy else 99f,
                    dopplerSpeedMps = doppler,
                    speedAccuracyMps = speedAcc
                )
            )
            speedLedView.speedKmh = out.displaySpeedKmh
        }

        @Deprecated("Deprecated in Android")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private val installPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val apk = pendingInstallApkFile
        pendingInstallApkFile = null
        if (apk != null && apk.exists() && AppUpdater.canRequestPackageInstalls(this)) {
            AppUpdater.launchApkInstaller(this, apk)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val fineGranted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            hasLocationPermission()
        val shouldStart = pendingStartAfterPermission
        pendingStartAfterPermission = false
        if (fineGranted) {
            ensureMyLocationOverlay()
            if (shouldStart) {
                startTrackingIfGpsReady()
            } else {
                syncPreviewGps(shouldRun = TrackingBus.state.status == RecordStatus.IDLE)
            }
        } else {
            Toast.makeText(this, R.string.perm_location_needed, Toast.LENGTH_LONG).show()
        }
    }

    private val stateListener: (TrackingState) -> Unit = { state ->
        renderTrackingState(state)
    }

    private val tripFinishedListener: (Long?) -> Unit = { savedId ->
        refreshDrawerData()
        if (savedId != null) {
            Toast.makeText(this, R.string.trip_saved_msg, Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, R.string.trip_too_short_msg, Toast.LENGTH_SHORT).show()
        }
        lastPlottedCount = 0
        clearLiveTrackOverlays()
        liveMapView.invalidate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = AppPrefs(this)
        repo = TripRepository(this)
        spicyRepo = SpicyRouteRepository(this)
        previewSpeedFilter = SpeedFilter(
            autoPauseEnabled = false,
            calibrationFactor = prefs.calibrationFactor,
            deadzoneKmh = prefs.deadzoneKmh,
            smoothingProfile = prefs.smoothingProfile
        )
        TrackingService.recoverOrphanedTripIfAny(this)
        nfcAdapter = NfcAdapter.getDefaultAdapter(this)

        bindViews()
        setupMap()
        setupDrawer()
        setupActions()
        applyMapStyle(prefs.mapStyle)
        applyUsageMode(prefs.usageMode)
        refreshDrawerData()
    }

    override fun onResume() {
        super.onResume()
        isResumedState = true
        TrackingBus.addListener(stateListener)
        TrackingBus.addTripFinishedListener(tripFinishedListener)
        syncMapLifecycle(shouldRun = shouldShowMap())
        syncPreviewGps(shouldRun = TrackingBus.state.status == RecordStatus.IDLE)
        refreshDrawerData()
        updateMountScreenFlag()
    }

    override fun onPause() {
        isResumedState = false
        stopNfcReaderMode()
        nfcWriteDialog?.dismiss()
        nfcWriteDialog = null
        syncPreviewGps(shouldRun = false)
        TrackingBus.removeListener(stateListener)
        TrackingBus.removeTripFinishedListener(tripFinishedListener)
        syncMapLifecycle(shouldRun = false)
        super.onPause()
    }

    private fun bindViews() {
        drawerLayout = findViewById(R.id.drawerLayout)
        topBar = findViewById(R.id.topBar)
        topDivider = findViewById(R.id.topDivider)
        tvMountBanner = findViewById(R.id.tvMountBanner)
        tvGpsStatus = findViewById(R.id.tvGpsStatus)
        btnModeActive = findViewById(R.id.btnModeActive)
        btnModeBackground = findViewById(R.id.btnModeBackground)
        btnToggleMap = findViewById(R.id.btnToggleMap)
        btnMountMode = findViewById(R.id.btnMountMode)
        mapContainer = findViewById(R.id.mapContainer)
        liveMapView = findViewById(R.id.liveMapView)
        btnRecenterMap = findViewById(R.id.btnRecenterMap)
        speedZone = findViewById(R.id.speedZone)
        telemetryDivider = findViewById(R.id.telemetryDivider)
        telemetryStrip = findViewById(R.id.telemetryStrip)
        tvRecordStatus = findViewById(R.id.tvRecordStatus)
        speedLedView = findViewById(R.id.speedLedView)
        tvDistance = findViewById(R.id.tvDistance)
        tvDuration = findViewById(R.id.tvDuration)
        tvAvgSpeed = findViewById(R.id.tvAvgSpeed)
        tvMaxSpeed = findViewById(R.id.tvMaxSpeed)
        btnSecondaryAction = findViewById(R.id.btnSecondaryAction)
        btnPrimaryAction = findViewById(R.id.btnPrimaryAction)

        btnOpenSpicy = findViewById(R.id.btnOpenSpicy)
        tvSpicySavedCount = findViewById(R.id.tvSpicySavedCount)
        btnDrawerModeActive = findViewById(R.id.btnDrawerModeActive)
        btnDrawerModeBackground = findViewById(R.id.btnDrawerModeBackground)
        tvUsageModeDesc = findViewById(R.id.tvUsageModeDesc)
        btnMapDark = findViewById(R.id.btnMapDark)
        btnMapLight = findViewById(R.id.btnMapLight)
        btnMapTopo = findViewById(R.id.btnMapTopo)
        tvCalibrationSummary = findViewById(R.id.tvCalibrationSummary)
        btnOpenCalibration = findViewById(R.id.btnOpenCalibration)
        btnSmoothFast = findViewById(R.id.btnSmoothFast)
        btnSmoothBalanced = findViewById(R.id.btnSmoothBalanced)
        btnSmoothSmooth = findViewById(R.id.btnSmoothSmooth)

        rvRecentTrips = findViewById(R.id.rvRecentTrips)
        rvFlightReports = findViewById(R.id.rvFlightReports)
        tvEmptyRecent = findViewById(R.id.tvEmptyRecent)
        tvEmptySaved = findViewById(R.id.tvEmptySaved)
        tvFlightStorage = findViewById(R.id.tvFlightStorage)
        btnLangTr = findViewById(R.id.btnLangTr)
        btnLangEn = findViewById(R.id.btnLangEn)
        btnSeg5 = findViewById(R.id.btnSeg5)
        btnSeg2km = findViewById(R.id.btnSeg2km)
        btnSeg1km = findViewById(R.id.btnSeg1km)
        swAutoPause = findViewById(R.id.swAutoPause)
        swKeepScreenOn = findViewById(R.id.swKeepScreenOn)
        swNfcMode = findViewById(R.id.swNfcMode)
        swNfcAutoSave = findViewById(R.id.swNfcAutoSave)
        btnWriteNfcCard = findViewById(R.id.btnWriteNfcCard)
        tvCacheUsage = findViewById(R.id.tvCacheUsage)
        tvDrawerVersion = findViewById(R.id.tvDrawerVersion)
        tvBatteryStatus = findViewById(R.id.tvBatteryStatus)
        btnFixBattery = findViewById(R.id.btnFixBattery)
        tvUpdateCurrentVersion = findViewById(R.id.tvUpdateCurrentVersion)
        btnCheckUpdate = findViewById(R.id.btnCheckUpdate)
        btnOpenDrive = findViewById(R.id.btnOpenDrive)
    }

    private fun setupMap() {
        liveMapView.setMultiTouchControls(true)
        liveMapView.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        liveMapView.setBackgroundColor(ContextCompat.getColor(this, R.color.oled_void))
        liveMapView.controller.setZoom(16.0)

        if (hasLocationPermission()) {
            ensureMyLocationOverlay()
        }
    }

    private fun ensureMyLocationOverlay() {
        if (myLocationOverlay != null) return
        val provider = GpsMyLocationProvider(this)
        val overlay = MyLocationNewOverlay(provider, liveMapView).apply {
            enableMyLocation()
            enableFollowLocation()
        }
        liveMapView.overlays.add(overlay)
        myLocationOverlay = overlay
    }

    private fun setupDrawer() {
        recentAdapter = TripListAdapter { trip -> openTripDetail(trip.id) }
        savedAdapter = TripListAdapter { trip -> openTripDetail(trip.id) }

        rvRecentTrips.layoutManager = LinearLayoutManager(this)
        rvRecentTrips.adapter = recentAdapter
        rvFlightReports.layoutManager = LinearLayoutManager(this)
        rvFlightReports.adapter = savedAdapter

        findViewById<ImageButton>(R.id.btnMenu).setOnClickListener {
            refreshDrawerData()
            drawerLayout.openDrawer(GravityCompat.START)
        }

        btnOpenSpicy.setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(Intent(this, SpicyActivity::class.java))
        }

        btnDrawerModeActive.setOnClickListener {
            applyUsageMode(UsageMode.ACTIVE)
            drawerLayout.closeDrawer(GravityCompat.START)
        }
        btnDrawerModeBackground.setOnClickListener {
            applyUsageMode(UsageMode.BACKGROUND)
            drawerLayout.closeDrawer(GravityCompat.START)
        }

        btnMapDark.setOnClickListener { applyMapStyle(MapStyle.OSM_DARK) }
        btnMapLight.setOnClickListener { applyMapStyle(MapStyle.OSM_LIGHT) }
        btnMapTopo.setOnClickListener { applyMapStyle(MapStyle.OPEN_TOPO) }

        btnOpenCalibration.setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            showCalibrationDialog()
        }

        btnSmoothFast.setOnClickListener { setSmoothingProfile(SmoothingProfile.FAST) }
        btnSmoothBalanced.setOnClickListener { setSmoothingProfile(SmoothingProfile.BALANCED) }
        btnSmoothSmooth.setOnClickListener { setSmoothingProfile(SmoothingProfile.SMOOTH) }

        btnLangTr.setOnClickListener { switchLanguage("tr") }
        btnLangEn.setOnClickListener { switchLanguage("en") }

        btnSeg5.setOnClickListener { setSegmentMode(SegmentMode.FIVE_ZONES) }
        btnSeg2km.setOnClickListener { setSegmentMode(SegmentMode.FIXED_2KM) }
        btnSeg1km.setOnClickListener { setSegmentMode(SegmentMode.FIXED_1KM) }

        swAutoPause.isChecked = prefs.autoPauseEnabled
        swAutoPause.setOnCheckedChangeListener { _, isChecked ->
            prefs.autoPauseEnabled = isChecked
            if (TrackingBus.state.status != RecordStatus.IDLE) {
                TrackingService.sendAction(this, TrackingService.ACTION_REFRESH_SETTINGS)
            }
        }

        swKeepScreenOn.isChecked = prefs.keepScreenOnMount
        swKeepScreenOn.setOnCheckedChangeListener { _, isChecked ->
            prefs.keepScreenOnMount = isChecked
            updateMountScreenFlag()
        }

        swNfcMode.isChecked = prefs.nfcModeEnabled
        swNfcAutoSave.isChecked = prefs.nfcAutoSaveEnabled
        syncNfcControlsUi()
        swNfcMode.setOnCheckedChangeListener { _, isChecked ->
            prefs.nfcModeEnabled = isChecked
            syncNfcControlsUi()
        }
        swNfcAutoSave.setOnCheckedChangeListener { _, isChecked ->
            prefs.nfcAutoSaveEnabled = isChecked
        }
        btnWriteNfcCard.setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            showNfcWriteDialog()
        }

        findViewById<Button>(R.id.btnClearCache).setOnClickListener {
            MapTileConfig.clearCache(this)
            refreshCacheUsage()
            Toast.makeText(this, R.string.cache_cleared, Toast.LENGTH_SHORT).show()
        }

        tvDrawerVersion.text = getString(R.string.version_badge, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
        tvUpdateCurrentVersion.text = getString(
            R.string.current_version_label,
            BuildConfig.VERSION_NAME,
            BuildConfig.VERSION_CODE
        )
        btnFixBattery.setOnClickListener {
            startActivity(BatteryOptimizationHelper.createRequestIgnoreIntent(this))
        }
        btnOpenDrive.setOnClickListener {
            openDriveFolder()
        }
        btnCheckUpdate.setOnClickListener {
            startDriveUpdateCheck()
        }

        updateSettingButtonsVisuals()
    }

    private fun setupActions() {
        btnModeActive.setOnClickListener { applyUsageMode(UsageMode.ACTIVE) }
        btnModeBackground.setOnClickListener { applyUsageMode(UsageMode.BACKGROUND) }

        btnRecenterMap.setOnClickListener {
            myLocationOverlay?.enableFollowLocation()
            val st = TrackingBus.state
            val target = when {
                st.lastLat != null && st.lastLon != null -> GeoPoint(st.lastLat, st.lastLon)
                myLocationOverlay?.myLocation != null -> myLocationOverlay?.myLocation
                else -> lastPreviewGeoPoint
            }
            if (target != null) {
                liveMapView.controller.animateTo(target)
            }
        }

        btnToggleMap.setOnClickListener {
            prefs.showLiveMap = !prefs.showLiveMap
            applyMapVisibility()
        }

        btnMountMode.setOnClickListener {
            if (!hasLocationPermission()) {
                pendingStartAfterPermission = false
                permissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
            toggleMountMode(true)
        }

        tvMountBanner.setOnClickListener {
            toggleMountMode(false)
        }

        btnPrimaryAction.setOnClickListener {
            val st = TrackingBus.state
            when (st.status) {
                RecordStatus.IDLE -> requestPermsAndStart()
                RecordStatus.RECORDING, RecordStatus.PAUSED -> confirmStopTrip()
            }
        }

        btnSecondaryAction.setOnClickListener {
            val st = TrackingBus.state
            when (st.status) {
                RecordStatus.IDLE -> openLastTrip()
                RecordStatus.RECORDING, RecordStatus.PAUSED -> {
                    TrackingService.sendAction(this, TrackingService.ACTION_TOGGLE_PAUSE)
                }
            }
        }
    }

    private fun applyUsageMode(mode: UsageMode) {
        prefs.usageMode = mode
        val isBg = mode == UsageMode.BACKGROUND

        if (isBg) {
            isMountMode = false
            topBar.visibility = View.VISIBLE
            topDivider.visibility = View.VISIBLE
            tvMountBanner.visibility = View.GONE
            speedLedView.isMountActive = false
            drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED)

            speedZone.visibility = View.GONE
            telemetryDivider.visibility = View.GONE
            telemetryStrip.visibility = View.GONE

            val lp = mapContainer.layoutParams as LinearLayout.LayoutParams
            lp.weight = 1f
            mapContainer.layoutParams = lp
            mapContainer.visibility = View.VISIBLE
            syncMapLifecycle(shouldRun = isResumedState)
        } else {
            speedZone.visibility = View.VISIBLE
            telemetryDivider.visibility = View.VISIBLE
            telemetryStrip.visibility = View.VISIBLE

            val lp = mapContainer.layoutParams as LinearLayout.LayoutParams
            lp.weight = 1.05f
            mapContainer.layoutParams = lp
            applyMapVisibility()
        }

        mapContainer.requestLayout()
        updateMountScreenFlag()
        updateSettingButtonsVisuals()

        if (TrackingBus.state.status != RecordStatus.IDLE) {
            TrackingService.sendAction(this, TrackingService.ACTION_REFRESH_SETTINGS)
        }
    }

    private fun applyMapStyle(style: MapStyle) {
        prefs.mapStyle = style
        MapTileConfig.applyStyle(liveMapView, style)
        lastPlottedCount = -1
        if (TrackingBus.state.status != RecordStatus.IDLE) {
            renderLiveTrackOverlays(TrackingBus.snapshotRoutePoints())
        }
        liveMapView.invalidate()
        updateSettingButtonsVisuals()
    }

    private fun setSmoothingProfile(profile: SmoothingProfile) {
        prefs.smoothingProfile = profile
        syncPreviewFilterConfig()
        updateSettingButtonsVisuals()
        if (TrackingBus.state.status != RecordStatus.IDLE) {
            TrackingService.sendAction(this, TrackingService.ACTION_REFRESH_SETTINGS)
        }
    }

    private fun toggleMountMode(enable: Boolean) {
        if (enable && prefs.usageMode == UsageMode.BACKGROUND) {
            applyUsageMode(UsageMode.ACTIVE)
        }
        isMountMode = enable
        topBar.visibility = if (enable) View.GONE else View.VISIBLE
        topDivider.visibility = if (enable) View.GONE else View.VISIBLE
        tvMountBanner.visibility = if (enable) View.VISIBLE else View.GONE
        speedLedView.isMountActive = enable

        if (enable) {
            drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED)
            mapContainer.visibility = View.GONE
            syncMapLifecycle(shouldRun = false)
        } else {
            drawerLayout.setDrawerLockMode(DrawerLayout.LOCK_MODE_UNLOCKED)
            applyMapVisibility()
        }
        updateMountScreenFlag()
    }

    private fun updateMountScreenFlag() {
        val keep = prefs.usageMode == UsageMode.ACTIVE && isMountMode && prefs.keepScreenOnMount
        if (keep) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun shouldShowMap(): Boolean =
        prefs.usageMode == UsageMode.BACKGROUND || (prefs.showLiveMap && !isMountMode)

    private fun applyMapVisibility() {
        if (prefs.usageMode == UsageMode.BACKGROUND) {
            mapContainer.visibility = View.VISIBLE
            btnToggleMap.isSelected = true
            syncMapLifecycle(shouldRun = isResumedState)
            return
        }
        val visible = prefs.showLiveMap && !isMountMode
        mapContainer.visibility = if (visible) View.VISIBLE else View.GONE
        btnToggleMap.isSelected = prefs.showLiveMap
        syncMapLifecycle(shouldRun = visible && isResumedState)
    }

    private fun syncMapLifecycle(shouldRun: Boolean) {
        if (shouldRun && !mapResumed) {
            liveMapView.onResume()
            myLocationOverlay?.enableMyLocation()
            mapResumed = true
        } else if (!shouldRun && mapResumed) {
            myLocationOverlay?.disableMyLocation()
            liveMapView.onPause()
            mapResumed = false
        }
    }

    private fun syncPreviewFilterConfig() {
        previewSpeedFilter.calibrationFactor = prefs.calibrationFactor
        previewSpeedFilter.deadzoneKmh = prefs.deadzoneKmh
        previewSpeedFilter.smoothingProfile = prefs.smoothingProfile
    }

    private fun syncPreviewGps(shouldRun: Boolean) {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        if (shouldRun && !previewGpsActive && hasLocationPermission()) {
            runCatching {
                if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    previewMonotonicOffsetMs = System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() / 1_000_000L)
                    previewSpeedFilter.reset()
                    syncPreviewFilterConfig()
                    lm.requestLocationUpdates(
                        LocationManager.GPS_PROVIDER,
                        500L,
                        0f,
                        previewLocationListener,
                        Looper.getMainLooper()
                    )
                    previewGpsActive = true
                    mainHandler.removeCallbacks(previewStaleRunnable)
                    mainHandler.postDelayed(previewStaleRunnable, 1000L)
                }
            }
        } else if (!shouldRun && previewGpsActive) {
            mainHandler.removeCallbacks(previewStaleRunnable)
            runCatching { lm.removeUpdates(previewLocationListener) }
            previewGpsActive = false
        }
    }

    private fun renderTrackingState(st: TrackingState) {
        syncPreviewGps(shouldRun = isResumedState && st.status == RecordStatus.IDLE && !isFinishing)
        if (st.status != RecordStatus.IDLE) {
            speedLedView.speedKmh = st.liveSpeedKmh
        }
        speedLedView.isPaused = st.status == RecordStatus.PAUSED

        tvDistance.text = TrackingService.formatDistance(st.distanceM)
        tvDuration.text = TrackingService.formatDuration(st.elapsedMs)
        tvAvgSpeed.text = String.format(Locale.US, "%.1f km/h", st.avgSpeedKmh)
        tvMaxSpeed.text = String.format(Locale.US, "%.1f km/h", st.maxSpeedKmh)

        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        val gpsOn = lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
        when {
            !gpsOn -> {
                tvGpsStatus.text = getString(R.string.gps_disabled)
                tvGpsStatus.setTextColor(ContextCompat.getColor(this, R.color.critical_red))
            }
            st.accuracyM != null -> {
                val accInt = st.accuracyM.toInt()
                val (labelRes, colorRes) = when (st.signalSource) {
                    SignalSource.FUSED -> R.string.gps_locked_fused to
                        if (st.accuracyM <= 25f) R.color.nominal_green else R.color.accent_gold
                    SignalSource.NETWORK -> R.string.gps_locked_net to R.color.accent_gold
                    SignalSource.GPS, SignalSource.NONE -> R.string.gps_locked to
                        if (st.accuracyM <= 25f) R.color.nominal_green else R.color.accent_gold
                }
                tvGpsStatus.text = getString(labelRes, accInt)
                tvGpsStatus.setTextColor(ContextCompat.getColor(this, colorRes))
            }
            else -> {
                tvGpsStatus.text = getString(R.string.gps_searching)
                tvGpsStatus.setTextColor(ContextCompat.getColor(this, R.color.ink_secondary))
            }
        }

        when (st.status) {
            RecordStatus.IDLE -> {
                tvRecordStatus.text = getString(R.string.status_ready)
                tvRecordStatus.setTextColor(ContextCompat.getColor(this, R.color.ink_secondary))
                btnPrimaryAction.text = getString(R.string.btn_start)
                btnPrimaryAction.setBackgroundResource(R.drawable.bg_s13_btn_gold)
                btnPrimaryAction.setTextColor(ContextCompat.getColor(this, R.color.oled_void))
                btnSecondaryAction.text = getString(R.string.btn_last_trip)
            }
            RecordStatus.RECORDING -> {
                tvRecordStatus.text = getString(R.string.status_recording)
                tvRecordStatus.setTextColor(ContextCompat.getColor(this, R.color.critical_red))
                btnPrimaryAction.text = getString(R.string.btn_stop)
                btnPrimaryAction.setBackgroundResource(R.drawable.bg_s13_btn_red)
                btnPrimaryAction.setTextColor(Color.WHITE)
                btnSecondaryAction.text = getString(R.string.btn_pause)
            }
            RecordStatus.PAUSED -> {
                tvRecordStatus.text = getString(R.string.status_paused)
                tvRecordStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_gold))
                btnPrimaryAction.text = getString(R.string.btn_stop)
                btnPrimaryAction.setBackgroundResource(R.drawable.bg_s13_btn_red)
                btnPrimaryAction.setTextColor(Color.WHITE)
                btnSecondaryAction.text = getString(R.string.btn_resume)
            }
        }

        if (mapResumed && st.status != RecordStatus.IDLE) {
            val pts = TrackingBus.snapshotRoutePoints()
            if (pts.size != lastPlottedCount) {
                lastPlottedCount = pts.size
                renderLiveTrackOverlays(pts)
                pts.lastOrNull()?.let { last ->
                    liveMapView.controller.animateTo(GeoPoint(last.lat, last.lon))
                }
                liveMapView.invalidate()
            }
        }
    }

    private fun clearLiveTrackOverlays() {
        liveTrackOverlays.forEach { liveMapView.overlays.remove(it) }
        liveTrackOverlays.clear()
    }

    private fun renderLiveTrackOverlays(pts: List<TrackPoint>) {
        clearLiveTrackOverlays()
        if (pts.size < 2) return

        val solidColor = MapTileConfig.routeLineColor(this, prefs.mapStyle)
        val density = resources.displayMetrics.density
        val solidWidth = 4f * density
        val gapColor = Color.argb(175, 212, 175, 55)
        val gapEffect = DashPathEffect(floatArrayOf(18f * density / 2f, 14f * density / 2f), 0f)

        val newLines = ArrayList<Polyline>()
        val currentSolid = ArrayList<GeoPoint>()
        currentSolid.add(GeoPoint(pts[0].lat, pts[0].lon))

        for (i in 0 until pts.size - 1) {
            val a = pts[i]
            val b = pts[i + 1]
            val gpB = GeoPoint(b.lat, b.lon)
            if (RouteGapResolver.isGapStep(a, b)) {
                if (currentSolid.size >= 2) {
                    newLines.add(
                        Polyline().apply {
                            setPoints(currentSolid.toList())
                            outlinePaint.color = solidColor
                            outlinePaint.strokeWidth = solidWidth
                        }
                    )
                }
                newLines.add(
                    Polyline().apply {
                        setPoints(listOf(GeoPoint(a.lat, a.lon), gpB))
                        outlinePaint.color = gapColor
                        outlinePaint.strokeWidth = 3f * density
                        outlinePaint.pathEffect = gapEffect
                    }
                )
                currentSolid.clear()
                currentSolid.add(gpB)
            } else {
                currentSolid.add(gpB)
            }
        }
        if (currentSolid.size >= 2) {
            newLines.add(
                Polyline().apply {
                    setPoints(currentSolid.toList())
                    outlinePaint.color = solidColor
                    outlinePaint.strokeWidth = solidWidth
                }
            )
        }

        val insertIdx = if (myLocationOverlay != null && liveMapView.overlays.contains(myLocationOverlay)) {
            liveMapView.overlays.indexOf(myLocationOverlay)
        } else {
            liveMapView.overlays.size
        }
        liveTrackOverlays.addAll(newLines)
        liveMapView.overlays.addAll(insertIdx, newLines)
    }

    private fun refreshDrawerData() {
        val recent = repo.getRecentTrips()
        recentAdapter.submit(recent)
        tvEmptyRecent.visibility = if (recent.isEmpty()) View.VISIBLE else View.GONE

        val saved = repo.getFlightReports()
        savedAdapter.submit(saved)
        tvEmptySaved.visibility = if (saved.isEmpty()) View.VISIBLE else View.GONE

        val kb = (repo.getFlightReportsStorageBytes() / 1024L).toInt()
        tvFlightStorage.text = getString(R.string.storage_kb, kb)
        tvSpicySavedCount.text = runCatching { spicyRepo.getRouteCount().toString() }.getOrDefault("0")
        refreshCacheUsage()
        refreshBatteryStatus()
        updateSettingButtonsVisuals()
    }

    private fun refreshBatteryStatus() {
        val unrestricted = BatteryOptimizationHelper.isIgnoringBatteryOptimizations(this)
        if (unrestricted) {
            tvBatteryStatus.text = getString(R.string.battery_unrestricted)
            tvBatteryStatus.setTextColor(ContextCompat.getColor(this, R.color.nominal_green))
            btnFixBattery.visibility = View.GONE
        } else {
            tvBatteryStatus.text = getString(R.string.battery_restricted)
            tvBatteryStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_gold))
            btnFixBattery.visibility = View.VISIBLE
        }
    }

    private fun refreshCacheUsage() {
        val mb = MapTileConfig.getCacheSizeBytes(this) / (1024.0 * 1024.0)
        tvCacheUsage.text = getString(R.string.cache_usage, mb)
    }

    private fun switchLanguage(tag: String) {
        if (prefs.languageTag == tag) return
        prefs.languageTag = tag
        LocaleHelper.applyLocale(tag)
        if (TrackingBus.state.status != RecordStatus.IDLE) {
            TrackingService.sendAction(this, TrackingService.ACTION_REFRESH_LOCALE)
        }
        updateSettingButtonsVisuals()
    }

    private fun setSegmentMode(mode: SegmentMode) {
        prefs.segmentMode = mode
        updateSettingButtonsVisuals()
    }

    private fun updateSettingButtonsVisuals() {
        val usageMode = prefs.usageMode
        val isActive = usageMode == UsageMode.ACTIVE
        btnModeActive.isSelected = isActive
        btnModeBackground.isSelected = !isActive
        btnDrawerModeActive.isSelected = isActive
        btnDrawerModeBackground.isSelected = !isActive
        tvUsageModeDesc.text = getString(
            if (isActive) R.string.mode_active_desc else R.string.mode_background_desc
        )

        val mapStyle = prefs.mapStyle
        btnMapDark.isSelected = mapStyle == MapStyle.OSM_DARK
        btnMapLight.isSelected = mapStyle == MapStyle.OSM_LIGHT
        btnMapTopo.isSelected = mapStyle == MapStyle.OPEN_TOPO

        val factor = prefs.calibrationFactor
        val pct = ((factor - 1.0f) * 100f).roundToInt()
        tvCalibrationSummary.text = getString(R.string.calibration_summary, factor, pct, prefs.deadzoneKmh)

        val smooth = prefs.smoothingProfile
        btnSmoothFast.isSelected = smooth == SmoothingProfile.FAST
        btnSmoothBalanced.isSelected = smooth == SmoothingProfile.BALANCED
        btnSmoothSmooth.isSelected = smooth == SmoothingProfile.SMOOTH

        val lang = prefs.languageTag
        btnLangTr.isSelected = lang == "tr"
        btnLangEn.isSelected = lang == "en"

        val mode = prefs.segmentMode
        btnSeg5.isSelected = mode == SegmentMode.FIVE_ZONES
        btnSeg2km.isSelected = mode == SegmentMode.FIXED_2KM
        btnSeg1km.isSelected = mode == SegmentMode.FIXED_1KM

        syncNfcControlsUi()
    }

    private fun syncNfcControlsUi() {
        val enabled = prefs.nfcModeEnabled
        swNfcMode.isChecked = enabled
        swNfcAutoSave.isChecked = prefs.nfcAutoSaveEnabled
        swNfcAutoSave.isEnabled = enabled
        swNfcAutoSave.alpha = if (enabled) 1f else 0.45f
    }

    private fun showNfcWriteDialog() {
        val adapter = nfcAdapter
        if (adapter == null) {
            Toast.makeText(this, R.string.nfc_not_supported, Toast.LENGTH_SHORT).show()
            return
        }
        if (!adapter.isEnabled) {
            AlertDialog.Builder(this)
                .setTitle(R.string.nfc_disabled_title)
                .setMessage(R.string.nfc_disabled_msg)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.nfc_open_settings) { _, _ ->
                    runCatching { startActivity(Intent(Settings.ACTION_NFC_SETTINGS)) }
                }
                .show()
            return
        }

        val view = LayoutInflater.from(this).inflate(R.layout.dialog_nfc_write, null)
        val tvStatus = view.findViewById<TextView>(R.id.tvNfcWriteStatus)

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.nfc_write_dialog_title)
            .setView(view)
            .setPositiveButton(R.string.nfc_write_close, null)
            .create()

        dialog.setOnDismissListener {
            stopNfcReaderMode()
            nfcWriteDialog = null
        }
        nfcWriteDialog = dialog
        dialog.show()

        isNfcReaderActive = true
        val flags = NfcAdapter.FLAG_READER_NFC_A or
            NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or
            NfcAdapter.FLAG_READER_NFC_V
        adapter.enableReaderMode(this, { tag ->
            if (isNfcWriteBusy) return@enableReaderMode
            isNfcWriteBusy = true
            runOnUiThread {
                tvStatus.setTextColor(ContextCompat.getColor(this, R.color.accent_gold))
                tvStatus.setText(R.string.nfc_write_in_progress)
            }
            Thread {
                val result = NfcCardWriter.writeToggleTag(tag, packageName)
                runOnUiThread {
                    isNfcWriteBusy = false
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    when (result) {
                        is NfcCardWriter.WriteResult.Success -> {
                            prefs.lastNfcTriggerMs = System.currentTimeMillis()
                            prefs.nfcModeEnabled = true
                            syncNfcControlsUi()
                            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.nominal_green))
                            tvStatus.setText(R.string.nfc_write_success)
                        }
                        is NfcCardWriter.WriteResult.ReadOnly -> {
                            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.critical_red))
                            tvStatus.setText(R.string.nfc_write_read_only)
                        }
                        is NfcCardWriter.WriteResult.TooSmall -> {
                            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.critical_red))
                            tvStatus.text = getString(
                                R.string.nfc_write_too_small,
                                result.maxBytes,
                                result.neededBytes
                            )
                        }
                        is NfcCardWriter.WriteResult.Unsupported -> {
                            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.critical_red))
                            tvStatus.setText(R.string.nfc_write_unsupported)
                        }
                        is NfcCardWriter.WriteResult.Failed -> {
                            tvStatus.setTextColor(ContextCompat.getColor(this, R.color.critical_red))
                            tvStatus.text = getString(R.string.nfc_write_failed, result.message)
                        }
                    }
                }
            }.start()
        }, flags, null)
    }

    private fun stopNfcReaderMode() {
        if (!isNfcReaderActive) return
        isNfcReaderActive = false
        isNfcWriteBusy = false
        runCatching { nfcAdapter?.disableReaderMode(this) }
    }

    private fun showCalibrationDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_calibration, null)
        val tvCalibStatus = view.findViewById<TextView>(R.id.tvCalibStatus)
        val btnStartStationary = view.findViewById<Button>(R.id.btnCalibStartStationary)
        val btnFactorMinus = view.findViewById<Button>(R.id.btnCalibFactorMinus)
        val tvFactorVal = view.findViewById<TextView>(R.id.tvCalibFactorVal)
        val btnFactorZero = view.findViewById<Button>(R.id.btnCalibFactorZero)
        val btnFactorPlus = view.findViewById<Button>(R.id.btnCalibFactorPlus)
        val btnDz08 = view.findViewById<Button>(R.id.btnDeadzone08)
        val btnDz12 = view.findViewById<Button>(R.id.btnDeadzone12)
        val btnDz20 = view.findViewById<Button>(R.id.btnDeadzone20)

        fun renderDialogValues() {
            val f = prefs.calibrationFactor
            val pct = ((f - 1.0f) * 100f).roundToInt()
            tvFactorVal.text = getString(R.string.calib_factor_value, f, pct)
            val dz = prefs.deadzoneKmh
            btnDz08.isSelected = abs(dz - 0.8f) <= 0.15f
            btnDz12.isSelected = abs(dz - 1.2f) <= 0.25f
            btnDz20.isSelected = abs(dz - 2.0f) <= 0.35f
        }

        fun applyCalibrationChanges() {
            syncPreviewFilterConfig()
            updateSettingButtonsVisuals()
            if (TrackingBus.state.status != RecordStatus.IDLE) {
                TrackingService.sendAction(this, TrackingService.ACTION_REFRESH_SETTINGS)
            }
        }

        renderDialogValues()

        btnFactorMinus.setOnClickListener {
            val next = (((prefs.calibrationFactor * 100f).roundToInt() - 1) / 100f).coerceIn(0.85f, 1.15f)
            prefs.calibrationFactor = next
            renderDialogValues()
            applyCalibrationChanges()
        }
        btnFactorZero.setOnClickListener {
            prefs.calibrationFactor = 1.0f
            renderDialogValues()
            applyCalibrationChanges()
        }
        btnFactorPlus.setOnClickListener {
            val next = (((prefs.calibrationFactor * 100f).roundToInt() + 1) / 100f).coerceIn(0.85f, 1.15f)
            prefs.calibrationFactor = next
            renderDialogValues()
            applyCalibrationChanges()
        }

        btnDz08.setOnClickListener {
            prefs.deadzoneKmh = 0.8f
            renderDialogValues()
            applyCalibrationChanges()
        }
        btnDz12.setOnClickListener {
            prefs.deadzoneKmh = 1.2f
            renderDialogValues()
            applyCalibrationChanges()
        }
        btnDz20.setOnClickListener {
            prefs.deadzoneKmh = 2.0f
            renderDialogValues()
            applyCalibrationChanges()
        }

        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        val calibHandler = Handler(Looper.getMainLooper())
        var calibRunning = false
        var calibCount = 0
        var calibMaxDriftKmh = 0f
        var calibLastAccM = 0
        var calibPrevLoc: Location? = null
        var secondsLeft = 5

        val calibListener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                if (!calibRunning) return
                calibCount++
                calibLastAccM = if (location.hasAccuracy()) location.accuracy.toInt() else 99
                var sampleKmh = if (location.hasSpeed()) location.speed * 3.6f else 0f
                val prev = calibPrevLoc
                if (prev != null) {
                    val dtSec = (location.time - prev.time).coerceAtLeast(100L) / 1000.0
                    val distM = SpeedFilter.haversineMeters(prev.latitude, prev.longitude, location.latitude, location.longitude)
                    val spatialKmh = ((distM / dtSec) * 3.6).toFloat()
                    sampleKmh = max(sampleKmh, spatialKmh)
                }
                calibPrevLoc = location
                if (sampleKmh < 12f) {
                    calibMaxDriftKmh = max(calibMaxDriftKmh, sampleKmh)
                }
                tvCalibStatus.text = getString(
                    R.string.calib_stationary_running,
                    secondsLeft,
                    calibCount,
                    calibLastAccM,
                    calibMaxDriftKmh
                )
            }

            @Deprecated("Deprecated in Android")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }

        fun stopStationarySampling() {
            calibRunning = false
            calibHandler.removeCallbacksAndMessages(null)
            runCatching { lm.removeUpdates(calibListener) }
            btnStartStationary.isEnabled = true
        }

        val countdownRunnable = object : Runnable {
            override fun run() {
                if (!calibRunning) return
                if (secondsLeft > 1) {
                    secondsLeft--
                    tvCalibStatus.text = getString(
                        R.string.calib_stationary_running,
                        secondsLeft,
                        calibCount,
                        calibLastAccM,
                        calibMaxDriftKmh
                    )
                    calibHandler.postDelayed(this, 1000L)
                } else {
                    stopStationarySampling()
                    if (calibCount >= 2) {
                        val optimalDeadzone = (calibMaxDriftKmh * 1.25f).coerceIn(0.8f, 3.5f)
                        val rounded = (optimalDeadzone * 10f).roundToInt() / 10f
                        prefs.deadzoneKmh = rounded
                        renderDialogValues()
                        applyCalibrationChanges()
                        tvCalibStatus.text = getString(R.string.calib_stationary_done, rounded, calibMaxDriftKmh)
                    } else {
                        tvCalibStatus.text = getString(R.string.calib_stationary_no_fix)
                    }
                }
            }
        }

        btnStartStationary.setOnClickListener {
            if (calibRunning) return@setOnClickListener
            if (!hasLocationPermission()) {
                Toast.makeText(this, R.string.perm_location_needed, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                Toast.makeText(this, R.string.perm_gps_disabled_hint, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            calibCount = 0
            calibMaxDriftKmh = 0f
            calibLastAccM = 0
            calibPrevLoc = null
            secondsLeft = 5
            calibRunning = true
            btnStartStationary.isEnabled = false
            tvCalibStatus.text = getString(R.string.calib_stationary_running, secondsLeft, 0, 0, 0f)
            runCatching {
                lm.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    500L,
                    0f,
                    calibListener,
                    Looper.getMainLooper()
                )
            }
            calibHandler.postDelayed(countdownRunnable, 1000L)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.calib_title)
            .setView(view)
            .setNeutralButton(R.string.calib_btn_reset, null)
            .setPositiveButton(R.string.calib_btn_ok, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                prefs.calibrationFactor = 1.0f
                prefs.deadzoneKmh = 1.2f
                prefs.smoothingProfile = SmoothingProfile.BALANCED
                renderDialogValues()
                applyCalibrationChanges()
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                dialog.dismiss()
            }
        }

        dialog.setOnDismissListener {
            stopStationarySampling()
        }

        dialog.show()
    }

    private fun requestPermsAndStart() {
        val needed = ArrayList<String>()
        if (!hasLocationPermission()) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            pendingStartAfterPermission = true
            permissionLauncher.launch(needed.toTypedArray())
        } else {
            startTrackingIfGpsReady()
        }
    }

    private fun startTrackingIfGpsReady() {
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            Toast.makeText(this, R.string.perm_gps_disabled_hint, Toast.LENGTH_LONG).show()
        }
        TrackingService.sendAction(this, TrackingService.ACTION_START)

        if (!BatteryOptimizationHelper.isIgnoringBatteryOptimizations(this) && !prefs.batteryOptPromptDismissed) {
            AlertDialog.Builder(this)
                .setTitle(R.string.battery_prompt_title)
                .setMessage(R.string.battery_prompt_msg)
                .setNegativeButton(R.string.battery_prompt_later) { _, _ ->
                    prefs.batteryOptPromptDismissed = true
                }
                .setPositiveButton(R.string.battery_prompt_allow) { _, _ ->
                    startActivity(BatteryOptimizationHelper.createRequestIgnoreIntent(this))
                }
                .show()
        }
    }

    private fun openDriveFolder() {
        drawerLayout.closeDrawer(GravityCompat.START)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(AppUpdater.DRIVE_FOLDER_URL))
        if (intent.resolveActivity(packageManager) != null) {
            startActivity(intent)
        } else {
            Toast.makeText(this, R.string.update_no_drive_app, Toast.LENGTH_SHORT).show()
        }
    }

    private fun startDriveUpdateCheck() {
        if (isUpdateBusy) return
        isUpdateBusy = true
        drawerLayout.closeDrawer(GravityCompat.START)

        val statusTv = TextView(this).apply {
            text = getString(R.string.update_checking)
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink_primary))
            textSize = 14f
            val pad = (20 * resources.displayMetrics.density).roundToInt()
            setPadding(pad, pad, pad, pad)
        }
        val progressDialog = AlertDialog.Builder(this)
            .setTitle(R.string.section_app_updates)
            .setView(statusTv)
            .setCancelable(false)
            .create()
        progressDialog.show()

        Thread {
            val release = runCatching { AppUpdater.checkLatestRelease() }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (release == null) {
                    // Manifest unavailable: fall back directly to Drive APK download
                    downloadAndInstallApk(AppUpdater.APK_FALLBACK_URL, statusTv, progressDialog)
                } else if (AppUpdater.isUpdateAvailable(release.versionCode, BuildConfig.VERSION_CODE)) {
                    downloadAndInstallApk(release.apkUrl, statusTv, progressDialog)
                } else {
                    isUpdateBusy = false
                    progressDialog.dismiss()
                    AlertDialog.Builder(this)
                        .setTitle(R.string.update_up_to_date_title)
                        .setMessage(
                            getString(
                                R.string.update_up_to_date_msg,
                                BuildConfig.VERSION_NAME,
                                BuildConfig.VERSION_CODE,
                                release.versionName,
                                release.versionCode
                            )
                        )
                        .setNegativeButton(R.string.calib_btn_ok, null)
                        .setPositiveButton(R.string.update_reinstall) { _, _ ->
                            isUpdateBusy = true
                            val dlTv = TextView(this).apply {
                                text = getString(R.string.update_downloading_indeterminate)
                                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.ink_primary))
                                textSize = 14f
                                val pad = (20 * resources.displayMetrics.density).roundToInt()
                                setPadding(pad, pad, pad, pad)
                            }
                            val dlDlg = AlertDialog.Builder(this)
                                .setTitle(R.string.section_app_updates)
                                .setView(dlTv)
                                .setCancelable(false)
                                .create()
                            dlDlg.show()
                            downloadAndInstallApk(release.apkUrl, dlTv, dlDlg)
                        }
                        .show()
                }
            }
        }.start()
    }

    private fun downloadAndInstallApk(
        apkUrl: String,
        statusTv: TextView,
        progressDialog: AlertDialog
    ) {
        statusTv.text = getString(R.string.update_downloading_indeterminate)
        Thread {
            val destFile = AppUpdater.getUpdateApkFile(this)
            val result = runCatching {
                AppUpdater.downloadApk(this, apkUrl, destFile) { pct ->
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed && progressDialog.isShowing) {
                            statusTv.text = if (pct >= 0) {
                                getString(R.string.update_downloading, pct)
                            } else {
                                getString(R.string.update_downloading_indeterminate)
                            }
                        }
                    }
                }
            }
            runOnUiThread {
                isUpdateBusy = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (progressDialog.isShowing) progressDialog.dismiss()

                result.onSuccess {
                    if (AppUpdater.canRequestPackageInstalls(this)) {
                        AppUpdater.launchApkInstaller(this, destFile)
                    } else {
                        pendingInstallApkFile = destFile
                        Toast.makeText(this, R.string.update_install_perm_msg, Toast.LENGTH_LONG).show()
                        installPermissionLauncher.launch(AppUpdater.createInstallPermissionIntent(this))
                    }
                }.onFailure { err ->
                    val msg = err.message ?: "unknown error"
                    Toast.makeText(
                        this,
                        getString(R.string.update_failed_msg, msg),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    private fun confirmStopTrip() {
        AlertDialog.Builder(this)
            .setTitle(R.string.confirm_stop_title)
            .setMessage(R.string.confirm_stop_msg)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.btn_stop) { _, _ ->
                TrackingService.sendAction(this, TrackingService.ACTION_STOP)
            }
            .show()
    }

    private fun openLastTrip() {
        val latestId = repo.getLatestTripId()
        if (latestId == null) {
            Toast.makeText(this, R.string.no_trips_yet, Toast.LENGTH_SHORT).show()
        } else {
            openTripDetail(latestId)
        }
    }

    private fun openTripDetail(tripId: Long) {
        drawerLayout.closeDrawer(GravityCompat.START)
        startActivity(
            Intent(this, TripDetailActivity::class.java)
                .putExtra(TripDetailActivity.EXTRA_TRIP_ID, tripId)
        )
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
}
