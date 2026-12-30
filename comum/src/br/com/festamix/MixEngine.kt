package br.com.festamix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Dois decks e uma fila. O deck ativo toca; o outro já fica com a próxima música carregada.
 * Tudo passa pelo [fader]: a mixagem automática apenas o move sozinha.
 * Use só na thread principal.
 */
class MixEngine(private val platform: Platform) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val version get() = platform.version
    val store = Store(platform)
    val updater = Updater(platform, scope)
    val playlists = Playlists(platform.data())
    val offline = Offline(platform.data(), scope)
    val othersPause get() = platform.othersPause
    val queue = mutableStateListOf<Track>()
    val decks = List(2) { Deck(platform, scope, store::categories, platform::online, offline, { (store.startCut * 1000).toLong() to (store.endCut * 1000).toLong() }, ::onFailed) }

    var active by mutableIntStateOf(0)
        private set
    var fader by mutableFloatStateOf(0f)
        private set
    var playing by mutableStateOf(false)
        private set
    var mixing by mutableStateOf(false)
        private set
    /** Pediram para mixar antes de a próxima estar pronta: entra assim que der. */
    var waiting by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)

    val current get() = decks[active]
    val next get() = decks[1 - active]

    private var mixMs = 8_000L
    private var gliding = false
    private var touching = false
    private var interrupted = false

    init {
        queue += store.loadQueue()
        fill()
        scope.launch {
            var last = System.nanoTime() / 1_000_000
            while (true) {
                val now = System.nanoTime() / 1_000_000
                tick(now - last)
                last = now
                delay(if (mixing || gliding || touching) 30L else if (playing) 100L else 400L)
            }
        }
    }

    fun play() {
        if (!platform.beforePlay()) {
            message = "Outro app está usando o áudio (uma ligação, por exemplo)."
            return
        }
        playing = true
    }

    fun pause() {
        interrupted = false
        stopDecks()
        platform.afterPause()
    }

    /** Outro app pegou o áudio; se for por pouco tempo (uma ligação), a festa volta sozinha. */
    fun interrupt(temporary: Boolean) {
        interrupted = temporary && (playing || interrupted)
        stopDecks()
    }

    fun endInterruption() { if (interrupted) { interrupted = false; playing = true } }

    private fun stopDecks() {
        playing = false
        decks.forEach { it.run(false) }
    }

    /** Passa agora para a próxima música, com crossfade. */
    fun mixNow() {
        if (next.track == null) { message = "Não há próxima música na fila."; return }
        if (!playing) commit() else if (next.canPlay) startMix() else waiting = true
    }

    private fun startMix() {
        val c = current
        mixMs = MixPlan.fadeMs((store.fadeSeconds * 1000).toLong(), c.start, c.end, c.duration - c.position)
        waiting = false
        mixing = true
    }

    fun dragFader(x: Float) {
        touching = true
        mixing = false
        gliding = false
        fader = x.coerceIn(0f, 1f)
    }

    fun releaseFader() { touching = false }

    /** Música repetida esperando confirmação: pedir de novo enquanto o aviso está na tela repete mesmo. */
    var again by mutableStateOf<String?>(null)
        private set

    fun dismiss() { message = null; again = null }

    /** Onde a música já está, ou null se não está em lugar nenhum. */
    private fun where(id: String): String? = when (id) {
        current.track?.id -> if (playing) "está tocando agora" else "já está no deck"
        next.track?.id -> "já é a próxima"
        else -> queue.indexOfFirst { it.id == id }.takeIf { it >= 0 }?.let { "já está na fila, na posição ${it + 1}" }
    }

    private fun repeated(t: Track): Boolean {
        val place = where(t.id)
        if (place == null || again == t.id) { again = null; return false }
        again = t.id
        message = "\"${t.title}\" $place. Clique de novo para repetir."
        return true
    }

    fun add(t: Track) { if (!repeated(t)) { insert(t.copy(auto = false)); changed() } }

    /** As da pessoa ficam antes das que o Sem fim pôs; com a ordem aleatória, em posição sorteada. */
    private fun insert(t: Track) {
        val end = queue.indexOfLast { !it.auto } + 1
        queue.add(if (store.shuffle) (0..end).random() else end, t)
    }

    /** Embaralha a fila na hora. Desligar mantém a ordem como está. */
    fun shuffle(on: Boolean) {
        store.shuffle(on)
        if (!on) return
        val (auto, mine) = queue.partition { it.auto }
        queue.clear()
        queue += mine.shuffled() + auto.shuffled()
        store()
    }

    /** Acrescenta só as que ainda não estão na fila nem nos decks; devolve quantas entraram, com os uids em [uids]. */
    fun addAll(tracks: List<Track>, uids: MutableSet<Long>? = null): Int {
        val fresh = tracks.filter { where(it.id) == null }.distinctBy { it.id }
        fresh.forEach { insert(it); uids?.add(it.uid) }
        changed()
        return fresh.size
    }

    /** Tira o que entrou junto, menos o que já está tocando. */
    fun undo(uids: Set<Long>) {
        queue.removeAll { it.uid in uids }
        decks.forEach { if (it.track?.uid in uids && !it.started && !(it === current && playing)) it.clear() }
        changed()
    }

    /** O que já tocou desde que o app abriu, para o Sem fim não repetir. */
    private val played = LinkedHashMap<String, Track>()
    private var seeking = false
    private var seekAt = 0L

    private fun nameOf(t: Track) = t.title.lowercase().replace(Regex("[(\\[].*?[)\\]]"), "").filter { it.isLetterOrDigit() }.ifEmpty { t.id }

    /** Sem fim: com a fila acabando, busca mais músicas parecidas com a última. */
    private fun refill() {
        decks.forEach { d -> d.track?.let { if (d.started) played[it.id] = it } }
        if (!store.endless || seeking || queue.size > LOW || System.nanoTime() / 1_000_000 < seekAt) return
        val seeds = (listOfNotNull(queue.lastOrNull(), next.track, current.track, played.values.lastOrNull()) + played.values.shuffled().take(2)).distinctBy { it.id }
        if (seeds.isEmpty()) return
        seeking = true
        scope.launch {
            try {
                var fresh = emptyList<Track>()
                for (s in seeds) {
                    fresh = unheard(withContext(Dispatchers.IO) { try { YouTube.recommended(s.id) } catch (e: java.io.IOException) { throw e } catch (e: Exception) { emptyList() } })
                    if (fresh.isNotEmpty()) break
                }
                // Já tocou tudo o que o YouTube recomenda: melhor repetir do que parar.
                if (fresh.isEmpty()) played.clear()
                enqueue(fresh)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Sem YouTube: espera voltar e, se a fila zerar, usa as baixadas.
                if (queue.isEmpty()) {
                    val saved = offline.saved.values.filter { where(it.id) == null }.shuffled()
                    enqueue(saved.filter { it.id !in played }.ifEmpty { saved })
                }
            } finally {
                seeking = false
                seekAt = System.nanoTime() / 1_000_000 + 15_000
            }
        }
    }

    private fun unheard(found: List<Track>): List<Track> {
        val names = (played.values + party()).mapTo(HashSet(), ::nameOf)
        return found.filter { it.seconds in 1..MAX_SECONDS && it.id !in played && where(it.id) == null && names.add(nameOf(it)) }
    }

    private fun enqueue(tracks: List<Track>) {
        if (!store.endless || tracks.isEmpty()) return
        queue += tracks.take(BATCH).map { it.copy(auto = true) }
        changed()
    }

    /** As músicas dos dois decks, a atual primeiro, e a fila. */
    fun party(): List<Track> = listOfNotNull(current.track, next.track) + queue

    fun keepPlaying(on: Boolean) {
        store.keep(on)
        if (playing) platform.beforePlay()
    }

    fun load(tracks: List<Track>) {
        val n = addAll(tracks.map { it.copy(auto = false) })
        message = if (n == 0) "Essas músicas já estão na fila ou nos decks." else "$n ${if (n == 1) "música entrou" else "músicas entraram"} na fila."
    }

    fun clearOffline() = offline.clear(decks.mapNotNull { it.track?.id }.toSet())

    /** Aplica na hora os cortes de início e fim escolhidos nos ajustes. */
    fun recut() = decks.forEach { it.recut() }

    /** Toca logo depois da atual; a que estava preparada volta para o começo da fila. */
    fun addNext(t: Track) {
        val i = queue.indexOfFirst { it.id == t.id }
        if (i >= 0 && t.id != next.track?.id && t.id != current.track?.id) promote(i) else if (!repeated(t)) cue(t.copy())
    }

    private fun cue(t: Track) {
        val cued = next.track
        if (cued == null || next.started) queue.add(0, t)
        else { queue.add(0, cued); next.load(t) }
        changed()
    }

    fun promote(index: Int) { cue(queue.removeAt(index)) }

    fun removeAt(index: Int) { queue.removeAt(index); changed() }

    fun move(index: Int, by: Int) {
        val to = index + by
        if (to in queue.indices) { queue.add(to, queue.removeAt(index)); store() }
    }

    /** Enquanto arrasta: troca de lugar sem gravar a cada passo. [dropped] grava no fim. */
    fun drag(from: Int, to: Int) { if (from in queue.indices && to in queue.indices) queue.add(to, queue.removeAt(from)) }

    fun dropped() = store()

    /** Tira a música preparada no deck que não está tocando. */
    fun eject() { if (!next.started) { waiting = false; next.clear(); changed() } }

    fun clearQueue() { queue.clear(); store() }

    private fun changed() { fill(); store() }

    private fun store() = store.saveQueue(party())

    private var noNetUntil = 0L

    /** A próxima da fila; sem internet, a primeira que já estiver baixada. */
    private fun take(): Track? {
        if (queue.isEmpty()) return null
        val i = if (offline.saved.isNotEmpty() && (System.nanoTime() / 1_000_000 < noNetUntil || !platform.online())) queue.indexOfFirst { offline.has(it.id) } else 0
        return queue.removeAt(i.coerceAtLeast(0))
    }

    /** Sem internet, uma música que não carrega volta para a fila e dá lugar a uma baixada, para a festa não parar. */
    private fun rescue() {
        val d = decks.firstOrNull { it.stuck } ?: return
        val t = d.track ?: return
        noNetUntil = System.nanoTime() / 1_000_000 + 60_000
        if (d === current && next.canPlay) {
            val began = d.started
            commit()
            if (!began) { queue.add(0, t); store() }
            return
        }
        if (d.started || offline.has(t.id)) return
        val i = queue.indexOfFirst { offline.has(it.id) }
        if (i < 0) return
        val s = queue.removeAt(i)
        queue.add(0, t)
        d.load(s)
        store()
    }

    private fun fill() {
        if (current.track == null && next.track == null) {
            take()?.let { fader = active.toFloat(); current.load(it, patience()) }
        }
        if (current.track != null && next.track == null) take()?.let { next.load(it, patience()) }
    }

    /** O outro deck vira o ativo e o antigo recebe a próxima da fila. */
    private fun commit() {
        current.clear()
        active = 1 - active
        mixing = false
        waiting = false
        gliding = true
        changed()
    }

    /** Músicas que falharam e quantas tinham carregado até ali. */
    private val failed = HashMap<String, Int>()
    private var loaded = 0
    private var refused = 0

    /** Depois de duas recusas seguidas o problema é a rede ou o YouTube: consulta mais devagar. */
    private fun patience() = if (refused >= 2) 10_000L else 0L

    /**
     * Quem falha vai para o fim da fila e só sai dela se falhar de novo depois de outra ter carregado.
     * Assim uma recusa geral do YouTube não esvazia a fila.
     */
    private fun onFailed(deck: Deck, t: Track, reason: String) {
        refused++
        val before = failed[t.id]
        val drop = before != null && loaded > before
        failed[t.id] = loaded
        val why = when {
            "your age" in reason -> "o YouTube exige confirmar a idade"
            Regex("\\bbot\\b|429|captcha|limitou", RegexOption.IGNORE_CASE).containsMatchIn(reason) -> "o YouTube limitou esta rede por um tempo"
            "not available" in reason || "unavailable" in reason -> "o YouTube diz que o vídeo não está disponível"
            else -> reason.take(90).ifEmpty { "erro no áudio" }
        }
        message = "\"${t.title}\" não tocou: $why. " + if (drop) "Tirei da fila." else "Foi para o fim da fila."
        deck.clear()
        if (!drop) queue += t
        if (deck === current && next.track != null) commit() else { mixing = false; gliding = true; changed() }
    }

    private fun tick(dt: Long) {
        decks.forEach { d -> val was = d.preparing; d.tick(); if (was && d.canPlay) { loaded++; refused = 0 } }
        rescue()
        refill()
        val home = active.toFloat()
        if (gliding) {
            val step = dt / 600f
            if (abs(fader - home) <= step) { fader = home; gliding = false } else fader += if (home > fader) step else -step
        }
        if (playing) advance(dt)
        // Só divide o volume quando os dois tocam; mover o fader sem próxima música não gera silêncio.
        val (a, b) = MixPlan.gains(fader)
        val both = current.started && next.started
        decks.forEachIndexed { i, d -> d.volume(if (both) (if (i == 0) a else b) else 1f) }
    }

    private fun advance(dt: Long) {
        val c = current
        val n = next
        if (c.track == null) { if (n.track != null) commit() else fill(); return }
        if (c.ended) {
            if (n.canPlay) { n.run(true); commit() } else if (n.track == null) { c.clear(); changed() }
            return
        }
        if (c.canPlay && !c.started) c.run(true)
        if (n.ended) { n.clear(); mixing = false; gliding = true; changed(); return }
        if (gliding) return

        if (waiting && n.canPlay && !touching) startMix()
        if (n.track == null) waiting = false
        if (!touching && !mixing && n.canPlay) {
            val fade = MixPlan.fadeMs((store.fadeSeconds * 1000).toLong(), c.start, c.end, Long.MAX_VALUE)
            if (c.canPlay && c.position >= c.end - fade) startMix()
        }
        if (mixing && (n.canPlay || n.started)) {
            val step = dt.toFloat() / mixMs
            fader = (fader + if (active == 0) step else -step).coerceIn(0f, 1f)
        }
        val away = abs(fader - active)
        if (away > 0.02f && n.canPlay && !n.started) n.run(true)
        if (away >= 0.99f && n.started) commit()
        else if (away <= 0.01f && !mixing && n.started) n.run(false)
    }

    private companion object {
        /** Com esta quantidade ou menos na fila, o Sem fim busca mais. */
        const val LOW = 2
        const val BATCH = 10
        const val MAX_SECONDS = 600L
    }
}
