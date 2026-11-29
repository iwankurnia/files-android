package com.iwankurnia.files.feature.browse.ops

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.iwankurnia.files.R
import com.iwankurnia.files.core.data.SettingsStore
import com.iwankurnia.files.core.data.Sources
import com.iwankurnia.files.core.model.FileEntry
import com.iwankurnia.files.core.model.LocalLoc
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Runs copies and moves one after another as a dataSync foreground service, so they keep going
 * when the screen goes away. The notification shows the running one with a Cancel button.
 * Without the notification permission Android still lists the service in its task manager.
 */
class FileOpService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var worker: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotified = 0L
    private var inForeground = false
    private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_CANCEL) {
            val id = intent.getLongExtra(EXTRA_ID, -1)
            if (id > 0) FileOps.cancel(id)
            if (worker?.isActive != true) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        ensureChannel(this)
        val current = FileOps.running.value.lastOrNull { !it.finished && !FileOps.isWaiting(it.id) }
            ?: FileOps.running.value.lastOrNull { !it.finished }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, progressNotification(current), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            inForeground = true
        } catch (_: Exception) {
            // Android refused the foreground start (app already in the background): run anyway while the process lives.
            inForeground = false
        }
        if (worker?.isActive != true) {
            worker = scope.launch {
                acquireWakeLock()
                try {
                    do {
                        OpRunner.drain(applicationContext, ::onUpdate)
                    } while (FileOps.queue.isNotEmpty())
                } finally {
                    releaseWakeLock()
                    ServiceCompat.stopForeground(this@FileOpService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    inForeground = false
                    // Only stops when no newer start is on its way (a copy queued this very moment
                    // must still get its startForeground, or Android ends the app).
                    stopSelfResult(lastStartId)
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15+ allows dataSync services about 6 hours a day; stop cleanly when that runs out. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        OpRunner.failQueued("Android stops long copies after about 6 hours a day. Start it again later to do the rest.")
        worker?.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun onUpdate(p: OpProgress) {
        // Called on the IO thread for progress and once at the end of each job.
        if (p.finished) {
            scope.launch { notifyFinished(p) }
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastNotified < 1_000) return
        lastNotified = now
        if (!inForeground) return
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, progressNotification(p)) }
    }

    /** When the app isn't on screen, say how it ended (the in-app card does it otherwise). */
    private fun notifyFinished(p: OpProgress) {
        val visible = runCatching { ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }.getOrDefault(true)
        if (visible) return
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_file_ops)
            .setContentTitle(p.title)
            .setContentText(p.error ?: "Done")
            .setStyle(p.error?.let { NotificationCompat.BigTextStyle().bigText(it) })
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setSilent(p.error == null)
            .setCategory(if (p.error == null) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_ERROR)
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(RESULT_ID_BASE + (p.id % 1000).toInt(), n) }
    }

    private fun progressNotification(p: OpProgress?): android.app.Notification {
        val b = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_file_ops)
            .setContentTitle(p?.title ?: "Getting ready")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openAppIntent())
        if (p == null || p.totalBytes <= 0) {
            b.setProgress(0, 0, true)
            if (p != null) b.setContentText(if (FileOps.isWaiting(p.id)) "Waiting" else "Getting ready…")
        } else {
            b.setProgress(1000, (p.doneBytes * 1000 / p.totalBytes).toInt().coerceIn(0, 1000), false)
            b.setContentText(ProgressText.line(p))
        }
        val waiting = FileOps.queue.size
        if (waiting > 0) b.setSubText(if (waiting == 1) "1 more waiting" else "$waiting more waiting")
        if (p != null) {
            val cancel = PendingIntent.getService(
                this, (p.id % 10_000).toInt(),
                Intent(this, FileOpService::class.java).setAction(ACTION_CANCEL).putExtra(EXTRA_ID, p.id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(0, "Cancel", cancel)
        }
        return b.build()
    }

    private fun openAppIntent(): PendingIntent? {
        val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return null
        launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = runCatching {
            getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Files:fileops")
                .apply { setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L) }
        }.getOrNull()
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    companion object {
        const val CHANNEL_ID = "file_ops"
        private const val NOTIFICATION_ID = 4101
        private const val RESULT_ID_BASE = 5000
        private const val ACTION_RUN = "com.iwankurnia.files.ops.RUN"
        private const val ACTION_CANCEL = "com.iwankurnia.files.ops.CANCEL"
        private const val EXTRA_ID = "id"

        /** Creates the "file_ops" notification channel if it isn't there yet (BrowseModule.init may call it too). */
        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) != null) return
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Copying and moving", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Progress of copies and moves, with a Cancel button."
                    setShowBadge(false)
                },
            )
        }

        /** Wakes the service to run whatever is queued in FileOps. */
        internal fun start(context: Context) {
            ensureChannel(context)
            try {
                ContextCompat.startForegroundService(context, Intent(context, FileOpService::class.java).setAction(ACTION_RUN))
            } catch (_: Exception) {
                // ForegroundServiceStartNotAllowedException (the app went to the background) or a
                // similar refusal: run in the process instead; it keeps going while the process lives.
                FileOps.scope.launch { OpRunner.drain(context.applicationContext) {} }
            }
        }
    }
}

/** Takes jobs off FileOps' queue one at a time and runs them with [CopyEngine]. */
internal object OpRunner {
    private val mutex = Mutex()

    suspend fun drain(context: Context, onUpdate: (OpProgress) -> Unit) = mutex.withLock {
        while (true) {
            val id = FileOps.queue.peek() ?: break
            FileOps.runningId = id
            FileOps.queue.remove(id)
            try {
                run(context, id, onUpdate)
            } finally {
                FileOps.runningId = null
            }
        }
    }

    /** Ends every queued job with [message] (Android stopped the service). */
    fun failQueued(message: String) {
        while (true) {
            val id = FileOps.queue.poll() ?: break
            val job = FileOps.jobs[id]
            FileOps.forget(id)
            if (job != null) FileOps.finish(OpProgress(id, job.title, 0, 0, 0, finished = true, error = message))
        }
    }

    private suspend fun run(context: Context, id: Long, onUpdate: (OpProgress) -> Unit) {
        val job = FileOps.jobs[id] ?: return
        if (FileOps.isCancelled(id)) {
            FileOps.forget(id)
            FileOps.dismiss(id)
            return
        }
        val useTrash = runCatching { SettingsStore.get(context).useTrash }.getOrDefault(true)
        val meter = SpeedMeter()
        var lastPublish = 0L
        val engine = CopyEngine(
            sourceOf = Sources::of,
            replaceExisting = { existing -> removeForReplace(context, existing, useTrash) },
            isCancelled = { FileOps.isCancelled(id) },
            onProgress = { done, total ->
                val now = SystemClock.elapsedRealtime()
                if (now - lastPublish >= 250 || done >= total) {
                    lastPublish = now
                    val p = OpProgress(id, job.title, done, total, meter.sample(done))
                    FileOps.publish(p)
                    onUpdate(p)
                }
            },
        )
        meter.sample(0)
        try {
            withContext(Dispatchers.IO) { engine.run(job.sources, job.destDir, job.move, job.resolutions, job.defaultResolution) }
            val problem = summarise(engine, job)
            val end = OpProgress(
                id, if (problem == null) job.doneTitle else job.title, engine.totalBytes, engine.totalBytes, 0,
                finished = true, error = problem,
            )
            FileOps.finish(end)
            onUpdate(end)
        } catch (_: OpCancelledException) {
            FileOps.dismiss(id)
        } catch (e: CancellationException) {
            if (FileOps.isCancelled(id)) {
                FileOps.dismiss(id)
            } else {
                FileOps.finish(
                    OpProgress(id, job.title, engine.doneBytes, engine.totalBytes, 0, finished = true, error = "Stopped before it finished. Start it again to do the rest."),
                )
            }
            throw e
        } catch (e: Exception) {
            val end = OpProgress(id, job.title, engine.doneBytes, engine.totalBytes, 0, finished = true, error = capitalised(CopyEngine.friendlyReason(e)))
            FileOps.finish(end)
            onUpdate(end)
        } finally {
            // Tell MediaStore about new files and, for moves, the ones that left (scanning a missing path drops it).
            val paths = (engine.created + if (job.move) job.sources else emptyList()).filterIsInstance<LocalLoc>().map { it.path }
            MediaTrash.scan(context, paths)
            FileOps.forget(id)
            FileOps.notifyChanged()
        }
    }

    private fun summarise(engine: CopyEngine, job: OpJob): String? {
        if (engine.problems.isEmpty()) return null
        val total = job.sources.size
        val verb = if (job.move) "Moved" else "Copied"
        val first = engine.problems.first()
        val more = engine.problems.size - 1
        val tail = if (more > 0) " (and $more more)" else ""
        return if (engine.finishedItems == 0 && engine.skipped == 0) "$first$tail" else "$verb ${engine.finishedItems} of $total. $first$tail"
    }

    /**
     * Makes room for a replacement: a file on the phone goes to Android's Trash when Trash is on
     * (refused → the old file is kept and the newcomer skipped); otherwise it is deleted.
     */
    private suspend fun removeForReplace(context: Context, existing: FileEntry, useTrash: Boolean) {
        val loc = existing.loc
        if (loc is LocalLoc && useTrash && !existing.isDir) {
            val uri = MediaTrash.urisFor(context, listOf(loc.path))[loc.path] ?: throw IOException("it can't go to Trash")
            if (MediaTrash.setTrashed(context, listOf(uri), trashed = true).isNotEmpty()) throw IOException("Android didn't let it go to Trash")
            if (File(loc.path).exists()) throw IOException("it didn't go to Trash")
        } else {
            Sources.of(loc).delete(loc.path)
        }
    }

    private fun capitalised(s: String) = s.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.UK) else it.toString() }
}
