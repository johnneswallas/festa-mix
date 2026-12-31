package br.com.festamix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException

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

    @Test fun reconheceOMotivoDaRecusa() {
        fun why(m: String) = YouTube.refusal(ContentNotAvailableException(m))
        assertEquals(Refusal.LIMIT, why("Got error LOGIN_REQUIRED: \"Sign in to confirm you’re not a bot\""))
        assertEquals(Refusal.AGE, why("Got error LOGIN_REQUIRED: \"Sign in to confirm your age\""))
        assertEquals(Refusal.BLOCKED, why("Got error UNPLAYABLE: \"This video is not available\""))
        assertEquals(Refusal.LIMIT, YouTube.refusal(Refused("Faça login para confirmar que você não é um bot")))
        assertEquals(Refusal.AGE, YouTube.refusal(Refused("Faça login para confirmar sua idade")))
        assertEquals(Refusal.LIMIT, YouTube.refusal(HttpError(429)))
        assertNull(YouTube.refusal(HttpError(404))); assertNull(YouTube.refusal(java.io.IOException("sem rede")))
    }

    @Test fun reconheceAMesmaGravacao() {
        fun t(title: String, artist: String, s: Long, id: String = title + artist) = Track(id, title, artist, s, null)
        val a = t("Entregador de Flor (Ao Vivo em Brasília)", "Diego & Victor Hugo", 191)
        assertTrue(YouTube.same(t("Diego e Victor Hugo - Entregador de Flor Ao Vivo em Brasilia (Vídeo Oficial)", "Diego e Victor Hugo", 191), a))
        assertTrue(YouTube.same(a, t(a.title, a.artist, 192, "outra")))
        assertFalse("mesma publicação", YouTube.same(a, a))
        assertFalse("outro artista", YouTube.same(a, t(a.title, "Guilherme & Benuto", 191)))
        assertFalse("outra versão", YouTube.same(a, t("Entregador de Flor", a.artist, 191)))
        assertFalse("remix", YouTube.same(a, t(a.title + " Remix", a.artist, 191)))
        assertFalse("outra duração", YouTube.same(a, t(a.title, a.artist, 162, "x")))
    }

    @Test fun acessoLevePrimeiroECompletoSoNaFalta() {
        val bot = "Sign in to confirm you're not a bot"
        var full = 0
        assertEquals("leve", YouTube.either({ "leve" }, { full++; "completo" })); assertEquals(0, full)
        assertEquals("completo", YouTube.either({ throw Refused(bot) }, { "completo" }))
        fun fails(light: Exception, other: Exception) = assertThrows(Exception::class.java) { YouTube.either({ throw light }, { full++; throw other }) }
        // Infantil: o completo sempre recusa, e isso não pode esconder o limite nem tirar a música da fila.
        val e = fails(Refused(bot), ContentNotAvailableException("This video is not available"))
        assertEquals(Refusal.LIMIT, YouTube.refusal(e)); assertEquals(1, e.suppressed.size)
        assertNull(YouTube.refusal(fails(HttpError(404), ContentNotAvailableException("This video is not available"))))
        assertEquals(Refusal.LIMIT, YouTube.refusal(fails(Refused("indisponível"), ContentNotAvailableException(bot))))
        assertEquals(Refusal.BLOCKED, YouTube.refusal(fails(Refused("indisponível"), IllegalStateException("formato"))))
        full = 0
        assertEquals(Refusal.AGE, YouTube.refusal(fails(Refused("Sign in to confirm your age"), IllegalStateException())))
        fails(java.io.IOException("sem rede"), IllegalStateException())
        assertEquals("idade e falta de rede não insistem no outro acesso", 0, full)
    }

    /** O acesso completo recusa conteúdo infantil; o leve tem de aceitar. */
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
