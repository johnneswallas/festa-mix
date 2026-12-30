package br.com.festamix

import androidx.compose.runtime.mutableStateListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Troca o arquivo de uma vez: se o aparelho desligar no meio, a versão antiga continua inteira. */
fun File.replaceText(text: String) {
    parentFile?.mkdirs()
    val temp = File("$path.tmp")
    temp.writeText(text)
    Files.move(temp.toPath(), toPath(), StandardCopyOption.REPLACE_EXISTING)
}

/**
 * Grava fora da thread principal; pedidos seguidos viram uma gravação só, para uma fila enorme não travar a tela.
 * Chame [save] e [flush] na thread principal.
 */
class Saver(private val file: File, private val scope: CoroutineScope) {
    private var next: (() -> String)? = null
    private var job: Job? = null
    private var asked = 0L
    private var written = 0L

    fun read(): String? = runCatching { file.readText() }.getOrNull()

    fun save(text: () -> String) {
        next = text
        if (job?.isActive == true) return
        job = scope.launch {
            while (true) {
                delay(400)
                val t = next ?: break
                next = null
                val turn = ++asked
                withContext(Dispatchers.IO) { write(turn, t) }
            }
        }
    }

    /** Grava já o que estiver esperando: o app vai fechar. */
    fun flush() { next?.let { next = null; write(++asked, it) } }

    @Synchronized private fun write(turn: Long, text: () -> String) {
        if (turn < written) return
        written = turn
        runCatching { file.replaceText(text()) }
    }
}

/** Os últimos erros e tentativas, para descobrir depois o que aconteceu. Não guarda endereço de rede. */
class Log(root: File, scope: CoroutineScope) {
    private val file = Saver(File(root, "log.txt"), scope)
    val lines = mutableStateListOf<String>().apply { addAll(file.read().orEmpty().lines().filter { it.isNotBlank() }.takeLast(MAX)) }

    fun add(text: String) {
        lines += LocalDateTime.now().format(TIME) + " " + text.replace('\n', ' ').take(300)
        while (lines.size > MAX) lines.removeAt(0)
        val now = lines.toList()
        file.save { now.joinToString("\n") }
    }

    fun flush() = file.flush()

    private companion object {
        const val MAX = 300
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM HH:mm:ss")
    }
}
