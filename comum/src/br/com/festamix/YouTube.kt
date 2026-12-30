package br.com.festamix

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.math.pow

/** [auto]: posta na fila pelo Sem fim, e não por alguém. */
data class Track(val id: String, val title: String, val artist: String, val seconds: Long, val thumb: String?, val auto: Boolean = false) {
    /** Diferencia duas entradas da mesma música na fila; copy() gera outra. */
    val uid: Long = uids.incrementAndGet()

    private companion object { val uids = java.util.concurrent.atomic.AtomicLong() }
}

/** Playlist encontrada na busca. [count] é negativo quando o YouTube não informa. */
class Album(val link: Link, val title: String, val author: String, val count: Long, val thumb: String?)

/** [gain] nivela o volume entre músicas, a partir do volume que o próprio YouTube informa. */
class Source(val url: String, val hls: Boolean, val gain: Float = 1f)

class HlsPart(val url: String, val ms: Long)

class HttpError(val code: Int) : Exception("HTTP $code")

/** Busca e endereço de áudio do YouTube. Todas as funções bloqueiam: chame fora da thread principal. */
object YouTube {
    const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    private val OTHER = setOf("karaoke", "cover", "playback", "instrumental", "slowed", "8d", "nightcore", "react", "tutorial", "cifra")
    private val COMMON = setOf("the", "and", "mc", "dos", "das", "grupo", "banda", "oficial", "official", "musica", "music", "feat", "topic")
    private const val SPARE_VERSION = "0.147.945"
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

    private object Http : Downloader() {
        override fun execute(request: Request): Response {
            val b = okhttp3.Request.Builder().url(request.url())
                .method(request.httpMethod(), request.dataToSend()?.toRequestBody())
                .header("User-Agent", USER_AGENT)
            request.headers().forEach { (k, vs) -> b.removeHeader(k); vs.forEach { b.addHeader(k, it) } }
            http.newCall(b.build()).execute().use { r ->
                if (r.code == 429) throw ReCaptchaException("O YouTube limitou os acessos", request.url())
                return Response(r.code, r.message, r.headers.toMultimap(), r.body.string(), r.request.url.toString())
            }
        }
    }

    fun init() = NewPipe.init(Http, Localization("pt", "BR"), ContentCountry("BR"))

    /** [songs] = catálogo do YouTube Music (sem falação); senão, vídeos em geral (remix, ao vivo, sets). */
    fun search(query: String, songs: Boolean): List<Track> {
        val yt = ServiceList.YouTube
        val handler = yt.searchQHFactory.fromQuery(query, listOf(if (songs) "music_songs" else "videos"), "")
        return tracks(SearchInfo.getInfo(yt, handler).relatedItems.filterIsInstance<StreamInfoItem>())
    }

    fun searchPlaylists(query: String): List<Album> {
        val yt = ServiceList.YouTube
        return SearchInfo.getInfo(yt, yt.searchQHFactory.fromQuery(query, listOf("playlists"), "")).relatedItems.filterIsInstance<PlaylistInfoItem>()
            .mapNotNull { p ->
                val link = Link.parse(p.url)?.takeIf { it.list != null } ?: return@mapNotNull null
                Album(link, p.name, p.uploaderName.orEmpty(), p.streamCount, cover(p.thumbnails.maxByOrNull { it.height }?.url))
            }.distinctBy { it.link.list }
    }

    /** O que o YouTube sugere enquanto se digita. */
    fun suggestions(text: String): List<String> = ServiceList.YouTube.suggestionExtractor.suggestionList(text)

    /** Recomendadas a partir de uma música: a "mix" que o YouTube monta para ela ou, na falta, os vídeos relacionados. */
    fun recommended(id: String): List<Track> {
        val out = mutableListOf<Track>()
        try { playlist(Link(id, "RD$id")) { out += it } } catch (e: Exception) { if (e is IOException) throw e }
        if (out.count { it.id != id } < 5) out += tracks(StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id").relatedItems.filterIsInstance<StreamInfoItem>())
        return out.filter { it.id != id }.distinctBy { it.id }
    }

    private fun tracks(items: List<StreamInfoItem>): List<Track> = items
        .filter { it.streamType == StreamType.VIDEO_STREAM || it.streamType == StreamType.AUDIO_STREAM }
        .map { Track(ServiceList.YouTube.streamLHFactory.getId(it.url), it.name, it.uploaderName.orEmpty(), it.duration, cover(it.thumbnails.maxByOrNull { t -> t.height }?.url)) }
        .distinctBy { it.id }

    fun track(id: String): Track = try { trackInfo(id) } catch (e: IOException) { throw e } catch (e: Exception) {
        val d = player(id).getJSONObject("videoDetails")
        val covers = d.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        Track(id, d.getString("title"), d.optString("author"), d.optString("lengthSeconds").toLongOrNull() ?: 0, covers?.optJSONObject(covers.length() - 1)?.optString("url"))
    }

    private fun trackInfo(id: String): Track {
        val i = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id")
        return Track(id, i.name, i.uploaderName.orEmpty(), i.duration, cover(i.thumbnails.maxByOrNull { it.height }?.url))
    }

    /** Lê a playlist página por página, sem repetir música, até [max]. */
    fun playlist(link: Link, max: Int = 500, onPage: (List<Track>) -> Unit) {
        val yt = ServiceList.YouTube
        val mix = link.list!!.startsWith("RD") && link.video != null
        val url = if (mix) "https://www.youtube.com/watch?v=${link.video}&list=${link.list}" else "https://www.youtube.com/playlist?list=${link.list}"
        // As "mix" do YouTube não têm fim: 50 já dão umas 3 horas.
        val limit = if (mix) minOf(max, 50) else max
        val info = PlaylistInfo.getInfo(yt, url)
        val seen = HashSet<String>()
        var items: List<StreamInfoItem> = info.relatedItems
        var page = info.nextPage
        while (true) {
            val fresh = tracks(items).filter { seen.add(it.id) }
            onPage(fresh.take(limit - (seen.size - fresh.size)))
            if (seen.size >= limit || !Page.isValid(page) || (mix && fresh.isEmpty())) return
            val more = PlaylistInfo.getMoreItems(yt, url, page)
            items = more.items
            page = more.nextPage
        }
    }

    /** As capas do YouTube Music vêm minúsculas; o tamanho faz parte do endereço. */
    fun cover(url: String?): String? = url?.replace(Regex("=w\\d+-h\\d+"), "=w544-h544")

    /**
     * Endereço do áudio. O HLS vem primeiro: nos testes, os links diretos às vezes
     * respondem 403 depois do primeiro trecho, o que cortaria a música no meio.
     */
    fun resolve(id: String): Source = try { resolveMain(id) } catch (e: IOException) { throw e } catch (e: Exception) {
        // O acesso principal recusa todo conteúdo infantil ("This video is not available"); o de reserva aceita.
        try { resolveSpare(id) } catch (e2: IOException) { throw e2 } catch (e2: Exception) { throw e }
    }

    /** O áudio da música ou, se o YouTube não liberar essa publicação, o de outra da mesma música. */
    fun open(t: Track): Pair<Track, Source> = try { t to resolve(t.id) } catch (e: ContentNotAvailableException) {
        // Pedido para provar que não é robô é bloqueio da rede: outra publicação também falharia.
        if (Regex("\\bbot\\b", RegexOption.IGNORE_CASE).containsMatchIn(e.message.orEmpty())) throw e
        alternative(t) ?: throw e
    }

    private fun alternative(t: Track): Pair<Track, Source>? {
        val query = "${t.title} ${t.artist}".trim()
        val found = listOf(true, false).flatMap { songs -> try { search(query, songs) } catch (e: IOException) { throw e } catch (e: Exception) { emptyList() } }
        for (c in similar(t, found).take(4)) {
            try { return c.copy(auto = t.auto) to resolve(c.id) } catch (e: IOException) { throw e } catch (e: Exception) { continue }
        }
        return null
    }

    private fun words(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")
        .split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.toSet()

    /** Publicações da mesma música: nome parecido, mesmo artista e duração próxima, sem karaokê nem cover. */
    fun similar(t: Track, found: List<Track>): List<Track> {
        val title = words(t.title.replace(Regex("[(\\[].*?[)\\]]"), "")).ifEmpty { words(t.title) }
        val artist = words(t.artist).filterTo(HashSet()) { it.length > 2 && it !in COMMON }
        val margin = maxOf(20L, t.seconds * 15 / 100)
        return found.distinctBy { it.id }.filter { c ->
            val name = words(c.title)
            val all = name + words(c.artist)
            c.id != t.id && kotlin.math.abs(c.seconds - t.seconds) <= margin && title.count { it in name } >= title.size * 0.75 &&
                (artist.isEmpty() || artist.any { it in all }) && OTHER.none { it in name && it !in words(t.title) }
        }.sortedBy { kotlin.math.abs(it.seconds - t.seconds) }
    }

    /** Consulta de reserva, com o mesmo tipo de acesso que o yt-dlp usa para vídeos infantis (ios_producer). */
    private fun player(id: String): JSONObject {
        val client = JSONObject().put("clientName", "IOS_PRODUCER").put("clientVersion", SPARE_VERSION).put("deviceMake", "Apple").put("deviceModel", "iPhone16,2")
            .put("osName", "iPhone").put("osVersion", "18.3.2.22D82").put("hl", "pt").put("gl", "BR")
        val body = JSONObject().put("context", JSONObject().put("client", client)).put("videoId", id).put("contentCheckOk", true).put("racyCheckOk", true)
        val req = okhttp3.Request.Builder().url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .header("User-Agent", "com.google.ios.youtubeproducer/$SPARE_VERSION (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)")
            .header("X-YouTube-Client-Name", "92").header("X-YouTube-Client-Version", SPARE_VERSION).build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw HttpError(r.code)
            val o = JSONObject(r.body.string())
            val status = o.getJSONObject("playabilityStatus")
            check(status.optString("status") == "OK") { status.optString("reason", "recusado") }
            return o
        }
    }

    private fun resolveSpare(id: String): Source {
        val o = player(id)
        val master = get(o.getJSONObject("streamingData").getString("hlsManifestUrl"))
        val lufs = o.optJSONObject("playerConfig")?.optJSONObject("audioConfig")?.optDouble("perceptualLoudnessDb")?.takeIf { !it.isNaN() }?.toFloat()
        return Source(checkNotNull(audioPlaylist(master)) { "Sem áudio disponível" }, true, if ("YT-EXT-ABSOLUTE-LOUDNESS" in master || lufs == null) gain(master) else gain(lufs))
    }

    private fun resolveMain(id: String): Source {
        val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id")
        info.hlsUrl?.takeIf { it.isNotBlank() }?.let { master ->
            runCatching { get(master).let { m -> audioPlaylist(m)?.let { Source(it, true, gain(m)) } } }.getOrNull()?.let { return it }
        }
        val best = info.audioStreams.filter { it.isUrl }.maxByOrNull { it.averageBitrate }
            ?: throw IllegalStateException("Sem áudio disponível")
        val middle = (best.itagItem?.contentLength ?: 0L) / 2
        val probe = okhttp3.Request.Builder().url(best.content).header("Range", "bytes=$middle-${middle + 999}").build()
        http.newCall(probe).execute().use { check(it.isSuccessful) { "Áudio bloqueado (${it.code})" } }
        return Source(best.content, false)
    }

    /** Escolhe na lista HLS a faixa só de áudio de melhor qualidade (itag 234; a 233 é a econômica). */
    fun audioPlaylist(master: String): String? {
        val uris = master.lineSequence().filter { it.startsWith("#EXT-X-MEDIA") && "TYPE=AUDIO" in it }
            .mapNotNull { Regex("URI=\"([^\"]+)\"").find(it)?.groupValues?.get(1) }.toList()
        return uris.firstOrNull { "/itag/234/" in it } ?: uris.lastOrNull()
    }

    /** Só abaixa: músicas acima de -14 LUFS descem até lá, como o próprio YouTube faz. */
    fun gain(master: String): Float {
        val lufs = Regex("YT-EXT-ABSOLUTE-LOUDNESS=(-?[0-9.]+)").find(master)?.groupValues?.get(1)?.toFloatOrNull() ?: return 1f
        return gain(lufs)
    }

    private fun gain(lufs: Float) = 10f.pow((-14f - lufs) / 20f).coerceIn(0.1f, 1f)

    /** [base]: pasta dos trechos quando a lista está no aparelho, com nomes de arquivo em vez de links. */
    fun parts(playlist: String, base: String = ""): List<HlsPart> {
        var ms = 0L
        val out = mutableListOf<HlsPart>()
        for (line in playlist.lineSequence()) {
            if (line.startsWith("#EXTINF:")) ms = (line.substring(8).substringBefore(',').toDouble() * 1000).toLong()
            else if (line.startsWith("http")) out += HlsPart(line.trim(), ms)
            else if (base.isNotEmpty() && line.isNotBlank() && !line.startsWith("#")) out += HlsPart(base + line.trim(), ms)
        }
        return out
    }

    fun download(url: String, to: File, onProgress: (Float) -> Unit) {
        http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val total = r.body.contentLength()
            to.outputStream().use { out ->
                val input = r.body.byteStream()
                val b = ByteArray(65_536)
                var done = 0L
                while (true) {
                    val n = input.read(b)
                    if (n < 0) break
                    out.write(b, 0, n)
                    done += n
                    if (total > 0) onProgress(done.toFloat() / total)
                }
            }
        }
    }

    fun get(url: String): String = bytes(url).decodeToString()

    fun bytes(url: String): ByteArray =
        if (url.startsWith("file:")) File(java.net.URI(url)).let { if (it.exists()) it.readBytes() else throw HttpError(404) }
        else http.newCall(okhttp3.Request.Builder().url(url).header("User-Agent", USER_AGENT).build()).execute().use {
            if (it.code >= 500) throw IOException("HTTP ${it.code}")
            if (!it.isSuccessful) throw HttpError(it.code)
            it.body.bytes()
        }

    /**
     * Trechos marcados pela comunidade do SponsorBlock. Só os 4 primeiros caracteres do hash
     * do vídeo são enviados, então o serviço não sabe exatamente o que está tocando.
     */
    fun segments(id: String, categories: List<String>): List<Segment> {
        if (categories.isEmpty()) return emptyList()
        val hash = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).joinToString("") { "%02x".format(it) }
        val query = categories.joinToString("&") { "category=$it" }
        val req = okhttp3.Request.Builder().url("https://sponsor.ajay.app/api/skipSegments/${hash.take(4)}?$query&actionType=skip").build()
        http.newCall(req).execute().use { r ->
            if (r.code == 404) return emptyList()
            if (!r.isSuccessful) throw IOException("SponsorBlock ${r.code}")
            return parseSegments(r.body.string(), id)
        }
    }

    fun parseSegments(json: String, id: String): List<Segment> {
        val all = JSONArray(json)
        for (i in 0 until all.length()) {
            val video = all.getJSONObject(i)
            if (video.getString("videoID") != id) continue
            val segs = video.getJSONArray("segments")
            return (0 until segs.length()).map {
                val o = segs.getJSONObject(it)
                val s = o.getJSONArray("segment")
                Segment((s.getDouble(0) * 1000).toLong(), (s.getDouble(1) * 1000).toLong(), o.optString("category"))
            }
        }
        return emptyList()
    }
}
