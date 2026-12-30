@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)
package br.com.festamix

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.math.log10
import kotlin.math.sqrt

class ControlesTest {
    private fun <T> ui(b: () -> T): T = runBlocking { withContext(Dispatchers.Main) { b() } }

    @Test fun filaRepetidasEArrastar() {
        assumeTrue(System.getenv("FESTA_ONLINE") == "1"); YouTube.init()
        val engine = ui { MixEngine(PcPlatform(Files.createTempDirectory("festa").toFile(), PcMixer(mute = true))) }
        val found = YouTube.search("forro", true).take(8)
        ui {
            assertEquals(8, engine.addAll(found)); assertEquals("playlist não repete", 0, engine.addAll(found))
            val f = found[4]
            engine.add(f); assertEquals(6, engine.queue.size); assertEquals(f.id, engine.again)
            assertTrue(engine.message!!, "posição 3" in engine.message!!)
            engine.add(f); assertEquals("segundo clique repete", 7, engine.queue.size); assertEquals(null, engine.again)
            engine.removeAt(6)
            engine.addNext(found[5]); assertEquals("sobe sem duplicar", found[5].id, engine.next.track?.id); assertEquals(1, (engine.queue + engine.decks.mapNotNull { it.track }).count { it.id == found[5].id })
        }
        val scene = ui { ImageComposeScene(1240, 1000, Density(1f)) { FestaApp(engine, keys = KeyNav()) } }
        var t = 0L
        fun frame() { ui { scene.render(t) }; t += 50_000_000; Thread.sleep(25) }
        repeat(40) { frame() }
        val old = ui { engine.queue.map { it.id } }
        fun mouse(type: PointerEventType, y: Float, down: Boolean) { ui { scene.sendPointerEvent(type, Offset(250f, y), buttons = PointerButtons(isPrimaryPressed = down), button = if (type == PointerEventType.Move) null else PointerButton.Primary) }; frame() }
        ui { engine.add(found[4]) }; repeat(8) { frame() }
        // A fila começa perto de y=480 e cada linha tem uns 60 px: leva a segunda para baixo.
        mouse(PointerEventType.Move, 545f, false); mouse(PointerEventType.Press, 545f, true)
        for (y in 550..670 step 10) mouse(PointerEventType.Move, y.toFloat(), true)
        System.getenv("FESTA_TELAS")?.let { File(it, "fila-arrastando.png").writeBytes(ui { scene.render(t) }.encodeToData()!!.bytes) }
        mouse(PointerEventType.Release, 670f, false); repeat(4) { frame() }
        val now = ui { engine.queue.map { it.id } }
        println("ARRASTAR ${old.map { o -> found.indexOfFirst { it.id == o } }} -> ${now.map { o -> found.indexOfFirst { it.id == o } }}")
        assertEquals(old.toSet(), now.toSet()); assertEquals(old.size, now.size); assertTrue(old != now)
        ui { scene.close(); engine.decks.forEach { it.clear() } }
    }

    @Test fun bolinhasDosCortes() {
        assumeTrue(System.getenv("FESTA_ONLINE") == "1"); YouTube.init()
        val cats = listOf("sponsor", "selfpromo", "interaction", "music_offtopic", "intro", "outro")
        val cut = listOf("kJQP7kiw5Fk", "fJ9rUzIMcZQ", "9bZkp7q19f0", "JGwWNGJdvx8", "hT_nvWreIhg", "OPf0YbXqDm0")
            .associateWith { YouTube.segments(it, cats) }.filterValues { it.isNotEmpty() }
        println("CORTES " + cut.map { (k, v) -> "$k ${v.map { "${it.start / 1000}-${it.end / 1000}" }}" })
        val ids = cut.keys.take(2); assertEquals(2, ids.size)
        val engine = ui { MixEngine(PcPlatform(Files.createTempDirectory("festa").toFile(), PcMixer(mute = true))) }
        ui { engine.store.end(40f); engine.addAll(ids.map(YouTube::track)) }
        val scene = ui { ImageComposeScene(1240, 600, Density(1f)) { FestaApp(engine) } }
        var t = 0L
        while (!ui { engine.decks.all { it.canPlay } } && t < 500) { ui { scene.render(t++ * 50_000_000) }; Thread.sleep(50) }
        repeat(20) { ui { scene.render(t++ * 50_000_000) }; Thread.sleep(30) }
        println("CORTES " + ui { engine.decks.map { it.marks } })
        System.getenv("FESTA_TELAS")?.let { File(it, "cortes.png").writeBytes(ui { scene.render(t * 50_000_000) }.encodeToData()!!.bytes) }
        assertTrue(ui { engine.decks.all { it.marks.end != null && it.end == it.marks.end!!.ms } })
        ui { scene.close(); engine.decks.forEach { it.clear() } }
    }

    @Test fun setasEEnterControlamOApp() {
        assumeTrue(System.getenv("FESTA_ONLINE") == "1")
        val engine = ui { MixEngine(PcPlatform(Files.createTempDirectory("festa").toFile(), PcMixer(mute = true))) }
        val keys = KeyNav()
        val scene = ui { ImageComposeScene(1240, 780, Density(1f)) { FestaApp(engine, keys = keys) } }
        var t = 0L
        fun frames() = repeat(4) { ui { scene.render(t) }; t += 100_000_000; Thread.sleep(20) }
        fun press(k: List<Key>) = k.forEach { ui { val d = KeyEvent(it, KeyEventType.KeyDown); if (!scene.sendKeyEvent(d)) keys.recover(d); scene.sendKeyEvent(KeyEvent(it, KeyEventType.KeyUp)) }; frames() }
        fun shot(n: String) = System.getenv("FESTA_TELAS")?.let { File(it, "teclas-$n.png").writeBytes(ui { scene.render(t) }.encodeToData()!!.bytes) }
        frames(); shot("0")
        // Da busca sobe para a aba logo acima, Minhas músicas; o Equalizador fica à direita dela.
        press(listOf(Key.DirectionUp, Key.DirectionRight, Key.Enter)); shot("1")
        var n = 0
        while (ui { engine.store.preset } == Sound.NORMAL && n++ < 12) {
            press(listOf(if (n % 2 == 1) Key.DirectionDown else Key.DirectionRight, Key.Enter))
        }
        shot("2")
        println("TECLAS passos=$n preset=${ui { engine.store.preset }}")
        assertTrue(ui { engine.store.preset } != Sound.NORMAL)
        val before = ui { engine.store.sound }
        // Segunda linha de botões, "Salvar como", volume: três passos para baixo e dois ajustes.
        press(listOf(Key.DirectionDown, Key.DirectionDown, Key.DirectionDown, Key.DirectionRight, Key.DirectionRight))
        assertEquals(1.2f, ui { engine.store.sound.volume }, 0.01f)
        press(listOf(Key.DirectionDown, Key.DirectionLeft))
        shot("3")
        println("TECLAS depois: ${ui { engine.store.sound }}")
        assertEquals(before.bands[0] - 1, ui { engine.store.sound.bands[0] }, 0.01f)
        ui { scene.close(); engine.decks.forEach { it.clear() } }
    }

    /** Clicar com o mouse escolhe o item: as setas seguem dali, e não do começo da tela. */
    @Test fun setasSeguemOClique() {
        val engine = ui { MixEngine(PcPlatform(Files.createTempDirectory("festa").toFile(), PcMixer(mute = true))) }
        val keys = KeyNav()
        val scene = ui { ImageComposeScene(1240, 780, Density(1f)) { FestaApp(engine, firstTab = 2, keys = keys) } }
        var t = 0L
        fun frames() = repeat(4) { ui { scene.render(t) }; t += 100_000_000; Thread.sleep(20) }
        fun click(x: Float, y: Float) {
            for ((type, down) in listOf(PointerEventType.Move to false, PointerEventType.Press to true, PointerEventType.Release to false)) {
                ui { scene.sendPointerEvent(type, Offset(x, y), buttons = PointerButtons(isPrimaryPressed = down), button = if (type == PointerEventType.Move) null else PointerButton.Primary) }; frames()
            }
        }
        fun press(k: Key) { ui { val d = KeyEvent(k, KeyEventType.KeyDown); if (!scene.sendKeyEvent(d)) keys.recover(d); scene.sendKeyEvent(KeyEvent(k, KeyEventType.KeyUp)) }; frames() }
        fun shot(n: String) = System.getenv("FESTA_TELAS")?.let { File(it, "clique-$n.png").writeBytes(ui { scene.render(t) }.encodeToData()!!.bytes) }
        frames(); shot("0")
        // Procura, de cima para baixo, o controle de uma faixa do meio do equalizador.
        var y = 300f
        while (ui { engine.store.sound.bands.take(4).all { it == 0f } } && y < 760) { click(1000f, y); y += 12 }
        val i = ui { engine.store.sound.bands.indexOfFirst { it != 0f } }; val was = ui { engine.store.sound.bands[i] }
        press(Key.DirectionRight); shot("1")
        println("CLIQUE faixa=$i y=$y $was -> ${ui { engine.store.sound.bands[i] }}")
        assertEquals(was + 1, ui { engine.store.sound.bands[i] }, 0.01f)
        press(Key.DirectionDown); press(Key.DirectionLeft)
        assertEquals("seta para baixo vai à faixa seguinte", -1f, ui { engine.store.sound.bands[i + 1] }, 0.01f)
        // Um botão clicado também vira o ponto de partida.
        val names = Sound.PRESETS.keys.toList()
        click(770f, 75f); shot("2")
        val chosen = ui { engine.store.preset }; press(Key.DirectionRight); press(Key.Enter); shot("3")
        println("CLIQUE botao=$chosen depois=${ui { engine.store.preset }}")
        assertEquals(names[names.indexOf(chosen) + 1], ui { engine.store.preset })
        ui { scene.close() }
    }

    /** Baixa duas músicas, reabre o app e toca a partir do aparelho. */
    @Test fun playlistEOffline() {
        assumeTrue(System.getenv("FESTA_ONLINE") == "1"); YouTube.init()
        val dir = File(Files.createTempDirectory("festa").toFile(), "João d'Ávila mix")
        val found = YouTube.search("forro", true).filter { it.seconds in 100..240 }.take(4)
        val first = ui { MixEngine(PcPlatform(dir, PcMixer(mute = true))) }
        ui {
            first.addAll(found); assertEquals(found.map { it.id }, first.party().map { it.id })
            assertTrue(first.playlists.save("Minha festa", first.party())); first.offline.download(first.party().drop(2))
        }
        val limit = System.nanoTime() + 150_000_000_000
        while (ui { first.offline.busy } && System.nanoTime() < limit) Thread.sleep(200)
        println("OFFLINE ${ui { first.offline.status }} ${ui { first.offline.bytes }} bytes")
        assertEquals(2, ui { first.offline.saved.size })
        val scene = { w: Int, scale: Float, tab: Int, n: String -> System.getenv("FESTA_TELAS")?.let { out ->
            val s = ui { ImageComposeScene(w, 780, Density(1f, scale)) { FestaApp(first, firstTab = tab) } }
            var img = ui { s.render(0) }
            fun run(from: Int) { for (i in from..from + 25) { Thread.sleep(30); img = ui { s.render(i * 40_000_000L) } } }
            run(1)
            if (n.startsWith("playlists")) {
                for ((type, down) in listOf(PointerEventType.Press to true, PointerEventType.Release to false)) ui { s.sendPointerEvent(type, Offset(if (scale > 1) 215f else 225f, 412f), buttons = PointerButtons(isPrimaryPressed = down), button = PointerButton.Primary) }
                run(30)
            }
            File(out, "novo-$n.png").writeBytes(img.encodeToData()!!.bytes); ui { s.close() }
        } }
        scene(360, 1f, 1, "fila"); scene(360, 1.3f, 1, "fila-letra-grande"); scene(360, 1f, 4, "ajustes"); scene(360, 1f, 1, "playlists"); scene(360, 1.3f, 3, "equalizador")
        ui { first.decks.forEach { it.clear() }; first.flush() }
        val again = ui { MixEngine(PcPlatform(dir, PcMixer(mute = true))) }
        assertEquals(found.map { it.id }, ui { again.playlists.all["Minha festa"]!!.map { it.id } })
        ui { again.clearQueue(); again.decks.forEach { it.clear() } }
        val t = found[2]
        val copy = again.offline.open(t.id)!!
        assertTrue(copy.source.url.startsWith("file:"))
        val parts = YouTube.parts(YouTube.get(copy.source.url), copy.source.url.substringBeforeLast('/') + "/")
        val reader = AacReader(); var frames = 0L
        parts.forEach { reader.open(YouTube.bytes(it.url)); while (reader.next()) frames += reader.frames }
        println("OFFLINE decodificou ${frames / reader.rate}s de ${t.seconds}s")
        assertEquals(t.seconds.toDouble(), frames.toDouble() / reader.rate, 2.0)
        while (ui { again.offline.saved.size } < 2) Thread.sleep(50)
        ui { again.load(found.takeLast(2)); again.play() }
        val end = System.nanoTime() + 15_000_000_000
        while (!ui { again.current.position > 1_000 && again.next.canPlay }) { assertTrue("não tocou", System.nanoTime() < end); Thread.sleep(50) }
        ui { again.pause(); again.decks.forEach { it.clear() }; again.erase(found.map { it.id }) }
        Thread.sleep(1_000); assertEquals(0, ui { again.offline.saved.size }); assertEquals(0L, ui { again.offline.bytes })
    }

    @Test fun ganhoEmMusicaDeVerdade() {
        assumeTrue(System.getenv("FESTA_ONLINE") == "1"); YouTube.init()
        val src = YouTube.resolve("cqr6zkQuMXo")
        val reader = AacReader(); val pcm = ArrayList<FloatArray>()
        YouTube.parts(YouTube.get(src.url)).drop(8).take(3).forEach { reader.open(YouTube.bytes(it.url)); while (reader.next()) pcm += reader.pcm.copyOf(reader.frames * 2) }
        fun db(gain: Float, sound: Sound?): Double {
            val chain = SoundChain(44_100, 2); var e = 0.0; var c = 0L
            for (p in pcm) { val b = FloatArray(p.size) { p[it] * gain }; if (sound != null) chain.process(b, b.size / 2, sound); for (x in b) { val y = x.coerceIn(-1f, 1f); e += y * y }; c += b.size }
            return 20 * log10(sqrt(e / c))
        }
        val base = db(src.gain, Sound())
        println("GANHO nivelamento=${src.gain} original=%.1f dB".format(db(1f, null) - base) + listOf(1f, 2f, 3f, 5f).joinToString { " | ${(it * 100).toInt()}%%=%+.1f dB".format(db(src.gain, Sound(volume = it)) - base) })
        println("GANHO celular, sobre o original:" + listOf(1.5f, 2f, 3f, 5f).joinToString { " | ${(it * 100).toInt()}%%=%+.1f dB".format(db(src.gain, Sound(volume = it).boosted()) - db(1f, null)) })
        assertTrue(db(src.gain, Sound(volume = 5f)) - db(1f, null) > 2)
    }
}
