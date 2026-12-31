package br.com.festamix

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.audiofx.DynamicsProcessing
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.log10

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
    private val session = audio.generateAudioSessionId()
    private var amplifier: DynamicsProcessing? = null

    private val main = Handler(Looper.getMainLooper())
    private var inCall = false
    /** Sem o foco de áudio o Android não avisa das ligações, então o app mesmo confere. */
    private val watchCalls = object : Runnable {
        override fun run() {
            val now = calling()
            if (now != inCall) { inCall = now; if (now) engine().interrupt(true) else engine().endInterruption() }
            if (inCall || engine().playing) main.postDelayed(this, 700)
        }
    }

    private fun calling() = audio.mode.let { it == AudioManager.MODE_RINGTONE || it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_IN_COMMUNICATION }

    override val version: String? = app.packageManager.getPackageInfo(app.packageName, 0).versionName
    override val installer = ".apk"
    override fun newOutput(listener: Output.Listener): Output = ExoOutput(app, session, { sound }, listener)
    override fun setSound(sound: Sound) {
        this.sound = sound
        if (Build.VERSION.SDK_INT >= 28) amplify(sound.volume)
    }

    /**
     * Amplificador do próprio Android, como nos apps de aumentar volume. Em muitos aparelhos ele age depois
     * do volume do celular e consegue ir além do que o som digital permite. Alguns não têm: aí vale só o nosso ganho.
     */
    @RequiresApi(28)
    private fun amplify(volume: Float) {
        if (volume <= 1f && amplifier == null) return
        try {
            val a = amplifier ?: DynamicsProcessing(
                0, session,
                DynamicsProcessing.Config.Builder(DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2, false, 0, false, 0, false, 0, true).build(),
            ).also {
                amplifier = it
                it.setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1f, 0f))
            }
            a.setInputGainAllChannelsTo(20 * log10(volume.coerceAtLeast(1f)))
            a.setEnabled(volume > 1f)
        } catch (e: RuntimeException) {
            runCatching { amplifier?.release() }
            amplifier = null
        }
    }

    override fun downloads() = File(app.cacheDir, "atualizacao")
    override fun data(): File = app.filesDir
    override val othersPause = true

    override fun install(file: File) {
        val uri = FileProvider.getUriForFile(app, app.packageName + ".arquivos", file)
        app.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    override fun read(key: String): String? = prefs.getString(key, null)
    override fun write(key: String, value: String) = prefs.edit().putString(key, value).apply()
    override fun network(): Net {
        val now = network.activeNetwork
        return Net(now?.toString(), now != null && network.isActiveNetworkMetered, now == null && othersOnline(), network.getNetworkCapabilities(now).let {
            when {
                it == null -> ""
                it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "dados móveis"
                else -> "outra"
            }
        })
    }

    /** O Android esconde a rede de um app cortado, mas ainda a mostra na lista geral. */
    @Suppress("DEPRECATION")
    private fun othersOnline() = network.allNetworks.any { network.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true }

    override fun downloading(on: Boolean) {
        // Para desligar, o próprio serviço cuida: pará-lo daqui antes de ele abrir derruba o app.
        if (!on) return
        // Com o app fora da tela o Android pode recusar; o download segue enquanto ele deixar.
        try { ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java)) } catch (e: IllegalStateException) { engine().log.add("Android não deixou baixar com a tela apagada: $e") }
    }

    override fun beforePlay(): Boolean {
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        main.removeCallbacks(watchCalls)
        inCall = false
        if (read(Store.KEEP) != "false") {
            if (calling()) { audio.abandonAudioFocusRequest(focus); return false }
            // O pedido acima já parou os outros tocadores. Devolver o foco evita que a câmera nos pause.
            audio.abandonAudioFocusRequest(focus)
            main.postDelayed(watchCalls, 700)
        }
        ContextCompat.startForegroundService(app, Intent(app, PlaybackService::class.java))
        return true
    }

    override fun afterPause() { main.removeCallbacks(watchCalls); inCall = false; audio.abandonAudioFocusRequest(focus) }
}

@OptIn(UnstableApi::class)
private class ExoOutput(context: Context, session: Int, sound: () -> Sound, listener: Output.Listener) : Output {
    private val processor = SoundProcessor(sound)
    @Volatile private var sink: Sink? = null
    private val renderers = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(processor)).build()
    }
    private val player = ExoPlayer.Builder(context, renderers)
        .setMediaSourceFactory(
            // O DefaultDataSource também abre os arquivos das músicas offline.
            DefaultMediaSourceFactory(
                DefaultDataSource.Factory(context, DefaultHttpDataSource.Factory().setUserAgent(YouTube.USER_AGENT).setAllowCrossProtocolRedirects(true)).let { net ->
                    DataSource.Factory { CopyingSource(net.createDataSource()) { sink } }
                },
            ),
        )
        .setLoadControl(
            // Guarda até 15 min de áudio: a música já carregada segue tocando se a internet oscilar.
            DefaultLoadControl.Builder().setBufferDurationsMs(600_000, 900_000, 10_000, 3_000)
                .setPrioritizeTimeOverSizeThresholds(true).build(),
        )
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()

    init {
        player.audioSessionId = session
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_READY) listener.onReady() }
            override fun onPlayerError(error: PlaybackException) = listener.onError(
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                "tocador: ${error.errorCodeName}",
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
        sink = source.sink
        player.setMediaItem(item, from)
        player.prepare()
    }

    override fun setPlaying(on: Boolean) { player.playWhenReady = on }
    override fun setVolume(v: Float) { player.volume = v }
    override fun seek(ms: Long) = player.seekTo(ms)
    override fun stop() { player.stop(); player.clearMediaItems() }
}

/** Entrega ao cache uma cópia de cada arquivo que o ExoPlayer baixar inteiro. */
@OptIn(UnstableApi::class)
private class CopyingSource(private val from: DataSource, private val sink: () -> Sink?) : DataSource by from {
    private var url = ""
    private var to: Sink? = null
    private var copy: ByteArrayOutputStream? = null
    private var size = C.LENGTH_UNSET.toLong()

    override fun open(dataSpec: DataSpec): Long {
        to = sink()
        url = dataSpec.uri.toString()
        copy = if (to != null && dataSpec.position == 0L && dataSpec.length == C.LENGTH_UNSET.toLong()) ByteArrayOutputStream() else null
        return from.open(dataSpec).also { size = it }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val n = from.read(buffer, offset, length)
        if (n > 0) copy?.write(buffer, offset, n) else if (n == C.RESULT_END_OF_INPUT) deliver()
        return n
    }

    override fun close() {
        // Sem ter lido o fim, só vale se o tamanho informado chegou inteiro.
        if (size > 0 && copy?.size()?.toLong() == size) deliver()
        copy = null
        from.close()
    }

    override fun getResponseHeaders(): Map<String, List<String>> = from.responseHeaders

    private fun deliver() { copy?.let { to?.put(url, it.toByteArray()) }; copy = null }
}
