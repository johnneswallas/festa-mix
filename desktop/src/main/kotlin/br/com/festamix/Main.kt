package br.com.festamix

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.awt.Dimension
import java.io.File
import java.net.NetworkInterface
import java.util.Properties

class PcPlatform(private val dir: File) : Platform {
    private val file = File(dir, "festa.properties")
    private val values = Properties().apply { runCatching { file.reader().use { load(it) } } }

    override fun newOutput(listener: Output.Listener): Output = PcOutput(listener)
    override fun read(key: String): String? = values.getProperty(key)

    override fun write(key: String, value: String) {
        values.setProperty(key, value)
        runCatching { dir.mkdirs(); file.writer().use { values.store(it, null) } }
    }

    override fun online() = runCatching {
        NetworkInterface.getNetworkInterfaces().asSequence().any { it.isUp && !it.isLoopback && it.inetAddresses.hasMoreElements() }
    }.getOrDefault(true)

    override fun beforePlay() = true
    override fun afterPause() = Unit
}

fun main() {
    YouTube.init()
    val base = System.getenv("FESTA_DADOS") ?: ((System.getenv("APPDATA") ?: System.getProperty("user.home")) + "/FestaMix")
    application {
        val engine = remember { MixEngine(PcPlatform(File(base))) }
        var closing by remember { mutableStateOf(false) }
        val state = rememberWindowState(width = 1240.dp, height = 780.dp, position = WindowPosition(Alignment.Center))
        // Fechar sem querer no meio da festa pararia a música.
        Window({ if (engine.playing) closing = true else exitApplication() }, state, title = "Festa Mix") {
            window.minimumSize = Dimension(420, 600)
            FestaApp(engine)
            if (closing) AlertDialog(
                { closing = false },
                title = { Text("Parar a música e fechar?") },
                confirmButton = { TextButton(::exitApplication) { Text("Parar e fechar") } },
                dismissButton = { TextButton({ closing = false }) { Text("Continuar tocando") } },
            )
        }
    }
}
