package br.com.festamix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MixPlanTest {
    private val dur = 200_000L

    @Test fun semTrechosTocaInteira() = assertEquals(0L to dur, MixPlan.bounds(emptyList(), dur))

    @Test fun cortaIntroEEncerramento() {
        val m = MixPlan.merge(listOf(Segment(180_000, 200_000), Segment(0, 10_000), Segment(9_000, 15_000)))
        assertEquals(listOf(Segment(0, 15_000), Segment(180_000, 200_000)), m)
        assertEquals(15_000L to 180_000L, MixPlan.bounds(m, dur))
    }

    @Test fun ignoraMarcacaoQueApagaAMusica() =
        assertEquals(0L to dur, MixPlan.bounds(listOf(Segment(0, 195_000)), dur))

    @Test fun pulaPropagandaNoMeio() {
        val m = listOf(Segment(60_000, 90_000))
        assertNull(MixPlan.skipTarget(59_900, m, 0, dur))
        assertEquals(90_000L, MixPlan.skipTarget(60_050, m, 0, dur))
        assertNull(MixPlan.skipTarget(90_000, m, 0, dur))
    }

    @Test fun volumeConstanteNaPassagem() {
        assertEquals(1f, MixPlan.gains(0f).first, 1e-3f)
        assertEquals(0f, MixPlan.gains(0f).second, 1e-3f)
        assertEquals(1f, MixPlan.gains(1f).second, 1e-3f)
        for (i in 0..10) {
            val (a, b) = MixPlan.gains(i / 10f)
            assertEquals(1f, a * a + b * b, 1e-3f)
        }
    }

    @Test fun passagemCabeNaMusica() {
        assertEquals(8_000L, MixPlan.fadeMs(8_000, 0, dur, 60_000))
        assertEquals(5_000L, MixPlan.fadeMs(8_000, 0, 15_000, 60_000))
        assertEquals(2_000L, MixPlan.fadeMs(8_000, 0, dur, 2_000))
        assertEquals(500L, MixPlan.fadeMs(8_000, 0, dur, 10))
    }
}
