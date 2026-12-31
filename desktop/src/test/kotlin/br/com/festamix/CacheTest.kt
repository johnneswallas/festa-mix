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

/** Cache, bloqueio de idade e bloqueio da rede. */
class CacheTest : Simulado() {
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
        waitFor("cache e fila lidos", 5) { again.cache.has(a.id) && again.party().any { it.id == b.id } }
        // A fila salva traz b de volta; tira para medir só a música do cache.
        again.quit(); Thread.sleep(1_000); val used = files.get()
        assertTrue(ui { again.cache.bytes } > 20_000)
        ui { again.add(a); again.play() }
        waitFor("a de novo", 10) { again.current.started && again.current.position > 500 }
        assertEquals("nenhuma consulta", asked, YouTube.asked); assertEquals("nenhum download: $hits", used, files.get())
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
        val e = engine(limit = 2)
        ui {
            for (id in listOf("a", "b", "c")) e.cache.keep(e.cache.record(source(track(id).id)), track(id), emptyList())
        }
        waitFor("só duas cabem", 15) { e.cache.saved.size == 2 && File(dir, "cache").list()!!.size == 2 }
        assertEquals(ui { e.cache.sizes.values.sum() }, ui { e.cache.bytes }); e.quit()
    }

    @Test fun bloqueadaTocaPelaOutraPublicacao() {
        val gone = track("presa"); val twin = track("livre").copy(title = gone.title); val age = track("idade")
        YouTube.resolver = { id -> when (id) { gone.id -> throw Refused("This video is not available"); age.id -> throw Refused("Sign in to confirm your age"); else -> source(id) } }
        val asked = mutableListOf<String>()
        YouTube.finder = { asked += it; listOf(track("remix").copy(title = "Musica presa remix"), twin) }
        val e = engine(); ui { e.add(gone); e.play() }
        waitFor("a presa toca", 15) { e.current.track?.id == gone.id && e.current.started && e.current.position > 500 }
        assertNull(ui { e.message }); assertNull(ui { e.memory.refused(gone.id) })
        assertTrue(ui { e.log.lines.any { twin.id in it } })
        ui { e.offline.download(listOf(gone)) }; waitFor("baixada", 15) { e.offline.has(gone.id) }
        ui { e.add(age) }; waitFor("idade só avisa", 10) { e.message?.contains("bloqueio de idade") == true }
        assertEquals("idade não procura outra", listOf("Musica presa Teste"), asked.distinct()); e.quit()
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
        waitFor("anotado no log, sem aviso na tela", 5) { e.log.lines.any { "recusou os pedidos" in it } && e.message == null }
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

