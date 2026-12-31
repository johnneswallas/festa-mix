package br.com.festamix

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Mantém a música tocando com a tela apagada, com controles na notificação e no Bluetooth. */
class PlaybackService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val engine get() = (application as App).engine
    private lateinit var session: MediaSession
    private lateinit var awake: PowerManager.WakeLock

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Tocando agora", NotificationManager.IMPORTANCE_LOW))
        session = MediaSession(this, "FestaMix").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = engine.play()
                override fun onPause() = engine.pause()
                override fun onSkipToNext() = engine.mixNow()
            })
            isActive = true
        }
        show()
        awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "festamix:tocar").apply { setReferenceCounted(false) }
        // O tocador só segura o aparelho acordado com áudio em mãos; esperando a música carregar, ele dormiria.
        scope.launch { snapshotFlow { engine.playing && engine.current.track != null }.collect { if (it) awake.acquire() else awake.release() } }
        scope.launch {
            snapshotFlow { Triple(engine.playing, engine.current.track, engine.current.status) }.collect { show() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            PAUSE -> engine.pause()
            PLAY -> engine.play()
            NEXT -> engine.mixNow()
        }
        show()
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) { if (!engine.playing) stopSelf() }

    override fun onDestroy() {
        scope.cancel()
        awake.release()
        session.release()
        super.onDestroy()
    }

    private fun show() {
        val t = engine.current.track
        session.setMetadata(
            MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, t?.title ?: "Festa Mix")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, t?.artist ?: "Adicione músicas à fila").build(),
        )
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT)
                .setState(if (engine.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build(),
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val toggle = if (engine.playing) action(PAUSE, "Pausar", android.R.drawable.ic_media_pause) else action(PLAY, "Tocar", android.R.drawable.ic_media_play)
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_note)
            .setContentTitle(t?.title ?: "Festa Mix").setContentText(t?.artist.orEmpty()).setContentIntent(open).setOngoing(engine.playing)
            .addAction(toggle).addAction(action(NEXT, "Mixar próxima", android.R.drawable.ic_media_next))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1)).build()
        // Continua em primeiro plano mesmo pausado: assim dá para retomar pela notificação ou pelo Bluetooth.
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(1, n)
    }

    private fun action(name: String, label: String, icon: Int): Notification.Action {
        val pi = PendingIntent.getService(this, name.hashCode(), Intent(this, PlaybackService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Action.Builder(Icon.createWithResource(this, icon), label, pi).build()
    }

    private companion object {
        const val CHANNEL = "tocando"
        const val PLAY = "play"
        const val PAUSE = "pause"
        const val NEXT = "next"
    }
}
