package br.com.festamix

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.decodeToImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.WindowState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.io.File
import java.util.Base64
import java.util.Properties
import kotlin.system.exitProcess

class PcPlatform(private val dir: File, val mixer: PcMixer = PcMixer(), private val net: () -> Net = PcNetwork()::now) : Platform {
    override val version: String? = System.getProperty("jpackage.app-version")
    override val installer = ".msi"
    private val file = File(dir, "festa.properties")
    private val values = Properties().apply { runCatching { file.reader().use { load(it) } } }

    override fun newOutput(listener: Output.Listener): Output = mixer.newOutput(listener)
    override fun setSound(sound: Sound) { mixer.sound = sound }
    override fun read(key: String): String? = values.getProperty(key)

    override fun write(key: String, value: String) {
        values.setProperty(key, value)
        runCatching { dir.mkdirs(); file.replaceText(java.io.StringWriter().also { values.store(it, null) }.toString()) }
    }

    override fun network() = net()
    override fun downloading(on: Boolean) = Unit

    override fun beforePlay() = true
    override fun afterPause() = Unit
    override fun downloads() = File(dir, "atualizacao")
    override fun data() = dir
    override val othersPause = false
    /** Grava a fila antes de fechar para atualizar. */
    var beforeExit = {}

    /** Um processo à parte espera o app fechar, instala por cima e abre de novo. */
    override fun install(file: File) {
        val exe = System.getProperty("jpackage.app-path") ?: throw IllegalStateException("sem instalação")
        ProcessBuilder(updateCommand(ProcessHandle.current().pid(), file.absolutePath, exe)).start()
        beforeExit()
        exitProcess(0)
    }
}

/** O script vai codificado: como texto comum, as aspas se perdem e caminhos com espaço quebram. */
fun updateCommand(pid: Long, msi: String, exe: String): List<String> {
    fun q(s: String) = "'" + s.replace("'", "''") + "'"
    val script = "\$ProgressPreference = 'SilentlyContinue'; Wait-Process -Id $pid -Timeout 30 -ErrorAction SilentlyContinue; Start-Sleep 1; " +
        "Start-Process msiexec -ArgumentList ('/i \"' + ${q(msi)} + '\" /passive /norestart') -Wait; Start-Process -FilePath ${q(exe)}"
    return listOf("powershell", "-NoProfile", "-WindowStyle", "Hidden", "-EncodedCommand", Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE)))
}

fun main() {
    YouTube.init()
    val base = System.getenv("FESTA_DADOS") ?: ((System.getenv("APPDATA") ?: System.getProperty("user.home")) + "/FestaMix")
    application {
        val platform = remember { PcPlatform(File(base)) }
        val engine = remember { MixEngine(platform).also { platform.beforeExit = it::flush; it.updater.check(true) } }
        val icon = remember { BitmapPainter(PcPlatform::class.java.getResourceAsStream("/icone.png")!!.use { it.readAllBytes().decodeToImageBitmap() }) }
        val keys = remember { KeyNav() }
        var closing by remember { mutableStateOf(false) }
        val state = remember {
            WindowMemory.parse(platform.read("window"))?.state()
                ?: GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds.let {
                    // Cabe na tela, descontada a barra de tarefas.
                    WindowState(width = minOf(1240, it.width).dp, height = minOf(780, it.height).dp, position = WindowPosition(Alignment.Center))
                }
        }
        LaunchedEffect(state) {
            var last = WindowMemory.parse(platform.read("window"))
            // Espera parar de arrastar para não gravar a cada pixel.
            snapshotFlow { Triple(state.size, state.position, state.placement) }.collectLatest {
                delay(400)
                val now = WindowMemory.of(state, last)
                if (now != null && now != last) { last = now; platform.write("window", now.text()) }
            }
        }
        fun leave() { engine.flush(); exitApplication() }
        // Fechar sem querer no meio da festa pararia a música.
        Window({ if (engine.playing) closing = true else leave() }, state, title = "Festa Mix", icon = icon, onKeyEvent = keys::recover) {
            window.minimumSize = Dimension(WindowMemory.MIN_WIDTH, WindowMemory.MIN_HEIGHT)
            FestaApp(engine, keys = keys)
            if (closing) AlertDialog(
                { closing = false },
                title = { Text("Parar a música e fechar?") },
                confirmButton = { TextButton(::leave) { Text("Parar e fechar") } },
                dismissButton = { TextButton({ closing = false }) { Text("Continuar tocando") } },
            )
        }
    }
}
