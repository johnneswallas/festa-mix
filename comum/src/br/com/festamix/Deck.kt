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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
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
    private val library: Library,
    private val cuts: () -> Pair<Long, Long>,
    private val onFailed: (Deck, Track, String) -> Unit,
    private val onRefused: (Deck, Track, Refusal) -> Unit,
    /** Outra música, que toca antes desta, ainda não teve a resposta do YouTube. */
    private val behind: (Deck) -> Boolean,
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
    val stuck get() = preparing && since > 0 && now() - since > if (limited) 2_000 else if (noNet) 10_000 else 45_000

    /** Há quanto tempo espera por áudio. */
    val waited get() = if (preparing && since > 0) now() - since else 0L

    /** Esperando o YouTube voltar a aceitar pedidos desta rede. */
    val limited get() = asking && library.gate.closed
    private var asking by mutableStateOf(false)

    /** Ainda na primeira tentativa de conseguir o endereço da música. */
    var searching = false
        private set

    /** A espera de antes foi culpa da rede antiga, ou do bloqueio: a música ganha o tempo inteiro para carregar. */
    fun restartWait() { since = if (preparing) now() else 0; noNet = false }

    /** Sem rede nenhuma não adianta pedir. Tenta mesmo assim de vez em quando, caso o aparelho informe errado. */
    private suspend fun awaitNet() {
        val until = now() + 15_000
        while (!online() && now() < until) { noNet = true; delay(200) }
    }

    /** Fora do job da música: uma consulta presa na rede não se cancela, e esperar por ela atrasaria a festa. */
    private suspend fun findSegments(id: String): List<Segment>? {
        val answer = scope.async(Dispatchers.IO) { runCatching { YouTube.segments(id, Store.CATEGORIES) }.getOrNull() }
        return withTimeoutOrNull(4_000) { answer.await() }
    }

    // Guarda no cache o que for baixado para tocar.
    private var recording: Recording? = null
    private var found: List<Segment>? = null

    private fun now() = System.nanoTime() / 1_000_000

    private val output = platform.newOutput(object : Output.Listener {
        override fun onReady() { if (status == DeckStatus.LOADING) becomeReady() }

        override fun onError(network: Boolean, reason: String) {
            val t = track ?: return
            if (status == DeckStatus.READY) resumeAt = position
            if (network) noNet = true else failures++
            library.log.add("\"${t.title}\" parou: $reason")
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

    /** Fim da música neste deck: guarda se tocou até o fim. */
    private fun drop() {
        val r = recording ?: return
        recording = null
        val t = track
        if (t != null && t.id !in library.unwanted && status == DeckStatus.READY && end > start && position >= start + (end - start) * 9 / 10) library.cache.keep(r, t, found)
        else scope.launch(Dispatchers.IO) { r.discard() }
    }

    private fun fetch(t: Track, wait: Long) {
        job?.cancel()
        asking = false
        drop()
        status = DeckStatus.LOADING
        // Já aqui: uma música do aparelho pode ficar pronta antes da próxima atualização da posição.
        preparing = true
        searching = true
        job = scope.launch {
            delay(wait)
            val cats = categories()
            // Guardada no aparelho: nem usa a internet. Se o arquivo falhou antes, vai pelo YouTube.
            val copy = if (failures == 0) withContext(Dispatchers.IO) { library.open(t.id) } else null
            if (failures > 0) { library.cache.remove(setOf(t.id)); library.memory.forget(t.id) }
            if (copy == null) awaitNet()
            // Sem a marcação do SponsorBlock a música toca normalmente, só não pula nada.
            val segs = async { copy?.segments ?: findSegments(t.id) }
            var source: Source? = copy?.source ?: library.memory.address(t.id)
            var said = ""
            while (source == null) {
                try {
                    awaitNet()
                    // As consultas são uma por vez: a próxima não pode ocupar o lugar da que toca agora.
                    while (behind(this@Deck)) delay(50)
                    asking = true
                    source = library.gate.pass { runInterruptible(Dispatchers.IO) { YouTube.resolve(t) } }
                    library.memory.remember(t.id, source)
                    source.instead?.let { library.log.add("\"${t.title}\": publicação ${t.id} bloqueada pelo YouTube; tocando a mesma música pela ${it.id}") }
                    // O YouTube respondeu: o áudio tem o tempo inteiro para chegar.
                    restartWait()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // A música saiu do deck durante a consulta: o erro não vale para a que entrou.
                    currentCoroutineContext().ensureActive()
                    val why = YouTube.refusal(e)
                    if (why != Refusal.LIMIT) searching = false
                    val text = if (why == null) "\"${t.title}\" não abriu: $e"
                    else "Resposta do YouTube para \"${t.title}\" (${t.id}): ${e.message}" + e.suppressed.joinToString("") { "; no outro acesso: ${it.message}" }
                    if (text != said) { said = text; library.log.add(text) }
                    when (why) {
                        // O gate segura a próxima tentativa; a música continua no deck.
                        Refusal.LIMIT -> { library.gate.awaitOpen(); restartWait(); continue }
                        Refusal.AGE, Refusal.BLOCKED -> { onRefused(this@Deck, t, why); return@launch }
                        null -> {}
                    }
                    // Sem internet, espera voltar em vez de descartar a fila inteira.
                    if (e is IOException) noNet = true
                    if (online() && e !is IOException) failures++
                    if (failures >= MAX_FAILURES) { onFailed(this@Deck, t, e.message.orEmpty()); return@launch }
                    delay(2_000)
                }
            }
            asking = false
            searching = false
            // A primeira consulta pode ter sido feita sem internet.
            found = segs.await() ?: if (said.isNotEmpty()) findSegments(t.id) else null
            segments = MixPlan.merge(found.orEmpty().filter { it.category in cats })
            if (copy == null && source.hls) recording = library.cache.record(source).also { source.sink = it }
            output.load(source, resumeAt ?: 0L)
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
        asking = false
        searching = false
        drop()
        found = null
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
