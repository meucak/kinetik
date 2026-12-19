package com.kinetik.app.spicy

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.DashPathEffect
import android.location.LocationManager
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.kinetik.app.R
import com.kinetik.app.data.AppPrefs
import com.kinetik.app.tracking.TrackingBus
import com.kinetik.app.tracking.TrackingService
import com.kinetik.app.ui.MapTileConfig
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class SpicyActivity : AppCompatActivity() {

    private enum class Tab { STUDIO, MAP, SAVED }

    private lateinit var prefs: AppPrefs
    private lateinit var spicyRepo: SpicyRouteRepository

    private lateinit var btnTabStudio: Button
    private lateinit var btnTabMap: Button
    private lateinit var btnTabSaved: Button
    private lateinit var panelStudio: View
    private lateinit var panelMap: View
    private lateinit var panelSaved: View

    // Studio
    private lateinit var btnInputDraw: Button
    private lateinit var btnInputText: Button
    private lateinit var layoutDrawTools: View
    private lateinit var layoutTextTools: View
    private lateinit var etSpicyText: EditText
    private lateinit var spicyCanvas: SpicyDrawCanvasView
    private lateinit var btnNextToMap: Button

    // Map
    private lateinit var spicyMapView: MapView
    private lateinit var btnSpicyRecenter: Button
    private lateinit var tvMapHint: TextView
    private lateinit var tvScaleLabel: TextView
    private lateinit var seekScale: SeekBar
    private lateinit var tvRotationLabel: TextView
    private lateinit var seekRotation: SeekBar
    private lateinit var btnModeWalk: Button
    private lateinit var btnModeBike: Button
    private lateinit var btnConnectPause: Button
    private lateinit var btnConnectContinuous: Button
    private lateinit var layoutSnapSummary: View
    private lateinit var tvSnapDist: TextView
    private lateinit var tvSnapEta: TextView
    private lateinit var tvSnapSim: TextView
    private lateinit var tvSnapSource: TextView
    private lateinit var btnSnapRoads: Button
    private lateinit var btnAutoFit: Button
    private lateinit var layoutPostSnapActions: View
    private lateinit var btnSaveSpicyRoute: Button
    private lateinit var btnStartSpicyNav: Button

    // Saved
    private lateinit var tvEmptySpicy: TextView
    private lateinit var rvSavedSpicy: RecyclerView
    private lateinit var savedAdapter: SpicyRouteAdapter

    private var activeTab = Tab.STUDIO
    private var isTextMode = false
    private var travelMode = SpicyTravelMode.WALK
    private var connectMode = SpicyConnectMode.PAUSE_JUMP
    private var scaleMeters = 600.0
    private var rotationDeg = 0f
    private var currentStrokes: List<List<NormPoint>> = emptyList()
    private var snappedPlan: SpicyRoutePlan? = null
    private var isSnapping = false
    private var mapResumed = false
    private var hasCenteredMap = false
    private val previewOverlays = ArrayList<Any>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_spicy)

        prefs = AppPrefs(this)
        spicyRepo = SpicyRouteRepository(this)
        travelMode = SpicyTravelMode.fromKey(prefs.spicyTravelModeKey)
        connectMode = SpicyConnectMode.fromKey(prefs.spicyConnectModeKey)

        bindViews()
        setupStudio()
        setupMap()
        setupSaved()
        switchTab(Tab.STUDIO)
    }

    override fun onResume() {
        super.onResume()
        refreshSavedList()
        syncMapLifecycle(activeTab == Tab.MAP)
    }

    override fun onPause() {
        syncMapLifecycle(false)
        super.onPause()
    }

    private fun bindViews() {
        findViewById<ImageButton>(R.id.btnSpicyBack).setOnClickListener { finish() }
        btnTabStudio = findViewById(R.id.btnTabStudio)
        btnTabMap = findViewById(R.id.btnTabMap)
        btnTabSaved = findViewById(R.id.btnTabSaved)
        panelStudio = findViewById(R.id.panelStudio)
        panelMap = findViewById(R.id.panelMap)
        panelSaved = findViewById(R.id.panelSaved)

        btnInputDraw = findViewById(R.id.btnInputDraw)
        btnInputText = findViewById(R.id.btnInputText)
        layoutDrawTools = findViewById(R.id.layoutDrawTools)
        layoutTextTools = findViewById(R.id.layoutTextTools)
        etSpicyText = findViewById(R.id.etSpicyText)
        spicyCanvas = findViewById(R.id.spicyCanvas)
        btnNextToMap = findViewById(R.id.btnNextToMap)

        spicyMapView = findViewById(R.id.spicyMapView)
        btnSpicyRecenter = findViewById(R.id.btnSpicyRecenter)
        tvMapHint = findViewById(R.id.tvMapHint)
        tvScaleLabel = findViewById(R.id.tvScaleLabel)
        seekScale = findViewById(R.id.seekScale)
        tvRotationLabel = findViewById(R.id.tvRotationLabel)
        seekRotation = findViewById(R.id.seekRotation)
        btnModeWalk = findViewById(R.id.btnModeWalk)
        btnModeBike = findViewById(R.id.btnModeBike)
        btnConnectPause = findViewById(R.id.btnConnectPause)
        btnConnectContinuous = findViewById(R.id.btnConnectContinuous)
        layoutSnapSummary = findViewById(R.id.layoutSnapSummary)
        tvSnapDist = findViewById(R.id.tvSnapDist)
        tvSnapEta = findViewById(R.id.tvSnapEta)
        tvSnapSim = findViewById(R.id.tvSnapSim)
        tvSnapSource = findViewById(R.id.tvSnapSource)
        btnSnapRoads = findViewById(R.id.btnSnapRoads)
        btnAutoFit = findViewById(R.id.btnAutoFit)
        layoutPostSnapActions = findViewById(R.id.layoutPostSnapActions)
        btnSaveSpicyRoute = findViewById(R.id.btnSaveSpicyRoute)
        btnStartSpicyNav = findViewById(R.id.btnStartSpicyNav)

        tvEmptySpicy = findViewById(R.id.tvEmptySpicy)
        rvSavedSpicy = findViewById(R.id.rvSavedSpicy)

        btnTabStudio.setOnClickListener { switchTab(Tab.STUDIO) }
        btnTabMap.setOnClickListener {
            if (currentStrokes.isEmpty() && spicyCanvas.hasDrawing()) {
                currentStrokes = spicyCanvas.getNormalizedStrokes()
            }
            switchTab(Tab.MAP)
        }
        btnTabSaved.setOnClickListener {
            refreshSavedList()
            switchTab(Tab.SAVED)
        }
    }

    private fun setupStudio() {
        btnInputDraw.setOnClickListener { setInputMode(textMode = false) }
        btnInputText.setOnClickListener { setInputMode(textMode = true) }
        findViewById<Button>(R.id.btnCanvasUndo).setOnClickListener { spicyCanvas.undo() }
        findViewById<Button>(R.id.btnCanvasClear).setOnClickListener {
            spicyCanvas.clear()
            currentStrokes = emptyList()
            clearSnappedPlan()
        }

        etSpicyText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isTextMode) {
                    val strokes = SingleStrokeFont.textToStrokes(s?.toString().orEmpty())
                    spicyCanvas.setNormalizedStrokes(strokes)
                }
            }
        })

        btnNextToMap.setOnClickListener {
            val strokes = spicyCanvas.getNormalizedStrokes()
            if (strokes.isEmpty()) {
                Toast.makeText(this, R.string.spicy_need_drawing, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            currentStrokes = strokes
            clearSnappedPlan()
            switchTab(Tab.MAP)
            centerMapOnUserIfNeeded()
            renderShapePreviewOnMap()
        }

        setInputMode(textMode = false)
    }

    private fun setInputMode(textMode: Boolean) {
        isTextMode = textMode
        btnInputDraw.isSelected = !textMode
        btnInputText.isSelected = textMode
        layoutDrawTools.visibility = if (textMode) View.GONE else View.VISIBLE
        layoutTextTools.visibility = if (textMode) View.VISIBLE else View.GONE
        spicyCanvas.isDrawingEnabled = !textMode
        if (textMode) {
            val strokes = SingleStrokeFont.textToStrokes(etSpicyText.text?.toString().orEmpty())
            spicyCanvas.setNormalizedStrokes(strokes)
        } else {
            spicyCanvas.clear()
        }
    }

    private fun setupMap() {
        spicyMapView.setMultiTouchControls(true)
        spicyMapView.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        spicyMapView.setBackgroundColor(ContextCompat.getColor(this, R.color.oled_void))
        MapTileConfig.applyStyle(spicyMapView, prefs.mapStyle)
        spicyMapView.controller.setZoom(15.5)
        // Default center (Istanbul) until GPS fix is read
        spicyMapView.controller.setCenter(GeoPoint(41.0082, 28.9784))
        centerMapOnUserIfNeeded()

        spicyMapView.addMapListener(object : MapListener {
            override fun onScroll(event: ScrollEvent?): Boolean {
                if (snappedPlan == null && currentStrokes.isNotEmpty() && activeTab == Tab.MAP) {
                    renderShapePreviewOnMap()
                }
                return false
            }

            override fun onZoom(event: ZoomEvent?): Boolean = false
        })

        btnSpicyRecenter.setOnClickListener {
            hasCenteredMap = false
            centerMapOnUserIfNeeded()
            if (snappedPlan == null && currentStrokes.isNotEmpty()) {
                renderShapePreviewOnMap()
            }
        }

        updateScaleLabel()
        updateRotationLabel()
        updateTravelModeVisuals()
        updateConnectModeVisuals()

        seekScale.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                scaleMeters = (150 + progress * 50).toDouble()
                updateScaleLabel()
                if (fromUser && currentStrokes.isNotEmpty()) {
                    clearSnappedPlan()
                    renderShapePreviewOnMap()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        seekRotation.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                rotationDeg = (progress - 180).toFloat()
                updateRotationLabel()
                if (fromUser && currentStrokes.isNotEmpty()) {
                    clearSnappedPlan()
                    renderShapePreviewOnMap()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        btnModeWalk.setOnClickListener {
            travelMode = SpicyTravelMode.WALK
            prefs.spicyTravelModeKey = travelMode.key
            updateTravelModeVisuals()
            clearSnappedPlan()
            renderShapePreviewOnMap()
        }
        btnModeBike.setOnClickListener {
            travelMode = SpicyTravelMode.BIKE
            prefs.spicyTravelModeKey = travelMode.key
            updateTravelModeVisuals()
            clearSnappedPlan()
            renderShapePreviewOnMap()
        }

        btnConnectPause.setOnClickListener {
            connectMode = SpicyConnectMode.PAUSE_JUMP
            prefs.spicyConnectModeKey = connectMode.key
            updateConnectModeVisuals()
            clearSnappedPlan()
            renderShapePreviewOnMap()
        }
        btnConnectContinuous.setOnClickListener {
            connectMode = SpicyConnectMode.CONTINUOUS
            prefs.spicyConnectModeKey = connectMode.key
            updateConnectModeVisuals()
            clearSnappedPlan()
            renderShapePreviewOnMap()
        }

        btnSnapRoads.setOnClickListener { snapCurrentShape() }
        btnAutoFit.setOnClickListener { autoFitCurrentShape() }
        btnSaveSpicyRoute.setOnClickListener { promptSaveCurrentRoute() }
        btnStartSpicyNav.setOnClickListener {
            val plan = snappedPlan ?: return@setOnClickListener
            launchNav(plan)
        }
    }

    private fun setupSaved() {
        savedAdapter = SpicyRouteAdapter(
            onStart = { plan -> launchNav(plan) },
            onOpen = { plan -> loadSavedPlanToMap(plan) },
            onDelete = { plan -> confirmDeleteRoute(plan) }
        )
        rvSavedSpicy.layoutManager = LinearLayoutManager(this)
        rvSavedSpicy.adapter = savedAdapter
        refreshSavedList()
    }

    private fun switchTab(tab: Tab) {
        activeTab = tab
        btnTabStudio.isSelected = tab == Tab.STUDIO
        btnTabMap.isSelected = tab == Tab.MAP
        btnTabSaved.isSelected = tab == Tab.SAVED

        panelStudio.visibility = if (tab == Tab.STUDIO) View.VISIBLE else View.GONE
        panelMap.visibility = if (tab == Tab.MAP) View.VISIBLE else View.GONE
        panelSaved.visibility = if (tab == Tab.SAVED) View.VISIBLE else View.GONE

        syncMapLifecycle(tab == Tab.MAP)
        if (tab == Tab.MAP) {
            if (snappedPlan != null) {
                renderSnappedPlanOnMap(snappedPlan!!)
            } else if (currentStrokes.isNotEmpty()) {
                renderShapePreviewOnMap()
            }
        }
    }

    private fun syncMapLifecycle(shouldRun: Boolean) {
        if (shouldRun && !mapResumed) {
            spicyMapView.onResume()
            mapResumed = true
        } else if (!shouldRun && mapResumed) {
            spicyMapView.onPause()
            mapResumed = false
        }
    }

    private fun centerMapOnUserIfNeeded() {
        if (hasCenteredMap) return
        val st = TrackingBus.state
        if (st.lastLat != null && st.lastLon != null) {
            spicyMapView.controller.setCenter(GeoPoint(st.lastLat, st.lastLon))
            hasCenteredMap = true
            return
        }
        val hasFine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (hasFine) {
            runCatching {
                val lm = getSystemService(LOCATION_SERVICE) as LocationManager
                val loc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                    ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                if (loc != null) {
                    spicyMapView.controller.setCenter(GeoPoint(loc.latitude, loc.longitude))
                    hasCenteredMap = true
                }
            }
        }
    }

    private fun updateScaleLabel() {
        tvScaleLabel.text = getString(R.string.spicy_scale_label, scaleMeters.roundToInt())
    }

    private fun updateRotationLabel() {
        tvRotationLabel.text = getString(R.string.spicy_rot_label, rotationDeg.roundToInt())
    }

    private fun updateTravelModeVisuals() {
        btnModeWalk.isSelected = travelMode == SpicyTravelMode.WALK
        btnModeBike.isSelected = travelMode == SpicyTravelMode.BIKE
    }

    private fun updateConnectModeVisuals() {
        btnConnectPause.isSelected = connectMode == SpicyConnectMode.PAUSE_JUMP
        btnConnectContinuous.isSelected = connectMode == SpicyConnectMode.CONTINUOUS
    }

    private fun clearPreviewOverlays() {
        previewOverlays.forEach {
            when (it) {
                is Polyline -> spicyMapView.overlays.remove(it)
                is Marker -> spicyMapView.overlays.remove(it)
            }
        }
        previewOverlays.clear()
    }

    private fun renderShapePreviewOnMap() {
        clearPreviewOverlays()
        if (currentStrokes.isEmpty()) {
            spicyMapView.invalidate()
            return
        }
        val minRec = SpicyGeometry.recommendedMinScaleMeters(currentStrokes)
        if (scaleMeters < minRec) {
            tvMapHint.text = getString(R.string.spicy_scale_too_small_hint, minRec)
            tvMapHint.setTextColor(ContextCompat.getColor(this, R.color.accent_gold))
        } else {
            tvMapHint.text = getString(R.string.spicy_snap_hint)
            tvMapHint.setTextColor(ContextCompat.getColor(this, R.color.ink_primary))
        }
        val center = spicyMapView.mapCenter
        val sep = SpicyGeometry.projectSeparateStrokesToGeo(
            strokes = currentStrokes,
            centerLat = center.latitude,
            centerLon = center.longitude,
            scaleMeters = scaleMeters,
            rotationDeg = rotationDeg
        )
        val density = resources.displayMetrics.density
        val dash = DashPathEffect(floatArrayOf(12f * density, 8f * density), 0f)
        for (st in sep) {
            if (st.size < 2) continue
            val line = Polyline().apply {
                setPoints(st.map { GeoPoint(it.lat, it.lon) })
                outlinePaint.color = Color.argb(215, 212, 175, 55)
                outlinePaint.strokeWidth = 3f * density
                outlinePaint.pathEffect = dash
            }
            previewOverlays.add(line)
            spicyMapView.overlays.add(line)
        }
        spicyMapView.invalidate()
    }

    private fun renderSnappedPlanOnMap(plan: SpicyRoutePlan) {
        clearPreviewOverlays()
        val density = resources.displayMetrics.density

        val targetStrokes = plan.targetStrokes.ifEmpty {
            if (plan.targetPoints.size >= 2) listOf(plan.targetPoints) else emptyList()
        }
        val ghostDash = DashPathEffect(floatArrayOf(8f * density, 8f * density), 0f)
        for (st in targetStrokes) {
            if (st.size < 2) continue
            val ghost = Polyline().apply {
                setPoints(st.map { GeoPoint(it.lat, it.lon) })
                outlinePaint.color = Color.argb(95, 242, 244, 247)
                outlinePaint.strokeWidth = 2f * density
                outlinePaint.pathEffect = ghostDash
            }
            previewOverlays.add(ghost)
            spicyMapView.overlays.add(ghost)
        }

        val routeStrokes = plan.routeStrokes.ifEmpty {
            if (plan.routePoints.size >= 2) listOf(plan.routePoints) else emptyList()
        }
        if (routeStrokes.isNotEmpty()) {
            val routeColor = MapTileConfig.routeLineColor(this@SpicyActivity, prefs.mapStyle)
            if (routeStrokes.size > 1) {
                val transferDash = DashPathEffect(floatArrayOf(4f * density, 7f * density), 0f)
                for (k in 0 until routeStrokes.lastIndex) {
                    val a = routeStrokes[k].last()
                    val b = routeStrokes[k + 1].first()
                    val transferLine = Polyline().apply {
                        setPoints(listOf(GeoPoint(a.lat, a.lon), GeoPoint(b.lat, b.lon)))
                        outlinePaint.color = Color.argb(125, 212, 175, 55)
                        outlinePaint.strokeWidth = 1.8f * density
                        outlinePaint.pathEffect = transferDash
                    }
                    previewOverlays.add(transferLine)
                    spicyMapView.overlays.add(transferLine)
                }
            }

            val allGeoPts = ArrayList<GeoPoint>()
            for (st in routeStrokes) {
                if (st.size < 2) continue
                val gPts = st.map { GeoPoint(it.lat, it.lon) }
                allGeoPts.addAll(gPts)
                val snapped = Polyline().apply {
                    setPoints(gPts)
                    outlinePaint.color = routeColor
                    outlinePaint.strokeWidth = 4.5f * density
                }
                previewOverlays.add(snapped)
                spicyMapView.overlays.add(snapped)
            }

            if (allGeoPts.size >= 2) {
                val startMarker = Marker(spicyMapView).apply {
                    position = allGeoPts.first()
                    title = "START"
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                }
                val endMarker = Marker(spicyMapView).apply {
                    position = allGeoPts.last()
                    title = "FINISH"
                    setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                }
                previewOverlays.add(startMarker)
                previewOverlays.add(endMarker)
                spicyMapView.overlays.add(startMarker)
                spicyMapView.overlays.add(endMarker)

                spicyMapView.post {
                    if (!isFinishing && allGeoPts.size >= 2) {
                        val bbox = BoundingBox.fromGeoPoints(allGeoPts)
                        runCatching { spicyMapView.zoomToBoundingBox(bbox, true, (48 * density).roundToInt()) }
                    }
                }
            }
        }

        tvSnapDist.text = TrackingService.formatDistance(plan.distanceM)
        tvSnapEta.text = TrackingService.formatDuration(plan.estimatedDurationSec * 1000L)
        tvSnapSim.text = "${plan.similarityPct}%"
        tvSnapSim.setTextColor(
            ContextCompat.getColor(
                this,
                if (plan.similarityPct >= 65) R.color.nominal_green else R.color.accent_gold
            )
        )
        tvSnapSource.text = plan.routingSource
        layoutSnapSummary.visibility = View.VISIBLE
        layoutPostSnapActions.visibility = View.VISIBLE
        tvMapHint.visibility = View.GONE
        spicyMapView.invalidate()
    }

    private fun clearSnappedPlan() {
        snappedPlan = null
        layoutSnapSummary.visibility = View.GONE
        layoutPostSnapActions.visibility = View.GONE
        tvMapHint.visibility = View.VISIBLE
    }

    private fun snapCurrentShape() {
        if (isSnapping) return
        if (currentStrokes.isEmpty()) {
            Toast.makeText(this, R.string.spicy_need_drawing, Toast.LENGTH_SHORT).show()
            switchTab(Tab.STUDIO)
            return
        }
        val center = spicyMapView.mapCenter
        val srcKind = if (isTextMode) "text" else "draw"
        val srcText = if (isTextMode) etSpicyText.text?.toString()?.trim().orEmpty() else ""
        val dateStr = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()).format(Date())
        val defaultName = if (srcText.isNotEmpty()) srcText else getString(R.string.spicy_default_route_name, dateStr)

        isSnapping = true
        btnSnapRoads.isEnabled = false
        btnAutoFit.isEnabled = false
        btnSnapRoads.text = getString(R.string.spicy_btn_snapping)

        val lat = center.latitude
        val lon = center.longitude
        val scale = scaleMeters
        val rot = rotationDeg
        val mode = travelMode
        val cMode = connectMode
        val strokesCopy = currentStrokes

        Thread {
            val plan = runCatching {
                SpicyRouteEngine.planRoute(
                    name = defaultName,
                    strokes = strokesCopy,
                    sourceKind = srcKind,
                    sourceText = srcText,
                    centerLat = lat,
                    centerLon = lon,
                    scaleMeters = scale,
                    rotationDeg = rot,
                    mode = mode,
                    connectMode = cMode
                )
            }.getOrNull()

            runOnUiThread {
                isSnapping = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                btnSnapRoads.isEnabled = true
                btnAutoFit.isEnabled = true
                btnSnapRoads.text = getString(R.string.spicy_btn_snap)

                if (plan == null) {
                    Toast.makeText(this, R.string.spicy_snap_failed, Toast.LENGTH_LONG).show()
                } else {
                    snappedPlan = plan
                    renderSnappedPlanOnMap(plan)
                }
            }
        }.start()
    }

    private fun autoFitCurrentShape() {
        if (isSnapping) return
        if (currentStrokes.isEmpty()) {
            Toast.makeText(this, R.string.spicy_need_drawing, Toast.LENGTH_SHORT).show()
            switchTab(Tab.STUDIO)
            return
        }
        val center = spicyMapView.mapCenter
        val srcKind = if (isTextMode) "text" else "draw"
        val srcText = if (isTextMode) etSpicyText.text?.toString()?.trim().orEmpty() else ""
        val dateStr = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()).format(Date())
        val defaultName = if (srcText.isNotEmpty()) srcText else getString(R.string.spicy_default_route_name, dateStr)

        isSnapping = true
        btnSnapRoads.isEnabled = false
        btnAutoFit.isEnabled = false
        btnAutoFit.text = getString(R.string.spicy_btn_autofitting)

        val lat = center.latitude
        val lon = center.longitude
        val scale = scaleMeters
        val rot = rotationDeg
        val mode = travelMode
        val cMode = connectMode
        val strokesCopy = currentStrokes

        Thread {
            val result = runCatching {
                SpicyRouteEngine.planRouteAutoFit(
                    name = defaultName,
                    strokes = strokesCopy,
                    sourceKind = srcKind,
                    sourceText = srcText,
                    centerLat = lat,
                    centerLon = lon,
                    scaleMeters = scale,
                    rotationDeg = rot,
                    mode = mode,
                    connectMode = cMode
                )
            }.getOrNull()

            runOnUiThread {
                isSnapping = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                btnSnapRoads.isEnabled = true
                btnAutoFit.isEnabled = true
                btnAutoFit.text = getString(R.string.spicy_btn_autofit)

                if (result == null) {
                    Toast.makeText(this, R.string.spicy_snap_failed, Toast.LENGTH_LONG).show()
                } else {
                    val plan = result.plan
                    scaleMeters = plan.scaleMeters.coerceIn(150.0, 3000.0)
                    rotationDeg = plan.rotationDeg.coerceIn(-180f, 180f)
                    seekScale.progress = (((scaleMeters - 150.0) / 50.0).roundToInt()).coerceIn(0, seekScale.max)
                    seekRotation.progress = (rotationDeg + 180f).roundToInt().coerceIn(0, seekRotation.max)
                    updateScaleLabel()
                    updateRotationLabel()
                    snappedPlan = plan
                    spicyMapView.controller.setCenter(GeoPoint(plan.centerLat, plan.centerLon))
                    renderSnappedPlanOnMap(plan)
                    Toast.makeText(
                        this,
                        getString(
                            R.string.spicy_autofit_done,
                            plan.similarityPct,
                            result.deltaRotDeg.roundToInt(),
                            (result.scaleRatio * 100.0).roundToInt()
                        ),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    private fun promptSaveCurrentRoute() {
        val current = snappedPlan ?: return
        val input = EditText(this).apply {
            setText(current.name)
            hint = getString(R.string.spicy_save_dialog_hint)
            setTextColor(ContextCompat.getColor(this@SpicyActivity, R.color.ink_primary))
            setHintTextColor(ContextCompat.getColor(this@SpicyActivity, R.color.ink_secondary))
            val pad = (16 * resources.displayMetrics.density).roundToInt()
            setPadding(pad, pad, pad, pad)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.spicy_save_dialog_title)
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                val title = input.text?.toString()?.trim().takeIf { !it.isNullOrEmpty() } ?: current.name
                val savedId = spicyRepo.saveRoute(current.copy(name = title))
                snappedPlan = current.copy(id = savedId, name = title)
                refreshSavedList()
                Toast.makeText(this, R.string.spicy_saved_ok, Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun loadSavedPlanToMap(plan: SpicyRoutePlan) {
        snappedPlan = plan
        travelMode = plan.travelMode
        connectMode = plan.connectMode
        scaleMeters = plan.scaleMeters.coerceIn(150.0, 3000.0)
        rotationDeg = plan.rotationDeg.coerceIn(-180f, 180f)
        seekScale.progress = (((scaleMeters - 150.0) / 50.0).roundToInt()).coerceIn(0, seekScale.max)
        seekRotation.progress = (rotationDeg + 180f).roundToInt().coerceIn(0, seekRotation.max)
        updateScaleLabel()
        updateRotationLabel()
        updateTravelModeVisuals()
        updateConnectModeVisuals()
        hasCenteredMap = true
        switchTab(Tab.MAP)
        renderSnappedPlanOnMap(plan)
    }

    private fun confirmDeleteRoute(plan: SpicyRoutePlan) {
        AlertDialog.Builder(this)
            .setTitle(R.string.spicy_delete_title)
            .setMessage(R.string.spicy_delete_msg)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.btn_delete) { _, _ ->
                spicyRepo.deleteRoute(plan.id)
                if (snappedPlan?.id == plan.id) {
                    clearSnappedPlan()
                }
                refreshSavedList()
            }
            .show()
    }

    private fun refreshSavedList() {
        val list = spicyRepo.getAllRoutes()
        savedAdapter.submit(list)
        tvEmptySpicy.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun launchNav(plan: SpicyRoutePlan) {
        SpicySessionHolder.activePlan = plan
        val intent = Intent(this, SpicyNavActivity::class.java)
        if (plan.id > 0L) {
            intent.putExtra(SpicyNavActivity.EXTRA_ROUTE_ID, plan.id)
        }
        startActivity(intent)
    }
}
