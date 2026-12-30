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

/** Cache, bloqueio de idade e bloqueio da rede, com um YouTube de mentira neste computador: não usa a internet. */
class CacheTest {
    private fun <T> ui(b: () -> T): T = runBlocking { withContext(Dispatchers.Main) { b() } }
    private val dir = Files.createTempDirectory("festa").toFile()

    private fun waitFor(what: String, seconds: Int, check: () -> Boolean) {
        val limit = System.nanoTime() + seconds * 1_000_000_000L
        while (!ui(check)) { assertTrue("Demorou demais: $what", System.nanoTime() < limit); Thread.sleep(30) }
    }

    /** Quadro AAC mudo, estéreo, 44,1 kHz. */
    private val part = run {
        val body = byteArrayOf(0x21, 0x00, 0x49, 0x90.toByte(), 0x02, 0x19, 0x00, 0x23, 0x80.toByte())
        val n = body.size + 7
        val head = byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50, (0x80 or (n shr 11)).toByte(), (n shr 3).toByte(), (((n and 7) shl 5) or 0x1F).toByte(), 0xFC.toByte())
        ByteArray(215 * n) { val i = it % n; if (i < 7) head[i] else body[i - 7] }
    }
    private val files = AtomicInteger()
    private val hits = ConcurrentHashMap<String, Int>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val path = x.requestURI.path
            val base = "http://127.0.0.1:${address.port}"
            hits.merge(path, 1, Int::plus); files.incrementAndGet()
            val b = if (path.endsWith(".m3u8")) ("#EXTM3U\n#EXT-X-TARGETDURATION:5\n" + (0 until 8).joinToString("") { "#EXTINF:4.992,\n$base${path.removeSuffix("lista.m3u8")}$it\n" }).toByteArray() else part
            x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.use { it.write(b) }
        }
        start()
    }

    private fun source(id: String) = Source("http://127.0.0.1:${server.address.port}/expire/${System.currentTimeMillis() / 1000 + 21_600}/$id/lista.m3u8", true, 0.5f)
    private fun track(id: String) = Track(id.padEnd(11, '_'), "Musica $id", "Teste", 40, null)
    private fun engine(waits: List<Long>? = null, limit: Long? = null) = ui { MixEngine(PcPlatform(dir, PcMixer(mute = true, output = { fakeLine() })), waits, limit) }
    private fun MixEngine.quit() = ui { pause(); clearQueue(); decks.forEach { it.clear() } }

    @After fun close() { server.stop(0); YouTube.resolver = YouTube::ask }

    @Test fun segundaVezNaoConsultaOYouTube() {
        YouTube.resolver = { source(it) }
        val a = track("a"); val b = track("b"); val e = engine()
        val before = YouTube.asked
        ui { e.store.fade(1f); e.addAll(listOf(a, b)); e.play() }
        waitFor("a tocando", 15) { e.current.track?.id == a.id && e.current.started && e.next.canPlay }
        ui { e.current.seek(35_000) }
        waitFor("a no cache", 20) { e.cache.has(a.id) }
        assertEquals("uma consulta por música", 2, YouTube.asked - before)
        assertTrue("trecho baixado duas vezes: $hits", hits.values.all { it == 1 })
        // b foi interrompida: não entra no cache, mas o endereço ainda vale.
        e.quit(); Thread.sleep(300)
        assertFalse(ui { e.cache.has(b.id) })
        val again = engine(); val asked = YouTube.asked
        waitFor("cache lido", 5) { again.cache.has(a.id) }
        // A fila salva traz b de volta; tira para medir só a música do cache.
        again.quit(); Thread.sleep(1_000); val used = files.get()
        assertTrue(ui { again.cache.bytes } > 20_000)
        ui { again.add(a); again.play() }
        waitFor("a de novo", 10) { again.current.started && again.current.position > 500 }
        assertEquals("nenhuma consulta", asked, YouTube.asked); assertEquals("nenhum download", used, files.get())
        ui { again.add(b) }; waitFor("b pelo endereço guardado", 15) { again.next.canPlay }
        assertEquals(asked, YouTube.asked)
        // Baixar para offline o que está no cache é só copiar.
        ui { again.offline.download(listOf(a)) }; waitFor("offline", 10) { again.offline.has(a.id) }
        assertEquals(asked, YouTube.asked)
        again.quit(); ui { again.clearCache() }; waitFor("limpo", 5) { again.cache.saved.isEmpty() && again.cache.bytes == 0L }
        assertTrue("limpar o cache não mexe nas baixadas", ui { again.offline.has(a.id) } && again.offline.open(a.id) != null)
        println("CACHE ok, sobras: ${File(dir, "cache").list()?.toList()}")
    }

    @Test fun cacheRespeitaOLimite() {
        YouTube.resolver = { source(it) }
        val e = engine(limit = part.size * 8 * 2L + 1_000)
        ui {
            for (id in listOf("a", "b", "c")) e.cache.keep(e.cache.record(source(track(id).id)), track(id), emptyList())
        }
        waitFor("só duas cabem", 15) { e.cache.saved.size == 2 && File(dir, "cache").list()!!.size == 2 }
        assertTrue(ui { e.cache.bytes } <= part.size * 8 * 2L + 1_000); e.quit()
    }

    @Test fun bloqueadaAvisaESaiDaFila() {
        val age = track("idade"); val gone = track("presa"); val ok = track("boa")
        YouTube.resolver = { id -> when (id) { age.id -> throw Refused("Sign in to confirm your age"); gone.id -> throw Refused("This video is not available"); else -> source(id) } }
        val e = engine(); val before = YouTube.asked
        ui { e.add(age); e.play() }
        waitFor("aviso", 10) { e.message?.contains("bloqueio de idade") == true && e.party().isEmpty() }
        ui { e.message = null; e.add(age) }
        assertTrue(ui { e.message!! }.contains("bloqueio de idade")); assertEquals(0, ui { e.party().size })
        ui { e.addAll(listOf(gone, age, ok)) }
        waitFor("a boa toca", 15) { e.current.track?.id == ok.id && e.current.started }
        assertEquals("cada uma consultada uma vez", 3, YouTube.asked - before)
        assertEquals(listOf(ok.id), ui { e.party().map { it.id } }); e.quit(); Thread.sleep(300)
        val again = engine(); assertEquals("lembra ao reabrir", Refusal.AGE, ui { again.memory.refused(age.id) })
    }

    @Test fun redeBloqueadaEsperaETocaDoAparelho() {
        val saved = track("guardada"); val x = track("x"); val y = track("y")
        var blocked = true
        YouTube.resolver = { if (blocked) throw Refused("Sign in to confirm you’re not a bot") else source(it) }
        val e = engine(waits = listOf(4_000, 6_000))
        ui { e.cache.keep(e.cache.record(source(saved.id)), saved, emptyList()) }; waitFor("guardada", 10) { e.cache.has(saved.id) }
        val before = YouTube.asked
        ui { e.addAll(listOf(x, y, saved)); e.play() }
        waitFor("aviso", 5) { e.message?.contains("limitou esta rede") == true }
        waitFor("toca a do aparelho", 12) { e.current.track?.id == saved.id && e.current.started }
        assertEquals("nada se perde", setOf(x.id, y.id, saved.id), ui { e.party().map { it.id }.toSet() })
        Thread.sleep(3_000)
        println("REDE consultas durante o bloqueio: ${YouTube.asked - before}")
        assertTrue("${YouTube.asked - before}", YouTube.asked - before <= 3)
        blocked = false
        waitFor("volta sozinha", 15) { e.next.canPlay && e.next.track?.id in setOf(x.id, y.id) }
        assertEquals(3, ui { e.party().size }); e.quit()
    }

    @Test fun semFimUsaOCacheComARedeBloqueada() {
        val saved = track("guardada"); val x = track("x")
        YouTube.resolver = { throw Refused("Sign in to confirm you’re not a bot") }
        val e = engine(waits = listOf(60_000))
        ui { e.cache.keep(e.cache.record(source(saved.id)), saved, emptyList()) }; waitFor("guardada", 10) { e.cache.has(saved.id) }
        // Três na fila: o Sem fim ainda não busca recomendadas, então o teste não sai para a internet.
        ui { e.store.endless(true); e.addAll(listOf(x, track("y"), track("z"), track("w"), track("v"), track("u"))); e.play() }
        waitFor("toca do cache", 12) { e.current.track?.id == saved.id && e.current.started }
        assertTrue(ui { e.party().any { it.id == x.id } }); ui { e.store.endless(false) }; e.quit()
    }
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
