package br.com.festamix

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
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Mantém o download andando com a tela apagada. O trabalho em si é do [Offline]. */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engine get() = (application as App).engine
    private lateinit var awake: PowerManager.WakeLock

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "Baixando músicas", NotificationManager.IMPORTANCE_LOW))
        awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "festamix:baixar").apply { setReferenceCounted(false) }
        val n = note()
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(ID, n)
        scope.launch { snapshotFlow { engine.offline.working }.collect { if (!it) stopSelf() } }
        scope.launch {
            snapshotFlow { engine.offline.status }.collect {
                // Renovado a cada música; se tudo parar, o aparelho volta a dormir sozinho.
                awake.acquire(15 * 60_000L)
                getSystemService(NotificationManager::class.java).notify(ID, note())
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) engine.offline.cancel()
        // Acabou antes de o serviço abrir.
        if (!engine.offline.working) stopSelf()
        return START_NOT_STICKY
    }

    /** O Android limita este tipo de serviço a algumas horas por dia. O que falta continua com o app aberto. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        if (awake.isHeld) awake.release()
        super.onDestroy()
    }

    private fun note(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, DownloadService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_note).setContentTitle("Festa Mix").setContentText(engine.offline.status)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Parar", stop).build()).build()
    }

    private companion object {
        const val CHANNEL = "baixando"
        const val ID = 2
        const val STOP = "stop"
    }
}
