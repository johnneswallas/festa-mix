package br.com.festamix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class YouTubeTest {
    @Test fun escolheAudioDeMelhorQualidade() {
        val m = "#EXTM3U\n#EXT-X-MEDIA:URI=\"https://x/itag/234/a.m3u8\",TYPE=AUDIO\n#EXT-X-MEDIA:URI=\"https://x/itag/233/a.m3u8\",TYPE=AUDIO\n"
        assertEquals("https://x/itag/234/a.m3u8", YouTube.audioPlaylist(m))
        assertNull(YouTube.audioPlaylist("#EXTM3U"))
    }

    @Test fun nivelaVolumeECapa() {
        assertEquals(0.5f, YouTube.gain("#EXT-X-MEDIA:YT-EXT-ABSOLUTE-LOUDNESS=-7.98,X"), 0.01f)
        assertEquals(1f, YouTube.gain("#EXT-X-MEDIA:YT-EXT-ABSOLUTE-LOUDNESS=-20.0,X"), 0f)
        assertEquals(1f, YouTube.gain("#EXTM3U"), 0f)
        assertEquals("https://x/a=w544-h544-l90", YouTube.cover("https://x/a=w120-h120-l90"))
    }

    @Test fun leListaDeTrechosDeAudio() {
        val p = YouTube.parts("#EXTM3U\n#EXTINF:7.0,\nhttps://a\n#EXTINF:3.5,\nhttps://b\n#EXT-X-ENDLIST")
        assertEquals(listOf("https://a" to 7_000L, "https://b" to 3_500L), p.map { it.url to it.ms })
    }

    @Test fun usaSoOsTrechosDoVideoCerto() {
        val j = """[{"videoID":"outro","segments":[{"segment":[1,2]}]},{"videoID":"meu","segments":[{"segment":[0,12.5]}]}]"""
        assertEquals(listOf(Segment(0, 12_500)), YouTube.parseSegments(j, "meu"))
        assertTrue(YouTube.parseSegments(j, "nada").isEmpty())
    }

    @Test fun escolheAMesmaMusica() {
        val t = Track("a", "Você é Meu Mô (Ao Vivo)", "Grupo Kamisa 10", 150, null)
        fun c(id: String, title: String, artist: String, s: Long) = Track(id, title, artist, s, null)
        val r = YouTube.similar(t, listOf(
            t, c("longe", "Kamisa 10 - VOCE E MEU MO | DVD", "Kamisa 10", 165), c("perto", "Você é meu mô", "Kamisa 10 - Topic", 152),
            c("karaoke", "Você é Meu Mô Karaokê", "Kamisa 10", 150), c("outroartista", "Você é Meu Mô", "Fulano", 150),
            c("set", "Você é Meu Mô e outras", "Kamisa 10", 900), c("outra", "Cinco Letras", "Kamisa 10", 150),
        ))
        assertEquals(listOf("perto", "longe"), r.map { it.id })
    }

    /** Publicações que o YouTube não libera em nenhum acesso (dezembro de 2026): toca outra da mesma música. */
    @Test fun gravacaoBloqueadaUsaOutra() {
        assumeTrue(System.getenv("FESTA_ONLINE") == "1")
        YouTube.init()
        val blocked = listOf(
            Track("d69CYL7cyyw", "Pagode Russo (Versão BH)", "Dj JM DA IGREJINHA", 119, null),
            Track("r0PREky3Jyg", "Kamisa 10 - Você é Meu Mô part. Menos é Mais | DVD Ao Vivo Em Brasília", "Kamisa 10", 150, null),
        )
        for (t in blocked) {
            val r = runCatching { YouTube.open(t) }
            println("OUTRA ${t.title} -> " + r.fold({ "${it.first.id} ${it.first.title} (${it.first.artist}) ${it.first.seconds}s" }, { "nenhuma: ${it.message}" }))
            r.onSuccess { assertTrue(YouTube.parts(YouTube.get(it.second.url)).isNotEmpty()) }
        }
    }

    /** O acesso principal do extrator recusa conteúdo infantil; o de reserva tem de assumir. */
    @Test fun musicaInfantilToca() {
        assumeTrue(System.getenv("FESTA_ONLINE") == "1")
        YouTube.init()
        val r = YouTube.search("o jacare foi passear la na lagoa clube do pititico", true).take(3)
        for (t in r) {
            val s = YouTube.resolve(t.id)
            val parts = YouTube.parts(YouTube.get(s.url))
            println("INFANTIL ${t.title} ganho=${s.gain} trechos=${parts.size}")
            assertEquals(t.seconds.toDouble(), parts.sumOf { it.ms } / 1000.0, 3.0)
            assertTrue(YouTube.bytes(parts.last().url).size > 1_000)
        }
        assertTrue(YouTube.track(r.first().id).title.isNotEmpty())
    }

    /** Usa a internet: FESTA_ONLINE=1. Avisa quando o YouTube muda e quebra a busca ou o áudio. */
    @Test fun buscaEAudioDeVerdade() {
        assumeTrue(System.getenv("FESTA_ONLINE") == "1")
        YouTube.init()
        for (songs in listOf(true, false)) {
            val r = YouTube.search("piseiro", songs)
            assertTrue(r.size > 5)
            assertTrue(YouTube.resolve(r.first().id).hls)
        }
        YouTube.segments("dQw4w9WgXcQ", listOf("sponsor", "music_offtopic", "intro", "outro"))
    }
}
