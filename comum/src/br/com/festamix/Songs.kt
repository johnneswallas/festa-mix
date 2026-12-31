package br.com.festamix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

private const val TEMP = ".tmp"
private const val META = "musica.json"
private const val LIST = "lista.m3u8"
private const val COVER = "capa.jpg"

/** Música guardada no aparelho. [segments] é nulo se os cortes da comunidade não puderam ser lidos ao guardar. */
class LocalCopy(val source: Source, val segments: List<Segment>?)

/**
 * Pasta de músicas guardadas. Cada uma é uma subpasta com a mesma lista de trechos do YouTube,
 * apontando para arquivos locais: o som passa pelo mesmo caminho de quando toca pela internet.
 * Use só na thread principal, menos [open].
 */
abstract class Songs(root: File, name: String, protected val scope: CoroutineScope) {
    protected val dir = File(root, name)
    val saved = mutableStateMapOf<String, Track>()
    var bytes by mutableLongStateOf(0L)
        protected set

    /** Já leu a pasta. */
    protected var ready = false
        private set
    val sizes = mutableStateMapOf<String, Long>()

    /** Apagadas da lista, mas ainda tocando: o arquivo sai em [sweep]. */
    private val later = HashSet<String>()

    init {
        val began = System.currentTimeMillis()
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                dir.listFiles().orEmpty().mapNotNull { d ->
                    // Sobras de quando o app foi fechado no meio; as desta abertura ainda estão em uso.
                    if (d.name.endsWith(TEMP)) { if (d.lastModified() < began) d.deleteRecursively(); null }
                    // Apagada enquanto tocava, com o app fechado logo depois.
                    else if (!File(d, META).exists()) { if (d.lastModified() < began) d.deleteRecursively(); null }
                    else runCatching { JSONObject(File(d, META).readText()).let { trackOf(it) to it.getLong("size") } }.getOrNull()
                }
            }
            // Uma que acabou de ser gravada tem dados mais novos.
            found.forEach { (t, size) -> if (!has(t.id)) added(t, size) }
            ready = true
        }
    }

    protected fun added(t: Track, size: Long) {
        later -= t.id
        saved[t.id] = t
        bytes += size - (sizes.put(t.id, size) ?: 0L)
    }

    /** Apaga do aparelho. As que estão em [inUse] somem da lista já, e o arquivo sai quando pararem de tocar. */
    open fun remove(ids: Collection<String>, inUse: Set<String> = emptySet()) {
        val gone = ids.filter { saved.remove(it) != null }
        gone.forEach { bytes -= sizes.remove(it) ?: 0L }
        val (wait, now) = gone.partition { it in inUse }
        later += wait
        // Sem este arquivo ela não volta para a lista ao reabrir o app; o áudio continua até parar de tocar.
        wait.forEach { File(dir, "$it/$META").delete() }
        erase(now)
    }

    fun sweep(inUse: Set<String>) {
        if (later.isEmpty()) return
        val now = later.filter { it !in inUse }
        later -= now.toSet()
        erase(now)
    }

    private fun erase(ids: List<String>) {
        if (ids.isEmpty()) return
        scope.launch {
            withContext(Dispatchers.IO) {
                // Tira do nome definitivo primeiro: se baixar de novo ao mesmo tempo, a cópia nova não é apagada.
                ids.map { File(dir, it) to File(dir, "$it-${System.nanoTime()}$TEMP") }.forEach { (d, t) -> (if (d.renameTo(t)) t else d).deleteRecursively() }
            }
        }
    }

    fun has(id: String) = id in saved

    fun cover(id: String): File? = if (has(id)) File(dir, "$id/$COVER").takeIf { it.exists() } else null

    /** Lê o disco; pode ser chamada de qualquer thread. */
    open fun open(id: String): LocalCopy? = runCatching {
        val d = File(dir, id)
        val o = JSONObject(File(d, META).readText())
        val segments = o.optJSONArray("segs")?.let { a ->
            List(a.length()) { a.getJSONObject(it).let { s -> Segment(s.getLong("s"), s.getLong("e"), s.getString("c")) } }
        }
        val list = File(d, LIST)
        check(list.exists())
        LocalCopy(Source(list.toURI().toASCIIString().replaceFirst("file:/", "file:///"), true, o.getDouble("gain").toFloat()), segments)
    }.getOrNull()

    protected fun lastUse(id: String) = File(dir, "$id/$META").lastModified()
    protected fun touch(id: String) { File(dir, "$id/$META").setLastModified(System.currentTimeMillis()) }
    protected fun sizeOf(id: String) = runCatching { JSONObject(File(dir, "$id/$META").readText()).getLong("size") }.getOrDefault(0L)

    /** Copia uma música de outra pasta; devolve o tamanho ou nulo se não deu. */
    protected fun copyFrom(other: Songs, id: String): Long? = runCatching {
        val temp = File(dir, "$id$TEMP")
        val to = File(dir, id)
        try {
            temp.deleteRecursively()
            check(File(other.dir, id).copyRecursively(temp))
            to.deleteRecursively()
            check(temp.renameTo(to))
        } finally { temp.deleteRecursively() }
        sizeOf(id)
    }.getOrNull()

    fun record(source: Source) = Recording(dir, source)

}

/**
 * Guarda em disco os trechos que o tocador vai baixando. No fim, [finish] completa o que faltar.
 * [put] pode vir de qualquer thread e nunca atrapalha o som: erro de disco só deixa o trecho faltando.
 */
class Recording(private val dir: File, private val source: Source) : Sink {
    private val temp = File(dir, "gravando-${ids.incrementAndGet()}-${System.currentTimeMillis()}$TEMP")
    private var text = ""
    private var parts = emptyList<String>()
    private var index = emptyMap<String, Int>()
    private var closed = false

    @Synchronized override fun put(url: String, bytes: ByteArray) {
        if (closed) return
        runCatching {
            if (url == source.url) {
                if (parts.isEmpty()) {
                    text = bytes.decodeToString()
                    parts = YouTube.parts(text).map { it.url }
                    index = parts.withIndex().associate { it.value to it.index }
                }
                return
            }
            val i = index[url] ?: return
            temp.mkdirs()
            // Escreve com outro nome antes: um trecho cortado pela falta de espaço não pode parecer completo.
            val part = File(temp, "$i.parte")
            part.writeBytes(bytes)
            part.renameTo(File(temp, "$i.aac"))
        }
    }

    @Synchronized fun discard() { closed = true; temp.deleteRecursively() }

    /** Completa, grava e devolve o tamanho. Bloqueia. */
    suspend fun finish(t: Track, segments: List<Segment>?): Long {
        try {
            if (parts.isEmpty()) put(source.url, YouTube.bytes(source.url))
            check(parts.isNotEmpty() && "#EXT-X-KEY" !in text && "#EXT-X-MAP" !in text) { "Formato sem suporte offline" }
            check(temp.isDirectory || temp.mkdirs()) { "Não consegui gravar" }
            var size = 0L
            parts.forEachIndexed { i, url ->
                currentCoroutineContext().ensureActive()
                val f = File(temp, "$i.aac")
                if (!f.exists()) put(url, bytes(url))
                check(f.length() > 0) { "Não consegui gravar" }
                size += f.length()
            }
            var n = 0
            val local = text.lineSequence().joinToString("\n") { if (it.startsWith("http")) "${n++}.aac" else it }
            File(temp, LIST).writeText(if ("#EXT-X-ENDLIST" in local) local else local.trimEnd() + "\n#EXT-X-ENDLIST\n")
            t.thumb?.let { runCatching { YouTube.bytes(it) }.getOrNull() }?.let { File(temp, COVER).writeBytes(it); size += it.size }
            val meta = t.copy(auto = false).json().put("gain", source.gain.toDouble()).put("size", size)
            segments?.let { all -> meta.put("segs", JSONArray().also { a -> all.forEach { a.put(JSONObject().put("s", it.start).put("e", it.end).put("c", it.category)) } }) }
            File(temp, META).writeText(meta.toString())
            currentCoroutineContext().ensureActive()
            val to = File(dir, t.id)
            to.deleteRecursively()
            synchronized(this) { closed = true; check(temp.renameTo(to)) { "Não consegui gravar" } }
            return size
        } finally {
            discard()
        }
    }

    /** Uma oscilação da internet não pode jogar fora a música quase completa. */
    private suspend fun bytes(url: String): ByteArray {
        repeat(3) { try { return YouTube.bytes(url) } catch (e: IOException) { delay(1_000L * (it + 1)) } }
        return YouTube.bytes(url)
    }

    private companion object { val ids = AtomicLong() }
}

/** O que já tocou até o fim, para tocar de novo sem consultar o YouTube. Quem não toca há mais tempo sai primeiro. */
class Cache(root: File, scope: CoroutineScope, private val limit: Int = LIMIT, private val inUse: () -> Set<String>) : Songs(root, "cache", scope) {
    override fun open(id: String) = super.open(id)?.also { touch(id) }

    fun keep(r: Recording, t: Track, segments: List<Segment>?) {
        scope.launch {
            val size = withContext(Dispatchers.IO) { runCatching { check(dir.apply { mkdirs() }.usableSpace > RESERVE); r.finish(t, segments) }.getOrElse { r.discard(); null } } ?: return@launch
            added(t.copy(auto = false), size)
            if (saved.size > limit) trim()
        }
    }

    private suspend fun trim() {
        val ids = saved.keys - inUse()
        val old = withContext(Dispatchers.IO) { ids.map { it to lastUse(it) }.sortedBy { it.second } }
        remove(old.take((saved.size - limit).coerceAtLeast(0)).map { it.first }, inUse())
    }

    private companion object {
        const val LIMIT = 1_000
        /** Espaço que o aparelho precisa manter livre. */
        const val RESERVE = 500_000_000L
    }
}
