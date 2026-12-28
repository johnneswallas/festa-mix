package br.com.festamix

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Trecho a pular, em milissegundos. */
data class Segment(val start: Long, val end: Long, val category: String = "")

/** Cortes para mostrar na barra da música. [start] e [end] são nulos quando não há corte naquela ponta. */
data class Marks(val start: Mark? = null, val end: Mark? = null, val skips: List<Segment> = emptyList())

/** [community]: veio do SponsorBlock; senão, dos ajustes da pessoa. */
data class Mark(val ms: Long, val community: Boolean)

/** Contas da mixagem, sem dependência do Android (testadas em MixPlanTest). */
object MixPlan {
    private const val EDGE_MS = 3_000L
    private const val MIN_MUSIC_MS = 30_000L

    fun merge(segments: List<Segment>): List<Segment> {
        val out = mutableListOf<Segment>()
        for (s in segments.filter { it.end > it.start }.sortedBy { it.start }) {
            val last = out.lastOrNull()
            if (last != null && s.start <= last.end + 500) out[out.size - 1] = Segment(last.start, maxOf(last.end, s.end))
            else out += s
        }
        return out
    }

    /**
     * Onde a música começa e termina: vale o maior corte entre a marcação do SponsorBlock
     * e o escolhido nos ajustes ([startCut] e [endCut]).
     */
    fun bounds(merged: List<Segment>, duration: Long, startCut: Long = 0, endCut: Long = 0): Pair<Long, Long> {
        val s = merged.firstOrNull()?.takeIf { it.start <= EDGE_MS }?.end ?: 0L
        val e = merged.lastOrNull()?.takeIf { it.end >= duration - EDGE_MS }?.start ?: duration
        // Do corte mais desejado ao menor: música curta ou marcação errada não pode sumir.
        return listOf(maxOf(s, startCut) to minOf(e, duration - endCut), startCut to duration - endCut, s to e)
            .firstOrNull { it.second - it.first >= MIN_MUSIC_MS } ?: (0L to duration)
    }

    fun marks(merged: List<Segment>, duration: Long, start: Long, end: Long, startCut: Long, endCut: Long) = Marks(
        if (start > 0) Mark(start, start != startCut) else null,
        if (end < duration) Mark(end, end != duration - endCut) else null,
        merged.filter { it.start >= start && it.end < end },
    )

    /** Se [pos] está em um trecho a pular no meio da música, devolve para onde ir. */
    fun skipTarget(pos: Long, merged: List<Segment>, start: Long, end: Long): Long? =
        merged.firstOrNull { it.start >= start && it.end < end && pos >= it.start && pos < it.end - 300 }?.end

    /** Volumes de A e B para a posição do crossfader (0 = só A, 1 = só B), com potência constante. */
    fun gains(fader: Float): Pair<Float, Float> {
        val x = fader.coerceIn(0f, 1f) * (PI / 2)
        return cos(x).toFloat().coerceIn(0f, 1f) to sin(x).toFloat().coerceIn(0f, 1f)
    }

    /** Duração da passagem: nunca maior que 1/3 da música nem que o tempo que resta. */
    fun fadeMs(wanted: Long, start: Long, end: Long, remaining: Long): Long =
        minOf(wanted, (end - start) / 3, remaining).coerceAtLeast(500L)
}
