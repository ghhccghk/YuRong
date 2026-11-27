package top.ghhccghk.yadea

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.annotation.MainThread
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import top.ghhccghk.yadea.mirror.NavigationMirrorSource
import top.ghhccghk.yadea.mirror.source.AndroidFrameSourceFactory.NavigationForegroundLease

class NavigationProjectionService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var servedLease: Lease? = null
    private var lastStartId = 0

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        runningService = this
        val lease = requestedLease?.takeUnless { it.isClosed }
        servedLease = lease
        try {
            val notification = buildNotification(lease?.source)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            // Even a canceled start must enter foreground once to satisfy the system's start request.
            if (lease == null || lease.isClosed) {
                stopIfIdle()
            } else {
                acquireWakeLock()
                lease.ready.complete(Unit)
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not start navigation foreground service", error)
            if (requestedLease === lease) requestedLease = null
            stopIfIdle()
            lease?.fail("无法保持车联在后台运行，请返回应用后重试")
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        releaseWakeLock()
        if (runningService === this) runningService = null
        servedLease?.let { lease ->
            if (requestedLease === lease) {
                requestedLease = null
                lease.fail("车联后台服务已停止，请重新开启预览或投屏")
            }
        }
        servedLease = null
        super.onDestroy()
    }

    @SuppressLint("WakelockTimeout") // Navigation may run for hours. The session owns the wake lock.
    private fun acquireWakeLock() {
        if (wakeLock != null) return
        val powerManager = checkNotNull(getSystemService(PowerManager::class.java))
        val lock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:NavigationProjection")
        lock.setReferenceCounted(false)
        lock.acquire()
        wakeLock = lock
        Log.i(TAG, "Navigation wake lock acquired")
    }

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        wakeLock = null
        if (lock.isHeld) lock.release()
        Log.i(TAG, "Navigation wake lock released")
    }

    private fun stopIfIdle() {
        if (requestedLease?.isClosed == false) return
        releaseWakeLock()
        if (stopSelfResult(lastStartId)) stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun buildNotification(source: NavigationMirrorSource?): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "车联导航", NotificationManager.IMPORTANCE_LOW),
            )
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        val openApp = PendingIntent.getActivity(
            this,
            NOTIFICATION_ID,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = when (source) {
            NavigationMirrorSource.CarWith -> "CarWith 导航"
            NavigationMirrorSource.CarLifePlus -> "CarLife+ 导航"
            else -> "车联导航"
        }
        return builder
            .setContentTitle(title)
            .setContentText("正在保持车联导航运行")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(openApp)
            .setOngoing(true)
            .build()
    }

    private class Lease(
        val source: NavigationMirrorSource,
        private val onServiceLost: (String) -> Unit,
    ) : NavigationForegroundLease {
        val ready = CompletableDeferred<Unit>()
        private val closed = AtomicBoolean()
        val isClosed: Boolean get() = closed.get()

        override suspend fun awaitReady() {
            check(withTimeoutOrNull(READY_TIMEOUT_MS) { ready.await() } != null) {
                "车联后台服务启动超时，请返回应用后重试"
            }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            ready.cancel()
            if (Looper.myLooper() == Looper.getMainLooper()) clear(this)
            else mainHandler.post { clear(this) }
        }

        fun fail(message: String) {
            if (closed.compareAndSet(false, true) && !ready.completeExceptionally(IllegalStateException(message))) {
                onServiceLost(message)
            }
        }
    }

    companion object {
        private const val TAG = "NavProjectionService"
        private const val CHANNEL_ID = "navigation_projection"
        private const val NOTIFICATION_ID = 44
        private const val READY_TIMEOUT_MS = 5_000L
        private val mainHandler = Handler(Looper.getMainLooper())

        // Service callbacks and lease registration run on the main thread. close() may be called by a frame worker.
        private var requestedLease: Lease? = null
        private var runningService: NavigationProjectionService? = null

        @MainThread
        fun start(
            context: Context,
            source: NavigationMirrorSource,
            onServiceLost: (String) -> Unit,
        ): NavigationForegroundLease {
            check(Looper.myLooper() == Looper.getMainLooper())
            check(requestedLease?.isClosed != false) { "已有车联后台服务在运行" }
            val lease = Lease(source, onServiceLost)
            requestedLease = lease
            try {
                val intent = Intent(context, NavigationProjectionService::class.java)
                checkNotNull(ContextCompat.startForegroundService(context, intent))
            } catch (error: RuntimeException) {
                lease.close()
                Log.w(TAG, "Could not request navigation foreground service", error)
                throw IllegalStateException("无法启动车联后台服务，请返回应用后重试", error)
            }
            return lease
        }

        @MainThread
        private fun clear(lease: Lease) {
            if (requestedLease === lease) requestedLease = null
            runningService?.stopIfIdle()
        }
    }
}
