package com.kinetik.app.ui

import android.graphics.Color
import android.graphics.DashPathEffect
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.kinetik.app.R
import com.kinetik.app.data.AppPrefs
import com.kinetik.app.data.GpxActivityType
import com.kinetik.app.data.GpxExporter
import com.kinetik.app.data.GpxShareHelper
import com.kinetik.app.data.TripDetail
import com.kinetik.app.data.TripRepository
import com.kinetik.app.tracking.BatteryTelemetry
import com.kinetik.app.tracking.RouteGapResolver
import com.kinetik.app.tracking.SegmentCalculator
import com.kinetik.app.tracking.TrackingService
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TripDetailActivity : AppCompatActivity() {

    private lateinit var prefs: AppPrefs
    private lateinit var repo: TripRepository

    private lateinit var mapView: MapView
    private lateinit var tvTitle: TextView
    private lateinit var tvDate: TextView
    private lateinit var tvMax: TextView
    private lateinit var tvAvg: TextView
    private lateinit var tvDist: TextView
    private lateinit var tvDur: TextView
    private lateinit var layoutDetailBattery: View
    private lateinit var tvDetailBattery: TextView
    private lateinit var btnToggleSpeeds: Button
    private lateinit var btnFixRoute: Button
    private lateinit var btnExportGpx: Button
    private lateinit var btnFlightReport: Button
    private lateinit var btnDeleteTrip: Button

    private var tripId: Long = -1L
    private var detail: TripDetail? = null
    private var speedBadgeOverlay: SpeedBadgeOverlay? = null
    private var showSpeeds = false
    private var isFixingRoute = false
    private var isExportingGpx = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_trip_detail)

        prefs = AppPrefs(this)
        repo = TripRepository(this)
        tripId = intent.getLongExtra(EXTRA_TRIP_ID, -1L)

        bindViews()
        setupMap()
        loadTrip()
    }

    override fun onResume() {
        super.onResume()
        mapView.onResume()
    }

    override fun onPause() {
        mapView.onPause()
        super.onPause()
    }

    private fun bindViews() {
        mapView = findViewById(R.id.detailMapView)
        tvTitle = findViewById(R.id.tvDetailTitle)
        tvDate = findViewById(R.id.tvDetailDate)
        tvMax = findViewById(R.id.tvDetailMax)
        tvAvg = findViewById(R.id.tvDetailAvg)
        tvDist = findViewById(R.id.tvDetailDist)
        tvDur = findViewById(R.id.tvDetailDur)
        layoutDetailBattery = findViewById(R.id.layoutDetailBattery)
        tvDetailBattery = findViewById(R.id.tvDetailBattery)
        btnToggleSpeeds = findViewById(R.id.btnToggleSpeeds)
        btnFixRoute = findViewById(R.id.btnFixRoute)
        btnExportGpx = findViewById(R.id.btnExportGpx)
        btnFlightReport = findViewById(R.id.btnFlightReport)
        btnDeleteTrip = findViewById(R.id.btnDeleteTrip)

        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }

        btnToggleSpeeds.setOnClickListener {
            showSpeeds = !showSpeeds
            applySpeedBadges()
        }

        btnFixRoute.setOnClickListener {
            val current = detail ?: return@setOnClickListener
            if (isFixingRoute) return@setOnClickListener
            fixRouteGaps(current)
        }

        btnExportGpx.setOnClickListener {
            val current = detail ?: return@setOnClickListener
            if (isExportingGpx) return@setOnClickListener
            showGpxExportDialog(current)
        }

        btnFlightReport.setOnClickListener {
            val current = detail ?: return@setOnClickListener
            if (current.summary.isSaved) {
                repo.setFlightReport(current.summary.id, saved = false)
                Toast.makeText(this, R.string.flight_report_removed, Toast.LENGTH_SHORT).show()
                loadTrip()
            } else {
                promptSaveFlightReport(current)
            }
        }

        btnDeleteTrip.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(R.string.confirm_delete_title)
                .setMessage(R.string.confirm_delete_msg)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.btn_delete) { _, _ ->
                    repo.deleteTrip(tripId)
                    finish()
                }
                .show()
        }
    }

    private fun setupMap() {
        MapTileConfig.applyStyle(mapView, prefs.mapStyle)
        mapView.setMultiTouchControls(true)
        mapView.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        mapView.setBackgroundColor(ContextCompat.getColor(this, R.color.oled_void))
    }

    private fun loadTrip() {
        val loaded = repo.getTripDetail(tripId)
        if (loaded == null) {
            finish()
            return
        }
        detail = loaded
        val s = loaded.summary

        tvTitle.text = s.title
        val fmt = SimpleDateFormat("dd MMM yyyy · HH:mm", Locale.getDefault())
        tvDate.text = "${fmt.format(Date(s.startedAtMs))} · ${maxOf(1, s.blobBytes / 1024)} KB"
        tvMax.text = String.format(Locale.US, "%.1f km/h", s.maxSpeedKmh)
        tvAvg.text = String.format(Locale.US, "%.1f km/h", s.avgSpeedKmh)
        tvDist.text = TrackingService.formatDistance(s.distanceM)
        tvDur.text = TrackingService.formatDuration(s.durationMs)

        val batteryText = BatteryTelemetry.formatDetail(
            startPct = s.batteryStartPct,
            endPct = s.batteryEndPct,
            durationMs = s.durationMs,
            hourUnit = getString(R.string.unit_hour_short)
        )
        if (batteryText != null) {
            layoutDetailBattery.visibility = View.VISIBLE
            tvDetailBattery.text = batteryText
        } else {
            layoutDetailBattery.visibility = View.GONE
        }

        btnExportGpx.isEnabled = loaded.points.size >= 2 && !isExportingGpx
        updateFlightReportButton(s.isSaved)
        updateFixRouteButton(loaded)
        renderPolylineAndBounds(loaded)
        applySpeedBadges()
    }

    private fun updateFixRouteButton(loaded: TripDetail) {
        val gapCount = RouteGapResolver.detectGapSpans(loaded.points).size
        if (gapCount > 0) {
            btnFixRoute.visibility = View.VISIBLE
            btnFixRoute.isEnabled = !isFixingRoute
            btnFixRoute.text = if (isFixingRoute) {
                getString(R.string.btn_fixing_route)
            } else {
                getString(R.string.btn_fix_route, gapCount)
            }
        } else {
            btnFixRoute.visibility = View.GONE
        }
    }

    private fun fixRouteGaps(current: TripDetail) {
        isFixingRoute = true
        updateFixRouteButton(current)
        Thread {
            val res = RouteGapResolver.reconstructGaps(current.points)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                isFixingRoute = false
                if (res.resolvedCount > 0) {
                    repo.updateTripTrack(
                        id = current.summary.id,
                        points = res.points,
                        distanceM = res.totalDistanceM,
                        avgSpeedKmh = res.avgSpeedKmh
                    )
                    Toast.makeText(
                        this,
                        getString(R.string.route_fixed_msg, res.resolvedCount),
                        Toast.LENGTH_SHORT
                    ).show()
                    loadTrip()
                } else {
                    updateFixRouteButton(current)
                    Toast.makeText(this, R.string.route_fix_failed_msg, Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun updateFlightReportButton(isSaved: Boolean) {
        if (isSaved) {
            btnFlightReport.text = getString(R.string.btn_saved_flight_report)
            btnFlightReport.setBackgroundResource(R.drawable.bg_s13_btn_outline)
            btnFlightReport.setTextColor(ContextCompat.getColor(this, R.color.accent_gold))
            btnFlightReport.isSelected = true
        } else {
            btnFlightReport.text = getString(R.string.btn_save_flight_report)
            btnFlightReport.setBackgroundResource(R.drawable.bg_s13_btn_gold)
            btnFlightReport.setTextColor(ContextCompat.getColor(this, R.color.oled_void))
            btnFlightReport.isSelected = false
        }
    }

    private fun renderPolylineAndBounds(loaded: TripDetail) {
        mapView.overlays.clear()
        val pts = loaded.points
        if (pts.isEmpty()) return

        val solidColor = MapTileConfig.routeLineColor(this@TripDetailActivity, prefs.mapStyle)
        val density = resources.displayMetrics.density
        val solidWidth = 4.5f * density
        val gapColor = Color.argb(175, 212, 175, 55)
        val gapEffect = DashPathEffect(floatArrayOf(18f * density / 2f, 14f * density / 2f), 0f)

        val currentSolid = ArrayList<GeoPoint>()
        currentSolid.add(GeoPoint(pts[0].lat, pts[0].lon))

        for (i in 0 until pts.size - 1) {
            val a = pts[i]
            val b = pts[i + 1]
            val gpB = GeoPoint(b.lat, b.lon)
            if (RouteGapResolver.isGapStep(a, b)) {
                if (currentSolid.size >= 2) {
                    mapView.overlays.add(
                        Polyline().apply {
                            setPoints(currentSolid.toList())
                            outlinePaint.color = solidColor
                            outlinePaint.strokeWidth = solidWidth
                        }
                    )
                }
                mapView.overlays.add(
                    Polyline().apply {
                        setPoints(listOf(GeoPoint(a.lat, a.lon), gpB))
                        outlinePaint.color = gapColor
                        outlinePaint.strokeWidth = 3.0f * density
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
            mapView.overlays.add(
                Polyline().apply {
                    setPoints(currentSolid.toList())
                    outlinePaint.color = solidColor
                    outlinePaint.strokeWidth = solidWidth
                }
            )
        }

        val geoPoints = pts.map { GeoPoint(it.lat, it.lon) }

        if (geoPoints.size >= 2) {
            val startMarker = Marker(mapView).apply {
                position = geoPoints.first()
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                title = "START"
            }
            val endMarker = Marker(mapView).apply {
                position = geoPoints.last()
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                title = "END"
            }
            mapView.overlays.add(startMarker)
            mapView.overlays.add(endMarker)
        }

        mapView.post {
            if (geoPoints.size == 1) {
                mapView.controller.setZoom(16.0)
                mapView.controller.setCenter(geoPoints.first())
            } else {
                val bbox = BoundingBox.fromGeoPoints(geoPoints)
                mapView.zoomToBoundingBox(bbox, true, 90)
            }
        }
        mapView.invalidate()
    }

    private fun applySpeedBadges() {
        speedBadgeOverlay?.let { mapView.overlays.remove(it) }
        speedBadgeOverlay = null

        val loaded = detail
        if (showSpeeds && loaded != null) {
            val segments = SegmentCalculator.computeSegments(loaded.points, prefs.segmentMode)
            val overlay = SpeedBadgeOverlay(this, segments)
            speedBadgeOverlay = overlay
            mapView.overlays.add(overlay)
            btnToggleSpeeds.text = getString(R.string.btn_hide_speeds)
            btnToggleSpeeds.isSelected = true
        } else {
            btnToggleSpeeds.text = getString(R.string.btn_show_speeds)
            btnToggleSpeeds.isSelected = false
        }
        mapView.invalidate()
    }

    private fun showGpxExportDialog(current: TripDetail) {
        val types = GpxActivityType.entries
        val labels = arrayOf(
            getString(R.string.gpx_type_cycling),
            getString(R.string.gpx_type_running),
            getString(R.string.gpx_type_walking),
            getString(R.string.gpx_type_hiking)
        )
        var selectedIndex = types.indexOf(prefs.gpxActivityType).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle(R.string.gpx_dialog_title)
            .setSingleChoiceItems(labels, selectedIndex) { _, which ->
                selectedIndex = which
            }
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.gpx_action_download) { _, _ ->
                val chosen = types[selectedIndex]
                prefs.gpxActivityType = chosen
                exportGpx(current, chosen, share = false)
            }
            .setPositiveButton(R.string.gpx_action_share) { _, _ ->
                val chosen = types[selectedIndex]
                prefs.gpxActivityType = chosen
                exportGpx(current, chosen, share = true)
            }
            .show()
    }

    private fun exportGpx(current: TripDetail, activityType: GpxActivityType, share: Boolean) {
        isExportingGpx = true
        btnExportGpx.isEnabled = false
        val appCtx = applicationContext
        Thread {
            val result = runCatching {
                val gpx = GpxExporter.toGpx(current, activityType)
                    ?: return@runCatching null to null
                val fileName = GpxExporter.buildFileName(current.summary)
                if (share) {
                    val file = GpxShareHelper.writeCacheExport(appCtx, fileName, gpx)
                    file to fileName
                } else {
                    val savedPath = GpxShareHelper.saveToDownloads(appCtx, fileName, gpx)
                    null to savedPath
                }
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                isExportingGpx = false
                btnExportGpx.isEnabled = (detail?.points?.size ?: 0) >= 2

                result.onFailure { err ->
                    val msg = err.localizedMessage ?: err.javaClass.simpleName
                    Toast.makeText(
                        this,
                        getString(R.string.gpx_export_failed_msg, msg),
                        Toast.LENGTH_LONG
                    ).show()
                }.onSuccess { (file, label) ->
                    if (label == null) {
                        Toast.makeText(this, R.string.gpx_too_short_msg, Toast.LENGTH_SHORT).show()
                        return@onSuccess
                    }
                    if (share && file != null) {
                        val intent = GpxShareHelper.buildShareIntent(
                            context = this,
                            file = file,
                            chooserTitle = getString(R.string.gpx_chooser_title),
                            shareSubject = current.summary.title
                        )
                        runCatching { startActivity(intent) }.onFailure {
                            Toast.makeText(this, R.string.gpx_no_share_app_msg, Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        Toast.makeText(
                            this,
                            getString(R.string.gpx_saved_msg, label),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }.start()
    }

    private fun promptSaveFlightReport(current: TripDetail) {
        val input = EditText(this).apply {
            setText(current.summary.title)
            setSelection(text.length)
            setTextColor(ContextCompat.getColor(this@TripDetailActivity, R.color.ink_primary))
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.rename_flight_report)
            .setView(input)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ ->
                repo.setFlightReport(
                    id = current.summary.id,
                    saved = true,
                    customTitle = input.text.toString()
                )
                Toast.makeText(this, R.string.flight_report_saved, Toast.LENGTH_SHORT).show()
                loadTrip()
            }
            .show()
    }

    companion object {
        const val EXTRA_TRIP_ID = "extra_trip_id"
    }
}
