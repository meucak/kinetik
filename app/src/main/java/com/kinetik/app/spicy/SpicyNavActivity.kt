package com.kinetik.app.spicy

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.DashPathEffect
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.kinetik.app.R
import com.kinetik.app.data.AppPrefs
import com.kinetik.app.data.RecordStatus
import com.kinetik.app.data.TrackingState
import com.kinetik.app.tracking.TrackingBus
import com.kinetik.app.tracking.TrackingService
import com.kinetik.app.ui.MapTileConfig
import com.kinetik.app.ui.TripDetailActivity
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.util.Locale
import kotlin.math.roundToInt

class SpicyNavActivity : AppCompatActivity() {

    private lateinit var prefs: AppPrefs
    private lateinit var spicyRepo: SpicyRouteRepository
    private lateinit var voiceAnnouncer: VoiceAnnouncer

    private var plan: SpicyRoutePlan? = null
    private var tracker: SpicyNavTracker? = null
    private var viewMode = SpicyNavViewMode.STANDARD
    private var mapResumed = false
    private var isResumedState = false
    private var waitingForStopFinish = false
    private var lastSnapshot: SpicyNavigator.NavSnapshot? = null

    private lateinit var tvNavMountBanner: TextView
    private lateinit var navTopBar: View
    private lateinit var tvNavTitle: TextView
    private lateinit var btnNavVoice: Button
    private lateinit var btnNavPocket: Button
    private lateinit var btnNavMount: Button
    private lateinit var tvTurnArrow: TextView
    private lateinit var tvTurnDist: TextView
    private lateinit var tvTurnLabel: TextView
    private lateinit var tvOffRouteAlert: TextView
    private lateinit var navMapContainer: View
    private lateinit var navMapView: MapView
    private lateinit var btnNavRecenter: Button
    private lateinit var tvNavElapsed: TextView
    private lateinit var tvNavRemaining: TextView
    private lateinit var tvNavProgress: TextView
    private lateinit var tvNavSpeed: TextView
    private lateinit var btnNavPause: Button
    private lateinit var btnNavStop: Button

    // Pocket overlay
    private lateinit var layoutPocketOverlay: View
    private lateinit var tvPocketArrow: TextView
    private lateinit var tvPocketTurnDist: TextView
    private lateinit var tvPocketMeta: TextView
    private lateinit var btnPocketVoice: Button
    private lateinit var btnPocketExit: Button

    private var myLocationOverlay: MyLocationNewOverlay? = null
    private var ghostLine: Polyline? = null
    private var remainingLine: Polyline? = null
    private var elapsedLine: Polyline? = null

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val fineGranted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true || hasLocationPermission()
        if (fineGranted) {
            ensureMyLocationOverlay()
            startTrackingIfIdle()
        } else {
            Toast.makeText(this, R.string.perm_location_needed, Toast.LENGTH_LONG).show()
        }
    }

    private val stateListener: (TrackingState) -> Unit = { st ->
        onTrackingState(st)
    }

    private val finishedListener: (Long?) -> Unit = { tripId ->
        if (waitingForStopFinish) {
            waitingForStopFinish = false
            if (tripId != null) {
                Toast.makeText(this, R.string.trip_saved_msg, Toast.LENGTH_SHORT).show()
                startActivity(
                    Intent(this, TripDetailActivity::class.java)
                        .putExtra(TripDetailActivity.EXTRA_TRIP_ID, tripId)
                )
            }
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_spicy_nav)

        prefs = AppPrefs(this)
        spicyRepo = SpicyRouteRepository(this)
        voiceAnnouncer = VoiceAnnouncer(this, prefs)

        val routeId = intent.getLongExtra(EXTRA_ROUTE_ID, -1L)
        plan = when {
            routeId > 0L -> spicyRepo.getRouteById(routeId)
            else -> SpicySessionHolder.activePlan
        }
        val activePlan = plan
        if (activePlan == null || activePlan.routePoints.size < 2) {
            Toast.makeText(this, R.string.spicy_nav_no_route, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        tracker = SpicyNavTracker(activePlan.routePoints, activePlan.travelMode)
        if (activePlan.id > 0L) {
            runCatching { spicyRepo.recordRun(activePlan.id) }
        }

        bindViews()
        tvNavTitle.text = activePlan.name
        setupMap(activePlan)
        updateVoiceVisuals()
        applyViewMode(SpicyNavViewMode.STANDARD)

        // Register listeners for entire Activity lifetime so TTS keeps running in Pocket Mode
        TrackingBus.addListener(stateListener)
        TrackingBus.addTripFinishedListener(finishedListener)

        if (hasLocationPermission()) {
            ensureMyLocationOverlay()
            startTrackingIfIdle()
        } else {
            val req = ArrayList<String>().apply {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
                add(Manifest.permission.ACCESS_COARSE_LOCATION)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            permLauncher.launch(req.toTypedArray())
        }
    }

    override fun onResume() {
        super.onResume()
        isResumedState = true
        syncMapLifecycle(viewMode != SpicyNavViewMode.POCKET)
        lastSnapshot?.let { renderSnapshotOnMap(it) }
    }

    override fun onPause() {
        isResumedState = false
        syncMapLifecycle(false)
        super.onPause()
    }

    override fun onDestroy() {
        TrackingBus.removeListener(stateListener)
        TrackingBus.removeTripFinishedListener(finishedListener)
        voiceAnnouncer.shutdown()
        super.onDestroy()
    }

    private fun bindViews() {
        tvNavMountBanner = findViewById(R.id.tvNavMountBanner)
        navTopBar = findViewById(R.id.navTopBar)
        tvNavTitle = findViewById(R.id.tvNavTitle)
        btnNavVoice = findViewById(R.id.btnNavVoice)
        btnNavPocket = findViewById(R.id.btnNavPocket)
        btnNavMount = findViewById(R.id.btnNavMount)
        tvTurnArrow = findViewById(R.id.tvTurnArrow)
        tvTurnDist = findViewById(R.id.tvTurnDist)
        tvTurnLabel = findViewById(R.id.tvTurnLabel)
        tvOffRouteAlert = findViewById(R.id.tvOffRouteAlert)
        navMapContainer = findViewById(R.id.navMapContainer)
        navMapView = findViewById(R.id.navMapView)
        btnNavRecenter = findViewById(R.id.btnNavRecenter)
        tvNavElapsed = findViewById(R.id.tvNavElapsed)
        tvNavRemaining = findViewById(R.id.tvNavRemaining)
        tvNavProgress = findViewById(R.id.tvNavProgress)
        tvNavSpeed = findViewById(R.id.tvNavSpeed)
        btnNavPause = findViewById(R.id.btnNavPause)
        btnNavStop = findViewById(R.id.btnNavStop)

        layoutPocketOverlay = findViewById(R.id.layoutPocketOverlay)
        tvPocketArrow = findViewById(R.id.tvPocketArrow)
        tvPocketTurnDist = findViewById(R.id.tvPocketTurnDist)
        tvPocketMeta = findViewById(R.id.tvPocketMeta)
        btnPocketVoice = findViewById(R.id.btnPocketVoice)
        btnPocketExit = findViewById(R.id.btnPocketExit)

        findViewById<ImageButton>(R.id.btnNavBack).setOnClickListener { finish() }
        btnNavVoice.setOnClickListener { toggleVoice() }
        btnPocketVoice.setOnClickListener { toggleVoice() }
        btnNavPocket.setOnClickListener { applyViewMode(SpicyNavViewMode.POCKET) }
        btnPocketExit.setOnClickListener { applyViewMode(SpicyNavViewMode.STANDARD) }
        btnNavMount.setOnClickListener { applyViewMode(SpicyNavViewMode.MOUNT) }
        tvNavMountBanner.setOnClickListener { applyViewMode(SpicyNavViewMode.STANDARD) }

        btnNavRecenter.setOnClickListener {
            myLocationOverlay?.enableFollowLocation()
            val st = TrackingBus.state
            val target = when {
                st.lastLat != null && st.lastLon != null -> GeoPoint(st.lastLat, st.lastLon)
                myLocationOverlay?.myLocation != null -> myLocationOverlay?.myLocation
                else -> plan?.routePoints?.firstOrNull()?.let { GeoPoint(it.lat, it.lon) }
            }
            if (target != null) navMapView.controller.animateTo(target)
        }

        btnNavPause.setOnClickListener {
            TrackingService.sendAction(this, TrackingService.ACTION_TOGGLE_PAUSE)
        }

        btnNavStop.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.confirm_stop_title)
                .setMessage(R.string.confirm_stop_msg)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.btn_stop) { _, _ ->
                    waitingForStopFinish = true
                    TrackingService.sendAction(this, TrackingService.ACTION_STOP)
                }
                .show()
        }
    }

    private fun setupMap(activePlan: SpicyRoutePlan) {
        navMapView.setMultiTouchControls(true)
        navMapView.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        navMapView.setBackgroundColor(ContextCompat.getColor(this, R.color.oled_void))
        MapTileConfig.applyStyle(navMapView, prefs.mapStyle)
        navMapView.controller.setZoom(16.5)

        val density = resources.displayMetrics.density
        if (activePlan.targetPoints.size >= 2) {
            ghostLine = Polyline().apply {
                setPoints(activePlan.targetPoints.map { GeoPoint(it.lat, it.lon) })
                outlinePaint.color = Color.argb(90, 242, 244, 247)
                outlinePaint.strokeWidth = 2f * density
            }
            navMapView.overlays.add(ghostLine)
        }

        remainingLine = Polyline().apply {
            setPoints(activePlan.routePoints.map { GeoPoint(it.lat, it.lon) })
            outlinePaint.color = MapTileConfig.routeLineColor(this@SpicyNavActivity, prefs.mapStyle)
            outlinePaint.strokeWidth = 4.5f * density
            outlinePaint.pathEffect = DashPathEffect(floatArrayOf(12f * density, 8f * density), 0f)
        }
        navMapView.overlays.add(remainingLine)

        elapsedLine = Polyline().apply {
            outlinePaint.color = ContextCompat.getColor(this@SpicyNavActivity, R.color.nominal_green)
            outlinePaint.strokeWidth = 5.5f * density
        }
        navMapView.overlays.add(elapsedLine)

        val pts = activePlan.routePoints.map { GeoPoint(it.lat, it.lon) }
        navMapView.controller.setCenter(pts.first())
        navMapView.post {
            if (!isFinishing && pts.size >= 2) {
                runCatching {
                    navMapView.zoomToBoundingBox(BoundingBox.fromGeoPoints(pts), true, (48 * density).roundToInt())
                }
            }
        }
        tvNavRemaining.text = TrackingService.formatDistance(tracker?.totalDistM ?: 0.0)
    }

    private fun ensureMyLocationOverlay() {
        if (myLocationOverlay != null) return
        val provider = GpsMyLocationProvider(this)
        val overlay = MyLocationNewOverlay(provider, navMapView).apply {
            enableMyLocation()
            enableFollowLocation()
        }
        navMapView.overlays.add(overlay)
        myLocationOverlay = overlay
    }

    private fun startTrackingIfIdle() {
        if (TrackingBus.state.status == RecordStatus.IDLE) {
            val title = plan?.name?.let { "SPICY: $it" }
            TrackingService.sendAction(this, TrackingService.ACTION_START, customTitle = title)
        }
    }

    private fun toggleVoice() {
        prefs.spicyVoiceEnabled = !prefs.spicyVoiceEnabled
        updateVoiceVisuals()
        if (prefs.spicyVoiceEnabled) {
            voiceAnnouncer.speakTest(getString(R.string.spicy_tts_enabled_msg))
        }
    }

    private fun updateVoiceVisuals() {
        val enabled = prefs.spicyVoiceEnabled
        val label = getString(if (enabled) R.string.spicy_nav_voice_on else R.string.spicy_nav_voice_off)
        btnNavVoice.text = label
        btnNavVoice.isSelected = enabled
        btnPocketVoice.text = label
        btnPocketVoice.isSelected = enabled
    }

    private fun applyViewMode(mode: SpicyNavViewMode) {
        viewMode = mode
        when (mode) {
            SpicyNavViewMode.STANDARD -> {
                layoutPocketOverlay.visibility = View.GONE
                navTopBar.visibility = View.VISIBLE
                tvNavMountBanner.visibility = View.GONE
                tvTurnArrow.textSize = 38f
                tvTurnDist.textSize = 26f
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                syncMapLifecycle(isResumedState)
            }
            SpicyNavViewMode.MOUNT -> {
                layoutPocketOverlay.visibility = View.GONE
                navTopBar.visibility = View.GONE
                tvNavMountBanner.visibility = View.VISIBLE
                tvTurnArrow.textSize = 60f
                tvTurnDist.textSize = 34f
                if (prefs.keepScreenOnMount) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
                syncMapLifecycle(isResumedState)
            }
            SpicyNavViewMode.POCKET -> {
                layoutPocketOverlay.visibility = View.VISIBLE
                tvNavMountBanner.visibility = View.GONE
                // Allow device screen to sleep in pocket while voice guidance continues
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                syncMapLifecycle(false)
            }
        }
        lastSnapshot?.let { if (mode != SpicyNavViewMode.POCKET) renderSnapshotOnMap(it) }
    }

    private fun syncMapLifecycle(shouldRun: Boolean) {
        if (shouldRun && !mapResumed) {
            navMapView.onResume()
            myLocationOverlay?.enableMyLocation()
            mapResumed = true
        } else if (!shouldRun && mapResumed) {
            myLocationOverlay?.disableMyLocation()
            navMapView.onPause()
            mapResumed = false
        }
    }

    private fun onTrackingState(st: TrackingState) {
        btnNavPause.text = getString(
            if (st.status == RecordStatus.PAUSED) R.string.btn_resume else R.string.btn_pause
        )
        tvNavSpeed.text = String.format(Locale.US, "%.1f km/h", st.liveSpeedKmh)

        val lat = st.lastLat ?: return
        val lon = st.lastLon ?: return
        val nav = tracker ?: return
        val snap = nav.update(lat, lon, System.currentTimeMillis())
        lastSnapshot = snap

        // Voice cue runs even in Pocket Mode / screen off (NO haptics)
        snap.voiceEvent?.let { voiceAnnouncer.speak(it) }

        val arrow = VoiceAnnouncer.maneuverArrow(snap.nextInstruction?.maneuver)
        val turnDistStr = TrackingService.formatDistance(snap.distToNextTurnM)
        val turnLabel = VoiceAnnouncer.maneuverLabel(this, snap.nextInstruction?.maneuver)

        tvTurnArrow.text = arrow
        tvTurnDist.text = if (snap.arrived) "✓" else turnDistStr
        tvTurnLabel.text = turnLabel

        tvPocketArrow.text = arrow
        tvPocketTurnDist.text = if (snap.arrived) "✓" else turnDistStr
        tvPocketMeta.text = "${TrackingService.formatDistance(snap.remainingDistM)} · ${snap.progressPct}%"

        tvNavElapsed.text = TrackingService.formatDistance(snap.elapsedDistM)
        tvNavRemaining.text = TrackingService.formatDistance(snap.remainingDistM)
        tvNavProgress.text = "${snap.progressPct}%"

        if (snap.isOffRoute && !snap.arrived) {
            tvOffRouteAlert.visibility = View.VISIBLE
            tvOffRouteAlert.text = getString(R.string.spicy_nav_off_route, snap.offRouteDistM.roundToInt())
        } else {
            tvOffRouteAlert.visibility = View.GONE
        }

        if (isResumedState && viewMode != SpicyNavViewMode.POCKET && mapResumed) {
            renderSnapshotOnMap(snap)
        }
    }

    private fun renderSnapshotOnMap(snap: SpicyNavigator.NavSnapshot) {
        elapsedLine?.setPoints(snap.elapsedPath.map { GeoPoint(it.lat, it.lon) })
        remainingLine?.setPoints(snap.remainingPath.map { GeoPoint(it.lat, it.lon) })
        navMapView.invalidate()
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    companion object {
        const val EXTRA_ROUTE_ID = "extra_spicy_route_id"
    }
}
