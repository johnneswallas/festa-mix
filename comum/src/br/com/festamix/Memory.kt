package br.com.festamix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Por que o YouTube não entregou a música: idade, publicação não liberada, ou a rede fez acessos demais. */
enum class Refusal { AGE, BLOCKED, LIMIT }

/** Respostas do YouTube que valem por um tempo, para não perguntar de novo. Use só na thread principal. */
class Memory(root: File, private val scope: CoroutineScope) {
    private class Address(val url: String, val gain: Float, val until: Long)
    private class No(val why: Refusal, val until: Long)

    private val file = File(root, "consultas.json")
    private val addresses = HashMap<String, Address>()
    private val no = HashMap<String, No>()
    private val writing = Mutex()
    private fun now() = System.currentTimeMillis()

    init {
        runCatching {
            val o = JSONObject(file.readText())
            o.getJSONObject("enderecos").let { a -> for (k in a.keys()) a.getJSONObject(k).let { addresses[k] = Address(it.getString("u"), it.getDouble("g").toFloat(), it.getLong("t")) } }
            // Nome novo: as recusas de antes da 1.1.17 não tinham procurado outra publicação da música.
            o.getJSONObject("recusas2").let { a -> for (k in a.keys()) a.getJSONObject(k).let { no[k] = No(Refusal.valueOf(it.getString("r")), it.getLong("t")) } }
        }
    }

    fun address(id: String): Source? = addresses[id]?.takeIf { it.until > now() }?.let { Source(it.url, true, it.gain) }

    fun remember(id: String, s: Source) {
        if (!s.hls) return
        // O endereço traz a hora em que o YouTube o cancela; para uma hora antes.
        val expires = Regex("/expire/(\\d+)/").find(s.url)?.groupValues?.get(1)?.toLongOrNull()?.times(1000) ?: return
        addresses[id] = Address(s.url, s.gain, minOf(expires - HOUR, now() + 5 * HOUR))
        save()
    }

    fun forget(id: String) { if (addresses.remove(id) != null) save() }

    fun refused(id: String): Refusal? = no[id]?.takeIf { it.until > now() }?.why

    fun refuse(id: String, why: Refusal) {
        // A idade não muda; a liberação de uma publicação pode mudar de um dia para o outro.
        no[id] = No(why, now() + if (why == Refusal.AGE) 720 * HOUR else 24 * HOUR)
        save()
    }

    private fun save() {
        val t = now()
        addresses.values.removeAll { it.until < t }
        no.values.removeAll { it.until < t }
        val o = JSONObject()
            .put("enderecos", JSONObject().also { a -> addresses.forEach { (k, v) -> a.put(k, JSONObject().put("u", v.url).put("g", v.gain.toDouble()).put("t", v.until)) } })
            .put("recusas2", JSONObject().also { a -> no.forEach { (k, v) -> a.put(k, JSONObject().put("r", v.why.name).put("t", v.until)) } })
            .toString()
        scope.launch {
            writing.withLock {
                withContext(Dispatchers.IO) {
                    runCatching {
                        file.parentFile?.mkdirs()
                        val temp = File(file.path + ".tmp")
                        temp.writeText(o)
                        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                }
            }
        }
    }

    private companion object { const val HOUR = 3_600_000L }
}

/**
 * Porta única dos pedidos de música ao YouTube: um por vez, com quem vai tocar na frente dos downloads, que ainda
 * esperam [calm] ms entre um e outro. Se ele disser que a rede fez acessos demais, ninguém pergunta até passar a
 * espera, que cresce a cada recusa. Trocar de rede zera a espera. Use só na thread principal.
 */
class Gate(private val waits: List<Long> = listOf(60_000, 120_000, 300_000, 600_000), private val calm: Long = 3_000, private val onLimit: (Long) -> Unit) {
    private var step = 0
    private var until by mutableLongStateOf(0L)
    private var free = 0L
    private var busy = false
    private var urgent = 0
    private var network = 0

    private fun now() = System.currentTimeMillis()

    val closed get() = until > now()

    /** Outra rede: o bloqueio era da anterior. */
    fun reset() { step = 0; until = 0; network++ }

    suspend fun awaitOpen() { while (closed) delay(100) }

    suspend fun <T> pass(first: Boolean = true, ask: suspend () -> T): T {
        if (first) urgent++
        try {
            while (busy || closed || (!first && (urgent > 0 || now() < free))) delay(100)
            busy = true
        } finally {
            if (first) urgent--
        }
        val from = network
        try {
            return ask().also { if (from == network) { step = 0; until = 0 } }
        } catch (e: Exception) {
            if (YouTube.refusal(e) == Refusal.LIMIT && from == network) {
                val wait = waits[step.coerceAtMost(waits.lastIndex)]
                step++
                until = now() + wait
                onLimit(wait)
            }
            throw e
        } finally {
            busy = false
            free = now() + calm
        }
    }
}
