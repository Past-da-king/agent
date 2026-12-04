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
 * captured (it is declared as the assistant, which is not asked for here).
 *
 * Android's consent pop-up: with [ProjectionConsent] allowed it never shows. Without it, switching listening off (or
 * ending the call) only stops the recording and keeps the consent until midnight, so it is asked once a day at most.
 */
class ListenService : Service() {
    private var projection: MediaProjection? = null
    private var record: AudioRecord? = null
    @Volatile private var running = false
    private var reader: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    private val main = Handler(Looper.getMainLooper())
    private val dayOver = Runnable { stopSelf() }

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> { pause(); if (projection == null || ProjectionConsent.granted(this)) stopSelf(); return START_NOT_STICKY }
            ACTION_RESUME -> { if (projection == null) stopSelf() else listen(); return START_NOT_STICKY }
        }
        val data: Intent? = intent?.getParcelableExtra(DATA)
        if (Build.VERSION.SDK_INT < 29 || data == null || running) { if (!running && projection == null) stopSelf(); return START_NOT_STICKY }
        if (!ForegroundGuard.enter(this, ID, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) { notification() }) return START_NOT_STICKY
        runCatching {
            val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, data)!!
            projection = p
            ready = true
            p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { ready = false; stopSelf() } }, main)
            main.removeCallbacks(dayOver)
            main.postDelayed(dayOver, untilMidnight(System.currentTimeMillis()))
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
            state.value = true
            LiveHost.listening(mix)
            runCatching { getSystemService(NotificationManager::class.java).notify(ID, notification()) }
            reader = thread(name = "aos-listen", isDaemon = true) {
                val b = ByteArray(3200)
                while (running) { val n = rec.read(b, 0, b.size); if (n > 0) mix.offer(b, n) else runCatching { Thread.sleep(20) } }
            }
        }.onFailure { Log.w(TAG, "could not listen: ${it.message}"); stopSelf() }
    }

    /** Stops recording; the consent stays. */
    private fun pause() {
        val was = running
        running = false
        state.value = false
        if (was) LiveHost.listening(null)
        runCatching { record?.stop() }
        runCatching { reader?.join(500) }
        runCatching { record?.release() }
        record = null; reader = null
        if (was && ready) runCatching { getSystemService(NotificationManager::class.java).notify(ID, notification()) }
    }

    override fun onDestroy() {
        pause()
        ready = false
        main.removeCallbacks(dayOver)
        runCatching { projection?.stop() }
        projection = null
        ForegroundGuard.left(this)
        super.onDestroy()
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.live_listen), NotificationManager.IMPORTANCE_LOW))
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.live_listen)).setContentText(getString(if (running) R.string.live_listen_on else R.string.live_listen_off))
            .setOngoing(true).setSilent(true).build()
    }

    companion object {
        private const val TAG = "ListenService"
        private const val ID = 79
        private const val CHANNEL = "live_listen"
        private const val DATA = "data"
        val state = MutableStateFlow(false)
        val on: StateFlow<Boolean> get() = state

        private const val ACTION_PAUSE = "com.past9.phoneaos.listen.PAUSE"
        private const val ACTION_RESUME = "com.past9.phoneaos.listen.RESUME"
        /** The consent is already held: listening can start again with nothing to ask. */
        @Volatile var ready = false
            private set

        fun untilMidnight(now: Long): Long = java.util.Calendar.getInstance().run {
            timeInMillis = now
            add(java.util.Calendar.DAY_OF_YEAR, 1)
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
            timeInMillis - now
        }

        fun consentIntent(context: Context): Intent = context.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent()
        fun start(context: Context, data: Intent) { context.startForegroundService(Intent(context, ListenService::class.java).putExtra(DATA, data)) }
        fun resume(context: Context) { runCatching { context.startService(Intent(context, ListenService::class.java).setAction(ACTION_RESUME)) } }
        /** Listening off. Nothing happens when the service is not running. */
        fun pause(context: Context) {
            if (ready) runCatching { context.startService(Intent(context, ListenService::class.java).setAction(ACTION_PAUSE)) }
            else context.stopService(Intent(context, ListenService::class.java))
        }
    }
}
