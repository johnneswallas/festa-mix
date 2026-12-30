package br.com.festamix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

enum class DeckStatus { EMPTY, LOADING, READY }

/** Um toca-discos: uma saída de som e a música carregada nele. Use só na thread principal. */
class Deck(
    platform: Platform,
    private val scope: CoroutineScope,
    private val categories: () -> List<String>,
    private val online: () -> Boolean,
    private val offline: Offline,
    private val cuts: () -> Pair<Long, Long>,
    private val onFailed: (Deck, Track, String) -> Unit,
) {
    var track by mutableStateOf<Track?>(null)
        private set
    var status by mutableStateOf(DeckStatus.EMPTY)
        private set
    var position = 0L
        private set
    /** Posição para a tela: muda duas vezes por segundo, para não redesenhar à toa. */
    var shown by mutableLongStateOf(0L)
        private set
    /** Carregando ou ainda juntando áudio para poder entrar sem travar. */
    var preparing by mutableStateOf(false)
        private set
    var duration by mutableLongStateOf(0L)
        private set
    var segments: List<Segment> = emptyList()
        private set
    var start = 0L
        private set
    var end = 0L
        private set

    var marks by mutableStateOf(Marks())
        private set

    private var job: Job? = null
    private var failures = 0
    private var resumeAt: Long? = null
    private var noNet = false
    private var since = 0L

    /** Há tempo demais sem conseguir áudio, quase sempre por falta de internet. */
    val stuck get() = preparing && since > 0 && now() - since > if (noNet) 10_000 else 45_000

    private fun now() = System.nanoTime() / 1_000_000

    private val output = platform.newOutput(object : Output.Listener {
        override fun onReady() { if (status == DeckStatus.LOADING) becomeReady() }

        override fun onError(network: Boolean, reason: String) {
            val t = track ?: return
            if (status == DeckStatus.READY) resumeAt = position
            if (network) noNet = true else failures++
            if (failures >= MAX_FAILURES) onFailed(this@Deck, t, reason) else fetch(t, 1_000L)
        }
    })

    val canPlay get() = status == DeckStatus.READY && output.canPlay
    val ended get() = status == DeckStatus.READY && output.ended
    var started by mutableStateOf(false)
        private set
    fun run(on: Boolean) { started = on; output.setPlaying(on) }

    fun volume(v: Float) = output.setVolume(v)

    /** [wait]: pausa antes de consultar o YouTube, quando ele está recusando tudo. */
    fun load(t: Track, wait: Long = 0) {
        clear()
        track = t
        duration = t.seconds.coerceAtLeast(0) * 1000
        fetch(t, wait)
    }

    private fun fetch(t: Track, wait: Long) {
        job?.cancel()
        status = DeckStatus.LOADING
        job = scope.launch {
            delay(wait)
            val cats = categories()
            // Baixada no aparelho: nem usa a internet. Se o arquivo falhou antes, vai pelo YouTube.
            val local = if (failures == 0) withContext(Dispatchers.IO) { offline.open(t.id) } else null
            val known = local?.segments?.filter { it.category in cats }
            // Sem a marcação do SponsorBlock a música toca normalmente, só não pula nada.
            val segs = async { known ?: withTimeoutOrNull(8_000) { withContext(Dispatchers.IO) { runCatching { YouTube.segments(t.id, cats) }.getOrNull() } } }
            var source: Source? = local?.source
            var real = t
            while (source == null) {
                try {
                    withContext(Dispatchers.IO) { YouTube.open(t) }.let { real = it.first; source = it.second }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Sem internet, espera voltar em vez de descartar a fila inteira.
                    if (e is IOException) noNet = true
                    if (online() && e !is IOException) failures++
                    if (failures >= MAX_FAILURES) { onFailed(this@Deck, t, e.message.orEmpty()); return@launch }
                    delay(2_000)
                }
            }
            var marked = segs.await()
            if (real.id != t.id) {
                // Tocando outra publicação da mesma música: os cortes são os dela.
                track = real
                marked = withTimeoutOrNull(8_000) { withContext(Dispatchers.IO) { runCatching { YouTube.segments(real.id, cats) }.getOrNull() } }
            }
            segments = MixPlan.merge(marked.orEmpty())
            output.load(source!!, resumeAt ?: 0L)
        }
    }

    private fun becomeReady() {
        duration = output.duration.takeIf { it > 0 } ?: duration
        status = DeckStatus.READY
        cut()
        val to = resumeAt ?: start
        resumeAt = null
        if (to > 0) output.seek(to)
        position = to
        shown = to
    }

    private fun cut() {
        val (from, until) = cuts()
        val (s, e) = MixPlan.bounds(segments, duration, from, until)
        start = s
        end = e
        marks = MixPlan.marks(segments, duration, s, e, from, until)
    }

    /** Os cortes mudaram nos ajustes: quem ainda não tocou vai para o novo começo. */
    fun recut() {
        if (status != DeckStatus.READY) return
        val old = start
        cut()
        if (!started && position == old && start != old) seek(start)
    }

    /** Atualiza a posição e pula propaganda ou falação no meio da música. */
    fun tick() {
        preparing = status == DeckStatus.LOADING || (status == DeckStatus.READY && !output.canPlay && !output.ended)
        if (!preparing) { since = 0; noNet = false } else if (since == 0L) since = now()
        if (status != DeckStatus.READY) return
        position = output.position
        if (position / 500 != shown / 500) shown = position
        if (position > 15_000) failures = 0
        if (started) MixPlan.skipTarget(position, segments, start, end)?.let { seek(it) }
    }

    fun seek(ms: Long) {
        if (status != DeckStatus.READY) return
        output.seek(ms.coerceIn(0, duration))
        position = ms
        shown = ms
    }

    fun clear() {
        job?.cancel()
        track = null
        status = DeckStatus.EMPTY
        run(false)
        output.stop()
        segments = emptyList()
        marks = Marks()
        position = 0
        shown = 0
        preparing = false
        duration = 0
        start = 0
        end = 0
        failures = 0
        noNet = false
        since = 0
        resumeAt = null
    }

    private companion object { const val MAX_FAILURES = 3 }
}
