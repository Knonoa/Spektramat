package com.spektra.latent.integration

import com.spektra.latent.i18n.tr
import com.spektra.latent.R

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.spektra.latent.LatentApp
import kotlinx.coroutines.*

/** App-owned process, independent of any chat or activity. */
class DshService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var execution: Job? = null
    private var stopDetail: String? = null
    private val runtime get() = (application as LatentApp).dsh
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (execution != null) return START_NOT_STICKY
        val start = runtime.serviceStarted(this)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, tr(R.string.ui_1068), NotificationManager.IMPORTANCE_LOW))
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, notification(runtime.status.value.detail), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(ID, notification(runtime.status.value.detail))
        } catch (_: Exception) {
            stopDetail = tr(R.string.ui_1069)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!start) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        execution = scope.launch(start = CoroutineStart.LAZY) {
            val progress = launch { runtime.status.collect {
                val text = it.percent?.let { percent -> "${it.detail} · $percent%" } ?: it.detail
                runCatching { manager.notify(ID, notification(text)) }
            } }
            try { runtime.keepRunning() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                android.util.Log.w("FilinUbuntu", "Runtime failed (${e.javaClass.simpleName}): ${e.message?.take(200)}")
                stopDetail = e.message?.takeIf { it.any { c -> c in '\u4e00'..'\u9fff' } }?.take(160) ?: tr(R.string.ui_1070)
            } finally {
                progress.cancel()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        execution?.start()
        return START_NOT_STICKY
    }

    fun cancelRunning() {
        execution?.cancel() ?: stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        val job = execution
        if (job == null || job.isCompleted) runtime.serviceFinished(this, stopDetail)
        else (application as LatentApp).scope.launch {
            job.join() // Wait for tracees and image staging to be released before a restart.
            runtime.serviceFinished(this@DshService, stopDetail)
        }
        super.onDestroy()
    }

    private fun notification(status: String): Notification {
        val launch = packageManager.getLaunchIntentForPackage(packageName)?.putExtra(FilinService.OPEN_CHAT, true)
        val open = launch?.let { PendingIntent.getActivity(this, ID, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE) }
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(tr(R.string.ui_0014)).setContentText(status).setContentIntent(open)
            .setOnlyAlertOnce(true).setOngoing(true).setVisibility(Notification.VISIBILITY_PRIVATE).build()
    }

    companion object {
        private const val CHANNEL = "filin-ubuntu"
        private const val ID = 1220
    }
}
