package br.com.festamix

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Files

class SemInternetTest {
    private fun <T> ui(b: () -> T): T = runBlocking { withContext(Dispatchers.Main) { b() } }

    private fun waitFor(what: String, seconds: Int, check: () -> Boolean) {
        val limit = System.nanoTime() + seconds * 1_000_000_000L
        while (!ui(check)) { assertTrue("Demorou demais: $what", System.nanoTime() < limit); Thread.sleep(50) }
    }

    /** A internet cai com músicas não baixadas na frente: as baixadas tocam e as outras voltam para a fila. */
    @Test fun baixadasPassamNaFrente() {
        assumeTrue(System.getenv("FESTA_ONLINE") == "1"); YouTube.init()
        val dir = Files.createTempDirectory("festa").toFile()
        val found = YouTube.search("arrocha", true).filter { it.seconds in 100..240 }.take(4)
        val engine = ui { MixEngine(PcPlatform(dir, PcMixer(mute = true))) }
        ui { engine.offline.download(found.takeLast(2)) }
        waitFor("baixar", 90) { !engine.offline.busy }
        assertEquals(2, ui { engine.offline.saved.size })
        val http = YouTube::class.java.getDeclaredField("http").apply { isAccessible = true }.get(YouTube) as OkHttpClient
        try {
            System.setProperty("https.proxyHost", "127.0.0.1"); System.setProperty("https.proxyPort", "9")
            http.connectionPool.evictAll()
            val began = System.nanoTime()
            ui { engine.addAll(found); engine.play() }
            waitFor("tocar uma baixada", 40) { engine.current.started && engine.current.position > 500 }
            println("SEM INTERNET tocou em ${(System.nanoTime() - began) / 1_000_000}ms")
            waitFor("as duas baixadas nos decks", 40) { engine.decks.all { it.canPlay && engine.offline.has(it.track!!.id) } }
            assertEquals("nenhuma se perde", found.map { it.id }.toSet(), ui { engine.party().map { it.id }.toSet() })
            assertEquals(4, ui { engine.party().size })
        } finally {
            System.clearProperty("https.proxyHost"); System.clearProperty("https.proxyPort")
        }
        ui { engine.pause(); engine.decks.forEach { it.clear() } }
        dir.deleteRecursively()
    }
}
