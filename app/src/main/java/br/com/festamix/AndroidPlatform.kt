package br.com.festamix

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.ConnectivityManager
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.File

class AndroidPlatform(private val app: Context, private val engine: () -> MixEngine) : Platform {
    private val prefs = app.getSharedPreferences("festa", Context.MODE_PRIVATE)
    private val audio = app.getSystemService(AudioManager::class.java)
    private val network = app.getSystemService(ConnectivityManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build(),
        )
        .setOnAudioFocusChangeListener { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> engine().interrupt(false)
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> engine().interrupt(true)
                AudioManager.AUDIOFOCUS_GAIN -> engine().endInterruption()
            }
        }.build()

    init {
        // Fone ou cabo desconectado: pausa em vez de tocar alto no celular.
        ContextCompat.registerReceiver(
            app,
            object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = engine().pause() },
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    @Volatile private var sound = Sound()

    override val version: String? = app.packageManager.getPackageInfo(app.packageName, 0).versionName
    override val installer = ".apk"
    override fun newOutput(listener: Output.Listener): Output = ExoOutput(app, { sound }, listener)
    override fun setSound(sound: Sound) { this.sound = sound }
    override fun downloads() = File(app.cacheDir, "atualizacao")

    override fun install(file: File) {
        val uri = FileProvider.getUriForFile(app, app.packageName + ".arquivos", file)
        app.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    override fun read(key: String): String? = prefs.getString(key, null)
    override fun write(key: String, value: String) = prefs.edit().putString(key, value).apply()
    override fun online() = network.activeNetwork != null

    override fun beforePlay(): Boolean {
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        ContextCompat.startForegroundService(app, Intent(app, PlaybackService::class.java))
        return true
    }

    override fun afterPause() { audio.abandonAudioFocusRequest(focus) }
}

@OptIn(UnstableApi::class)
private class ExoOutput(context: Context, sound: () -> Sound, listener: Output.Listener) : Output {
    private val processor = SoundProcessor(sound)
    private val renderers = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(processor)).build()
    }
    private val player = ExoPlayer.Builder(context, renderers)
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(DefaultHttpDataSource.Factory().setUserAgent(YouTube.USER_AGENT).setAllowCrossProtocolRedirects(true)),
        )
        .setLoadControl(
            // Guarda até 15 min de áudio: a música já carregada segue tocando se a internet oscilar.
            DefaultLoadControl.Builder().setBufferDurationsMs(600_000, 900_000, 10_000, 3_000)
                .setPrioritizeTimeOverSizeThresholds(true).build(),
        )
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_READY) listener.onReady() }
            override fun onPlayerError(error: PlaybackException) = listener.onError(
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            )
        })
    }

    override val canPlay get() = player.playbackState == Player.STATE_READY
    override val ended get() = player.playbackState == Player.STATE_ENDED
    override val position get() = player.currentPosition
    override val duration get() = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L

    override fun load(source: Source, from: Long) {
        val item = MediaItem.Builder().setUri(source.url).apply { if (source.hls) setMimeType(MimeTypes.APPLICATION_M3U8) }.build()
        processor.gain = source.gain
        player.setMediaItem(item, from)
        player.prepare()
    }

    override fun setPlaying(on: Boolean) { player.playWhenReady = on }
    override fun setVolume(v: Float) { player.volume = v }
    override fun seek(ms: Long) = player.seekTo(ms)
    override fun stop() { player.stop(); player.clearMediaItems() }
}
