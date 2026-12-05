package com.past9.phoneaos.assist

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import com.past9.phoneaos.R
import com.past9.phoneaos.system.ForegroundGuard
import com.past9.phoneaos.voice.PlaybackMix
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.concurrent.thread

/**
 * "Listen with me": captures what OTHER apps are playing (media, games) with AudioPlaybackCapture, under the screen
 * capture consent. Calls cannot be captured, and an app may refuse. Nothing is stored. The agent's own voice is not
 * captured (it is declared as the assistant, which is not asked for here). It has its own AudioRecord: the call's
 * microphone is never touched.
 *
 * Off means off: the recording AND the screen capture consent end at once, so Android's cast indicator goes away.
 * Android's consent pop-up is skipped when [ProjectionConsent] is allowed; otherwise it asks again next time.
 */
class ListenService : Service() {
    private var projection: MediaProjection? = null
    private var record: AudioRecord? = null
    @Volatile private var running = false
    private var reader: Thread? = null
    /** Bytes of the device or screen audio actually captured: a silent capture shows up as 0. */
    @Volatile private var deviceBytes = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    private val main = Handler(Looper.getMainLooper())

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val data: Intent? = intent?.getParcelableExtra(DATA)
        if (Build.VERSION.SDK_INT < 29 || data == null || projection != null) { if (projection == null) stopSelf(); return START_NOT_STICKY }
        if (!ForegroundGuard.enter(this, ID, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) { notification() }) return START_NOT_STICKY
        state.value = true
        runCatching {
            val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, data)!!
            projection = p
            p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { stopSelf() } }, main)
            current = this
            listen()
        }.onFailure { Log.w(TAG, "could not listen: ${it.message}"); stopSelf() }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun listen() {
        val p = projection ?: return
        if (running || Build.VERSION.SDK_INT < 29) return
        runCatching {
            val config = AudioPlaybackCaptureConfiguration.Builder(p)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
            val rec = AudioRecord.Builder().setAudioPlaybackCaptureConfig(config)
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(16_000).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(12_800).build()
            record = rec
            rec.startRecording()
            val mix = PlaybackMix()
            running = true
            LiveHost.listening(mix)
            runCatching { getSystemService(NotificationManager::class.java).notify(ID, notification()) }
            reader = thread(name = "aos-listen", isDaemon = true) {
                val b = ByteArray(3200)
                while (running) {
                    val n = rec.read(b, 0, b.size)
                    if (n > 0) {
                        mix.offer(b, n)
                        deviceBytes += n.toLong()
                        if (deviceBytes == n.toLong() || deviceBytes % 32_000 < n) LiveDiag.note("device audio captured " + deviceBytes + " bytes")
                    } else runCatching { Thread.sleep(20) }
                }
            }
        }.onFailure { Log.w(TAG, "could not listen: ${it.message}"); stopSelf() }
    }

    /** Ends the recording and the capture consent. Safe to call twice. */
    private fun release() {
        val was = running
        running = false
        if (was) LiveHost.listening(null)
        runCatching { record?.stop() }
        runCatching { projection?.stop() }
        projection = null
        runCatching { reader?.join(500) }
        runCatching { record?.release() }
        record = null; reader = null
        if (current === this) current = null
    }

    override fun onDestroy() {
        release()
        state.value = false
        ForegroundGuard.left(this)
        super.onDestroy()
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.live_listen), NotificationManager.IMPORTANCE_LOW))
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.live_listen)).setContentText(getString(R.string.live_listen_on))
            .setOngoing(true).setSilent(true).build()
    }

    companion object {
        private const val TAG = "ListenService"
        private const val ID = 79
        private const val CHANNEL = "live_listen"
        private const val DATA = "data"
        val state = MutableStateFlow(false)
        val on: StateFlow<Boolean> get() = state

        @Volatile private var current: ListenService? = null

        fun consentIntent(context: Context): Intent = context.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent()
        fun start(context: Context, data: Intent) { context.startForegroundService(Intent(context, ListenService::class.java).putExtra(DATA, data)) }
        /** Listening off, now: the switch, the recording and the capture. Nothing happens when it is not running. Main thread. */
        fun stop(context: Context) {
            state.value = false
            current?.release()
            context.stopService(Intent(context, ListenService::class.java))
        }
    }
}
