package br.com.festamix

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException

/** Downloads em paralelo, troca de rede, músicas que falham, playlists e limpeza. */
class ListasTest : Simulado() {
    private fun names(n: Int) = List(n) { track("m%02d".format(it)) }
    private fun peak(e: MixEngine, seconds: Int, until: () -> Boolean): Int {
        var top = 0; val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!ui(until)) { top = maxOf(top, ui { e.offline.parallel }); assertTrue("Demorou demais", System.nanoTime() < end); Thread.sleep(10) }
        return top
    }

    @Test fun baixaQuatroParadaEDuasTocando() {
        YouTube.resolver = { source(it) }; slow = 60
        val e = engine()
        ui { e.offline.download(names(8)) }
        assertEquals("parada", 4, peak(e, 20) { !e.offline.busy })
        assertEquals(8, ui { e.offline.saved.size }); println("LISTAS ${ui { e.offline.status }}")
        assertEquals(ui { e.offline.sizes.values.sum() }, ui { e.offline.bytes })
        slow = 0; ui { e.addAll(listOf(track("festa"), track("outra"))); e.play() }; waitFor("tocando", 10) { e.current.started }
        slow = 60; ui { e.offline.download(List(6) { track("n$it") }) }
        assertEquals("tocando", 2, peak(e, 20) { !e.offline.busy }); e.quit()
    }

    @Test fun dadosMoveisPerguntaEContinuaAoReabrir() {
        YouTube.resolver = { source(it) }; slow = 40; net = Net("celular", true)
        val e = engine(); val list = names(6)
        ui { e.offline.download(list) }
        waitFor("pergunta", 5) { e.offline.asking }; Thread.sleep(600); assertEquals(0, ui { e.offline.parallel + e.offline.saved.size })
        ui { e.offline.waitWifi() }; assertFalse(ui { e.offline.asking }); println("LISTAS ${ui { e.offline.status }}")
        ui { e.offline.useMobile() }
        assertEquals("um por vez", 1, peak(e, 15) { e.offline.saved.size >= 2 })
        // Volta ao Wi-Fi e cai de novo no meio: pausa e pergunta outra vez.
        net = Net("wifi", false); waitFor("mais de uma", 6) { e.offline.parallel > 1 || !e.offline.busy }
        slow = 400; ui { e.offline.download(List(4) { track("z$it") }) }; Thread.sleep(600)
        net = Net("celular", true); waitFor("pausa e pergunta", 6) { e.offline.asking && e.offline.parallel == 0 }
        val left = ui { e.offline.left }; assertTrue(left > 0); ui { e.flush() }
        // Este sai de cena sem rede; o app reaberto continua o que faltava.
        ui { e.offline.waitWifi() }; val again = engine(); slow = 0
        waitFor("lista retomada", 5) { again.offline.left == left }
        net = Net("wifi", false); waitFor("termina", 20) { !again.offline.busy && again.offline.saved.size == 10 }
        e.quit(); again.quit()
    }

    @Test fun trocarDeRedeTentaNaHora() {
        YouTube.resolver = { if (net.id == "wifi") throw Refused("Sign in to confirm you’re not a bot") else source(it) }
        val e = engine(waits = listOf(600_000)); val x = track("x")
        ui { e.offline.download(listOf(track("d"))); e.add(x); e.play() }
        waitFor("bloqueio", 5) { e.gate.closed }; Thread.sleep(2_500); assertFalse(ui { e.current.started }); assertNull(ui { e.message })
        net = Net("3g", false); val began = System.nanoTime()
        waitFor("toca no 3G", 8) { e.current.started }; waitFor("e baixa", 8) { e.offline.has(track("d").id) }
        println("LISTAS voltou ${(System.nanoTime() - began) / 1_000_000} ms depois de trocar de rede"); e.quit()
    }

    /** Sem internet não insiste à toa; quando ela volta, a música tem tempo para carregar. */
    @Test fun redeQueVoltaDaTempoParaCarregar() {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        YouTube.resolver = { asked.incrementAndGet(); if (net.id == null) throw java.net.UnknownHostException("www.youtube.com") else { Thread.sleep(3_000); source(it) } }
        val e = engine(); val saved = track("salva"); val x = track("x")
        ui { e.offline.download(listOf(saved)) }; waitFor("baixar", 15) { e.offline.has(saved.id) }
        // A do aparelho não está na fila: só entraria no lugar se x fosse dada como demorada.
        net = Net(null, false); waitFor("cai", 5) { e.log.lines.any { "Sem internet" in it } }
        val before = asked.get(); ui { e.add(x); e.play() }; Thread.sleep(12_500)
        assertTrue("insistiu ${asked.get() - before} vezes", asked.get() - before <= 1)
        ui { e.log.lines.clear() }
        net = Net("wifi", false); waitFor("toca", 12) { e.current.started }
        e.log.lines.forEach { println("LISTAS log $it") }
        assertEquals(x.id, ui { e.current.track?.id }); assertTrue(e.log.lines.none { "demorou" in it }); e.quit()
    }

    /** Uma falha rápida de rede não encurta o tempo da música que ainda está chegando, e o bloqueio também não conta. */
    @Test fun esperaDoBloqueioNaoContaComoDemora() {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        YouTube.resolver = { if (asked.incrementAndGet() == 1) throw Refused("Sign in to confirm you’re not a bot") else { slow = 1_500; source(it) } }
        val e = engine(waits = listOf(47_000)); ui { e.add(track("x")); e.play() }
        waitFor("bloqueio", 5) { e.gate.closed }; waitFor("reabre", 55) { !e.gate.closed }
        waitFor("toca", 20) { e.current.started }
        e.log.lines.forEach { println("LISTAS log $it") }
        assertTrue(e.log.lines.none { "demorou" in it }); assertTrue(e.log.lines.any { "Resposta do YouTube" in it }); e.quit()
    }

    /** O YouTube recusa as recomendações e a fila acaba: seguem as do aparelho. */
    @Test fun semFimComRecomendacoesRecusadas() {
        YouTube.resolver = { source(it) }; YouTube.recommender = { throw Refused("Sign in to confirm you’re not a bot") }
        try {
            val e = engine(); val saved = track("salva")
            ui { e.offline.download(listOf(saved)) }; waitFor("baixar", 10) { e.offline.has(saved.id) }
            ui { e.store.endless(true); e.add(track("x")); e.play() }
            waitFor("entra a do aparelho", 10) { e.next.track?.id == saved.id }; ui { e.store.endless(false) }; e.quit()
        } finally { YouTube.recommender = YouTube::askRecommended }
    }

    /** A primeira não chega, mas há outra no aparelho: o silêncio é curto e a primeira volta para a fila. */
    @Test fun silencioCurtoQuandoHaOutraPronta() {
        val x = track("x"); val saved = track("salva")
        YouTube.resolver = { if (it == x.id) Thread.sleep(25_000); source(it) }
        val e = engine(); ui { e.offline.download(listOf(saved)) }; waitFor("baixar", 10) { e.offline.has(saved.id) }
        ui { e.addAll(listOf(x, saved)); e.play() }; val began = System.nanoTime()
        waitFor("toca a salva", 12) { e.current.track?.id == saved.id && e.current.started }
        println("LISTAS silêncio ${(System.nanoTime() - began) / 1_000_000} ms")
        assertTrue(ui { e.party().any { it.id == x.id } }); e.quit()
    }

    /** As consultas são uma por vez, e a da atual vem antes da próxima mesmo quando demora mais para começar. */
    @Test fun aAtualConsultaAntesDaProxima() {
        val order = java.util.Collections.synchronizedList(ArrayList<String>())
        YouTube.resolver = { order += it; Thread.sleep(150); source(it) }
        val e = engine()
        repeat(12) { n ->
            order.clear(); val x = track("x$n"); val y = track("y$n")
            ui { e.addAll(listOf(x, y)); e.play() }
            waitFor("as duas consultadas", 10) { order.size == 2 }
            assertEquals(listOf(x.id, y.id), order.toList()); e.quit()
        }
    }

    /** O SponsorBlock fora do ar não pode atrasar a festa nem trocar a música. */
    @Test fun marcacaoLentaNaoSeguraAMusica() {
        val x = track("x"); val saved = track("salva")
        YouTube.resolver = { source(it) }
        val e = engine(); ui { e.offline.download(listOf(saved)) }; waitFor("baixar", 10) { e.offline.has(saved.id) }
        YouTube.marker = { _, _ -> Thread.sleep(20_000); emptyList() }
        ui { e.addAll(listOf(x, saved)); e.play() }
        waitFor("x toca", 7) { e.current.track?.id == x.id && e.current.started }; e.quit()
    }

    /** A atual para no meio e a próxima não chega: entra a do aparelho. */
    @Test fun atualEProximaTravadas() {
        val x = track("x"); val y = track("y"); val saved = track("salva")
        YouTube.resolver = { if (it == y.id) Thread.sleep(100_000); source(it) }
        val e = engine(); ui { e.offline.download(listOf(saved)) }; waitFor("baixar", 10) { e.offline.has(saved.id) }
        slow = 900; ui { e.addAll(listOf(x, y, saved)); e.play() }
        waitFor("x toca", 15) { e.current.track?.id == x.id && e.current.started }; slow = 100_000
        waitFor("toca a salva", 50) { e.current.track?.id == saved.id && e.current.started }
        assertTrue("y volta para a fila", ui { e.party().any { it.id == y.id } }); e.quit()
    }

    /** Fechar o app logo depois de apagar a que toca não a traz de volta. */
    @Test fun apagadaTocandoNaoVoltaAoReabrir() {
        YouTube.resolver = { source(it) }
        val e = engine(); val a = track("a")
        ui { e.offline.download(listOf(a)) }; waitFor("baixar", 10) { e.offline.has(a.id) }
        ui { e.add(a); e.play() }; waitFor("toca", 10) { e.current.started }
        ui { e.erase(listOf(a.id)) }; Thread.sleep(300); assertTrue(ui { e.current.canPlay })
        val again = engine(); Thread.sleep(1_000); assertFalse(ui { again.offline.has(a.id) }); e.quit(); again.quit()
    }

    @Test fun aFestaPassaNaFrenteDoDownload() {
        val order = java.util.Collections.synchronizedList(ArrayList<String>())
        YouTube.resolver = { order += it; Thread.sleep(150); source(it) }
        val e = engine(calm = 1_000)
        ui { e.offline.download(names(4)) }; Thread.sleep(700); ui { e.add(track("festa")) }
        waitFor("tudo", 25) { !e.offline.busy && e.current.canPlay }
        assertTrue("$order", order.indexOf(track("festa").id) <= 2); e.quit()
    }

    @Test fun musicaRuimSaiDaFilaSemTravar() {
        val bad = track("ruim")
        YouTube.resolver = { if (it == bad.id) error("quebrou") else source(it) }
        val e = engine(); val good = names(9)
        ui { e.store.fade(1f); e.store.endless(true); e.addAll(listOf(good[0], bad) + good.drop(1)); e.play() }
        waitFor("volta 3 à frente", 12) { e.queue.indexOfFirst { it.id == bad.id } in 1..3 && e.next.track?.id != bad.id }
        val end = System.nanoTime() + 60_000_000_000
        while (ui { e.unplayed.isEmpty() }) { if (System.nanoTime() >= end) fail("travou" + state()); ui { if (e.next.canPlay) e.mixNow() }; Thread.sleep(300) }
        assertTrue(ui { e.party().none { it.id == bad.id } }); println("LISTAS ${ui { e.message }}"); e.log.lines.forEach { println("LISTAS log $it") }
        ui { e.store.endless(false); e.clearQueue(); e.retry(listOf(bad.id)) }
        assertTrue(ui { e.unplayed.isEmpty() && e.party().any { it.id == bad.id } }); e.quit()
    }

    /** Só sobrou a ruim e a que tocava acabou: ela sai, em vez de o app tentar para sempre em silêncio. */
    @Test fun ruimNoFimDaFilaNaoPrendeOApp() {
        val good = track("boa"); val bad = track("ruim")
        YouTube.resolver = { if (it == bad.id) error("quebrou") else source(it) }
        val e = engine(); ui { e.addAll(listOf(good, bad)); e.play() }
        waitFor("boa toca", 10) { e.current.started }; ui { e.current.seek(38_000) }
        waitFor("a ruim sai", 45) { e.unplayed.any { it.id == bad.id } }
        waitFor("fila vazia", 5) { e.party().isEmpty() }; e.quit()
    }

    /** Uma pane geral não pode jogar a fila inteira fora. */
    @Test fun paneGeralNaoEsvaziaAFila() {
        YouTube.resolver = { error("tudo fora") }
        val e = engine(); val list = names(4)
        ui { e.addAll(list); e.play() }; Thread.sleep(25_000)
        assertEquals(list.map { it.id }.toSet(), ui { e.party().map { it.id }.toSet() }); assertTrue(ui { e.unplayed.isEmpty() }); e.quit()
    }

    @Test fun removerDaPlaylistApagaDoAparelho() {
        YouTube.resolver = { source(it) }
        val e = engine(); val (a, b, c) = names(3)
        ui { e.offline.download(listOf(a, b, c)) }; waitFor("baixar", 10) { e.offline.saved.size == 3 }
        ui { e.playlists.save("Um", listOf(a, b, c)); e.playlists.save("Dois", listOf(b)); e.add(c); e.play() }
        waitFor("c tocando", 10) { e.current.started }
        ui { e.removeFromPlaylist("Um", listOf(a.id, b.id, c.id)) }
        assertEquals(setOf("Dois"), ui { e.playlists.all.keys.toSet() })
        assertEquals("b fica: está em outra", setOf(b.id), ui { e.offline.saved.keys.toSet() })
        Thread.sleep(500); assertFalse(File(dir, "offline/${a.id}").exists()); assertTrue("c ainda toca", File(dir, "offline/${c.id}").exists())
        val at = ui { e.current.position }; Thread.sleep(700); assertTrue(ui { e.current.position } > at)
        e.quit(); waitFor("c apagada ao parar", 5) { !File(dir, "offline/${c.id}").exists() && !File(dir, "cache/${c.id}").exists() }
        assertEquals(ui { e.offline.sizes[b.id] }, ui { e.offline.bytes })
    }

    @Test fun filaEnormeELimparComDesfazer() {
        val e = engine(); val all = List(3_000) { Track("p%010d".format(it), "Musica $it", "", 200, null) }
        YouTube.resolver = { throw IOException("parado") }
        var worst = 0L; var got = 0
        val pages = all.chunked(100); var fails = 2
        YouTube.readPages(Int.MAX_VALUE, 5, pages[0], 1, { p: Int ->
            if (p == 7 && fails-- > 0) throw IOException("caiu") else pages[p] to (p + 1).takeIf { it < pages.size }
        }, pause = 10) { page -> val t = System.nanoTime(); ui { got += e.addAll(page) }; worst = maxOf(worst, System.nanoTime() - t) }
        assertEquals("a página que falhou foi pedida de novo", 3_000, got)
        println("LISTAS pior página ${worst / 1_000_000} ms"); assertTrue(worst < 400_000_000)
        val order = ui { e.queue.map { it.uid } }
        ui { e.clearQueue() }; assertEquals(0, ui { e.queue.size }); ui { e.unclear() }; assertEquals(order, ui { e.queue.map { it.uid } })
        ui { e.flush() }; val again = engine(); assertEquals(3_000, ui { again.party().size }); again.quit(); e.quit()
    }

    /** Percorre a aba nova com o mouse e guarda as telas. */
    @Test fun telaMinhasMusicas() {
        YouTube.resolver = { source(it) }
        val e = engine(); val list = List(12) { Track("tela-%06d".format(it), listOf("Evidências", "Ai Se Eu Te Pego", "Festa no Apê", "Vai Malandra")[it % 4] + " $it (Ao Vivo em Goiânia)", "Artista $it", 200, null) }
        ui { e.offline.download(list) }; waitFor("baixar", 15) { e.offline.saved.size == 12 }
        ui { e.playlists.save("Churrasco 2027", list.take(5)); e.playlists.save("Forró", list.drop(3)) }
        for ((name, w, scale) in listOf(Triple("celular", 360, 1f), Triple("celular-grande", 360, 1.3f), Triple("pc", 1240, 1f))) {
            val s = ui { ImageComposeScene(w, 780, Density(1f, scale)) { FestaApp(e, firstTab = if (w < 840) 2 else 1) } }
            var t = 0L
            fun shot(n: String) { repeat(12) { ui { s.render(t) }; t += 60_000_000; Thread.sleep(15) }; System.getenv("FESTA_TELAS")?.let { File(it, "minhas-$name-$n.png").writeBytes(ui { s.render(t) }.encodeToData()!!.bytes) } }
            fun click(x: Float, y: Float) = listOf(PointerEventType.Move to false, PointerEventType.Press to true, PointerEventType.Release to false).forEach { (type, down) ->
                ui { s.sendPointerEvent(type, Offset(x, y), buttons = PointerButtons(isPrimaryPressed = down), button = if (type == PointerEventType.Move) null else PointerButton.Primary) }; ui { s.render(t) }; t += 60_000_000
            }
            shot("1")
            if (name == "pc") {
                click(721f, 229f); click(950f, 283f); click(950f, 343f); shot("2-selecionar")
                val had = ui { e.offline.saved.size }
                click(909f, 229f); shot("3-apagar"); assertEquals("pergunta antes", had, ui { e.offline.saved.size })
                var y = 395f; while (ui { e.offline.saved.size } == had && y < 460) { click(745f, y); y += 8 }
                assertEquals(had - 2, ui { e.offline.saved.size }); shot("3-apagadas")
                click(851f, 77f); shot("4"); click(900f, 130f); shot("5-playlist")
                ui { e.addAll(names(5)) }; shot("6"); click(625f, 447f); shot("7-limpar")
                ui { e.clearQueue() }; shot("8-desfazer")
            } else {
                click(57f, 561f); shot("2"); ui { net = Net("celular", true); e.offline.download(names(48)) }; Thread.sleep(3_000); shot("3-dados"); ui { e.offline.cancel() }; net = Net("wifi", false); Thread.sleep(2_500)
            }
            ui { s.close() }
        }
        e.quit()
    }

    @Test fun telaAjuda() {
        val e = engine()
        for ((name, w) in listOf("pc" to 1240, "celular" to 390)) {
            val s = ui { ImageComposeScene(w, 1500, Density(1f)) { FestaApp(e, firstTab = 4) } }; var t = 0L
            fun frames() { repeat(12) { ui { s.render(t) }; t += 60_000_000; Thread.sleep(15) } }
            fun pixels() = ui { s.render(t) }.encodeToData()!!.bytes
            frames(); val closed = pixels()
            // O último "Ver" da tela é o da Ajuda: sobe do fim até algo mudar.
            var y = 1480f
            while (y > 500 && pixels().contentEquals(closed)) {
                listOf(PointerEventType.Move to false, PointerEventType.Press to true, PointerEventType.Release to false).forEach { (type, down) ->
                    ui { s.sendPointerEvent(type, Offset(w - 45f, y), buttons = PointerButtons(isPrimaryPressed = down), button = if (type == PointerEventType.Move) null else PointerButton.Primary) }
                }
                frames(); y -= 20
            }
            assertTrue("abriu", y > 500)
            System.getenv("FESTA_TELAS")?.let { File(it, "ajuda-$name.png").writeBytes(pixels()) }; ui { s.close() }
        }
        e.quit()
    }

    @Test fun oWindowsDizQualEARede() {
        val n = PcNetwork(); val now = n.now()
        println("LISTAS rede encontrada=${now.id != null} limitada=${now.metered} windows=${runCatching { n.limited() }}")
        assertNotNull(now.id); assertEquals(now, n.now())
    }
}
