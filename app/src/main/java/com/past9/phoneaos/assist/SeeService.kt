package com.past9.phoneaos.assist

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.past9.phoneaos.MainActivity
import com.past9.phoneaos.R
import com.past9.phoneaos.system.ForegroundGuard
import com.past9.phoneaos.voice.PlaybackMix
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import kotlin.concurrent.thread

/**
 * The pictures the Live agent watches: the SCREEN (MediaProjection) or the CAMERA (CameraX), in one foreground service so
 * they keep coming while he scrolls other apps and while the sheet is a bubble.
 *
 * The screen is the reason this is a service: an accessibility-screenshot path only sees what it is told to look at and
 * dies with the window; a MediaProjection keeps mirroring whatever is on screen. Nothing is recorded, nothing is stored:
 * a frame is turned into a JPEG, handed to [SeeLive] to go into the session, and dropped.
 *
 * Frames only leave here when a watch is armed ([SeeLive.tick] decides through [SeeGovernor]); with nothing armed the
 * display keeps mirroring but nothing is converted or sent, so a share with nothing to watch costs no data and no tokens.
 */
class SeeService : Service(), LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate)

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var camera: ProcessCameraProvider? = null
    private var analysis: ImageAnalysis? = null
    private var loop: Job? = null
    private var screenOn: BroadcastReceiver? = null
    private var audio: AudioRecord? = null
    private var audioMix: PlaybackMix? = null
    private var audioThread: Thread? = null

    override fun onCreate() {
        super.onCreate()
        SeeLive.attach(this)
        registry.currentState = Lifecycle.State.CREATED
        registry.currentState = Lifecycle.State.RESUMED
        // Android 29+ wants the service type at startForeground; mediaProjection must be running BEFORE the projection
        // is used, which is why the projection is opened from onStartCommand and never from the activity.
        val type = when {
            Build.VERSION.SDK_INT >= 34 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            Build.VERSION.SDK_INT >= 30 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            else -> 0
        }
        if (!ForegroundGuard.enter(this, ID, type) { notification() }) {
            Log.w(TAG, "not in the foreground: no sharing")
            stopSelf()
        }
        screenOn = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) = SeeLive.visible(interactive())
        }
        registerReceiver(screenOn, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT)
        })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { SeeLive.stopCapture(SeeStop.SAID_STOP); return START_NOT_STICKY }
        when (intent?.getStringExtra(EXTRA_MODE)) {
            MODE_CAMERA -> startCamera()
            MODE_SCREEN -> {
                val code = intent.getIntExtra(EXTRA_CODE, 0)
                val data = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_DATA, Intent::class.java) else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_DATA)
                startScreen(code, data)
            }
        }
        startTicking()
        SeeLive.visible(interactive())
        return START_NOT_STICKY
    }

    /** MediaProjection, mirroring the whole display into an ImageReader we pull from. */
    private fun startScreen(code: Int, data: Intent?) {
        if (projection != null) return
        if (code == 0 || data == null) { Log.w(TAG, "no screen consent"); SeeLive.captureFailed("Screen sharing was not allowed."); return }
        val mgr = getSystemService(MediaProjectionManager::class.java)
        val p: MediaProjection = runCatching { mgr.getMediaProjection(code, data) }.getOrNull()
            ?: run { Log.w(TAG, "projection refused"); SeeLive.captureFailed("Screen sharing was not allowed."); return }
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                // He revoked the share from the system, or the phone took it away: stop watching, say why.
                Log.i(TAG, "projection stopped by the system")
                SeeLive.captureLost()
            }
        }, Handler(mainLooper))
        val dm = resources.displayMetrics
        val w = (dm.widthPixels / 2).coerceAtLeast(360)
        val h = (dm.heightPixels / 2).coerceAtLeast(360)
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        val t = HandlerThread("aos-see-screen").also { it.start() }
        val hd = Handler(t.looper)
        r.setOnImageAvailableListener({ ir -> onImage(ir) }, hd)
        val d = runCatching {
            p.createVirtualDisplay("aos-see", w, h, dm.densityDpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, hd)
        }.getOrNull()
        if (d == null) { SeeLive.captureFailed("The screen could not be shared."); runCatching { r.close() }; return }
        projection = p; reader = r; display = d; thread = t; handler = hd
        startAudio(p)
        SeeLive.captureStarted(SeeSource.SCREEN)
        Log.i(TAG, "screen sharing at ${w}x$h")
    }

    /**
     * Every camera frame is offered here by the display driver; we only convert the ones the governor asks for, so a
     * still screen costs nothing. Everything else is closed at once (buffers are recycled, never kept).
     */
    private fun onImage(ir: ImageReader) {
        val img = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return
        try {
            if (SeeLive.wantsFrame()) shot(img)?.let { SeeLive.frame(it.jpeg, it.grid) }
        } catch (e: Exception) {
            Log.w(TAG, "frame failed: ${e.message}")
        } finally { runCatching { img.close() } }
    }

    /** The camera, through CameraX, giving JPEGs straight out of the analyser. */
    private fun startCamera() {
        if (analysis != null) return
        val f = ProcessCameraProvider.getInstance(this)
        f.addListener({
            runCatching {
                val provider = f.get()
                val sel = ResolutionSelector.Builder()
                    .setResolutionStrategy(ResolutionStrategy(android.util.Size(960, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                    .build()
                val a = ImageAnalysis.Builder()
                    .setResolutionSelector(sel)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    // CameraX 1.4 has no JPEG analyser output any more (only YUV and RGBA), so the frame arrives as RGBA
                    // and is JPEG'd here: at one frame a second that is one small conversion, and no YUV maths to get wrong.
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                a.setAnalyzer(cameraExecutor, ::onCameraFrame)
                provider.unbindAll()
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, a)
                camera = provider; analysis = a
                SeeLive.captureStarted(SeeSource.CAMERA)
                Log.i(TAG, "camera sharing")
            }.onFailure { Log.w(TAG, "camera failed: ${it.message}"); SeeLive.captureFailed("The camera could not be opened.") }
        }, mainExecutor)
    }

    private val cameraExecutor by lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }

    private fun onCameraFrame(p: ImageProxy) {
        try {
            if (!SeeLive.wantsFrame()) return
            val plane = p.planes.firstOrNull() ?: return
            val jpeg = rgbaJpeg(plane.buffer, p.width, p.height, plane.rowStride, plane.pixelStride) ?: return
            // No change check on the camera: everything it sees at one frame a second is new.
            SeeLive.frame(jpeg, null)
        } catch (e: Exception) {
            Log.w(TAG, "camera frame failed: ${e.message}")
        } finally { p.close() }
    }

    /** The loop that decides when a frame goes (the governor) and hands it to the session. 4 Hz: fine for a 1 fps cap. */
    private fun startTicking() {
        if (loop?.isActive == true) return
        loop = scope.launch {
            while (isActive) {
                runCatching { SeeLive.tick() }
                delay(250)
            }
        }
    }

    private fun interactive(): Boolean =
        (getSystemService(PowerManager::class.java))?.isInteractive ?: true

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.see_channel), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.see_channel_desc); setShowBadge(false)
            })
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, SeeService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_agent)
            .setContentTitle(getString(R.string.see_notif_title))
            .setContentText(SeeLive.view.value.let { if (it.condition.isNotBlank()) getString(R.string.see_notif_watching, it.condition) else getString(R.string.see_notif_idle) })
            .setOngoing(true).setSilent(true).setShowWhen(false)
            .setContentIntent(open)
            .addAction(0, getString(R.string.see_stop), stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    /**
     * The sound of what is on screen, under the same consent he already gave for the picture. Ayanda, 5 Dec 2026:
     * "with my earphones on, it's not hearing the audio coming from that screen, but I am sharing the screen."
     * AudioPlaybackCapture keeps what OTHER apps play and never our own voice (ours is ALLOW_CAPTURE_BY_NONE), and it
     * reaches the session the same way "Listen with me" does. Nothing is stored.
     */
    private fun startAudio(p: MediaProjection) {
        if (Build.VERSION.SDK_INT < 29 || audio != null) return
        // "Listen with me" already carries the sound: never capture it twice.
        if (ListenService.on.value) { SeeLive.shareAudio = true; LiveSight.shared.audioShared(true); return }
        runCatching {
            val config = AudioPlaybackCaptureConfiguration.Builder(p)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val rec = AudioRecord.Builder().setAudioPlaybackCaptureConfig(config)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(16_000)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(12_800).build()
            if (rec.state != AudioRecord.STATE_INITIALIZED) { runCatching { rec.release() }; return }
            val mix = PlaybackMix()
            rec.startRecording()
            audio = rec; audioMix = mix
            SeeLive.shareAudio = true
            LiveHost.listening(mix)
            LiveSight.shared.audioShared(true)
            LiveDiag.note("screen audio: capture on")
            audioThread = thread(name = "aos-see-audio", isDaemon = true) {
                val b = ByteArray(3200)
                var bytes = 0L
                while (audio === rec) {
                    val n = runCatching { rec.read(b, 0, b.size) }.getOrDefault(-1)
                    if (n > 0) {
                        mix.offer(b, n)
                        bytes += n
                        if (bytes == n.toLong() || bytes % 320_000 < n) LiveDiag.note("screen audio captured " + bytes + " bytes")
                    } else runCatching { Thread.sleep(20) }
                }
            }
        }.onFailure { Log.w(TAG, "screen audio: " + it.message); LiveDiag.note("screen audio: failed " + it.message) }
    }

    /** The sound stops with the share: nothing keeps capturing after he stops it. */
    private fun stopAudio() {
        val rec = audio
        audio = null; audioMix = null
        SeeLive.shareAudio = false
        runCatching { audioThread?.join(300) }; audioThread = null
        if (rec != null) {
            runCatching { rec.stop() }
            runCatching { rec.release() }
            runCatching { LiveHost.listening(null) }
            LiveSight.shared.audioShared(false)
            LiveDiag.note("screen audio: capture off")
        }
    }

    override fun onDestroy() {
        stopAudio()
        loop?.cancel(); loop = null
        scope.cancel()
        runCatching { screenOn?.let { unregisterReceiver(it) } }; screenOn = null
        runCatching { analysis?.clearAnalyzer() }
        runCatching { camera?.unbindAll() }
        analysis = null; camera = null
        runCatching { reader?.setOnImageAvailableListener(null, null) }
        runCatching { reader?.close() }; reader = null
        runCatching { display?.release() }; display = null
        runCatching { projection?.stop() }; projection = null
        runCatching { thread?.quitSafely() }; thread = null; handler = null
        runCatching { cameraExecutor.shutdown() }
        ForegroundGuard.left(this)
        registry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "SeeService"
        const val CHANNEL = "see_live"
        const val ID = 0x5EE1
        const val ACTION_STOP = "com.past9.phoneaos.see.STOP"
        const val EXTRA_MODE = "mode"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val MODE_SCREEN = "screen"
        const val MODE_CAMERA = "camera"

        fun screen(context: Context, code: Int, data: Intent) {
            val i = Intent(context, SeeService::class.java).putExtra(EXTRA_MODE, MODE_SCREEN).putExtra(EXTRA_CODE, code).putExtra(EXTRA_DATA, data)
            context.startForegroundService(i)
        }

        fun camera(context: Context) {
            context.startForegroundService(Intent(context, SeeService::class.java).putExtra(EXTRA_MODE, MODE_CAMERA))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SeeService::class.java))
        }

        /**
         * RGBA bytes to a JPEG of about [maxSide] px. One path for the screen and the camera: both arrive as one RGBA
         * plane with a row stride that may be padded, which is the only thing that differs between them.
         */
        fun rgbaJpeg(buffer: java.nio.ByteBuffer, w: Int, h: Int, rowStride: Int, pixelStride: Int,
                     maxSide: Int = SeeLive.MAX_SIDE, quality: Int = SeeLive.JPEG_QUALITY): ByteArray? {
            if (w <= 0 || h <= 0 || pixelStride <= 0) return null
            buffer.rewind()
            val padded = w + (rowStride - pixelStride * w) / pixelStride
            var full = Bitmap.createBitmap(padded, h, Bitmap.Config.ARGB_8888)
            runCatching { full.copyPixelsFromBuffer(buffer) }.onFailure { full.recycle(); return null }
            if (padded != w) { val c = Bitmap.createBitmap(full, 0, 0, w, h); full.recycle(); full = c }
            val scale = maxSide.toFloat() / maxOf(full.width, full.height)
            val out = if (scale < 1f) {
                val s = Bitmap.createScaledBitmap(full, (full.width * scale).toInt().coerceAtLeast(1), (full.height * scale).toInt().coerceAtLeast(1), true)
                full.recycle(); s
            } else full
            return ByteArrayOutputStream().use { bos ->
                out.compress(Bitmap.CompressFormat.JPEG, quality, bos)
                out.recycle()
                bos.toByteArray()
            }
        }

        /** A frame: the JPEG that goes to the model, and a small luma grid for the "did the screen change" check. */
        class Shot(val jpeg: ByteArray, val grid: IntArray)

        /**
         * Shrink an RGBA_8888 screen image to about [maxSide] px, JPEG it, and read a 16x16 brightness grid off the small
         * copy so the governor can tell a still screen from a moving one without decoding anything again.
         */
        fun shot(image: Image, maxSide: Int = SeeLive.MAX_SIDE, quality: Int = SeeLive.JPEG_QUALITY): Shot? {
            val plane = image.planes.firstOrNull() ?: return null
            val w = image.width; val h = image.height
            if (w <= 0 || h <= 0) return null
            val buf = plane.buffer
            buf.rewind()
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val rowPadding = rowStride - pixelStride * w
            val padded = w + if (pixelStride > 0) rowPadding / pixelStride else 0
            var full = Bitmap.createBitmap(padded, h, Bitmap.Config.ARGB_8888)
            runCatching { full.copyPixelsFromBuffer(buf) }.onFailure { full.recycle(); return null }
            if (padded != w) {
                val cropped = Bitmap.createBitmap(full, 0, 0, w, h)
                full.recycle(); full = cropped
            }
            val scale = maxSide.toFloat() / maxOf(full.width, full.height)
            val out = if (scale < 1f) {
                val s = Bitmap.createScaledBitmap(full, (full.width * scale).toInt().coerceAtLeast(1), (full.height * scale).toInt().coerceAtLeast(1), true)
                full.recycle(); s
            } else full
            val grid = SeeGrid.of(out)
            val bytes = ByteArrayOutputStream().use { bos ->
                out.compress(Bitmap.CompressFormat.JPEG, quality, bos)
                bos.toByteArray()
            }
            out.recycle()
            return Shot(bytes, grid)
        }
    }
}
