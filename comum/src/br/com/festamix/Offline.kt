package br.com.festamix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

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
        file.parentFile?.mkdirs()
        val temp = File(file.path + ".tmp")
        temp.writeText(o.toString())
        // Troca de uma vez: se o aparelho desligar no meio, a versão antiga continua inteira.
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        all.keys.retainAll(next.keys)
        all.putAll(next)
    }.isSuccess
}

/** Músicas baixadas a pedido da pessoa. Ficam fora do limite do cache. */
class Offline(root: File, scope: CoroutineScope, private val cache: Cache, private val memory: Memory, private val gate: Gate) : Songs(root, "offline", scope) {
    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set

    private val pending = ArrayDeque<Track>()
    private var job: Job? = null
    private var total = 0

    fun download(tracks: List<Track>) {
        val fresh = tracks.distinctBy { it.id }.filter { t -> !has(t.id) && pending.none { it.id == t.id } }
        if (fresh.isEmpty()) { if (!busy) status = "Todas já estão baixadas."; return }
        if (!busy) total = 0
        total += fresh.size
        pending += fresh
        if (!busy) { busy = true; val old = job; job = scope.launch { old?.join(); run() } }
    }

    fun cancel() {
        job?.cancel()
        pending.clear()
        busy = false
        status = "Download parado. As músicas que terminaram continuam salvas."
    }

    private suspend fun run() {
        var done = 0
        var failed = 0
        var blocked = 0
        while (true) {
            val t = pending.firstOrNull() ?: break
            status = "Baixando ${done + failed + blocked + 1} de $total: ${t.title}"
            var size: Long? = null
            var tries = 0
            while (size == null && tries < 3 && memory.refused(t.id) == null) {
                try {
                    size = fetch(t)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    when (val r = YouTube.refusal(e)) {
                        // A rede está bloqueada: o gate espera a hora de tentar de novo.
                        Refusal.LIMIT -> Unit
                        null -> { tries++; delay(2_000L * tries) }
                        else -> memory.refuse(t.id, r)
                    }
                }
            }
            if (size != null) { added(t.copy(auto = false), size); done++ } else if (memory.refused(t.id) != null) blocked++ else failed++
            pending.removeFirstOrNull()
        }
        busy = false
        status = listOfNotNull(
            if (done > 0) "$done ${if (done == 1) "música pronta" else "músicas prontas"} para tocar sem internet." else null,
            if (blocked > 0) "$blocked ${if (blocked == 1) "bloqueada" else "bloqueadas"} pelo YouTube." else null,
            if (failed > 0) "$failed não ${if (failed == 1) "baixou" else "baixaram"}: confira a internet e o espaço livre e tente de novo." else null,
        ).joinToString(" ")
    }

    private suspend fun fetch(t: Track): Long {
        // Já está no cache: copia, sem consultar nada.
        if (cache.has(t.id)) withContext(Dispatchers.IO) { copyFrom(cache, t.id) }?.let { return it }
        val source = memory.address(t.id) ?: gate.pass { withContext(Dispatchers.IO) { YouTube.resolve(t.id) } }
        check(source.hls) { "Formato sem suporte offline" }
        return withContext(Dispatchers.IO) { record(source).finish(t, runCatching { YouTube.segments(t.id, Store.CATEGORIES) }.getOrNull()) }
    }

    override fun clear(keep: Set<String>) {
        if (busy) cancel()
        status = ""
        super.clear(keep)
    }
}
