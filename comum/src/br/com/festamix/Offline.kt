package br.com.festamix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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

/** Música guardada no aparelho. [segments] é nulo se os cortes da comunidade não puderam ser lidos ao baixar. */
class LocalCopy(val source: Source, val segments: List<Segment>?)

/**
 * Músicas baixadas a pedido da pessoa. Cada uma é uma pasta com a mesma lista de trechos do YouTube,
 * apontando para arquivos locais: o som passa pelo mesmo caminho de quando toca pela internet.
 * Use só na thread principal, menos [open].
 */
class Offline(root: File, private val scope: CoroutineScope) {
    private val dir = File(root, "offline")
    val saved = mutableStateMapOf<String, Track>()
    var bytes by mutableLongStateOf(0L)
        private set
    var busy by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
        private set

    private val pending = ArrayDeque<Track>()
    private var job: Job? = null
    private var total = 0

    init {
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                dir.listFiles().orEmpty().mapNotNull { d ->
                    if (d.name.endsWith(TEMP)) { d.deleteRecursively(); null }
                    else runCatching { JSONObject(File(d, META).readText()).let { trackOf(it) to it.getLong("size") } }.getOrNull()
                }
            }
            found.forEach { (t, size) -> if (saved.put(t.id, t) == null) bytes += size }
        }
    }

    fun has(id: String) = id in saved

    fun cover(t: Track): Any? = if (has(t.id)) File(dir, "${t.id}/$COVER").takeIf { it.exists() } ?: t.thumb else t.thumb

    /** Lê o disco; pode ser chamada de qualquer thread. */
    fun open(id: String): LocalCopy? = runCatching {
        val d = File(dir, id)
        val o = JSONObject(File(d, META).readText())
        val segments = o.optJSONArray("segs")?.let { a ->
            List(a.length()) { a.getJSONObject(it).let { s -> Segment(s.getLong("s"), s.getLong("e"), s.getString("c")) } }
        }
        val list = File(d, LIST)
        check(list.exists())
        LocalCopy(Source(list.toURI().toASCIIString().replaceFirst("file:/", "file:///"), true, o.getDouble("gain").toFloat()), segments)
    }.getOrNull()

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
        while (true) {
            val t = pending.firstOrNull() ?: break
            status = "Baixando ${done + failed + 1} de $total: ${t.title}"
            var size: Long? = null
            for (attempt in 1..3) {
                try {
                    size = withContext(Dispatchers.IO) { fetch(t) }
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    delay(2_000L * attempt)
                }
            }
            if (size != null) { saved[t.id] = t; bytes += size; done++ } else failed++
            pending.removeFirstOrNull()
        }
        busy = false
        status = (if (done > 0) "$done ${if (done == 1) "música pronta" else "músicas prontas"} para tocar sem internet. " else "") +
            if (failed > 0) "$failed não ${if (failed == 1) "baixou" else "baixaram"}: confira a internet e o espaço livre e tente de novo." else ""
    }

    private suspend fun fetch(t: Track): Long {
        val (real, source) = YouTube.open(t)
        check(source.hls) { "Formato sem suporte offline" }
        val list = YouTube.get(source.url)
        check("#EXT-X-KEY" !in list && "#EXT-X-MAP" !in list) { "Formato sem suporte offline" }
        val parts = YouTube.parts(list)
        check(parts.isNotEmpty())
        val temp = File(dir, t.id + TEMP)
        try {
            temp.deleteRecursively()
            check(temp.mkdirs())
            var size = 0L
            parts.forEachIndexed { i, p ->
                currentCoroutineContext().ensureActive()
                val b = YouTube.bytes(p.url)
                File(temp, "$i.aac").writeBytes(b)
                size += b.size
            }
            var n = 0
            File(temp, LIST).writeText(list.lineSequence().joinToString("\n") { if (it.startsWith("http")) "${n++}.aac" else it })
            t.thumb?.let { runCatching { YouTube.bytes(it) }.getOrNull() }?.let { File(temp, COVER).writeBytes(it); size += it.size }
            val meta = t.json().put("gain", source.gain.toDouble()).put("size", size)
            // Todos os tipos de corte: quais pular é decidido na hora de tocar.
            runCatching { YouTube.segments(real.id, Store.CATEGORIES) }.getOrNull()?.let { all ->
                meta.put("segs", JSONArray().also { a -> all.forEach { a.put(JSONObject().put("s", it.start).put("e", it.end).put("c", it.category)) } })
            }
            File(temp, META).writeText(meta.toString())
            currentCoroutineContext().ensureActive()
            val to = File(dir, t.id)
            to.deleteRecursively()
            check(temp.renameTo(to)) { "Não consegui gravar" }
            return size
        } finally {
            temp.deleteRecursively()
        }
    }

    /** Apaga tudo, menos o que está nos decks. */
    fun clear(keep: Set<String>) {
        if (busy) cancel()
        val gone = saved.keys.filter { it !in keep }
        gone.forEach { saved.remove(it) }
        status = ""
        scope.launch {
            bytes = withContext(Dispatchers.IO) {
                gone.forEach { File(dir, it).deleteRecursively() }
                dir.walk().filter { it.isFile }.sumOf { it.length() }
            }
        }
    }

    private companion object {
        const val TEMP = ".tmp"
        const val META = "musica.json"
        const val LIST = "lista.m3u8"
        const val COVER = "capa.jpg"
    }
}
