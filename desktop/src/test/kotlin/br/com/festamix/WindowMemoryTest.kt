package br.com.festamix

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.awt.Rectangle

class WindowMemoryTest {
    private val screen = listOf(Rectangle(0, 0, 1366, 768))

    @Test fun voltaComoFoiDeixada() {
        val m = WindowMemory(100, 50, 900, 650, false)
        assertEquals(m, WindowMemory.parse(m.text()))
        val s = m.state(screen)
        assertEquals(DpSize(900.dp, 650.dp), s.size); assertEquals(WindowPosition(100.dp, 50.dp), s.position)
        s.placement = WindowPlacement.Maximized
        val big = WindowMemory.of(s, m)!!
        assertEquals("guarda o tamanho de antes", m.copy(maximized = true), big)
        assertEquals(WindowPlacement.Maximized, big.state(screen).placement)
    }

    @Test fun naoAbreForaDaTela() {
        assertFalse(WindowMemory(3000, 50, 900, 650, false).state(screen).position.isSpecified)
        assertEquals(DpSize(1366.dp, 768.dp), WindowMemory(0, 0, 5000, 4000, false).state(screen).size)
        assertNull(WindowMemory.parse("x")); assertNull(WindowMemory.parse(null))
    }
}
