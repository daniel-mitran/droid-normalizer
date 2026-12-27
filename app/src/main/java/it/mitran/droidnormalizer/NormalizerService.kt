package it.mitran.droidnormalizer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

class NormalizerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wake: PowerManager.WakeLock? = null
    private var started = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            Job.cancel = true
            if (!started) stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this, NOTIF_RUNNING, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        if (started) return START_NOT_STICKY
        started = true
        val target = intent?.getFloatExtra(EXTRA_TARGET, -14f) ?: -14f
        val bitrate = intent?.getIntExtra(EXTRA_BITRATE, 0) ?: 0
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DroidNormalizer:work")
            .apply { acquire(6 * 60 * 60 * 1000L) }

        scope.launch {
            try {
                work(target.toDouble(), bitrate)
            } finally {
                finish()
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun work(target: Double, bitrate: Int) = coroutineScope {
        val ticker = launch {
            while (true) { delay(1000); notifyRunning() }
        }
        val files = SafeOverwrite(this@NormalizerService)
        val next = AtomicInteger(0)
        val total = Job.state.value.items.size
        val workers = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)
        coroutineScope {
            repeat(workers) {
                launch(Dispatchers.IO) {
                    while (!Job.cancel) {
                        val i = next.getAndIncrement()
                        if (i >= total) break
                        process(files, i, target, bitrate)
                    }
                }
            }
        }
        ticker.cancel()
    }

    private fun process(files: SafeOverwrite, index: Int, target: Double, bitrate: Int) {
        val file = Job.state.value.items[index].file
        val id = "${System.currentTimeMillis()}_$index"   // never reuses the id of a copy still to be recovered
        Job.set(index) { it.copy(status = Status.WORKING) }
        val (status, detail) = try {
            if (files.freeBytes < file.size * 5 + 50_000_000) throw java.io.IOException("Spațiu insuficient pe telefon")
            files.fetch(file.uri, id)
            val r = DoubleArray(6)
            val rc = NativeEngine.normalize(
                files.input(id).path, files.output(id).path, target, bitrate, r,
                object : NativeEngine.Progress {
                    override fun onProgress(value: Float): Boolean {
                        Job.set(index) { it.copy(progress = value) }
                        return !Job.cancel
                    }
                },
            )
            when (rc) {
                NativeEngine.OK -> {
                    files.commit(file.uri, id)
                    Status.DONE to fmt("%.1f → %.1f LUFS", r[0], r[2]) + if (r[5] > 0) " · limitat" else ""
                }
                NativeEngine.ON_TARGET -> Status.SKIPPED to fmt("Deja la nivel (%.1f LUFS)", r[0])
                NativeEngine.SILENT -> Status.SKIPPED to "Prea scurt sau fără sunet"
                NativeEngine.E_CANCELLED -> Status.CANCELLED to "Oprit, neschimbat"
                NativeEngine.E_FORMAT -> Status.FAILED to "Nu e un MP3 valid, neschimbat"
                NativeEngine.E_VERIFY -> Status.FAILED to "Rezultatul nu a trecut verificarea, neschimbat"
                NativeEngine.E_WRITE -> Status.FAILED to "Spațiu insuficient, neschimbat"
                else -> Status.FAILED to "Eroare la procesare ($rc), neschimbat"
            }
        } catch (e: Exception) {
            Status.FAILED to (e.message ?: e.javaClass.simpleName)
        }
        if (!files.hasPendingCopy(id)) files.clean(id)
        Job.set(index) { it.copy(status = status, detail = detail, progress = 1f) }
    }

    private fun finish() {
        Job.state.update { s ->
            s.copy(running = false, notice = null, items = s.items.map {
                if (it.status == Status.WAITING || it.status == Status.WORKING)
                    it.copy(status = Status.CANCELLED, detail = "Neprocesat") else it
            })
        }
        val s = Job.state.value
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java).notify(
            NOTIF_DONE,
            base().setContentTitle(if (Job.cancel) "Normalizare oprită" else "Normalizare terminată")
                .setContentText(summary(s)).setAutoCancel(true).build(),
        )
        stopSelf()
    }

    // Android 15 stops data-sync services after 6 hours.
    override fun onTimeout(startId: Int, fgsType: Int) { Job.cancel = true }

    override fun onDestroy() {
        scope.cancel()
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    private fun notifyRunning() =
        getSystemService(NotificationManager::class.java).notify(NOTIF_RUNNING, notification())

    private fun base(): NotificationCompat.Builder {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Progres normalizare", NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notif).setContentIntent(open)
    }

    private fun notification(): Notification {
        val s = Job.state.value
        val stop = PendingIntent.getService(
            this, 1, Intent(this, NormalizerService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE,
        )
        return base().setContentTitle("Se normalizează").setContentText("${s.finished} din ${s.items.size} fișiere")
            .setProgress(1000, (s.progress * 1000).toInt(), false).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(0, "Oprește", stop).build()
    }

    companion object {
        private const val CHANNEL = "progress"
        private const val NOTIF_RUNNING = 1
        private const val NOTIF_DONE = 2
        private const val ACTION_CANCEL = "cancel"
        private const val EXTRA_TARGET = "target"
        private const val EXTRA_BITRATE = "bitrate"

        fun start(context: Context, files: List<Mp3>, target: Float, bitrate: Int) {
            Job.cancel = false
            Job.state.value = JobState(files.map { Item(it) }, running = true)
            context.getSystemService(NotificationManager::class.java).cancel(NOTIF_DONE)
            context.startForegroundService(
                Intent(context, NormalizerService::class.java)
                    .putExtra(EXTRA_TARGET, target).putExtra(EXTRA_BITRATE, bitrate),
            )
        }

        fun summary(s: JobState): String = listOfNotNull(
            "${s.count(Status.DONE)} normalizate",
            s.count(Status.SKIPPED).takeIf { it > 0 }?.let { "$it sărite" },
            s.count(Status.FAILED).takeIf { it > 0 }?.let { "$it cu erori" },
            s.count(Status.CANCELLED).takeIf { it > 0 }?.let { "$it neprocesate" },
        ).joinToString(" · ")

        private fun fmt(f: String, vararg a: Any) = String.format(Locale("ro"), f, *a)
    }
}
