// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.storage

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
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.barybht.unreel.MainActivity
import io.github.barybht.unreel.R
import io.github.barybht.unreel.core.TimeFormatting
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates starting, updating, and stopping the background extraction foreground service.
 */
interface ForegroundWorkController {
    val cancelRequests: SharedFlow<Unit>

    fun startExtractionNotification()

    fun updateProgress(done: Int, total: Int)

    fun stopExtractionNotification()
}

/**
 * Android foreground service controller hardened for Android 10–17 (API 29–37):
 * - Starts the foreground service immediately while the Activity is resumed so backgrounding the app
 *   right after tapping Extract still shows live progress.
 * - Updates notification progress directly via [NotificationManager] (throttled) instead of firing
 *   repeated `startService` intents from worker threads.
 * - Coordinates start/stop state atomically so `stopService` never races `startForegroundService`
 *   (preventing `ForegroundServiceDidNotStartInTimeException`).
 */
class AndroidForegroundWorkController(context: Context) : ForegroundWorkController {
    private val appContext: Context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lastNotifyMs = AtomicLong(0L)

    override val cancelRequests: SharedFlow<Unit> = ExtractionForegroundService.cancelEvents

    override fun startExtractionNotification() {
        ExtractionForegroundService.markExtractionActive()
        lastNotifyMs.set(0L)
        mainHandler.post {
            if (!ExtractionForegroundService.isExtractionActive()) return@post
            if (ExtractionForegroundService.isForegroundActive()) {
                postProgressNotification(done = 0, total = 0)
                return@post
            }
            val intent = Intent(appContext, ExtractionForegroundService::class.java).apply {
                action = ExtractionForegroundService.ACTION_START
            }
            ExtractionForegroundService.markStartDispatched()
            runCatching { appContext.startForegroundService(intent) }
                .onFailure { ExtractionForegroundService.clearStartDispatched() }
        }
    }

    override fun updateProgress(done: Int, total: Int) {
        ExtractionForegroundService.recordProgress(done, total)
        if (!ExtractionForegroundService.isForegroundActive()) return
        val now = SystemClock.elapsedRealtime()
        val prev = lastNotifyMs.get()
        if (prev != 0L && done < total && now - prev < PROGRESS_THROTTLE_MS) return
        if (!lastNotifyMs.compareAndSet(prev, now)) return
        postProgressNotification(done, total)
    }

    override fun stopExtractionNotification() {
        ExtractionForegroundService.markExtractionInactive()
        mainHandler.post {
            ExtractionForegroundService.requestStopIfRunning(appContext)
        }
    }

    private fun postProgressNotification(done: Int, total: Int) {
        if (!canPostNotifications()) return
        val manager = appContext.getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            val notification = ExtractionForegroundService.buildProgressNotification(appContext, done, total)
            manager.notify(ExtractionForegroundService.NOTIFICATION_ID, notification)
        }
    }

    private fun canPostNotifications(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }

    private companion object {
        const val PROGRESS_THROTTLE_MS = 250L
    }
}

/**
 * Foreground service keeping long extractions alive when the app is backgrounded or the screen turns off.
 * Uses `mediaProcessing` on Android 15+ (API 35+) and `dataSync` on Android 10–14.
 */
class ExtractionForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        activeService = this
        ensureNotificationChannel(this)
        when (intent?.action) {
            ACTION_START -> {
                val notification = buildProgressNotification(
                    context = this,
                    done = latestDone.get(),
                    total = latestTotal.get(),
                )
                val promoted = promoteToForeground(notification)
                if (!promoted || !extractionActive.get()) {
                    stopAndCleanUp()
                }
            }

            ACTION_CANCEL -> {
                if (startDispatched.get() && !foregroundActive.get()) {
                    promoteToForeground(
                        buildProgressNotification(this, done = latestDone.get(), total = latestTotal.get()),
                    )
                }
                mutableCancelEvents.tryEmit(Unit)
                stopAndCleanUp()
            }

            ACTION_STOP, null -> {
                if (startDispatched.get() && !foregroundActive.get()) {
                    promoteToForeground(
                        buildProgressNotification(this, done = latestDone.get(), total = latestTotal.get()),
                    )
                }
                stopAndCleanUp()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        mutableCancelEvents.tryEmit(Unit)
        stopAndCleanUp()
    }

    override fun onDestroy() {
        if (activeService === this) {
            activeService = null
        }
        foregroundActive.set(false)
        startDispatched.set(false)
        super.onDestroy()
    }

    /**
     * Calls [Service.startForeground] directly (API 29+) instead of `ServiceCompat.startForeground`
     * because androidx.core's API 34 bitmask (`0x40000FFF`) strips out API 35's
     * [ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING] (`0x2000`) to `0`.
     */
    private fun promoteToForeground(notification: Notification): Boolean {
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        return runCatching {
            startForeground(NOTIFICATION_ID, notification, serviceType)
            foregroundActive.set(true)
            true
        }.getOrDefault(false)
    }

    private fun stopAndCleanUp() {
        foregroundActive.set(false)
        startDispatched.set(false)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    companion object {
        const val ACTION_START = "io.github.barybht.unreel.action.START_EXTRACTION"
        const val ACTION_CANCEL = "io.github.barybht.unreel.action.CANCEL_EXTRACTION"
        const val ACTION_STOP = "io.github.barybht.unreel.action.STOP_EXTRACTION"

        const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "unreel_extraction"
        private const val REQ_OPEN = 1
        private const val REQ_CANCEL = 2

        private val extractionActive = AtomicBoolean(false)
        private val startDispatched = AtomicBoolean(false)
        private val foregroundActive = AtomicBoolean(false)
        private val latestDone = AtomicInteger(0)
        private val latestTotal = AtomicInteger(0)

        @Volatile
        private var activeService: ExtractionForegroundService? = null

        private val mutableCancelEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val cancelEvents: SharedFlow<Unit> = mutableCancelEvents.asSharedFlow()

        internal fun markExtractionActive() {
            latestDone.set(0)
            latestTotal.set(0)
            extractionActive.set(true)
        }

        internal fun markExtractionInactive() {
            extractionActive.set(false)
        }

        internal fun recordProgress(done: Int, total: Int) {
            latestDone.set(done)
            latestTotal.set(total)
        }

        internal fun isExtractionActive(): Boolean = extractionActive.get()

        internal fun markStartDispatched() {
            startDispatched.set(true)
        }

        internal fun clearStartDispatched() {
            startDispatched.set(false)
        }

        internal fun isForegroundActive(): Boolean = foregroundActive.get()

        /**
         * Stops the service directly if it has already entered the foreground. If
         * `startForegroundService` was dispatched but `onStartCommand` has not run yet,
         * `onStartCommand` sees `extractionActive == false`, promotes safely, and stops.
         */
        internal fun requestStopIfRunning(appContext: Context) {
            extractionActive.set(false)
            if (!foregroundActive.get()) return
            val service = activeService
            if (service != null) {
                service.stopAndCleanUp()
            } else {
                runCatching {
                    appContext.stopService(Intent(appContext, ExtractionForegroundService::class.java))
                }
            }
        }

        internal fun ensureNotificationChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notification_channel_extraction_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.notification_channel_extraction_desc)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }

        internal fun buildProgressNotification(context: Context, done: Int, total: Int): Notification {
            ensureNotificationChannel(context)
            val openAppIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val contentPending = PendingIntent.getActivity(
                context,
                REQ_OPEN,
                openAppIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val cancelIntent = Intent(context, ExtractionForegroundService::class.java).apply {
                action = ACTION_CANCEL
            }
            val cancelPending = PendingIntent.getService(
                context,
                REQ_CANCEL,
                cancelIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val contentText = if (total > 0) {
                context.getString(
                    R.string.notification_extracting_progress,
                    TimeFormatting.formatNumber(done),
                    TimeFormatting.formatNumber(total),
                )
            } else {
                context.getString(R.string.notification_extracting_preparing)
            }

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_movie_extract)
                .setContentTitle(context.getString(R.string.notification_extracting_title))
                .setContentText(contentText)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setContentIntent(contentPending)
                .setProgress(total.coerceAtLeast(0), done.coerceAtLeast(0), total <= 0)
                .addAction(
                    R.drawable.ic_close,
                    context.getString(R.string.action_cancel),
                    cancelPending,
                )
                .build()
        }
    }
}
