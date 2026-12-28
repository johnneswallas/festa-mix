package br.com.festamix

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class NovidadesTest {
    private fun tone(freq: Int, amp: Float, sound: Sound): Pair<Float, Float> {
        val pcm = FloatArray(44_100 * 2) { amp * sin(2 * PI * freq * (it / 2) / 44_100).toFloat() }
        val chain = SoundChain(44_100, 2)
        for (b in 0 until 44_100 / 441) { val part = pcm.copyOfRange(b * 882, b * 882 + 882); chain.process(part, 441, sound); part.copyInto(pcm, b * 882) }
        val end = pcm.drop(44_100)
        return sqrt(end.map { it * it }.average()).toFloat() * sqrt(2f) to end.maxOf { abs(it) }
    }

    private fun flat(i: Int, db: Float) = Sound.FLAT.toMutableList().also { it[i] = db }

    @Test fun equalizadorMexeSoNaFaixaEscolhida() {
        val bass = Sound(flat(1, 10f))
        assertEquals(10f, 20 * log10(tone(62, 0.1f, bass).first / 0.1f), 0.3f)
        assertEquals(0f, 20 * log10(tone(4_000, 0.1f, bass).first / 0.1f), 0.2f)
        assertEquals(0.1f, tone(1_000, 0.1f, Sound()).first, 0.001f)
    }

    @Test fun volumeAmplificaDeVerdade() {
        assertEquals(0.4f, tone(1_000, 0.2f, Sound(volume = 2f)).first, 0.005f)
        assertEquals("100% não muda o som", 0.9f, tone(1_000, 0.9f, Sound()).first, 0.01f)
        var last = 0f
        for (v in listOf(1f, 2f, 3f, 5f)) {
            val (level, peak) = tone(1_000, 0.5f, Sound(volume = v))
            assertTrue("$v: pico $peak", peak <= 1f); assertTrue("$v: $level depois de $last", level > last); last = level
        }
    }

    @Test fun cortesDosAjustes() {
        val d = 200_000L
        assertEquals(10_000L to 195_000L, MixPlan.bounds(emptyList(), d, 10_000, 5_000))
        assertEquals("vale o maior corte", 20_000L to 195_000L, MixPlan.bounds(listOf(Segment(0, 20_000)), d, 10_000, 5_000))
        assertEquals("música curta fica inteira", 0L to 60_000L, MixPlan.bounds(emptyList(), 60_000, 30_000, 30_000))
    }

    @Test fun reconheceLinks() {
        val v = "dQw4w9WgXcQ"
        assertEquals(Link(v, null), Link.parse("https://www.youtube.com/watch?v=$v&t=10s"))
        assertEquals(Link(v, null), Link.parse(" youtu.be/$v?si=abc "))
        assertEquals(Link(v, null), Link.parse("https://youtube.com/shorts/$v"))
        assertEquals(Link(v, "PL123"), Link.parse("https://music.youtube.com/watch?v=$v&list=PL123"))
        assertEquals(Link(null, "PL123"), Link.parse("https://www.youtube.com/playlist?list=PL123"))
        assertEquals(Link(null, null), Link.parse("https://www.youtube.com/@canal"))
        assertNull(Link.parse("piseiro 2026"))
        assertNull(Link.parse("https://site.com/watch?v=$v"))
    }

    @Test fun escolheAtualizacao() {
        assertTrue(Updater.newer("1.1.10", "1.1.9"))
        assertTrue(Updater.newer("1.1.2", "1.0.1"))
        assertFalse(Updater.newer("1.1.2", "1.1.2"))
        assertFalse(Updater.newer("1.0.9", "1.1.0"))
        val j = """{"tag_name":"v1.1.4","body":"Oi","assets":[{"name":"a.apk","digest":"sha256:aa","browser_download_url":"u1"},{"name":"b.msi","digest":"sha256:bb","browser_download_url":"u2"}]}"""
        val r = Updater.parse(j, ".msi")!!
        assertEquals(listOf("1.1.4", "bb", "u2"), listOf(r.version, r.sha256, r.url))
        assertNull("sem SHA-256 não instala", Updater.parse(j.replace("sha256:bb", ""), ".msi"))
    }

    @Test fun atualizacaoUsaAReserva() {
        val dir = java.nio.file.Files.createTempDirectory("versao").toFile()
        val good = java.io.File(dir, "versao.json").apply { writeText("""{"tag_name":"v1.1.9","body":"Oi","assets":[{"name":"a.apk","digest":"sha256:aa","browser_download_url":"u"}]}""") }
        val missing = java.io.File(dir, "nada.json").toURI().toString()
        assertEquals("1.1.9", Updater.latest(listOf(missing, good.toURI().toString()), ".apk")!!.version)
        assertEquals(404, assertThrows(HttpError::class.java) { Updater.latest(listOf(missing), ".apk") }.code)
        dir.deleteRecursively()
    }

    @Test fun lePlaylistGrande() {
        assumeTrue(System.getenv("FESTA_ONLINE") == "1")
        YouTube.init()
        val pages = mutableListOf<Int>(); val ids = mutableListOf<String>()
        YouTube.playlist(Link(null, "PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI"), 150) { pages += it.size; ids += it.map { t -> t.id } }
        println("PLAYLIST paginas=$pages total=${ids.size}")
        assertTrue(ids.size > 50); assertTrue(ids.size <= 150); assertEquals(ids.size, ids.toSet().size)
        assertEquals("dQw4w9WgXcQ", YouTube.track("dQw4w9WgXcQ").id)
    }
}
