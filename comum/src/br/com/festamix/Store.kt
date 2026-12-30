package br.com.festamix

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

/** Ajustes e fila guardados no aparelho. */
class Store(private val platform: Platform) {
    private fun number(key: String, default: Float) = platform.read(key)?.toFloatOrNull() ?: default
    private fun save(key: String, v: Any) = platform.write(key, v.toString())

    var fadeSeconds by mutableFloatStateOf(number("fade", FADE))
        private set
    var startCut by mutableFloatStateOf(number("start", 0f))
        private set
    var endCut by mutableFloatStateOf(number("end", 0f))
        private set
    var skipAds by mutableStateOf(platform.read("ads") != "false")
        private set
    var skipTalk by mutableStateOf(platform.read("talk") != "false")
        private set

    fun fade(v: Float) { fadeSeconds = v; save("fade", v) }
    fun start(v: Float) { startCut = v; save("start", v) }
    fun end(v: Float) { endCut = v; save("end", v) }
    fun ads(v: Boolean) { skipAds = v; save("ads", v) }
    fun talk(v: Boolean) { skipTalk = v; save("talk", v) }
    /** Android: seguir tocando quando a câmera ou outro app usar o som. */
    var keepPlaying by mutableStateOf(platform.read(KEEP) != "false")
        private set
    fun keep(v: Boolean) { keepPlaying = v; save(KEEP, v) }
    var shuffle by mutableStateOf(platform.read("shuffle") == "true")
        private set
    /** Sem fim: quando a fila está acabando, entram as recomendadas do YouTube. */
    var endless by mutableStateOf(platform.read("endless") == "true")
        private set
    fun shuffle(v: Boolean) { shuffle = v; save("shuffle", v) }
    fun endless(v: Boolean) { endless = v; save("endless", v) }
    fun resetMix() { fade(FADE); start(0f); end(0f) }

    /** Equalizações salvas pela pessoa. */
    val custom = mutableStateMapOf<String, List<Float>>().apply {
        runCatching {
            val o = JSONObject(platform.read("eqs") ?: "{}")
            for (k in o.keys()) bands(o.getJSONArray(k))?.let { put(k, it) }
        }
    }
    var sound by mutableStateOf(
        Sound(runCatching { bands(JSONArray(platform.read("bands"))) }.getOrNull() ?: Sound.FLAT, number("volume", 1f).coerceIn(0f, Sound.MAX_VOLUME), platform.read("level") != "false"),
    )
        private set
    /** Nome da equalização em uso; vazio enquanto há mudanças ainda não salvas. */
    var preset by mutableStateOf(platform.read("preset") ?: Sound.NORMAL)
        private set

    init { platform.setSound(sound) }

    private fun bands(a: JSONArray): List<Float>? =
        if (a.length() == Sound.FREQS.size) List(a.length()) { a.getDouble(it).toFloat().coerceIn(-Sound.MAX_DB, Sound.MAX_DB) } else null

    fun volume(v: Float) { sound = sound.copy(volume = v.coerceIn(0f, Sound.MAX_VOLUME)); platform.setSound(sound); save("volume", sound.volume) }

    fun level(on: Boolean) { sound = sound.copy(level = on); platform.setSound(sound); save("level", on) }

    fun band(i: Int, db: Float) { useBands(sound.bands.toMutableList().also { it[i] = db }, "") }

    fun usePreset(name: String) { (Sound.PRESETS[name] ?: custom[name])?.let { useBands(it, name) } }

    private fun useBands(b: List<Float>, name: String) {
        sound = sound.copy(bands = b)
        preset = name
        platform.setSound(sound)
        save("bands", JSONArray(b.map { it.toDouble() }))
        save("preset", name)
    }

    /** Devolve o motivo se o nome não puder ser usado. */
    fun savePreset(raw: String): String? {
        val name = raw.trim()
        if (name.isEmpty()) return "Dê um nome."
        if (Sound.PRESETS.keys.any { it.equals(name, true) }) return "Esse nome é de uma equalização pronta."
        custom[name] = sound.bands
        saveCustom()
        useBands(sound.bands, name)
        return null
    }

    fun renamePreset(old: String, raw: String): String? {
        val name = raw.trim()
        if (name == old) return null
        if (custom.containsKey(name)) return "Já existe uma com esse nome."
        val b = custom[old] ?: return null
        savePreset(name)?.let { return it }
        custom.remove(old)
        saveCustom()
        useBands(b, name)
        return null
    }

    fun deletePreset(name: String) { custom.remove(name); saveCustom(); usePreset(Sound.NORMAL) }

    private fun saveCustom() {
        val o = JSONObject()
        custom.forEach { (k, v) -> o.put(k, JSONArray(v.map { it.toDouble() })) }
        save("eqs", o)
    }

    fun categories(): List<String> = (if (skipAds) ADS else emptyList()) + (if (skipTalk) TALK else emptyList())

    /** Músicas que falharam várias vezes e saíram da fila. */
    fun saveUnplayed(tracks: List<Track>) = save("unplayed", tracks.json())
    fun loadUnplayed() = tracksOf(platform.read("unplayed"))

    /** Até a 1.1.11 a fila ficava junto dos ajustes; agora tem arquivo próprio. */
    fun oldQueue(): List<Track> = tracksOf(platform.read("queue")).also { if (it.isNotEmpty()) save("queue", "[]") }

    companion object {
        private const val FADE = 8f
        const val KEEP = "keep"
        private val ADS = listOf("sponsor", "selfpromo", "interaction")
        private val TALK = listOf("music_offtopic", "intro", "outro")
        val CATEGORIES = ADS + TALK
    }
}
