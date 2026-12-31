package br.com.festamix

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.sound.sampled.SourceDataLine

/** Um YouTube e uma rede de mentira neste computador: os testes não usam a internet. */
abstract class Simulado {
    protected fun <T> ui(b: () -> T): T = runBlocking { withContext(Dispatchers.Main) { b() } }
    protected val dir = Files.createTempDirectory("festa").toFile()

    protected fun waitFor(what: String, seconds: Int, check: () -> Boolean) {
        val limit = System.nanoTime() + seconds * 1_000_000_000L
        while (!ui(check)) { if (System.nanoTime() >= limit) fail("Demorou demais: $what" + state()); Thread.sleep(30) }
    }

    private var last: MixEngine? = null

    /** Para entender uma falha que só acontece no GitHub. */
    protected fun state() = last?.let { e -> ui {
        e.decks.joinToString("") { d -> " [${if (d === e.current) "atual" else "outro"} ${d.track?.id} ${d.status} tocando=${d.started} pronto=${d.canPlay} pos=${d.position} espera=${d.waited}]" } +
            " fila=${e.queue.map { it.id }} pedidos=$hits log=${e.log.lines.takeLast(12)}"
    } }.orEmpty()

    /** Quadro AAC mudo, estéreo, 44,1 kHz. */
    protected val part = run {
        val body = byteArrayOf(0x21, 0x00, 0x49, 0x90.toByte(), 0x02, 0x19, 0x00, 0x23, 0x80.toByte())
        val n = body.size + 7
        val head = byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50, (0x80 or (n shr 11)).toByte(), (n shr 3).toByte(), (((n and 7) shl 5) or 0x1F).toByte(), 0xFC.toByte())
        ByteArray(215 * n) { val i = it % n; if (i < 7) head[i] else body[i - 7] }
    }
    init { YouTube.finder = { emptyList() }; YouTube.marker = { _, _ -> emptyList() }; YouTube.recommender = { emptyList() } }
    @Volatile protected var net = Net("wifi", false)
    /** Demora de cada arquivo. */
    @Volatile protected var slow = 0L
    protected val files = AtomicInteger()
    protected val hits = ConcurrentHashMap<String, Int>()
    protected val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            Thread.sleep(slow)
            val path = x.requestURI.path
            val base = "http://127.0.0.1:${address.port}"
            hits.merge(path, 1, Int::plus); files.incrementAndGet()
            val b = if (path.endsWith(".m3u8")) ("#EXTM3U\n#EXT-X-TARGETDURATION:5\n" + (0 until 8).joinToString("") { "#EXTINF:4.992,\n$base${path.removeSuffix("lista.m3u8")}$it\n" }).toByteArray() else part
            x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.use { it.write(b) }
        }
        executor = java.util.concurrent.Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        start()
    }

    protected fun source(id: String) = Source("http://127.0.0.1:${server.address.port}/expire/${System.currentTimeMillis() / 1000 + 21_600}/$id/lista.m3u8", true, 0.5f)
    protected fun track(id: String) = Track(id.padEnd(11, '_'), "Musica $id", "Teste", 40, null)
    protected fun engine(waits: List<Long>? = null, limit: Int? = null, calm: Long = 20) = ui { MixEngine(PcPlatform(dir, PcMixer(mute = true, output = { fakeLine() }), { net }), waits, limit, calm) }.also { last = it }
    protected fun MixEngine.quit() = ui { pause(); clearQueue(); decks.forEach { it.clear() } }

    @After fun close() { server.stop(0); YouTube.resolver = YouTube::ask; YouTube.finder = YouTube::findSongs; YouTube.marker = YouTube::askSegments; YouTube.recommender = YouTube::askRecommended }
}

/** Placa de som de mentira, que anda no tempo real: o servidor do GitHub não tem nenhuma. */
fun fakeLine(): SourceDataLine {
    val lock = Any()
    var size = 0; var written = 0L; var base = 0L; var since = 0L
    fun played() = if (since == 0L) base else minOf(written, base + (System.nanoTime() - since) * 441 / 10_000_000 * 4)
    fun hold() { base = played(); since = 0 }
    return Proxy.newProxyInstance(SourceDataLine::class.java.classLoader, arrayOf(SourceDataLine::class.java)) { _, m, args ->
        when (m.name) {
            "open" -> { size = args!![1] as Int; null }
            "start" -> synchronized(lock) { if (since == 0L) since = System.nanoTime(); null }
            "stop", "close" -> synchronized(lock) { hold(); null }
            "flush" -> synchronized(lock) { hold(); written = base; null }
            "getBufferSize" -> size
            "available" -> synchronized(lock) { size - (written - played()).toInt() }
            "getLongFramePosition" -> synchronized(lock) { played() / 4 }
            "write" -> {
                val n = args!![2] as Int
                while (synchronized(lock) { size - (written - played()) < n }) Thread.sleep(2)
                synchronized(lock) {
                    // Ficou vazia: o relógio recomeça daqui, sem compensar o tempo parado.
                    if (since != 0L && played() == written) { base = written; since = System.nanoTime() }
                    written += n
                }
                n
            }
            else -> throw UnsupportedOperationException(m.name)
        }
    } as SourceDataLine
}
