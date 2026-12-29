package vn.facematch.offline.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat

/**
 * Foreground Service giúp ứng dụng tiếp tục so sánh 5 x 10 ảnh dưới nền khi khóa màn hình.
 */
class MatchForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vn.facematch.offline:CpuMatchLock")
            .apply { acquire(15 * 60 * 1000L) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val progress = intent?.getIntExtra(EXTRA_PROGRESS, 0) ?: 0
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: "Đang so sánh khuôn mặt bằng CPU..."
        startForeground(NOTIFICATION_ID, buildNotification(progress, text))
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Tiến trình so sánh khuôn mặt",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(progress: Int, text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("FaceMatch Offline")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setOngoing(true)
            .setProgress(100, progress, progress == 0)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "facematch_cpu_channel"
        const val NOTIFICATION_ID = 1001
        const val EXTRA_PROGRESS = "progress"
        const val EXTRA_TEXT = "text"
    }
}
