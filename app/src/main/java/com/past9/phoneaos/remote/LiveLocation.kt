package com.past9.phoneaos.remote

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.past9.phoneaos.agent.Tool
import com.past9.phoneaos.agent.ToolContext
import com.past9.phoneaos.agent.ToolSpec
import com.past9.phoneaos.agent.int
import com.past9.phoneaos.agent.schema
import com.past9.phoneaos.agent.str
import com.past9.phoneaos.system.AndroidPhone
import com.past9.phoneaos.system.ForegroundGuard
import com.past9.phoneaos.system.PermissionBroker
import com.past9.phoneaos.tools.PhoneLocation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.time.Instant

/** State is process-local: Android never silently resumes tracking after process death. */
object LiveLocation {
    @Volatile var session: RemoteSession? = null
    @Volatile var ready: CompletableDeferred<String>? = null
    @Volatile var brainId: String? = null
    @Volatile var reason: String = ""
    fun bounds(interval: Int, minutes: Int) = interval.coerceIn(1, 60) to minutes.coerceIn(1, 120)
}

class LiveLocationStartTool(private val context: Context, private val session: RemoteSession?) : Tool {
    override val spec = ToolSpec("location_live_start", "Start a visible, time-limited live location stream to this linked computer.", schema(emptyList(),
        "interval_s" to int("Update interval in seconds, default 5 (1 to 60); also updates after 10 metres"), "minutes" to int("Duration in minutes, default 15 (1 to 120)"), "reason" to str("Why live location is needed")))
    override suspend fun run(input: JSONObject, ctx: ToolContext): String {
        val link = session ?: error("A connected computer is required.")
        if (!PermissionBroker.granted(context, PhoneLocation.FOREGROUND)) error("Location permission is not granted.")
        if (!PhoneLocation.onScreen() && !PhoneLocation.hasBackground(context)) error("Background location permission is not granted.")
        val brainId = (link.state.value as? LinkState.Connected)?.brain?.id ?: error("The linked computer is disconnected.")
        val (interval, minutes) = LiveLocation.bounds(input.optInt("interval_s", 5), input.optInt("minutes", 15))
        val ready = CompletableDeferred<String>()
        synchronized(LiveLocation) {
            if (LiveLocation.session != null || ForegroundGuard.isUp(LiveLocationService::class.java)) error("Live location is already running or stopping. Stop it before starting again.")
            LiveLocation.session = link; LiveLocation.brainId = brainId; LiveLocation.reason = input.optString("reason").trim().take(100); LiveLocation.ready = ready
        }
        val intent = Intent(context, LiveLocationService::class.java).putExtra("interval", interval).putExtra("minutes", minutes)
        if (!ForegroundGuard.start(context, LiveLocationService::class.java, intent)) { LiveLocation.session = null; error("Android refused to start the location service.") }
        val answer = withTimeoutOrNull(10_000) { ready.await() } ?: run { LiveLocation.session = null; ForegroundGuard.stop(context, LiveLocationService::class.java); error("Location service did not start in time.") }
        if (answer != "started") error(answer)
        return "Live location started for $minutes minutes, every $interval seconds or 10 metres. The phone shows a Stop action."
    }
}

class LiveLocationStopTool(private val context: Context) : Tool {
    override val spec = ToolSpec("location_live_stop", "Stop the live location stream on this phone.", schema())
    override suspend fun run(input: JSONObject, ctx: ToolContext): String { LiveLocation.session = null; ForegroundGuard.stop(context, LiveLocationService::class.java); return "Live location stopped." }
}

class LiveLocationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val fused by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private var callback: LocationCallback? = null
    private var distanceCallback: LocationCallback? = null
    private var lastFixNanos = 0L
    private var heldSession: RemoteSession? = null
    private var lease: InFlight.Lease? = null
    private var timer: kotlinx.coroutines.Job? = null
    private var sending: kotlinx.coroutines.Job? = null
    private val pending = ArrayDeque<JSONObject>()
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onCreate() {
        super.onCreate()
        if (!ForegroundGuard.enter(this, 9441, if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0) { notification() }) {
            LiveLocation.ready?.complete("Android refused the location foreground service.")
        }
    }
    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == "stop" || LiveLocation.session == null) { LiveLocation.session = null; stopSelf(); return START_NOT_STICKY }
        callback?.let { fused.removeLocationUpdates(it) }; distanceCallback?.let { fused.removeLocationUpdates(it) }; timer?.cancel()
        val activeSession = LiveLocation.session ?: run { stopSelf(); return START_NOT_STICKY }
        try { heldSession = activeSession; lease = activeSession.jobStarted() } catch (e: Exception) { LiveLocation.ready?.complete("Could not keep the device connection open: ${e.message}"); stopSelf(); return START_NOT_STICKY }
        val (interval, minutes) = LiveLocation.bounds(intent.getIntExtra("interval", 5), intent.getIntExtra("minutes", 15))
        runCatching { NotificationManagerCompat.from(this).notify(9441, notification()) }
        runCatching { getSystemService(AlarmManager::class.java).setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + minutes * 60_000L, stopIntent()) }
        val cb = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                val session = LiveLocation.session ?: return
                val brain = (session.state.value as? LinkState.Connected)?.brain?.id
                if (brain != null && brain != LiveLocation.brainId) { LiveLocation.session = null; stopSelf(); return }
                if (!DeviceTools.allowed(this@LiveLocationService, "location")) { LiveLocation.session = null; stopSelf(); return }
                for (location in result.locations) {
                    if (location.elapsedRealtimeNanos <= lastFixNanos) continue
                    lastFixNanos = location.elapsedRealtimeNanos
                    val payload = JSONObject().put("event_id", java.util.UUID.randomUUID().toString()).put("lat", location.latitude).put("lng", location.longitude)
                        .put("accuracy_m", if (location.hasAccuracy()) location.accuracy.toDouble() else JSONObject.NULL)
                        .put("speed_kmh", if (location.hasSpeed()) location.speed * 3.6 else JSONObject.NULL)
                        .put("bearing", if (location.hasBearing()) location.bearing.toDouble() else JSONObject.NULL)
                        .put("timestamp", Instant.ofEpochMilli(location.time).toString())
                    if (pending.size >= 15_000) pending.removeFirst()
                    pending.addLast(payload)
                }
                if (sending?.isActive != true) sending = scope.launch {
                    while (pending.isNotEmpty() && LiveLocation.session === session && (session.state.value as? LinkState.Connected)?.brain?.id == LiveLocation.brainId) {
                        val sent = runCatching { session.call("device.location_live", listOf(pending.first()), 10_000) }.isSuccess
                        if (!sent) break
                        pending.removeFirst()
                    }
                }
            }
        }
        callback = cb
        val distanceCb = object : LocationCallback() { override fun onLocationResult(result: LocationResult) = cb.onLocationResult(result) }
        distanceCallback = distanceCb
        try {
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, interval * 1000L).setMinUpdateIntervalMillis(interval * 1000L).setMaxUpdateAgeMillis(0).setDurationMillis(minutes * 60_000L).build()
            val moving = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_000L).setMinUpdateIntervalMillis(1_000L)
                .setMinUpdateDistanceMeters(10f).setMaxUpdateAgeMillis(0).setDurationMillis(minutes * 60_000L).build()
            var started = 0
            fun ready() { started++; if (started == 2) LiveLocation.ready?.complete("started") }
            fun failed(e: Exception) { LiveLocation.ready?.complete("Location updates failed: ${e.message}"); stopSelf() }
            fused.requestLocationUpdates(request, cb, Looper.getMainLooper()).addOnSuccessListener { ready() }.addOnFailureListener { failed(it) }
            fused.requestLocationUpdates(moving, distanceCb, Looper.getMainLooper()).addOnSuccessListener { ready() }.addOnFailureListener { failed(it) }
            timer = scope.launch { delay(minutes * 60_000L); LiveLocation.session = null; stopSelf() }
        } catch (e: Exception) { LiveLocation.ready?.complete("Location updates failed: ${e.message}"); stopSelf() }
        return START_NOT_STICKY
    }
    override fun onDestroy() { lease?.let { heldSession?.jobEnded(it) }; lease = null; heldSession = null; runCatching { getSystemService(AlarmManager::class.java).cancel(stopIntent()) }; callback?.let { fused.removeLocationUpdates(it) }; distanceCallback?.let { fused.removeLocationUpdates(it) }; timer?.cancel(); LiveLocation.session = null; scope.cancel(); ForegroundGuard.left(this); super.onDestroy() }
    private fun stopIntent(): PendingIntent = PendingIntent.getService(this, 9442, Intent(this, LiveLocationService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun notification(): Notification {
        val stop = stopIntent()
        return NotificationCompat.Builder(this, AndroidPhone.CH_WORK).setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Live location is on").setContentText(LiveLocation.reason.ifBlank { "Your agent can see your current location." })
            .setOngoing(true).addAction(0, "Stop", stop).build()
    }
}
