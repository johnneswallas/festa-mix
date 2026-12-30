package br.com.festamix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

fun Track.json(): JSONObject = JSONObject().put("id", id).put("t", title).put("a", artist).put("s", seconds).put("i", thumb ?: "").apply { if (auto) put("auto", true) }

fun trackOf(o: JSONObject) = Track(o.getString("id"), o.getString("t"), o.getString("a"), o.getLong("s"), o.getString("i").ifEmpty { null }, o.optBoolean("auto"))

/** Playlists que a pessoa salvou, em um arquivo só. */
class Playlists(root: File) {
    private val file = File(root, "playlists.json")
    val all = mutableStateMapOf<String, List<Track>>().apply {
        runCatching {
            val o = JSONObject(file.readText())
            for (k in o.keys()) put(k, o.getJSONArray(k).let { a -> List(a.length()) { trackOf(a.getJSONObject(it)) } })
        }
    }

    fun save(name: String, tracks: List<Track>) = write(all + (name to tracks))

    fun delete(name: String) = write(all - name)

    /** Só muda a tela depois de gravar; devolve false se o disco recusou. */
    private fun write(next: Map<String, List<Track>>): Boolean = runCatching {
        val o = JSONObject()
        next.forEach { (k, v) -> o.put(k, JSONArray().also { a -> v.forEach { t -> a.put(t.json()) } }) }
        file.replaceText(o.toString())
        all.keys.retainAll(next.keys)
        all.putAll(next)
    }.isSuccess
}

fun List<Track>.json() = JSONArray().also { a -> forEach { a.put(it.json()) } }.toString()

fun tracksOf(text: String?): List<Track> = runCatching { JSONArray(text ?: "[]").let { a -> List(a.length()) { trackOf(a.getJSONObject(it)) } } }.getOrDefault(emptyList())

/**
 * Músicas baixadas a pedido da pessoa. Ficam fora do limite do cache. O que falta fica gravado e continua ao reabrir o app.
 * [slots]: quantas baixam ao mesmo tempo. [step] precisa ser chamado com frequência.
 */
class Offline(
    root: File, scope: CoroutineScope, private val cache: Cache, private val memory: Memory, private val gate: Gate, private val log: Log,
    private val net: () -> Net?, private val slots: () -> Int,
) : Songs(root, "offline", scope) {
    private val file = Saver(File(root, "baixar.json"), scope)
    private val pending = mutableStateListOf<Track>()
    private val running = mutableStateMapOf<String, Job>()
    private var loaded = false
    private var total by mutableIntStateOf(0)
    private var done by mutableIntStateOf(0)
    private var blocked by mutableIntStateOf(0)
    private var failed by mutableIntStateOf(0)
    private var note by mutableStateOf("")
    /** Aceitou gastar dados móveis, ou preferiu esperar; vale até voltar ao Wi-Fi. */
    private var mobile by mutableStateOf(false)
    private var patient by mutableStateOf(false)

    init {
        scope.launch {
            val old = tracksOf(withContext(Dispatchers.IO) { file.read() })
            while (!ready) delay(50)
            loaded = true
            put(old)
        }
    }

    val busy get() = pending.isNotEmpty()
    val left get() = pending.size
    val parallel get() = running.size
    private val held get() = net()?.metered == true && !mobile
    /** Está nos dados móveis e a pessoa ainda não disse se quer baixar assim. */
    val asking get() = busy && held && !patient
    val working get() = busy && !held
    /** Tamanho aproximado do que falta. */
    val estimate get() = pending.sumOf { (if (it.seconds > 0) it.seconds else 240) * 16_500 }

    val status get() = when {
        !busy -> note
        held -> "Esperando o Wi-Fi: ${if (left == 1) "falta 1 música" else "faltam $left músicas"}."
        net() != null && net()?.id == null -> "Esperando a internet: ${if (left == 1) "falta 1 música" else "faltam $left músicas"}."
        else -> "Baixando ${(done + failed + blocked + 1).coerceAtMost(total)} de $total" + pending.filter { it.id in running }.joinToString(", ") { it.title }.let { if (it.isEmpty()) "" else ": $it" }
    }

    fun download(tracks: List<Track>) { if (put(tracks) == 0 && !busy) note = "Todas já estão baixadas." else patient = false }

    private fun put(tracks: List<Track>): Int {
        val known = pending.mapTo(HashSet()) { it.id }
        val fresh = tracks.filter { !has(it.id) && known.add(it.id) }
        if (fresh.isEmpty()) return 0
        if (!busy) { total = 0; done = 0; blocked = 0; failed = 0 }
        total += fresh.size
        pending += fresh
        store()
        return fresh.size
    }

    fun useMobile() { mobile = true }
    fun waitWifi() { patient = true }

    private fun store() { if (loaded) { val now = pending.toList(); file.save { now.json() } } }
    fun flush() = file.flush()

    fun cancel() {
        running.values.toList().forEach { it.cancel() }
        pending.clear()
        store()
        note = "Download parado. As músicas que terminaram continuam salvas."
    }

    override fun remove(ids: Collection<String>, inUse: Set<String>) {
        val gone = ids.toSet()
        if (pending.any { it.id in gone }) {
            gone.forEach { running[it]?.cancel() }
            total -= pending.count { it.id in gone }
            pending.removeAll { it.id in gone }
            store()
        }
        super.remove(ids, inUse)
    }

    /** Começa e pausa downloads conforme a rede e a festa. */
    fun step() {
        val n = net() ?: return
        if (n.id != null && !n.metered) { mobile = false; patient = false }
        if (!loaded || !busy) return
        if (held) { running.values.toList().forEach { it.cancel() }; return }
        if (n.id == null) return
        while (running.size < slots()) {
            val t = pending.firstOrNull { it.id !in running } ?: return
            val job = scope.launch(start = CoroutineStart.LAZY) { try { work(t) } finally { running.remove(t.id) } }
            running[t.id] = job
            job.start()
        }
    }

    private suspend fun work(t: Track) {
        var size: Long? = null
        var tries = 0
        while (size == null && memory.refused(t.id) == null) {
            try {
                size = fetch(t)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                when (val r = YouTube.refusal(e)) {
                    // A rede está bloqueada: o gate segura até a hora de tentar de novo.
                    Refusal.LIMIT -> Unit
                    null -> {
                        memory.forget(t.id)
                        // Sem internet não é culpa da música.
                        if (net()?.id != null) tries++
                        log.add("Download de \"${t.title}\", tentativa $tries: $e")
                        if (tries >= if (e is IOException) 8 else 3) break
                        delay(2_000L * tries.coerceAtLeast(1))
                    }
                    else -> { memory.refuse(t.id, r); log.add("Download de \"${t.title}\" recusado: ${e.message}") }
                }
            }
        }
        if (size != null) { added(t.copy(auto = false), size); done++ } else if (memory.refused(t.id) != null) blocked++ else failed++
        pending.removeAll { it.id == t.id }
        store()
        if (!busy) note = listOfNotNull(
            if (done > 0) "$done ${if (done == 1) "música pronta" else "músicas prontas"} para tocar sem internet." else null,
            if (blocked > 0) "$blocked ${if (blocked == 1) "bloqueada" else "bloqueadas"} pelo YouTube." else null,
            if (failed > 0) "$failed não ${if (failed == 1) "baixou" else "baixaram"}. O motivo está em Ajustes, no Log." else null,
        ).joinToString(" ")
    }

    private suspend fun fetch(t: Track): Long {
        // Já está no cache: copia, sem consultar nada.
        if (cache.has(t.id)) withContext(Dispatchers.IO) { copyFrom(cache, t.id) }?.let { return it }
        val source = memory.address(t.id) ?: gate.pass(false) { withContext(Dispatchers.IO) { YouTube.resolve(t.id) } }
        check(source.hls) { "Formato sem suporte offline" }
        return withContext(Dispatchers.IO) { record(source).finish(t, runCatching { YouTube.segments(t.id, Store.CATEGORIES) }.getOrNull()) }
    }
}
