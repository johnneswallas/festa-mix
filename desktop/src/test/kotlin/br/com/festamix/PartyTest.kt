package br.com.festamix

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.abs
import kotlin.math.sqrt

/** Festa de verdade, sem som: usa a internet e a placa de áudio. Rode com FESTA_ONLINE=1. */
class PartyTest {
    @Before fun online() { assumeTrue(System.getenv("FESTA_ONLINE") == "1"); YouTube.init() }

    private fun <T> ui(block: () -> T): T = runBlocking { withContext(Dispatchers.Main) { block() } }

    private fun waitFor(what: String, seconds: Int, check: () -> Boolean) {
        val limit = System.nanoTime() + seconds * 1_000_000_000L
        while (!ui(check)) { assertTrue("Demorou demais: $what", System.nanoTime() < limit); Thread.sleep(30) }
    }

    @Test fun decodificaMusicaInteira() {
        val t = YouTube.search("piseiro", true).first()
        val parts = YouTube.parts(YouTube.get(YouTube.resolve(t.id).url))
        val reader = AacReader()
        var frames = 0L; var sum = 0.0; var peak = 0f; var silent = 0; var worst = 0
        val began = System.nanoTime()
        parts.forEach {
            reader.open(YouTube.bytes(it.url))
            while (reader.next()) {
                var e = 0.0
                for (i in 0 until reader.frames * 2) { val v = reader.pcm[i]; e += v * v; peak = maxOf(peak, abs(v)) }
                sum += e; frames += reader.frames
                if (e == 0.0) silent++ else silent = 0
                worst = maxOf(worst, silent)
            }
        }
        val s = frames.toDouble() / reader.rate
        println("DECODE ${t.title}: ${s}s (esperado ${t.seconds}s) rms=${sqrt(sum / frames / 2)} pico=$peak silencioMax=${worst} quadros em ${(System.nanoTime() - began) / 1_000_000}ms")
        assertEquals(t.seconds.toDouble(), s, 2.0)
        assertTrue(sqrt(sum / frames / 2) in 0.02..0.6 && peak < 1.6f)
    }

    @Test fun passaDeUmaMusicaParaOutraSemParar() {
        val dir = Files.createTempDirectory("festa").toFile()
        val pc = PcPlatform(dir)
        val engine = ui { MixEngine(object : Platform by pc { override fun newOutput(listener: Output.Listener) = PcOutput(listener, mute = true) }) }
        val found = YouTube.search("sertanejo", true).take(4)
        ui { engine.store.fade(4f); found.take(3).forEach(engine::add); engine.play() }
        waitFor("primeira tocando", 25) { engine.decks[0].started && engine.decks[0].position > 500 && engine.decks[1].canPlay }
        ui { engine.add(found[3]) }
        assertEquals(listOf(found[2].id, found[3].id), ui { engine.queue.map { it.id } })

        System.getenv("FESTA_TELAS")?.let { out ->
            for ((name, w, h) in listOf(Triple("pc", 1240, 780), Triple("celular", 400, 800))) ui {
                ImageComposeScene(w, h, Density(1f)) { FestaApp(engine) }
            }.let { scene ->
                var img = ui { scene.render(0) }
                for (i in 1..60) { Thread.sleep(40); img = ui { scene.render(i * 40_000_000L) } }
                File(out, "tela-$name.png").writeBytes(img.encodeToData()!!.bytes)
                ui { scene.close() }
            }
        }

        ui { engine.decks[0].seek(engine.decks[0].end - 7_000) }
        waitFor("passagem automática", 15) { engine.mixing }
        var last = 0f; val began = System.nanoTime(); var both = 0; var stalled = 0; var steps = 0
        while (ui { engine.active == 0 }) {
            ui {
                if (engine.decks[0].started && engine.decks[1].started) both++
                if (engine.fader < last) stalled++
                last = engine.fader; steps++
            }
            assertTrue("passagem travou", steps < 400); Thread.sleep(25)
        }
        val overlap = (System.nanoTime() - began) / 1_000_000
        println("PASSAGEM ${overlap}ms amostras=$steps juntas=$both recuos=$stalled")
        // O primeiro instante pode cair antes de o segundo deck entrar.
        assertTrue("juntas $both de $steps", both >= steps - 5)
        assertTrue("durou $overlap ms", overlap in 3_300..5_500)
        assertEquals(0, stalled)
        assertEquals(found[1].id, ui { engine.current.track?.id })
        assertTrue(ui { engine.current.started && engine.current.position > 2_000 })
        waitFor("terceira preparada", 25) { engine.next.canPlay && engine.next.track?.id == found[2].id }

        val before = ui { engine.current.position }
        Thread.sleep(3_000)
        val walked = ui { engine.current.position } - before
        println("RELOGIO 3000ms -> ${walked}ms")
        assertTrue(walked in 2_700..3_300)

        ui { engine.pause() }; Thread.sleep(300)
        val still = ui { engine.current.position }; Thread.sleep(500)
        assertEquals(still, ui { engine.current.position })
        ui { engine.play(); engine.mixNow() }
        waitFor("mixar agora", 15) { engine.current.track?.id == found[2].id }
        assertEquals(listOf(found[2].id, found[3].id), Store(PcPlatform(dir)).loadQueue().map { it.id })
        ui { engine.pause(); engine.decks.forEach { it.clear() } }
        dir.deleteRecursively()
    }
}
