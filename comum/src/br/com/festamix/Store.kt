package br.com.festamix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

/** Ajustes e fila guardados no aparelho. */
class Store(private val platform: Platform) {

    var fadeSeconds by mutableFloatStateOf(platform.read("fade")?.toFloatOrNull() ?: 8f)
        private set
    var skipAds by mutableStateOf(platform.read("ads") != "false")
        private set
    var skipTalk by mutableStateOf(platform.read("talk") != "false")
        private set

    fun fade(v: Float) { fadeSeconds = v; platform.write("fade", v.toString()) }
    fun ads(v: Boolean) { skipAds = v; platform.write("ads", v.toString()) }
    fun talk(v: Boolean) { skipTalk = v; platform.write("talk", v.toString()) }

    fun categories(): List<String> = buildList {
        if (skipAds) { add("sponsor"); add("selfpromo"); add("interaction") }
        if (skipTalk) { add("music_offtopic"); add("intro"); add("outro") }
    }

    fun saveQueue(tracks: List<Track>) {
        val a = JSONArray()
        tracks.forEach {
            a.put(JSONObject().put("id", it.id).put("t", it.title).put("a", it.artist).put("s", it.seconds).put("i", it.thumb ?: ""))
        }
        platform.write("queue", a.toString())
    }

    fun loadQueue(): List<Track> = runCatching {
        val a = JSONArray(platform.read("queue") ?: "[]")
        (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Track(o.getString("id"), o.getString("t"), o.getString("a"), o.getLong("s"), o.getString("i").ifEmpty { null })
        }
    }.getOrDefault(emptyList())
}
