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
