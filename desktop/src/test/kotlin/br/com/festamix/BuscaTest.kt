@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)
package br.com.festamix

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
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
import javax.swing.JLabel

/** Digita na busca, escolhe uma sugestão com as setas e põe uma playlist inteira na fila. */
class BuscaTest {
    private fun <T> ui(b: () -> T): T = runBlocking { withContext(Dispatchers.Main) { b() } }

    @Test fun sugestaoPlaylistEDesfazer() {
        assumeTrue(System.getenv("FESTA_ONLINE") == "1"); YouTube.init()
        val e = ui { MixEngine(PcPlatform(Files.createTempDirectory("festa").toFile(), PcMixer(mute = true))) }
        val keys = KeyNav()
        val scene = ui { ImageComposeScene(1240, 780, Density(1f)) { FestaApp(e, keys = keys) } }
        var t = 0L
        fun frames(n: Int = 4) = repeat(n) { ui { scene.render(t) }; t += 50_000_000; Thread.sleep(25) }
        fun shot(n: String) = System.getenv("FESTA_TELAS")?.let { File(it, "busca-$n.png").writeBytes(ui { scene.render(t) }.encodeToData()!!.bytes) }
        fun press(k: Key) { ui { scene.sendKeyEvent(KeyEvent(k, KeyEventType.KeyDown)); scene.sendKeyEvent(KeyEvent(k, KeyEventType.KeyUp)) }; frames() }
        fun click(x: Float, y: Float) = listOf(PointerEventType.Move to false, PointerEventType.Press to true, PointerEventType.Release to false).forEach { (type, down) ->
            ui { scene.sendPointerEvent(type, Offset(x, y), buttons = PointerButtons(isPrimaryPressed = down), button = if (type == PointerEventType.Move) null else PointerButton.Primary) }; frames(2)
        }
        frames(8) // Sem clicar: ao abrir, o campo já aceita o texto.
        val source = JLabel()
        fun type(text: String) = text.forEach { c -> ui { scene.sendKeyEvent(KeyEvent(Key.Unknown, KeyEventType.Unknown, c.code, nativeEvent = java.awt.event.KeyEvent(source, java.awt.event.KeyEvent.KEY_TYPED, 0, 0, 0, c))) }; frames(1) }
        // O ✕ apaga tudo e o cursor fica no campo: se sobrasse o "zzqxw", a busca abaixo não acharia nada.
        type("zzqxw"); shot("0-antes-do-x")
        click(1130f, 88f); shot("0-depois-do-x")
        type("piseir")
        frames(60); shot("1-sugestoes")
        press(Key.DirectionDown); press(Key.DirectionDown); shot("2-seta"); press(Key.Enter)
        frames(120); shot("3-resultado")
        // Playlists é o terceiro botão, à direita de "Vídeos e remixes".
        click(958f, 146f); frames(140); shot("4-playlists")
        click(1190f, 205f)
        // Sair da aba Buscar logo depois não pode parar a playlist.
        click(1160f, 24f); shot("4b-outra-aba")
        val limit = System.nanoTime() + 30_000_000_000
        while (ui { e.queue.size } < 5 && System.nanoTime() < limit) frames(4)
        frames(20); shot("5-na-fila")
        println("BUSCA na fila: ${ui { e.queue.size }}")
        assertTrue(ui { e.queue.size } >= 5)
        ui { scene.close(); e.decks.forEach { it.clear() } }
    }
}
