package br.com.festamix

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine
import javax.swing.SwingUtilities
import kotlin.concurrent.thread

private const val RATE = 44_100
private const val BLOCK = 512

/**
 * Som no PC. Três tarefas separadas, para uma não atrasar a outra:
 *  - tocar: soma os decks em uma única saída, com equalizador e volume;
 *  - decodificar: um deck por vez, primeiro o que está tocando;
 *  - baixar: a música atual inteira e só depois a próxima.
 */
class PcMixer(private val mute: Boolean = false, private val output: (AudioFormat) -> SourceDataLine = AudioSystem::getSourceDataLine) {
    @Volatile var sound = Sound()
    /** Falhas de som desde a abertura: a placa ficou sem áudio, ou um deck ficou sem áudio pronto. */
    @Volatile var dry = 0
        private set
    @Volatile var starved = 0
        private set

    private val voices = CopyOnWriteArrayList<Voice>()
    private val ids = AtomicLong()
    @Volatile private var line: SourceDataLine? = null
    @Volatile private var flush = false
    @Volatile private var on = false
    @Volatile private var reopen = false
    /** Quantas vezes trocou de saída de som. */
    @Volatile var switches = 0
        private set

    init {
        thread(isDaemon = true, name = "tocar", priority = Thread.MAX_PRIORITY) { playLoop() }
        thread(isDaemon = true, name = "vigiar saida") { watchLoop() }
        thread(isDaemon = true, name = "decodificar", priority = Thread.NORM_PRIORITY + 1) { decodeLoop() }
    }

    fun newOutput(listener: Output.Listener): Output = PcOutput(listener)

    private fun queued() = line?.let { (it.bufferSize - it.available()) / 4 } ?: 0

    /** Fecha a saída atual; a thread de tocar abre a nova e segue do mesmo ponto. */
    internal fun switchOutput() {
        reopen = true
        switches++
        // Fechar por fora solta uma escrita presa em um aparelho que sumiu.
        runCatching { line?.close() }
    }

    /** Percebe fone colocado ou retirado, troca de saída no Windows e saída travada. */
    private fun watchLoop() {
        val device = try { DefaultDevice() } catch (e: Throwable) { null }
        // Reserva, se o Windows não responder: a lista de aparelhos muda quando um entra ou sai.
        fun now(): Any? = if (device != null) device.id() else AudioSystem.getMixerInfo().map { it.name }
        var last = runCatching { now() }.getOrNull()
        var frame = -1L
        var stuck = 0
        while (true) {
            Thread.sleep(500)
            try {
                val id = now()
                // Sem nenhuma saída por um instante durante a troca: espera a próxima aparecer.
                if (id != null && id != last) { last = id; stuck = 0; switchOutput(); continue }
                val l = line
                val at = if (on && l != null) l.longFramePosition else -1L
                stuck = if (at >= 0 && at == frame) stuck + 1 else 0
                frame = at
                if (stuck >= 3) { stuck = 0; switchOutput() }
            } catch (e: Exception) {
                stuck = 0
            }
        }
    }

    private fun playLoop() {
        val chain = SoundChain(RATE, 2)
        val mix = FloatArray(BLOCK * 2)
        val out = ByteArray(BLOCK * 4)
        val format = AudioFormat(RATE.toFloat(), 16, 2, true, false)
        while (true) try {
            if (reopen) { reopen = false; runCatching { line?.close() }; line = null; on = false }
            val live = voices.filter { it.playing }
            if (live.isEmpty()) {
                if (on) { line?.stop(); on = false }
                if (flush) { line?.flush(); flush = false }
                Thread.sleep(8)
                continue
            }
            flush = false
            mix.fill(0f)
            var any = false
            for (v in live) if (v.mixInto(mix)) any = true
            val l = line ?: output(format).apply { open(format, RATE / 4 * 4) }.also { line = it }
            if (!any) {
                // Nada pronto (carregando ou fim): deixa a saída esvaziar e recomeça com reserva.
                if (on && l.available() >= l.bufferSize) { l.stop(); on = false }
                Thread.sleep(5)
                continue
            }
            chain.process(mix, BLOCK, sound)
            for (i in mix.indices) {
                val v = if (mute) 0 else (mix[i] * 32767f).toInt()
                out[i * 2] = v.toByte()
                out[i * 2 + 1] = (v shr 8).toByte()
            }
            if (on && l.available() >= l.bufferSize) dry++
            if (!on && l.available() < out.size) { l.start(); on = true }
            l.write(out, 0, out.size)
            // Só liga a saída com metade da reserva cheia: começar vazia é o que causa travadas.
            if (!on && l.bufferSize - l.available() >= l.bufferSize / 2) { l.start(); on = true }
        } catch (e: Exception) {
            // Placa de som sumiu ou está ocupada: tenta de novo em vez de matar a festa.
            runCatching { line?.close() }
            line = null
            on = false
            Thread.sleep(300)
        }
    }

    private fun decodeLoop() {
        var n = 0
        while (true) {
            val order = voices.sortedWith(compareBy({ !it.playing }, { if (it.playing) it.ahead else 0L }, { it.id }))
            var worked: Voice? = null
            for ((i, v) in order.withIndex()) {
                val goal = if (v.playing || i == 0) FULL else READY
                if (v.ahead < goal && v.decode()) { worked = v; break }
            }
            when {
                worked == null -> Thread.sleep(15)
                // Com folga, vai aos poucos para não dar pico no processador.
                worked.ahead > READY && ++n % 8 == 0 -> Thread.sleep(4)
            }
        }
    }

    private inner class PcOutput(private val listener: Output.Listener) : Output {
        @Volatile var active = false
        @Volatile var level = 1f
        private var voice: Voice? = null

        override val canPlay get() = voice?.canPlay == true
        override val ended get() = voice?.ended == true
        override val position get() = voice?.position ?: 0L
        override val duration get() = voice?.duration ?: 0L
        override fun load(source: Source, from: Long) { stop(); voice = Voice(this, listener, source, from).also { voices += it; it.begin() } }
        override fun setPlaying(on: Boolean) { active = on }
        override fun setVolume(v: Float) { level = v }
        override fun seek(ms: Long) { voice?.seek(ms); if (!active) flush = true }
        override fun stop() { voice?.let { it.closed = true; voices -= it; if (!active) flush = true }; voice = null }
    }

    private inner class Voice(private val out: PcOutput, private val listener: Output.Listener, private val source: Source, from: Long) {
        val id = ids.incrementAndGet()
        @Volatile var closed = false
        @Volatile var ended = false
        @Volatile var duration = 0L
        @Volatile private var complete = false
        val playing get() = out.active

        // Áudio baixado.
        @Volatile private var parts = emptyList<HlsPart>()
        private var starts = LongArray(0)
        private var data = java.util.concurrent.atomic.AtomicReferenceArray<ByteArray?>(0)

        // Áudio decodificado, em um anel. Protegido por synchronized(ring).
        private val ring = FloatArray(CAPACITY * 2)
        private var base = from
        private var written = 0L
        private var taken = 0L
        private var decoded = false
        private var ready = false
        private var need = READY
        private var gain = -1f

        @Volatile private var seekTo = from

        // Só da thread de decodificar.
        private val reader = AacReader()
        private var index = 0
        private var opened = false
        private var skipMs = 0L
        private var skip = 0
        private var phase = 0.0

        val ahead get() = synchronized(ring) { if (seekTo >= 0) 0L else if (decoded) Long.MAX_VALUE else written - taken }
        val canPlay get() = synchronized(ring) { isReady() }
        val position get() = synchronized(ring) {
            seekTo.takeIf { it >= 0 } ?: (base + (taken - queued()).coerceAtLeast(0) * 1000 / RATE)
        }

        private fun isReady(): Boolean {
            if (ended || seekTo >= 0) return false
            if (!ready && (decoded || written - taken >= need)) ready = true
            return ready
        }

        fun begin() { thread(isDaemon = true, name = "baixar", priority = Thread.MIN_PRIORITY) { guard { download() } } }

        fun seek(ms: Long) = synchronized(ring) { need = if (playing) SHORT else READY; ready = false; ended = false; seekTo = ms }

        fun mixInto(mix: FloatArray): Boolean = synchronized(ring) {
            if (!isReady()) return false
            val n = minOf(BLOCK.toLong(), written - taken).toInt()
            val to = out.level * if (sound.level) source.gain else 1f
            if (gain < 0) gain = to
            // O volume muda aos poucos dentro do bloco, para não estalar durante a passagem.
            val step = (to - gain) / BLOCK
            var r = (taken % CAPACITY).toInt()
            for (i in 0 until n) {
                gain += step
                mix[i * 2] += ring[r * 2] * gain
                mix[i * 2 + 1] += ring[r * 2 + 1] * gain
                if (++r == CAPACITY) r = 0
            }
            gain = to
            taken += n
            if (n < BLOCK) {
                if (decoded) ended = true else { starved++; ready = false; need = SHORT }
            }
            return true
        }

        /** Decodifica um quadro (uns 23 ms de música). Devolve false se não há o que fazer agora. */
        fun decode(): Boolean = try { step() } catch (e: Exception) { fail(e); false }

        private fun step(): Boolean {
            if (closed || parts.isEmpty()) return false
            val target = seekTo
            if (target >= 0) {
                val i = partAt(target)
                val part = data[i] ?: return false
                index = i
                reader.reset(); reader.open(part); opened = true
                skipMs = target - starts[i]
                skip = 0
                phase = 0.0
                synchronized(ring) {
                    base = target; written = 0; taken = 0; decoded = false; ready = false; ended = false
                    if (seekTo == target) seekTo = -1
                }
            }
            if (synchronized(ring) { decoded }) return false
            if (!opened) {
                if (index >= parts.size) { synchronized(ring) { decoded = true }; return true }
                reader.open(data[index] ?: return false)
                opened = true
            }
            if (!reader.next()) { opened = false; index++; return true }
            if (skipMs > 0) { skip = (skipMs * reader.rate / 1000).toInt(); skipMs = 0 }
            val first = minOf(skip, reader.frames)
            skip -= first
            store(first)
            return true
        }

        private fun store(first: Int) = synchronized(ring) {
            val pcm = reader.pcm
            var w = (written % CAPACITY).toInt()
            val stride = reader.rate.toDouble() / RATE
            var at = first + phase
            while (at < reader.frames) {
                val i = at.toInt()
                val j = minOf(i + 1, reader.frames - 1)
                val f = (at - i).toFloat()
                ring[w * 2] = pcm[i * 2] + (pcm[j * 2] - pcm[i * 2]) * f
                ring[w * 2 + 1] = pcm[i * 2 + 1] + (pcm[j * 2 + 1] - pcm[i * 2 + 1]) * f
                if (++w == CAPACITY) w = 0
                written++
                at += stride
            }
            phase = if (first < reader.frames) at - reader.frames else 0.0
        }

        private fun partAt(ms: Long) = starts.indexOfLast { it <= ms }.coerceAtLeast(0)

        private fun tell(block: () -> Unit) = SwingUtilities.invokeLater { if (!closed) block() }

        private fun fail(e: Exception) {
            if (closed) return
            tell { out.stop(); listener.onError(e is IOException, e.message.orEmpty()) }
        }

        private fun guard(block: () -> Unit) = try { block() } catch (e: Exception) { fail(e) }

        private fun download() {
            check(source.hls) { "Formato sem suporte no PC" }
            val local = source.url.startsWith("file:")
            val text = YouTube.bytes(source.url)
            source.sink?.put(source.url, text)
            val list = YouTube.parts(text.decodeToString(), if (local) source.url.substringBeforeLast('/') + "/" else "")
            check(list.isNotEmpty()) { "Lista de áudio vazia" }
            starts = LongArray(list.size)
            for (i in 1 until list.size) starts[i] = starts[i - 1] + list[i - 1].ms
            duration = starts.last() + list.last().ms
            data = java.util.concurrent.atomic.AtomicReferenceArray(list.size)
            parts = list
            tell { listener.onReady() }
            while (!closed) {
                // A música mais antiga (a atual) baixa inteira antes da próxima começar.
                if (!local && !playing && voices.any { it.id < id && !it.complete }) { Thread.sleep(40); continue }
                // Primeiro o que vem a seguir na reprodução, depois o que ficou para trás.
                val from = partAt(position)
                val i = (from until list.size).firstOrNull { data[it] == null } ?: list.indices.firstOrNull { data[it] == null } ?: break
                try {
                    val b = YouTube.bytes(list[i].url)
                    data[i] = b
                    source.sink?.put(list[i].url, b)
                } catch (e: IOException) {
                    Thread.sleep(1_500)
                }
            }
            complete = true
        }
    }

    private companion object {
        /** Mínimo decodificado para uma música poder entrar. */
        const val READY = 10L * RATE
        /** Folga da música que está tocando; só depois disso a próxima é preparada. */
        const val FULL = 30L * RATE
        /** Mínimo depois de arrastar a posição com a música tocando, para responder rápido. */
        const val SHORT = 2L * RATE
        const val CAPACITY = 32 * RATE
    }
}
