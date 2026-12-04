package com.past9.phoneaos.assist

import android.app.AppOpsManager
import android.content.Context
import android.os.Process
import android.util.Log
import com.past9.phoneaos.screen.ScreenStarter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android's "share your screen" pop-up, answered once for good. With Shizuku running, the shell allows this app's
 * PROJECT_MEDIA app-op, and Android then hands out the capture without showing the pop-up. The app-op stays after
 * Shizuku stops. Without it the pop-up cannot be skipped, so [ListenService] keeps the one consent for the day.
 */
object ProjectionConsent {
    private const val OP = "android:project_media"

    fun command(pkg: String): Array<String> = arrayOf("appops", "set", pkg, "PROJECT_MEDIA", "allow")

    fun granted(context: Context): Boolean = runCatching {
        val ops = context.getSystemService(AppOpsManager::class.java)
        @Suppress("DEPRECATION")
        ops.checkOpNoThrow(OP, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    /** Allows it through Shizuku when that is possible. True when the pop-up will not show. */
    suspend fun ensure(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (granted(context)) return@withContext true
        if (!ScreenStarter.shizukuGranted()) return@withContext false
        runCatching { ScreenStarter.shizukuExec(*command(context.packageName)) }.onFailure { Log.w("ProjectionConsent", "not allowed: ${it.message}") }
        granted(context)
    }
}
