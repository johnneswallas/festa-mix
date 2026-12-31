package br.com.festamix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

class Release(val version: String, val notes: String, val url: String, val sha256: String)

/** Atualização pelo GitHub Releases. */
class Updater(private val platform: Platform, private val scope: CoroutineScope, private val sources: List<String> = SOURCES) {
    var found by mutableStateOf<Release?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var status by mutableStateOf("")
        private set

    /** [quiet]: na abertura do app, sem mostrar erro se não houver internet. */
    fun check(quiet: Boolean) = work {
        val mine = platform.version
        if (mine == null) { if (!quiet) status = "Rodando direto do código: sem versão instalada."; return@work }
        try {
            val r = withContext(Dispatchers.IO) { latest(sources, platform.installer) }
            found = r?.takeIf { newer(it.version, mine) }
            val tried = platform.read("updating").orEmpty()
            platform.write("updating", "")
            status = when {
                found == null -> if (quiet) "" else "Você já tem a versão mais nova."
                tried.isNotEmpty() && newer(tried, mine) -> "A última atualização não foi concluída. Tente de novo ou baixe em github.com/johnneswallas/festa-mix/releases"
                else -> ""
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!quiet) status = when ((e as? HttpError)?.code) {
                403, 429 -> "O GitHub limitou as consultas desta rede. Tente de novo em até 1 hora."
                null -> "Não consegui consultar o GitHub. Confira a internet."
                else -> "O GitHub não respondeu direito. Tente de novo daqui a pouco."
            }
        }
    }

    fun install() {
        val r = found ?: return
        work {
            try {
                progress = 0f
                val file = withContext(Dispatchers.IO) {
                    val f = File(platform.downloads().apply { mkdirs() }, "festa-mix-${r.version}${platform.installer}")
                    // Os instaladores antigos só ocupam espaço.
                    platform.downloads().listFiles().orEmpty().filter { it.name.startsWith("festa-mix-") }.forEach { it.delete() }
                    YouTube.download(r.url, f) { progress = it }
                    if (sha256(f) != r.sha256) { f.delete(); throw IllegalStateException("arquivo") }
                    f
                }
                platform.write("updating", r.version)
                platform.install(file)
                status = "Instalador aberto."
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalStateException) {
                status = "O arquivo baixado não confere com o do GitHub. Nada foi instalado."
            } catch (e: Exception) {
                status = "A atualização falhou. Nada foi instalado; tente de novo."
            }
        }
    }

    private fun work(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch { try { block() } finally { busy = false } }
    }

    companion object {
        /** O arquivo da versão não tem limite de acessos; a API aceita só 60 consultas por hora por rede e fica de reserva. */
        val SOURCES = listOf(
            "https://github.com/johnneswallas/festa-mix/releases/latest/download/versao.json",
            "https://api.github.com/repos/johnneswallas/festa-mix/releases/latest",
        )

        /** Usa a primeira fonte que responder. */
        fun latest(sources: List<String>, suffix: String): Release? {
            var error: Exception? = null
            for (s in sources) try { return parse(YouTube.get(s), suffix) } catch (e: Exception) { error = e }
            throw error!!
        }

        /** Só aceita instalador com o SHA-256 informado pelo GitHub. */
        fun parse(json: String, suffix: String): Release? {
            val o = JSONObject(json)
            val assets = o.getJSONArray("assets")
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                val digest = a.optString("digest")
                if (a.getString("name").endsWith(suffix) && digest.startsWith("sha256:")) {
                    return Release(o.getString("tag_name").removePrefix("v"), o.optString("body").trim(), a.getString("browser_download_url"), digest.removePrefix("sha256:"))
                }
            }
            return null
        }

        fun newer(a: String, b: String): Boolean {
            val x = a.split('.').map { it.toIntOrNull() ?: 0 }
            val y = b.split('.').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(x.size, y.size)) {
                val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
                if (d != 0) return d > 0
            }
            return false
        }

        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { s -> val b = ByteArray(65_536); while (true) { val n = s.read(b); if (n < 0) break; md.update(b, 0, n) } }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
