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
import kotlinx.coroutines.yield
import kotlin.math.abs

/**
 * Dois decks e uma fila. O deck ativo toca; o outro já fica com a próxima música carregada.
 * Tudo passa pelo [fader]: a mixagem automática apenas o move sozinha.
 * Use só na thread principal.
 */
class MixEngine(private val platform: Platform, waits: List<Long>? = null, cacheLimit: Int? = null, calm: Long = 3_000) {
    /** Vale enquanto o app estiver aberto, em qualquer aba. */
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val version get() = platform.version
    val system get() = if (platform.installer == ".apk") "Android" else "PC"
    val store = Store(platform)
    val updater = Updater(platform, scope)
    val playlists = Playlists(platform.data())
    val log = Log(platform.data(), scope)
    /** Nula até a primeira leitura. */
    private var net by mutableStateOf<Net?>(null)
    private val saver = Saver(java.io.File(platform.data(), "fila.json"), scope)
    val memory = Memory(platform.data(), scope)
    val gate = (::limited).let { if (waits == null) Gate(calm = calm, onLimit = it) else Gate(waits, calm, it) }
    val cache = (::inDecks).let { if (cacheLimit == null) Cache(platform.data(), scope, inUse = it) else Cache(platform.data(), scope, cacheLimit, it) }
    val offline = Offline(platform.data(), scope, cache, memory, gate, log, { net }) { if (net?.metered == true) 1 else if (playing) 2 else 4 }
    private val library = Library(offline, cache, memory, gate, log)
    val othersPause get() = platform.othersPause
    val queue = mutableStateListOf<Track>()
    val decks = List(2) { Deck(platform, scope, store::categories, ::online, library, { (store.startCut * 1000).toLong() to (store.endCut * 1000).toLong() }, ::onFailed, ::onRefused, ::behind) }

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

    val current: Deck get() = decks[active]
    val next get() = decks[1 - active]

    private var mixMs = 8_000L
    private var gliding = false
    private var touching = false
    private var interrupted = false

    init {
        queue += saver.read()?.let(::tracksOf) ?: store.oldQueue()
        fill()
        scope.launch {
            yield()
            while (true) {
                val now = withContext(Dispatchers.IO) { runCatching { platform.network() }.getOrNull() }
                if (now != null && now != net) {
                    val old = net
                    net = now
                    if (old == null || old.id != now.id) log.add(
                        if (now.id == null) (if (now.blocked) "O Android cortou a internet do app" else "Sem internet")
                        else (if (old == null) "Rede" else "Rede mudou") + (if (now.kind.isEmpty()) "" else ": ${now.kind}") + if (now.metered) " (limitada)" else "",
                    )
                    if (old != null && old.id != now.id) {
                        gate.reset()
                        noNetUntil = 0
                        withContext(Dispatchers.IO) { YouTube.networkChanged() }
                        if (now.id != null) decks.forEach { it.restartWait() }
                    }
                }
                delay(2_000)
            }
        }
        scope.launch {
            // Espera o resto da classe existir.
            yield()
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

    private fun inDecks(): Set<String> = decks.mapNotNull { it.track?.id }.toSet()

    private fun online() = net == null || net?.id != null

    /** Só no log: o app tenta de novo sozinho. */
    private fun limited(wait: Long) = log.add("O YouTube recusou os pedidos por enquanto. Nova tentativa em ${wait / 1000} s")

    private fun explain(t: Track, why: Refusal) {
        message = if (why == Refusal.AGE) "\"${t.title}\" tem bloqueio de idade e não pode ser tocada. Escolha outra."
        else "\"${t.title}\" está bloqueada pelo YouTube e não pode ser tocada. Escolha outra."
    }

    /** Já se sabe que não toca: avisa na hora, sem consultar de novo. */
    private fun known(t: Track): Boolean {
        val why = memory.refused(t.id)?.takeIf { !library.has(t.id) } ?: return false
        explain(t, why)
        return true
    }

    /** Não há mais nada para tocar além desta; a atual que já acabou não conta. */
    private fun alone(t: Track) = party().all { it.id == t.id || (current.ended && it.uid == current.track?.uid) }

    private fun behind(d: Deck) = d !== current && current.searching

    /** O YouTube não libera esta música: avisa, tira da fila e segue. */
    private fun onRefused(deck: Deck, t: Track, why: Refusal) {
        memory.refuse(t.id, why)
        queue.removeAll { it.id == t.id }
        explain(t, why)
        deck.clear()
        if (deck === current && next.track != null) commit() else { mixing = false; gliding = true; changed() }
    }

    fun cover(t: Track): Any? = library.cover(t.id) ?: t.thumb

    fun clearCache() = eraseCached(cache.saved.keys.toList())

    private fun unwanted(ids: Collection<String>): Set<String> = inDecks().also { d -> library.unwanted += ids.filter { it in d } }

    fun eraseCached(ids: Collection<String>) = cache.remove(ids, unwanted(ids))

    /** Apaga do aparelho, baixada ou do cache. A que está tocando some quando terminar. */
    fun erase(ids: Collection<String>) { val used = unwanted(ids); offline.remove(ids, used); cache.remove(ids, used) }

    /** Das músicas [ids] da playlist, as que nenhuma outra playlist usa. */
    fun only(name: String, ids: Collection<String>): List<String> {
        val others = playlists.all.filterKeys { it != name }.values.flatMapTo(HashSet()) { l -> l.map { it.id } }
        return ids.filter { it !in others }
    }

    fun size(id: String) = offline.sizes[id] ?: cache.sizes[id] ?: 0L

    /** Tira da playlist e apaga do aparelho. Uma playlist que ficou vazia some. */
    fun removeFromPlaylist(name: String, ids: Collection<String>) {
        val gone = ids.toSet()
        val mine = only(name, gone)
        val left = playlists.all[name].orEmpty().filter { it.id !in gone }
        if (if (left.isEmpty()) playlists.delete(name) else playlists.save(name, left)) erase(mine) else message = "Não consegui gravar. Confira o espaço livre."
    }

    /** Falharam várias vezes e saíram da fila. */
    val unplayed = mutableStateListOf<Track>().apply { addAll(store.loadUnplayed()) }

    fun forgetUnplayed(ids: Collection<String>) { val gone = ids.toSet(); unplayed.removeAll { it.id in gone }; store.saveUnplayed(unplayed) }

    fun retry(ids: Collection<String>) {
        val again = unplayed.filter { it.id in ids }
        ids.forEach { failed.remove(it) }
        forgetUnplayed(ids)
        load(again)
    }

    private fun repeated(t: Track): Boolean {
        val place = where(t.id)
        if (place == null || again == t.id) { again = null; return false }
        again = t.id
        message = "\"${t.title}\" $place."
        return true
    }

    fun add(t: Track) { if (!known(t) && !repeated(t)) { insert(t.copy(auto = false)); changed() } }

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
        val here = party().mapTo(HashSet()) { it.id }
        val fresh = tracks.filter { it.id !in here && (memory.refused(it.id) == null || library.has(it.id)) }.distinctBy { it.id }
        fresh.forEach { insert(it); uids?.add(it.uid) }
        changed()
        return fresh.size
    }

    /** Quantas destas o YouTube já recusou, e por isso não entram na fila. */
    fun refused(tracks: List<Track>) = tracks.count { memory.refused(it.id) != null && !library.has(it.id) }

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
        // Com a rede bloqueada ou caída, perguntar só atrapalha.
        if (gate.closed || !online()) { if (queue.isEmpty() && next.track == null) enqueue(fromDevice()); return }
        seeking = true
        scope.launch {
            try {
                var fresh = emptyList<Track>()
                var answered = false
                for (s in seeds) {
                    fresh = unheard(withContext(Dispatchers.IO) { try { YouTube.recommended(s.id).also { answered = true } } catch (e: java.io.IOException) { throw e } catch (e: Exception) { if (YouTube.refusal(e) == Refusal.LIMIT) throw e; emptyList() } })
                    if (fresh.isNotEmpty()) break
                }
                // Já tocou tudo o que o YouTube recomenda: melhor repetir do que parar.
                if (fresh.isEmpty() && answered) played.clear()
                enqueue(fresh.ifEmpty { if (queue.isEmpty()) fromDevice() else fresh })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Sem YouTube: espera voltar e, se a fila zerar, usa as baixadas.
                if (queue.isEmpty()) enqueue(fromDevice())
            } finally {
                seeking = false
                seekAt = System.nanoTime() / 1_000_000 + 15_000
            }
        }
    }

    /** Músicas do aparelho em ordem sorteada, de preferência as que ainda não tocaram. */
    private fun fromDevice(): List<Track> {
        val saved = library.all().filter { where(it.id) == null }.shuffled()
        return saved.filter { it.id !in played }.ifEmpty { saved }
    }

    private fun unheard(found: List<Track>): List<Track> {
        val names = (played.values + party()).mapTo(HashSet(), ::nameOf)
        return found.filter { it.seconds in 1..MAX_SECONDS && it.id !in played && where(it.id) == null && memory.refused(it.id) == null && names.add(nameOf(it)) }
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

    /** Aplica na hora os cortes de início e fim escolhidos nos ajustes. */
    fun recut() = decks.forEach { it.recut() }

    /** Toca logo depois da atual; a que estava preparada volta para o começo da fila. */
    fun addNext(t: Track) {
        if (known(t)) return
        val i = queue.indexOfFirst { it.id == t.id }
        if (i >= 0 && t.id != next.track?.id && t.id != current.track?.id) promote(i) else if (!repeated(t)) cue(t.copy())
    }

    private fun cue(t: Track) {
        val cued = next.track
        if (cued == null || next.started) queue.add(0, t)
        else { queue.add(0, cued); next.load(t) }
        changed()
    }

    fun promote(index: Int) { if (index in queue.indices) cue(queue.removeAt(index)) }

    fun removeAt(index: Int) { if (index in queue.indices) { queue.removeAt(index); changed() } }

    fun move(index: Int, by: Int) {
        val to = index + by
        if (index in queue.indices && to in queue.indices) { queue.add(to, queue.removeAt(index)); store() }
    }

    /** Enquanto arrasta: troca de lugar sem gravar a cada passo. [dropped] grava no fim. */
    fun drag(from: Int, to: Int) { if (from in queue.indices && to in queue.indices) queue.add(to, queue.removeAt(from)) }

    fun dropped() = store()

    /** Tira a música preparada no deck que não está tocando. */
    fun eject() { if (!next.started) { waiting = false; next.clear(); changed() } }

    /** A fila que acabou de ser limpa, enquanto ainda dá para desfazer. */
    var cleared by mutableStateOf<List<Track>>(emptyList())
        private set

    fun clearQueue() {
        val old = queue.toList()
        cleared = old
        queue.clear()
        store()
        scope.launch { delay(15_000); if (cleared === old) cleared = emptyList() }
    }

    fun unclear() {
        val here = party().mapTo(HashSet()) { it.uid }
        queue.addAll(0, cleared.filter { it.uid !in here })
        cleared = emptyList()
        changed()
    }

    private fun changed() { fill(); store() }

    private fun store() { val now = party(); saver.save { now.json() } }

    /** O app vai fechar: grava o que ainda estava esperando. */
    fun flush() { saver.flush(); offline.flush(); log.flush() }

    /** O app voltou para a tela: agora o Android deixa ligar o serviço de download. */
    fun wake() { told = false }

    private var told = false

    private var noNetUntil = 0L

    /** A próxima da fila; sem internet ou com a rede bloqueada, a primeira que já estiver no aparelho. */
    private fun take(): Track? {
        if (queue.isEmpty()) return null
        val i = if (!library.empty && (gate.closed || System.nanoTime() / 1_000_000 < noNetUntil || !online())) queue.indexOfFirst { library.has(it.id) } else 0
        return queue.removeAt(i.coerceAtLeast(0))
    }

    /** Sem internet, uma música que não carrega volta para a fila e dá lugar a uma do aparelho, para a festa não parar. */
    private fun rescue() {
        // Com a festa em silêncio a paciência é menor: entra a que já estiver pronta.
        val silent = playing && (current.ended || !current.canPlay)
        // A atual que travou no meio só sai quando a outra puder tocar; até lá, quem precisa de socorro é a outra.
        val waiting = listOf(current, next).filter { it.track != null && !(it.started && !(it === current && next.canPlay)) }
        val late = waiting.firstOrNull { it.stuck }
        val d = late ?: waiting.firstOrNull { silent && it.waited > SILENCE } ?: return
        if (late == null && !(d === current && next.canPlay) && queue.none { library.has(it.id) }) return
        val t = d.track ?: return
        if (System.nanoTime() / 1_000_000 >= noNetUntil) log.add("\"${t.title}\" " + (if (d.limited) "espera o YouTube liberar a rede" else if (!online()) "espera a internet voltar" else "demorou para carregar") + if (library.empty) "; nenhuma música no aparelho para tocar no lugar" else "; procurando uma do aparelho")
        noNetUntil = System.nanoTime() / 1_000_000 + 60_000
        if (d === current && next.canPlay) {
            val began = d.started
            commit()
            if (!began) { queue.add(0, t); store() }
            return
        }
        if (d.started) return
        // Terminou de baixar enquanto esperava: abre a cópia do aparelho.
        if (library.has(t.id)) { d.load(t); return }
        val i = queue.indexOfFirst { library.has(it.id) }
        val s = when {
            i >= 0 -> queue.removeAt(i)
            // Com o Sem fim ligado a festa não para: usa qualquer uma do aparelho, de preferência que ainda não tocou.
            store.endless -> fromDevice().firstOrNull()?.copy(auto = true) ?: return
            else -> return
        }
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

    /** Músicas que falharam: quantas vezes e quantas outras tinham carregado até ali. */
    private val failed = HashMap<String, Pair<Int, Int>>()
    private var loaded = 0
    private var refused = 0

    /** Depois de duas recusas seguidas o problema é a rede ou o YouTube: consulta mais devagar. */
    private fun patience() = if (refused >= 2) 10_000L else 0L

    /**
     * Quem falha volta 3 posições à frente; depois de [FAILURES] falhas sai da fila e vai para a lista das que não tocaram.
     * Só conta de novo se outra carregou no meio: uma recusa geral do YouTube não esvazia a fila.
     */
    private fun onFailed(deck: Deck, t: Track, reason: String) {
        refused++
        val before = failed[t.id]
        val count = if (before == null) 1 else if (loaded > before.second || alone(t)) before.first + 1 else before.first
        log.add("\"${t.title}\" não tocou ($count): $reason")
        deck.clear()
        if (count >= FAILURES) {
            failed.remove(t.id)
            unplayed.removeAll { it.id == t.id }
            unplayed += t.copy(auto = false)
            store.saveUnplayed(unplayed)
            message = "\"${t.title}\" não tocou e saiu da fila."
        } else {
            failed[t.id] = count to loaded
            queue.add(minOf(3, queue.size), t)
        }
        if (deck === current && next.track != null) commit() else { mixing = false; gliding = true; changed() }
    }

    private fun tick(dt: Long) {
        decks.forEach { d -> val was = d.preparing; d.tick(); if (was && d.canPlay) { loaded++; refused = 0 } }
        rescue()
        refill()
        offline.step()
        val used = inDecks()
        offline.sweep(used)
        cache.sweep(used)
        library.unwanted.retainAll(used)
        if (offline.working != told) { told = !told; platform.downloading(told) }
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
        const val FAILURES = 3
        /** Silêncio máximo, em ms, se houver outra música pronta. */
        const val SILENCE = 8_000L
        const val BATCH = 10
        const val MAX_SECONDS = 600L
    }
}

/** Tudo o que já está no aparelho, baixado ou do cache, e o que se sabe sobre o resto. */
class Library(private val offline: Offline, val cache: Cache, val memory: Memory, val gate: Gate, val log: Log) {
    /** Apagadas pela pessoa enquanto tocavam: não voltam para o cache. */
    val unwanted = HashSet<String>()
    val empty get() = offline.saved.isEmpty() && cache.saved.isEmpty()
    fun has(id: String) = offline.has(id) || cache.has(id)
    fun open(id: String) = offline.open(id) ?: cache.open(id)
    fun cover(id: String) = offline.cover(id) ?: cache.cover(id)
    fun all(): List<Track> = (offline.saved.values + cache.saved.values).distinctBy { it.id }
}
