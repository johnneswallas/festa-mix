package br.com.festamix

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/** Ajuste do som: ganho em dB de cada faixa, volume geral (1 = 100%, 5 = 500%) e se nivela as músicas ([level]). */
data class Sound(val bands: List<Float> = FLAT, val volume: Float = 1f, val level: Boolean = true) {
    /**
     * Para o celular: acima de 100%, devolve também o que o nivelamento tirou (uns 6 dB nas músicas de hoje),
     * para o aumento valer sobre o volume original e não só sobre o nivelado.
     */
    fun boosted(): Sound = if (level && volume > 1f) copy(volume = volume * minOf(volume, 2f)) else this

    companion object {
        val FREQS = listOf(31, 62, 125, 250, 500, 1_000, 2_000, 4_000, 8_000, 16_000)
        const val MAX_DB = 12f
        const val MAX_VOLUME = 5f
        val FLAT = List(FREQS.size) { 0f }
        const val NORMAL = "Normal"

        private fun eq(vararg db: Int) = db.map { it.toFloat() }

        val PRESETS: Map<String, List<Float>> = linkedMapOf(
            NORMAL to FLAT,
            "Voz" to eq(-4, -3, -2, 0, 2, 4, 5, 4, 1, 0),
            "Grave" to eq(5, 6, 5, 2, 0, 0, 0, 0, 0, 0),
            "Super grave" to eq(9, 10, 8, 4, 0, -1, 0, 0, 1, 1),
            "Festa" to eq(6, 5, 3, 0, -1, 0, 2, 3, 4, 4),
            "Pop" to eq(-1, 1, 3, 3, 1, 0, 1, 2, 3, 2),
            "Rock" to eq(5, 4, 2, -1, -2, 0, 2, 4, 5, 5),
            "Eletrônica" to eq(6, 5, 1, 0, -2, 1, 0, 2, 5, 6),
            "Sertanejo/Forró" to eq(3, 4, 3, 0, 1, 2, 3, 3, 3, 2),
        )
    }
}

/** Equalizador, volume geral e limitador. Uma instância por saída; use em uma só thread. */
class SoundChain(private val rate: Int, private val channels: Int) {
    private class Band(val f: DoubleArray, channels: Int) { val z = DoubleArray(channels * 2) }

    private var current: Sound? = null
    private var bands = emptyList<Band>()
    private var volume = -1f

    // Limitador com 5 ms de antecipação: abaixa o volume antes do pico, em vez de cortá-lo.
    private val look = rate / 200
    private val delay = FloatArray(look * channels)
    private var at = 0
    private var level = 1f
    private var target = 1f
    private var hold = 0
    private val attack = 1f - exp(-5f / look)
    private val release = 1f - exp(-1f / (0.2f * rate))

    fun process(pcm: FloatArray, frames: Int, sound: Sound) {
        if (sound !== current) {
            if (current?.bands != sound.bands) tune(sound.bands)
            current = sound
        }
        if (volume < 0) volume = sound.volume
        val step = (sound.volume - volume) / frames.coerceAtLeast(1)
        for (i in 0 until frames) {
            volume += step
            var peak = 0f
            for (c in 0 until channels) {
                var x = pcm[i * channels + c].toDouble()
                for (b in bands) {
                    val f = b.f
                    val y = f[0] * x + b.z[c * 2]
                    b.z[c * 2] = f[1] * x - f[3] * y + b.z[c * 2 + 1]
                    b.z[c * 2 + 1] = f[2] * x - f[4] * y
                    x = y
                }
                val v = x.toFloat() * volume
                pcm[i * channels + c] = v
                peak = maxOf(peak, abs(v))
            }
            // Acima de 100% deixa os picos passarem do teto e os arredonda: distorce um pouco, mas soa bem mais alto.
            val drive = 1f + ((volume - 1f) * 0.5f).coerceIn(0f, 2f)
            val need = if (peak > CEILING * drive) CEILING * drive / peak else 1f
            if (need <= target) { target = need; hold = look } else if (hold > 0) hold-- else target += (need - target) * release
            level += (target - level) * if (target < level) attack else 1f
            for (c in 0 until channels) {
                val out = delay[at * channels + c] * level
                delay[at * channels + c] = pcm[i * channels + c]
                pcm[i * channels + c] = if (drive > 1f) round(out) else out.coerceIn(-1f, 1f)
            }
            if (++at == look) at = 0
        }
        volume = sound.volume
    }

    /** Igual até 0,6; dali em diante a curva se aproxima de 1 sem quina. */
    private fun round(x: Float): Float {
        val a = abs(x)
        if (a <= KNEE) return x
        val y = KNEE + (1f - KNEE) * tanh((a - KNEE) / (1f - KNEE))
        return if (x < 0) -y else y
    }

    private fun tune(db: List<Float>) {
        val old = bands
        bands = Sound.FREQS.indices.filter { db[it] != 0f && Sound.FREQS[it] < rate * 0.45 }.map { Band(peaking(Sound.FREQS[it], db[it]), channels) }
        // Arrastar um controle não zera o filtro, o que daria um estalo.
        if (old.size == bands.size) bands.forEachIndexed { i, b -> old[i].z.copyInto(b.z) }
    }

    private fun peaking(freq: Int, db: Float): DoubleArray {
        val a = 10.0.pow(db / 40.0)
        val w = 2 * PI * freq / rate
        val alpha = sin(w) / (2 * 1.41)
        val a0 = 1 + alpha / a
        return doubleArrayOf((1 + alpha * a) / a0, -2 * cos(w) / a0, (1 - alpha * a) / a0, -2 * cos(w) / a0, (1 - alpha / a) / a0)
    }

    private companion object { const val CEILING = 0.97f; const val KNEE = 0.6f }
}
