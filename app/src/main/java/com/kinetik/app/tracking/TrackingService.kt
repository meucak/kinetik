package com.kinetik.app.tracking

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.kinetik.app.R
import com.kinetik.app.data.AppPrefs
import com.kinetik.app.data.RecordStatus
import com.kinetik.app.data.SignalSource
import com.kinetik.app.data.TrackCodec
import com.kinetik.app.data.TrackPoint
import com.kinetik.app.data.TrackingState
import com.kinetik.app.data.TripRepository
import com.kinetik.app.data.UsageMode
import com.kinetik.app.ui.LocaleHelper
import com.kinetik.app.ui.MainActivity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArraySet

object TrackingBus {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<(TrackingState) -> Unit>()
    private val finishedListeners = CopyOnWriteArraySet<(Long?) -> Unit>()

    @Volatile
    var state: TrackingState = TrackingState()
        private set

    private val routeLock = Any()
    private val routePoints = ArrayList<TrackPoint>()

    fun addListener(listener: (TrackingState) -> Unit) {
        listeners.add(listener)
        listener(state)
    }

    fun removeListener(listener: (TrackingState) -> Unit) {
        listeners.remove(listener)
    }

    fun addTripFinishedListener(listener: (Long?) -> Unit) {
        finishedListeners.add(listener)
    }

    fun removeTripFinishedListener(listener: (Long?) -> Unit) {
        finishedListeners.remove(listener)
    }

    fun updateState(newState: TrackingState) {
        state = newState
        mainHandler.post {
            listeners.forEach { it(newState) }
        }
    }

    fun appendRoutePoint(point: TrackPoint) {
        synchronized(routeLock) {
            routePoints.add(point)
        }
    }

    fun clearRoutePoints() {
        synchronized(routeLock) {
            routePoints.clear()
        }
    }

    fun snapshotRoutePoints(): List<TrackPoint> = synchronized(routeLock) {
        routePoints.toList()
    }

    fun notifyTripFinished(tripId: Long?) {
        mainHandler.post {
            finishedListeners.forEach { it(tripId) }
        }
    }
}

class TrackingService : Service() {

    private lateinit var locationManager: LocationManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var prefs: AppPrefs
    private lateinit var repo: TripRepository
    private lateinit var speedFilter: SpeedFilter

    private val mainHandler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null

    private var status: RecordStatus = RecordStatus.IDLE
    private var tripStartedAtMs: Long = 0L
    private var activeSegmentStartMs: Long = 0L
    private var accumulatedActiveMs: Long = 0L
    private var monotonicBaseOffsetMs: Long = 0L
    private var lastFilterOutput: SpeedFilter.FilterOutput? = null
    private var lastAccuracyM: Float? = null
    private var lastSignalSource: SignalSource = SignalSource.NONE
    private var lastLat: Double? = null
    private var lastLon: Double? = null
    private var lastGpsFixElapsedMs: Long = 0L
    private var lastWatchdogResetElapsedMs: Long = 0L

    private val recordedPoints = ArrayList<TrackPoint>()
    private lateinit var recoveryFile: File

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (status != RecordStatus.IDLE) {
                if (status == RecordStatus.RECORDING) {
                    speedFilter.onStaleTick(System.currentTimeMillis())
                    val nowElapsed = SystemClock.elapsedRealtime()
                    val noGpsForMs = nowElapsed - lastGpsFixElapsedMs
                    val sinceResetMs = nowElapsed - lastWatchdogResetElapsedMs
                    if (lastGpsFixElapsedMs > 0L && noGpsForMs >= GPS_WATCHDOG_TIMEOUT_MS &&
                        sinceResetMs >= GPS_WATCHDOG_TIMEOUT_MS
                    ) {
                        lastWatchdogResetElapsedMs = nowElapsed
                        acquireWakeLock()
                        requestLocationFixes()
                    }
                }
                publishState()
                updateNotification()
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    private val gpsListener = createProviderListener(SpeedFilter.ProviderKind.GPS)
    private val fusedListener = createProviderListener(SpeedFilter.ProviderKind.FUSED)
    private val networkListener = createProviderListener(SpeedFilter.ProviderKind.NETWORK)

    private fun createProviderListener(kind: SpeedFilter.ProviderKind): LocationListener =
        object : LocationListener {
            override fun onLocationChanged(location: Location) {
                handleLocation(location, kind)
            }

            @Deprecated("Deprecated in Android")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }

    private fun handleLocation(location: Location, providerKind: SpeedFilter.ProviderKind) {
        val acc = if (location.hasAccuracy()) location.accuracy else 99f
        val nowElapsed = SystemClock.elapsedRealtime()
        if (providerKind == SpeedFilter.ProviderKind.GPS && acc <= 25f) {
            lastGpsFixElapsedMs = nowElapsed
        }

        // Update UI indicator: always show GPS if fresh, otherwise show incoming provider
        val mappedSource = when (providerKind) {
            SpeedFilter.ProviderKind.GPS -> SignalSource.GPS
            SpeedFilter.ProviderKind.FUSED -> SignalSource.FUSED
            SpeedFilter.ProviderKind.NETWORK -> SignalSource.NETWORK
        }
        val gpsFresh = lastGpsFixElapsedMs > 0L && (nowElapsed - lastGpsFixElapsedMs) <= 8_000L
        if (providerKind == SpeedFilter.ProviderKind.GPS || !gpsFresh) {
            lastAccuracyM = if (location.hasAccuracy()) location.accuracy else null
            lastSignalSource = mappedSource
            lastLat = location.latitude
            lastLon = location.longitude
        }

        if (status != RecordStatus.RECORDING) {
            publishState()
            return
        }

        syncSpeedFilterConfig()
        val doppler = if (location.hasSpeed()) location.speed else null
        val speedAcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasSpeedAccuracy()) {
            location.speedAccuracyMetersPerSecond
        } else {
            null
        }
        val fixMs = if (location.elapsedRealtimeNanos > 0L) {
            monotonicBaseOffsetMs + (location.elapsedRealtimeNanos / 1_000_000L)
        } else {
            System.currentTimeMillis()
        }
        val out = speedFilter.onSample(
            SpeedFilter.SampleInput(
                timestampMs = fixMs,
                lat = location.latitude,
                lon = location.longitude,
                accuracyM = acc,
                dopplerSpeedMps = doppler,
                speedAccuracyMps = speedAcc,
                providerKind = providerKind
            )
        )
        if (out.accepted) {
            lastFilterOutput = out
            val pt = out.point
            if (pt != null) {
                recordedPoints.add(pt)
                TrackingBus.appendRoutePoint(pt)
                runCatching { TrackCodec.appendPointToStream(recoveryFile, pt) }
            }
            if (providerKind == SpeedFilter.ProviderKind.GPS && acc <= 25f) {
                lastGpsFixElapsedMs = nowElapsed
            }
            lastAccuracyM = if (location.hasAccuracy()) location.accuracy else null
            lastSignalSource = mappedSource
            lastLat = location.latitude
            lastLon = location.longitude
        }
        publishState()
    }

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        prefs = AppPrefs(this)
        repo = TripRepository(this)
        speedFilter = SpeedFilter(
            autoPauseEnabled = prefs.autoPauseEnabled,
            calibrationFactor = prefs.calibrationFactor,
            deadzoneKmh = prefs.deadzoneKmh,
            smoothingProfile = prefs.smoothingProfile
        )
        recoveryFile = File(filesDir, RECOVERY_FILE_NAME)
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            if (status == RecordStatus.IDLE && prefs.activeSessionRecording && recoveryFile.exists()) {
                resumeAfterProcessRestart()
            } else if (status == RecordStatus.IDLE) {
                stopSelf()
            }
            return START_STICKY
        }
        when (intent.action) {
            ACTION_START -> startRecording()
            ACTION_TOGGLE_PAUSE -> togglePause()
            ACTION_STOP -> stopAndSave()
            ACTION_REFRESH_SETTINGS -> {
                if (status != RecordStatus.IDLE) {
                    syncSpeedFilterConfig()
                    if (status == RecordStatus.RECORDING) {
                        requestLocationFixes()
                    }
                    publishState()
                } else {
                    stopSelf()
                }
            }
            ACTION_REFRESH_LOCALE -> {
                ensureChannel()
                if (status != RecordStatus.IDLE) {
                    updateNotification()
                } else {
                    stopSelf()
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        isServiceRunning = false
        mainHandler.removeCallbacks(tickRunnable)
        removeAllLocationUpdates()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun startRecording() {
        if (status != RecordStatus.IDLE) return

        val hasFine = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine) {
            stopSelf()
            return
        }

        syncSpeedFilterConfig()
        speedFilter.reset()
        recordedPoints.clear()
        TrackingBus.clearRoutePoints()
        if (recoveryFile.exists()) recoveryFile.delete()

        val now = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        monotonicBaseOffsetMs = now - (SystemClock.elapsedRealtimeNanos() / 1_000_000L)
        tripStartedAtMs = now
        activeSegmentStartMs = now
        accumulatedActiveMs = 0L
        lastFilterOutput = null
        lastGpsFixElapsedMs = nowElapsed
        lastWatchdogResetElapsedMs = nowElapsed
        status = RecordStatus.RECORDING
        isServiceRunning = true
        prefs.activeSessionRecording = true
        prefs.activeSessionStartedAtMs = now

        acquireWakeLock()
        beginForeground()

        requestLocationFixes()
        mainHandler.removeCallbacks(tickRunnable)
        mainHandler.postDelayed(tickRunnable, 1000L)
        publishState()
    }

    private fun resumeAfterProcessRestart() {
        val hasFine = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine) {
            prefs.activeSessionRecording = false
            stopSelf()
            return
        }

        val recovered = runCatching { TrackCodec.readRecoveryStream(recoveryFile) }.getOrDefault(emptyList())
        syncSpeedFilterConfig()
        speedFilter.restoreFromRecovery(recovered)

        recordedPoints.clear()
        recordedPoints.addAll(recovered)
        TrackingBus.clearRoutePoints()
        recovered.forEach { TrackingBus.appendRoutePoint(it) }

        val now = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        monotonicBaseOffsetMs = now - (SystemClock.elapsedRealtimeNanos() / 1_000_000L)
        val startedAt = prefs.activeSessionStartedAtMs.takeIf { it > 0L }
            ?: recovered.firstOrNull()?.timestampMs
            ?: now
        tripStartedAtMs = startedAt
        accumulatedActiveMs = (now - startedAt).coerceAtLeast(0L)
        activeSegmentStartMs = now
        lastGpsFixElapsedMs = nowElapsed
        lastWatchdogResetElapsedMs = nowElapsed
        lastFilterOutput = recovered.lastOrNull()?.let { last ->
            SpeedFilter.FilterOutput(
                accepted = true,
                displaySpeedKmh = 0f,
                rawFilteredSpeedKmh = last.speedKmh,
                point = last,
                distanceM = speedFilterDistanceFrom(recovered),
                elapsedMs = accumulatedActiveMs,
                movingMs = recoveredMovingMs(recovered),
                avgSpeedKmh = speedFilter.currentAvgSpeedKmh(),
                maxSpeedKmh = recoveredMaxSpeed(recovered)
            )
        }
        status = RecordStatus.RECORDING
        isServiceRunning = true

        acquireWakeLock()
        beginForeground()
        requestLocationFixes()
        mainHandler.removeCallbacks(tickRunnable)
        mainHandler.postDelayed(tickRunnable, 1000L)
        publishState()
    }

    private fun beginForeground() {
        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }
    }

    private fun togglePause() {
        val now = System.currentTimeMillis()
        when (status) {
            RecordStatus.RECORDING -> {
                accumulatedActiveMs += (now - activeSegmentStartMs).coerceAtLeast(0L)
                status = RecordStatus.PAUSED
                speedFilter.onPause(now)
            }
            RecordStatus.PAUSED -> {
                activeSegmentStartMs = now
                status = RecordStatus.RECORDING
                speedFilter.onResume(now)
            }
            RecordStatus.IDLE -> return
        }
        publishState()
        updateNotification()
    }

    private fun stopAndSave() {
        if (status == RecordStatus.IDLE) {
            stopSelf()
            return
        }

        val now = System.currentTimeMillis()
        val totalActiveMs = if (status == RecordStatus.RECORDING) {
            accumulatedActiveMs + (now - activeSegmentStartMs).coerceAtLeast(0L)
        } else {
            accumulatedActiveMs
        }

        mainHandler.removeCallbacks(tickRunnable)
        removeAllLocationUpdates()

        val out = lastFilterOutput
        val distanceM = out?.distanceM ?: 0.0
        val movingMs = out?.movingMs ?: 0L
        val maxKmh = out?.maxSpeedKmh ?: 0f
        val avgKmh = out?.avgSpeedKmh ?: 0f

        var savedId: Long? = null
        if (recordedPoints.size >= 2 || totalActiveMs >= 3000L) {
            val locCtx = LocaleHelper.wrapContext(this, prefs.languageTag)
            val dateStr = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()).format(Date(tripStartedAtMs))
            val title = locCtx.getString(R.string.default_trip_title, dateStr)
            savedId = repo.saveFinishedTrip(
                points = recordedPoints.toList(),
                startedAtMs = tripStartedAtMs,
                endedAtMs = now,
                durationMs = totalActiveMs,
                movingDurationMs = movingMs,
                distanceM = distanceM,
                avgSpeedKmh = avgKmh,
                maxSpeedKmh = maxKmh,
                defaultTitle = title
            )
        }

        if (recoveryFile.exists()) recoveryFile.delete()
        prefs.activeSessionRecording = false
        prefs.activeSessionStartedAtMs = 0L
        isServiceRunning = false
        recordedPoints.clear()
        TrackingBus.clearRoutePoints()
        status = RecordStatus.IDLE
        lastFilterOutput = null
        TrackingBus.updateState(
            TrackingState(
                status = RecordStatus.IDLE,
                accuracyM = lastAccuracyM,
                signalSource = lastSignalSource,
                lastLat = lastLat,
                lastLon = lastLon
            )
        )
        TrackingBus.notifyTripFinished(savedId)

        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun syncSpeedFilterConfig() {
        speedFilter.autoPauseEnabled = prefs.autoPauseEnabled
        speedFilter.calibrationFactor = prefs.calibrationFactor
        speedFilter.deadzoneKmh = prefs.deadzoneKmh
        speedFilter.smoothingProfile = prefs.smoothingProfile
    }

    private fun removeAllLocationUpdates() {
        runCatching { locationManager.removeUpdates(gpsListener) }
        runCatching { locationManager.removeUpdates(fusedListener) }
        runCatching { locationManager.removeUpdates(networkListener) }
    }

    private fun requestLocationFixes() {
        try {
            removeAllLocationUpdates()
            val minTimeMs = if (prefs.usageMode == UsageMode.ACTIVE) 500L else 1000L
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    minTimeMs,
                    0f,
                    gpsListener,
                    Looper.getMainLooper()
                )
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                locationManager.allProviders.contains(LocationManager.FUSED_PROVIDER)
            ) {
                runCatching {
                    locationManager.requestLocationUpdates(
                        LocationManager.FUSED_PROVIDER,
                        3000L,
                        10f,
                        fusedListener,
                        Looper.getMainLooper()
                    )
                }
            }
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                runCatching {
                    locationManager.requestLocationUpdates(
                        LocationManager.NETWORK_PROVIDER,
                        5000L,
                        25f,
                        networkListener,
                        Looper.getMainLooper()
                    )
                }
            }
        } catch (_: SecurityException) {
            stopAndSave()
        }
    }

    private fun currentElapsedMs(): Long {
        return when (status) {
            RecordStatus.IDLE -> 0L
            RecordStatus.PAUSED -> accumulatedActiveMs
            RecordStatus.RECORDING -> accumulatedActiveMs + (System.currentTimeMillis() - activeSegmentStartMs).coerceAtLeast(0L)
        }
    }

    private fun publishState() {
        val out = lastFilterOutput
        val elapsed = currentElapsedMs()
        val liveSpeed = if (status == RecordStatus.RECORDING) speedFilter.currentDisplaySpeedKmh() else 0f
        TrackingBus.updateState(
            TrackingState(
                status = status,
                liveSpeedKmh = liveSpeed,
                distanceM = out?.distanceM ?: 0.0,
                elapsedMs = elapsed,
                movingMs = out?.movingMs ?: 0L,
                avgSpeedKmh = out?.avgSpeedKmh ?: 0f,
                maxSpeedKmh = out?.maxSpeedKmh ?: 0f,
                accuracyM = lastAccuracyM,
                signalSource = lastSignalSource,
                lastLat = lastLat,
                lastLon = lastLon
            )
        )
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val locCtx = LocaleHelper.wrapContext(this, prefs.languageTag)
            val channel = NotificationChannel(
                CHANNEL_ID,
                locCtx.getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun updateNotification() {
        notificationManager.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val locCtx = LocaleHelper.wrapContext(this, prefs.languageTag)
        val st = TrackingBus.state
        val isPaused = status == RecordStatus.PAUSED

        val title = locCtx.getString(
            if (isPaused) R.string.notif_title_paused else R.string.notif_title_recording
        )
        val speedText = String.format(Locale.US, "%.1f km/h", st.liveSpeedKmh)
        val distText = formatDistance(st.distanceM)
        val timeText = formatDuration(currentElapsedMs())
        val content = "$speedText · $distText · $timeText"

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, TrackingService::class.java).setAction(ACTION_TOGGLE_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, TrackingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseLabel = locCtx.getString(
            if (isPaused) R.string.notif_action_resume else R.string.notif_action_pause
        )
        val stopLabel = locCtx.getString(R.string.notif_action_stop)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notif_speed)
            .setContentTitle(title)
            .setContentText(content)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                if (isPaused) R.drawable.ic_play else R.drawable.ic_pause,
                pauseLabel,
                pauseIntent
            )
            .addAction(R.drawable.ic_stop, stopLabel, stopIntent)
            .build()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Kinetik::GpsTracking").apply {
            setReferenceCounted(false)
            acquire(12L * 3600L * 1000L)
        }
    }

    private fun speedFilterDistanceFrom(points: List<TrackPoint>): Double {
        var dist = 0.0
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            val dt = (b.timestampMs - a.timestampMs).coerceAtLeast(0L)
            if (a.isMoving || b.isMoving) {
                val step = SpeedFilter.haversineMeters(a.lat, a.lon, b.lat, b.lon)
                if (dt == 0L || step / (dt / 1000.0) <= 60.0) {
                    dist += step
                }
            }
        }
        return dist
    }

    private fun recoveredMovingMs(points: List<TrackPoint>): Long {
        var moving = 0L
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            val dt = (b.timestampMs - a.timestampMs).coerceAtLeast(0L)
            if (a.isMoving || b.isMoving) {
                val step = SpeedFilter.haversineMeters(a.lat, a.lon, b.lat, b.lon)
                if (dt == 0L || step / (dt / 1000.0) <= 60.0) {
                    moving += dt
                }
            }
        }
        return moving
    }

    private fun recoveredMaxSpeed(points: List<TrackPoint>): Float {
        var maxKmh = 0f
        for (pt in points) {
            if (!pt.isCoarse && !pt.isReconstructed && pt.isMoving && pt.speedKmh > maxKmh) {
                maxKmh = pt.speedKmh
            }
        }
        return maxKmh
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    companion object {
        @Volatile
        var isServiceRunning: Boolean = false
            private set

        const val ACTION_START = "com.kinetik.app.ACTION_START"
        const val ACTION_TOGGLE_PAUSE = "com.kinetik.app.ACTION_TOGGLE_PAUSE"
        const val ACTION_STOP = "com.kinetik.app.ACTION_STOP"
        const val ACTION_REFRESH_LOCALE = "com.kinetik.app.ACTION_REFRESH_LOCALE"
        const val ACTION_REFRESH_SETTINGS = "com.kinetik.app.ACTION_REFRESH_SETTINGS"
        const val RECOVERY_FILE_NAME = "active_trip.tmp"

        private const val CHANNEL_ID = "kinetik_recording"
        private const val NOTIFICATION_ID = 4107
        private const val GPS_WATCHDOG_TIMEOUT_MS = 20_000L

        fun sendAction(context: Context, action: String) {
            val intent = Intent(context, TrackingService::class.java).setAction(action)
            if (action == ACTION_START) {
                ContextCompat.startForegroundService(context, intent)
            } else {
                context.startService(intent)
            }
        }

        fun recoverOrphanedTripIfAny(context: Context) {
            if (isServiceRunning || TrackingBus.state.status != RecordStatus.IDLE) return
            val prefs = AppPrefs(context)
            val file = File(context.filesDir, RECOVERY_FILE_NAME)
            if (!file.exists()) {
                prefs.activeSessionRecording = false
                prefs.activeSessionStartedAtMs = 0L
                return
            }
            val points = runCatching { TrackCodec.readRecoveryStream(file) }.getOrDefault(emptyList())
            if (points.size >= 2) {
                var dist = 0.0
                var movingMs = 0L
                var maxKmh = 0f
                for (i in 0 until points.size - 1) {
                    val a = points[i]
                    val b = points[i + 1]
                    val dt = (b.timestampMs - a.timestampMs).coerceAtLeast(0L)
                    if (a.isMoving || b.isMoving) {
                        val step = SpeedFilter.haversineMeters(a.lat, a.lon, b.lat, b.lon)
                        if (dt == 0L || step / (dt / 1000.0) <= 60.0) {
                            dist += step
                            movingMs += dt
                        }
                    }
                    if (!b.isCoarse && !b.isReconstructed && b.speedKmh > maxKmh) maxKmh = b.speedKmh
                }
                val startMs = points.first().timestampMs
                val endMs = points.last().timestampMs
                val durationMs = (endMs - startMs).coerceAtLeast(0L)
                val avgKmh = if (movingMs >= 1000L) ((dist / (movingMs / 1000.0)) * 3.6).toFloat() else 0f
                val dateStr = SimpleDateFormat("dd MMM HH:mm", Locale.getDefault()).format(Date(startMs))
                val title = context.getString(R.string.default_trip_title, dateStr)
                TripRepository(context).saveFinishedTrip(
                    points = points,
                    startedAtMs = startMs,
                    endedAtMs = endMs,
                    durationMs = durationMs,
                    movingDurationMs = movingMs,
                    distanceM = dist,
                    avgSpeedKmh = avgKmh,
                    maxSpeedKmh = maxKmh,
                    defaultTitle = title
                )
            }
            file.delete()
            prefs.activeSessionRecording = false
            prefs.activeSessionStartedAtMs = 0L
        }

        fun formatDistance(meters: Double): String {
            return if (meters < 1000.0) {
                String.format(Locale.US, "%.0f m", meters)
            } else {
                String.format(Locale.US, "%.2f km", meters / 1000.0)
            }
        }

        fun formatDuration(ms: Long): String {
            val totalSec = (ms / 1000L).coerceAtLeast(0L)
            val h = totalSec / 3600L
            val m = (totalSec % 3600L) / 60L
            val s = totalSec % 60L
            return if (h > 0L) {
                String.format(Locale.US, "%d:%02d:%02d", h, m, s)
            } else {
                String.format(Locale.US, "%02d:%02d", m, s)
            }
        }
    }
}
