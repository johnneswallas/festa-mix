package br.com.festamix

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SemFimTest {
    private fun <T> ui(b: () -> T): T = runBlocking { withContext(Dispatchers.Main) { b() } }
    private val dir = Files.createTempDirectory("festa").toFile()
    private fun engine() = ui { MixEngine(PcPlatform(dir, PcMixer(mute = true))) }
    private fun fake(n: Int) = List(n) { Track("teste-%03d".format(it), "Musica $it", "", 200, null) }

    private fun waitFor(what: String, seconds: Int, check: () -> Boolean) {
        val limit = System.nanoTime() + seconds * 1_000_000_000L
        while (!ui(check)) { assertTrue("Demorou demais: $what", System.nanoTime() < limit); Thread.sleep(50) }
    }

    @Test fun ordemAleatoriaEDesfazer() {
        val e = engine()
        ui {
            e.addAll(fake(42)); val order = e.queue.map { it.id }; val decks = e.decks.map { it.track }
            e.shuffle(true); val mixed = e.queue.map { it.id }
            assertNotEquals(order, mixed); assertEquals(order.toSet(), mixed.toSet()); assertEquals(decks, e.decks.map { it.track })
            e.shuffle(false); assertEquals("desligar mantém embaralhada", mixed, e.queue.map { it.id })
            val uids = HashSet<Long>()
            assertEquals(20, e.addAll(List(20) { Track("nova-%06d".format(it), "Nova $it", "", 200, null) }, uids))
            assertEquals("desligado entra no fim", mixed, e.queue.take(40).map { it.id })
            e.undo(uids); assertEquals(mixed, e.queue.map { it.id })
            // As do Sem fim ficam depois das da pessoa, também com sorteio.
            e.queue += Track("auto-000001", "Auto", "", 200, null, true)
            e.add(Track("minha-00001", "Minha", "", 200, null)); assertTrue(e.queue.last().auto); assertEquals("minha-00001", e.queue[40].id)
            e.shuffle(true); assertTrue(e.queue.last().auto)
            e.decks.forEach { it.clear() }
        }
        val again = engine()
        assertTrue(ui { again.store.shuffle && again.party().last().auto })
        ui { again.decks.forEach { it.clear() } }
    }

    @Test fun buscaPlaylistsESugestoes() {
        assumeTrue(System.getenv("FESTA_ONLINE") == "1"); YouTube.init()
        val hints = YouTube.suggestions("marilia mend")
        println("SUGESTOES $hints"); assertTrue(hints.size >= 3 && hints.any { "mendon" in it.lowercase() })
        val found = YouTube.searchPlaylists("piseiro 2026")
        println("ALBUNS " + found.map { "${it.title} (${it.count}) ${it.link.list}" })
        assertTrue(found.size > 3)
        val pages = mutableListOf<Track>(); YouTube.playlist(found.first().link, 100) { pages += it }
        println("ALBUNS a primeira tem ${pages.size}"); assertTrue(pages.size > 1)
    }

    @Test fun semFimEncheAFila() {
        assumeTrue(System.getenv("FESTA_ONLINE") == "1"); YouTube.init()
        val e = engine()
        val first = YouTube.search("sertanejo", true).first()
        ui { e.add(first) }; Thread.sleep(1_500); assertEquals("desligado não busca", 0, ui { e.queue.size })
        ui { e.store.endless(true); e.play() }
        waitFor("recomendadas", 30) { e.queue.size >= 5 }
        val one = ui { e.party() }
        println("SEM FIM de ${first.title}: " + one.map { "${it.title} (${it.seconds}s)" })
        assertEquals(one.size, one.map { it.id }.toSet().size); assertTrue(one.drop(1).all { it.auto && it.seconds in 1..600 })
        waitFor("tocando", 25) { e.current.started && e.next.canPlay }
        System.getenv("FESTA_TELAS")?.let { out ->
            for ((name, w, scale) in listOf(Triple("celular", 360, 1f), Triple("celular-grande", 360, 1.3f), Triple("pc", 1240, 1f))) {
                val s = ui { ImageComposeScene(w, 780, Density(1f, scale)) { FestaApp(e, firstTab = if (w < 840) 1 else 0) } }
                var img = ui { s.render(0) }
                for (i in 1..25) { Thread.sleep(30); img = ui { s.render(i * 40_000_000L) } }
                File(out, "semfim-$name.png").writeBytes(img.encodeToData()!!.bytes); ui { s.close() }
            }
        }
        ui { while (e.queue.size > 1) e.removeAt(0) }
        waitFor("segunda leva", 45) { e.queue.size >= 5 }
        val two = ui { e.party() }
        assertEquals(two.size, two.map { it.id }.toSet().size); assertFalse("não repete a que tocou", two.drop(1).any { it.id == first.id })
        ui { e.pause(); e.store.endless(false); e.decks.forEach { it.clear() } }
    }

    /** Vídeos que não existem no meio da fila: a boa toca, e as ruins só saem depois da segunda falha. */
    @Test fun recusaNaoEsvaziaAFila() {
        assumeTrue(System.getenv("FESTA_ONLINE") == "1"); YouTube.init()
        val e = engine(); val bad = fake(3)
        val good = YouTube.search("o jacare foi passear la na lagoa clube do pititico", true).first()
        ui { e.addAll(bad); e.play() }
        waitFor("primeira recusa", 30) { e.message?.contains("não tocou") == true }
        println("RECUSA ${ui { e.message }}")
        Thread.sleep(12_000); assertEquals("nenhuma some", bad.map { it.id }.toSet(), ui { e.party().map { it.id }.toSet() })
        ui { e.addNext(good) }
        waitFor("infantil tocando", 60) { e.current.track?.id == good.id && e.current.started && e.current.position > 500 }
        assertTrue(ui { e.party().size } in 2..4)
        ui { e.pause(); e.clearQueue(); e.decks.forEach { it.clear() } }
    }
}
