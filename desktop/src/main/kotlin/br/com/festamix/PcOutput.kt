package br.com.festamix

import java.io.IOException
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine
import javax.swing.SwingUtilities
import kotlin.concurrent.thread

/**
 * Som no PC: baixa a música inteira para a memória (poucos MB) e decodifica enquanto toca.
 * Depois de baixada, a música não depende mais da internet.
 */
class PcOutput(private val listener: Output.Listener, private val mute: Boolean = false) : Output {
    @Volatile private var playing = false
    @Volatile private var volume = 1f
    private var session: Session? = null

    override val canPlay get() = session?.canPlay == true
    override val ended get() = session?.ended == true
    override val position get() = session?.position ?: 0L
    override val duration get() = session?.duration ?: 0L

    override fun load(source: Source, from: Long) { stop(); session = Session(source, from) }
    override fun setPlaying(on: Boolean) { playing = on }
    override fun setVolume(v: Float) { volume = v }
    override fun seek(ms: Long) { session?.seek(ms) }
    override fun stop() { session?.closed = true; session = null }

    private inner class Session(private val source: Source, from: Long) {
        @Volatile var closed = false
        @Volatile var ended = false
        @Volatile var duration = 0L
        @Volatile private var seekTo = from
        @Volatile private var shown = from
        @Volatile private var index = 0
        @Volatile private var parts = emptyList<HlsPart>()
        private var starts = LongArray(0)
        @Volatile private var data = arrayOfNulls<ByteArray>(0)

        val position get() = seekTo.takeIf { it >= 0 } ?: shown
        val canPlay get() = !ended && parts.isNotEmpty() && data[partAt(position)] != null

        init {
            thread(isDaemon = true, name = "baixar") { guard { download() } }
        }

        fun seek(ms: Long) { ended = false; seekTo = ms }

        private fun partAt(ms: Long) = starts.indexOfLast { it <= ms }.coerceAtLeast(0)

        private fun tell(block: () -> Unit) = SwingUtilities.invokeLater { if (!closed) block() }

        private fun guard(block: () -> Unit) {
            try { block() } catch (e: Exception) { tell { stop(); listener.onError(network = e is IOException) } }
        }

        private fun download() {
            check(source.hls) { "Formato sem suporte no PC" }
            val list = YouTube.parts(YouTube.get(source.url))
            check(list.isNotEmpty()) { "Lista de áudio vazia" }
            starts = LongArray(list.size)
            for (i in 1 until list.size) starts[i] = starts[i - 1] + list[i - 1].ms
            duration = starts.last() + list.last().ms
            data = arrayOfNulls(list.size)
            index = partAt(seekTo.coerceAtLeast(0))
            parts = list
            thread(isDaemon = true, name = "tocar", priority = Thread.MAX_PRIORITY) { guard { play() } }
            var announced = false
            while (!closed) {
                // Primeiro o que vem a seguir na reprodução, depois o que ficou para trás.
                val from = partAt(position)
                val i = (from until list.size).firstOrNull { data[it] == null } ?: list.indices.firstOrNull { data[it] == null } ?: break
                data[i] = try {
                    YouTube.bytes(list[i].url)
                } catch (e: IOException) {
                    Thread.sleep(1_500)
                    continue
                }
                if (!announced) { announced = true; tell { listener.onReady() } }
            }
        }

        private fun play() {
            val reader = AacReader()
            var line: SourceDataLine? = null
            var opened = false
            var skip = 0L       // amostras a descartar até o ponto exato do seek
            var clock = 0L      // amostras decodificadas desde o começo da música
            var gain = volume
            val loud = if (mute) 0f else 1f
            var out = ByteArray(0)
            try {
                while (!closed) {
                    val target = seekTo
                    if (target >= 0) {
                        index = partAt(target)
                        val part = data[index]
                        if (part == null) { Thread.sleep(15); continue }
                        reader.reset(); reader.open(part); opened = true
                        skip = (target - starts[index]) * reader.rate / 1000
                        clock = starts[index] * reader.rate / 1000
                        line?.flush()
                        shown = target
                        if (seekTo == target) seekTo = -1
                    }
                    if (!playing) {
                        if (line?.isActive == true || line?.isRunning == true) line.stop()
                        Thread.sleep(10)
                        continue
                    }
                    line?.let { if (!it.isRunning) it.start() }
                    if (ended) { Thread.sleep(20); continue }
                    if (!opened) {
                        if (index >= parts.size) {
                            // Espera o que falta sair pela placa de som antes de avisar o fim.
                            if (line == null || line.available() >= line.bufferSize) { shown = duration; ended = true } else Thread.sleep(10)
                            continue
                        }
                        val part = data[index]
                        if (part == null) { Thread.sleep(15); continue }
                        reader.open(part); opened = true
                    }
                    if (!reader.next()) { opened = false; index++; continue }
                    val n = reader.frames
                    clock += n
                    if (skip >= n) { skip -= n; continue }
                    val first = skip.toInt()
                    skip = 0
                    if (line == null || line.format.sampleRate.toInt() != reader.rate) {
                        line?.close()
                        val format = AudioFormat(reader.rate.toFloat(), 16, 2, true, false)
                        line = AudioSystem.getSourceDataLine(format).apply { open(format, reader.rate * 3 / 10 * 4); start() }
                    }
                    if (out.size < n * 4) out = ByteArray(n * 4)
                    // O volume muda aos poucos dentro do quadro, para não estalar durante a passagem.
                    val step = (volume - gain) / n
                    var o = 0
                    for (i in first until n) {
                        gain += step
                        for (c in 0..1) {
                            val v = (reader.pcm[i * 2 + c] * gain * 32767f * loud).toInt().coerceIn(-32768, 32767)
                            out[o++] = v.toByte()
                            out[o++] = (v shr 8).toByte()
                        }
                    }
                    gain = volume
                    var sent = 0
                    // Escreve só o que cabe: assim pausa, seek e fechamento respondem na hora.
                    while (sent < o && !closed && seekTo < 0) {
                        val room = minOf(line.available(), o - sent) / 4 * 4
                        if (room == 0 || !playing) {
                            if (playing) { if (!line.isRunning) line.start() } else line.stop()
                            Thread.sleep(5)
                            continue
                        }
                        sent += line.write(out, sent, room)
                    }
                    shown = (clock - (line.bufferSize - line.available()) / 4).coerceAtLeast(0) * 1000 / reader.rate
                }
            } finally {
                line?.stop(); line?.close()
            }
        }
    }
}
