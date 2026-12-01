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
import android.os.PowerManager
import com.spektra.latent.LatentApp
import com.spektra.latent.Startup
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

/** Task-scoped Android host. No activity or Compose state is required to run the model loop. */
class FilinService : Service() {
    private val app get() = application as LatentApp
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private var task: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var latestStart = 0
    private var workId: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStart = startId
        if (intent?.action == STOP) {
            val id = intent.getStringExtra(WORK_ID)
            if (id != null && id == workId) app.integrations?.filin?.stop(id)
            if (task == null) stopSelf(startId)
            return if (task != null) START_STICKY else START_NOT_STICKY
        }
        if (task != null) return START_STICKY
        workId = intent?.getStringExtra(WORK_ID)
        try {
            notifications.createNotificationChannel(NotificationChannel(CHANNEL, tr(R.string.ui_1071), NotificationManager.IMPORTANCE_LOW))
            val starting = notification(tr(R.string.ui_1072))
            if (Build.VERSION.SDK_INT >= 34) startForeground(ID, starting, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(ID, starting)
        } catch (_: Exception) {
            val requested = workId
            stopSelf(startId)
            app.integrations?.filin?.startRejected(requested)
            return START_NOT_STICKY
        }
        // Bound the wake lock to the task's maximum lifetime, even if a network call stalls.
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:filin").apply {
            setReferenceCounted(false)
            acquire(11 * 60 * 1000L)
        }
        val execution = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (app.startup.first { it !is Startup.Loading } !is Startup.Ready) return@launch
                val runtime = checkNotNull(app.integrations).filin
                val requestedId = workId
                val progress = scope.launch {
                    runtime.view.collect { view ->
                        val body = when (view.phase) {
                            FilinPhase.ForegroundNeeded -> tr(R.string.ui_1073)
                            FilinPhase.ApprovalNeeded -> tr(R.string.ui_1074)
                            FilinPhase.RunningTool -> tr(R.string.ui_1075)
                            FilinPhase.Thinking -> tr(R.string.ui_1076)
                            FilinPhase.Stopping -> tr(R.string.ui_1077)
                            else -> tr(R.string.ui_1078)
                        }
                        workId = runtime.currentWorkId()
                        notifications.notify(ID, notification(body))
                    }
                }
                try { runtime.run(requestedId) } finally { progress.cancel() }
            } finally {
                task = null
                release()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(latestStart)
            }
        }
        task = execution
        execution.start()
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        release()
        super.onDestroy()
    }

    private fun release() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    private fun notification(body: String): Notification {
        val launch = packageManager.getLaunchIntentForPackage(packageName)?.putExtra(OPEN_CHAT, true)
        val open = launch?.let { PendingIntent.getActivity(this, ID, it, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE) }
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(tr(R.string.ui_1079))
            .setContentText(body).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        val id = workId
        if (id != null) {
            // Distinct PendingIntent identities prevent an old notification from stopping a new run.
            val intent = Intent(this, FilinService::class.java).setAction(STOP)
                .setData(android.net.Uri.fromParts("filin", id, null)).putExtra(WORK_ID, id)
            val cancel = PendingIntent.getService(this, ID, intent, PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(Notification.Action.Builder(null, tr(R.string.ui_0083), cancel).build())
        }
        return builder.build()
    }

    companion object {
        const val OPEN_CHAT = "com.spektra.latent.FILIN_CHAT"
        internal const val WORK_ID = "work-id"
        private const val CHANNEL = "filin-task"
        private const val ID = 1218
        private const val STOP = "com.spektra.latent.FILIN_STOP"
    }
}
