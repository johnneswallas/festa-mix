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
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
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
class Source(val url: String, val hls: Boolean, val gain: Float = 1f) {
    /** A publicação que tocou no lugar da pedida, que o YouTube não libera. */
    @Volatile var instead: Track? = null
    /** Recebe cada arquivo que o tocador baixar, para guardar no cache. */
    @Volatile var sink: Sink? = null
}

fun interface Sink { fun put(url: String, bytes: ByteArray) }

class HlsPart(val url: String, val ms: Long)

/** O YouTube respondeu, mas não libera a música. */
class Refused(reason: String) : Exception(reason)

class HttpError(val code: Int) : Exception("HTTP $code")

/** Busca e endereço de áudio do YouTube. Todas as funções bloqueiam: chame fora da thread principal. */
object YouTube {
    const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    private const val LIGHT_VERSION = "0.147.945"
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
    fun recommended(id: String): List<Track> = recommender(id)

    /** Os testes trocam por respostas simuladas. */
    internal var recommender: (String) -> List<Track> = ::askRecommended

    internal fun askRecommended(id: String): List<Track> {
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
        if (refusal(e) == Refusal.AGE) throw e
        val d = player(id).getJSONObject("videoDetails")
        val covers = d.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
        Track(id, d.getString("title"), d.optString("author"), d.optString("lengthSeconds").toLongOrNull() ?: 0, covers?.optJSONObject(covers.length() - 1)?.optString("url"))
    }

    private fun trackInfo(id: String): Track {
        val i = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id")
        return Track(id, i.name, i.uploaderName.orEmpty(), i.duration, cover(i.thumbnails.maxByOrNull { it.height }?.url))
    }

    /**
     * Lê a playlist inteira, página por página e sem repetir música. Devolve quantas o YouTube diz que ela tem,
     * ou -1 se não diz: privadas e apagadas contam, mas não vêm.
     */
    fun playlist(link: Link, max: Int = Int.MAX_VALUE, onPage: (List<Track>) -> Unit): Long {
        val yt = ServiceList.YouTube
        val mix = link.list!!.startsWith("RD") && link.video != null
        val url = if (mix) "https://www.youtube.com/watch?v=${link.video}&list=${link.list}" else "https://www.youtube.com/playlist?list=${link.list}"
        val info = PlaylistInfo.getInfo(yt, url)
        // As "mix" do YouTube não têm fim: 50 já dão umas 3 horas.
        readPages(if (mix) minOf(max, 50) else max, if (mix) 1 else 5, tracks(info.relatedItems), info.nextPage?.takeIf { Page.isValid(it) }, { p ->
            PlaylistInfo.getMoreItems(yt, url, p).let { m -> tracks(m.items) to m.nextPage?.takeIf { Page.isValid(it) } }
        }, onPage = onPage)
        return if (mix) -1 else info.streamCount
    }

    /** Uma página que falha é pedida de novo, em vez de perder o resto. [empty]: páginas seguidas sem novidade até desistir. */
    internal fun <P : Any> readPages(limit: Int, empty: Int, first: List<Track>, next: P?, more: (P) -> Pair<List<Track>, P?>, pause: Long = 1_500, onPage: (List<Track>) -> Unit) {
        val seen = HashSet<String>()
        var items = first
        var page = next
        var idle = 0
        while (true) {
            val fresh = items.filter { seen.size < limit && seen.add(it.id) }
            onPage(fresh)
            idle = if (fresh.isEmpty()) idle + 1 else 0
            val at = page
            if (seen.size >= limit || at == null || idle >= empty) return
            var tries = 0
            while (true) try { more(at).let { items = it.first; page = it.second }; break } catch (e: Exception) {
                if (++tries >= 5) throw e
                Thread.sleep(pause * tries)
                // Quem pediu pode ter desistido enquanto isso.
                onPage(emptyList())
            }
        }
    }

    /** As conexões abertas eram da rede antiga e só dariam erro depois de muita espera. */
    fun networkChanged() = http.connectionPool.evictAll()

    /** As capas do YouTube Music vêm minúsculas; o tamanho faz parte do endereço. */
    fun cover(url: String?): String? = url?.replace(Regex("=w\\d+-h\\d+"), "=w544-h544")

    /**
     * Endereço do áudio. O HLS vem primeiro: nos testes, os links diretos às vezes
     * respondem 403 depois do primeiro trecho, o que cortaria a música no meio.
     */
    fun resolve(id: String): Source {
        asked++
        return resolver(id)
    }

    /**
     * A mesma música pode ter várias publicações, e playlists antigas guardam algumas que o YouTube não libera mais.
     * Nesse caso, toca a mesma gravação por outra publicação. Bloqueio de idade não entra aqui.
     */
    fun resolve(t: Track): Source = try { resolve(t.id) } catch (e: Exception) {
        if (refusal(e) != Refusal.BLOCKED) throw e
        for (o in finder("${t.title} ${t.artist.removeSuffix(" - Topic")}").filter { same(t, it) }.take(2)) try {
            return resolve(o.id).also { it.instead = o }
        } catch (e2: Exception) { if (e2 is IOException || refusal(e2) == Refusal.LIMIT) throw e2 }
        throw e
    }

    /** Os testes trocam por respostas simuladas. */
    internal var finder: (String) -> List<Track> = ::findSongs
    internal fun findSongs(query: String) = search(query, true)

    private val filler = setOf("oficial", "official", "video", "videoclipe", "clipe", "audio", "music", "lyric", "lyrics", "letra", "hd", "4k", "feat", "ft", "part", "e", "and", "topic", "vevo")
    private fun words(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        .split(Regex("[^\\p{L}\\p{N}]+")).filterTo(HashSet()) { it.isNotEmpty() && it !in filler }

    /** Mesma gravação: nenhuma palavra do nome sobra de um lado só ("ao vivo", "remix"), artista em comum e a mesma duração. */
    internal fun same(a: Track, b: Track): Boolean {
        val nameA = words(a.title); val nameB = words(b.title)
        val allA = nameA + words(a.artist)
        return a.id != b.id && a.seconds > 0 && kotlin.math.abs(a.seconds - b.seconds) <= 3 && nameB.isNotEmpty() &&
            allA.containsAll(nameB) && (nameB + words(b.artist)).containsAll(nameA) && words(b.artist).any { it.length > 2 && it in allA }
    }

    /** Quantas vezes o app pediu uma música ao YouTube desde que abriu. */
    @Volatile var asked = 0
        private set

    /** Os testes trocam por respostas simuladas. */
    internal var resolver: (String) -> Source = ::ask

    internal fun ask(id: String): Source = either({ resolveLight(id) }, { resolveFull(id) })

    /**
     * O acesso leve faz um pedido por música e aceita conteúdo infantil; o completo, do extrator, faz cinco e se
     * apresenta como visitante novo a cada vez, o que pode parecer robô. Por isso ele é só a reserva.
     */
    internal fun <T> either(light: () -> T, full: () -> T): T = try { light() } catch (e: IOException) { throw e } catch (e: Exception) {
        if (refusal(e) == Refusal.AGE) throw e
        try { full() } catch (e2: IOException) { throw e2 } catch (e2: Exception) {
            val why = refusal(e2)
            // O completo recusa todo conteúdo infantil: sozinha, a recusa dele não diz nada sobre a música.
            val (main, other) = if (why == Refusal.AGE || (why == Refusal.LIMIT && refusal(e) != Refusal.LIMIT)) e2 to e else e to e2
            if (main !== other) main.addSuppressed(other)
            throw main
        }
    }

    /** O motivo da recusa, ou nulo se foi outro tipo de erro. */
    fun refusal(e: Throwable): Refusal? {
        val text = e.message.orEmpty()
        fun has(r: String) = Regex(r, RegexOption.IGNORE_CASE).containsMatchIn(text)
        return when {
            e is ReCaptchaException || (e is HttpError && e.code == 429) || has("\\bbot\\b|robô") -> Refusal.LIMIT
            e is AgeRestrictedContentException || has("your age|sua idade") -> Refusal.AGE
            e is ContentNotAvailableException || e is Refused -> Refusal.BLOCKED
            else -> null
        }
    }

    /** Consulta direta, com o mesmo tipo de acesso que o yt-dlp usa para vídeos infantis (ios_producer). */
    private fun player(id: String): JSONObject {
        val client = JSONObject().put("clientName", "IOS_PRODUCER").put("clientVersion", LIGHT_VERSION).put("deviceMake", "Apple").put("deviceModel", "iPhone16,2")
            .put("osName", "iPhone").put("osVersion", "18.3.2.22D82").put("hl", "pt").put("gl", "BR")
        val body = JSONObject().put("context", JSONObject().put("client", client)).put("videoId", id)
        val req = okhttp3.Request.Builder().url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .header("User-Agent", "com.google.ios.youtubeproducer/$LIGHT_VERSION (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)")
            .header("X-YouTube-Client-Name", "92").header("X-YouTube-Client-Version", LIGHT_VERSION).build()
        http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw HttpError(r.code)
            val o = JSONObject(r.body.string())
            val status = o.getJSONObject("playabilityStatus")
            if (status.optString("status") != "OK") throw Refused(status.optString("reason", "recusado"))
            return o
        }
    }

    private fun resolveLight(id: String): Source {
        val o = player(id)
        val master = get(o.getJSONObject("streamingData").getString("hlsManifestUrl"))
        val lufs = o.optJSONObject("playerConfig")?.optJSONObject("audioConfig")?.optDouble("perceptualLoudnessDb")?.takeIf { !it.isNaN() }?.toFloat()
        return Source(checkNotNull(audioPlaylist(master)) { "Sem áudio disponível" }, true, if ("YT-EXT-ABSOLUTE-LOUDNESS" in master || lufs == null) gain(master) else gain(lufs))
    }

    private fun resolveFull(id: String): Source {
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
    fun segments(id: String, categories: List<String>): List<Segment> = marker(id, categories)

    /** Os testes trocam por respostas simuladas. */
    internal var marker: (String, List<String>) -> List<Segment> = ::askSegments

    internal fun askSegments(id: String, categories: List<String>): List<Segment> {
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
