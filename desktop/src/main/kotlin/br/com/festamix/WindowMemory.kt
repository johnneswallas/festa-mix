package br.com.festamix

import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import java.awt.GraphicsEnvironment
import java.awt.Rectangle

/** Tamanho, posição e se a janela estava maximizada. */
data class WindowMemory(val x: Int, val y: Int, val width: Int, val height: Int, val maximized: Boolean) {
    fun text() = "$x,$y,$width,$height,$maximized"

    fun state(screens: List<Rectangle> = screens()): WindowState {
        // Se o monitor onde ela estava não existe mais, abre no centro em vez de fora da tela.
        val title = Rectangle(x, y, width, 40)
        val visible = screens.any { val r = it.intersection(title); r.width >= 120 && r.height >= 20 }
        val largest = screens.maxByOrNull { it.width.toLong() * it.height }
        return WindowState(
            placement = if (maximized) WindowPlacement.Maximized else WindowPlacement.Floating,
            position = if (visible) WindowPosition(x.dp, y.dp) else WindowPosition(Alignment.Center),
            size = DpSize(width.coerceIn(MIN_WIDTH, maxOf(MIN_WIDTH, largest?.width ?: width)).dp, height.coerceIn(MIN_HEIGHT, maxOf(MIN_HEIGHT, largest?.height ?: height)).dp),
        )
    }

    companion object {
        const val MIN_WIDTH = 420
        const val MIN_HEIGHT = 600

        fun parse(s: String?): WindowMemory? {
            val p = s?.split(',')?.takeIf { it.size == 5 } ?: return null
            val n = p.take(4).map { it.toIntOrNull() ?: return null }
            return WindowMemory(n[0], n[1], n[2], n[3], p[4] == "true")
        }

        /** Maximizada, guarda o tamanho de antes, para o botão de restaurar voltar ao que era. */
        fun of(s: WindowState, before: WindowMemory?): WindowMemory? {
            val floating = s.placement == WindowPlacement.Floating
            if (!floating || !s.position.isSpecified) return before?.copy(maximized = !floating)
            return WindowMemory(s.position.x.value.toInt(), s.position.y.value.toInt(), s.size.width.value.toInt(), s.size.height.value.toInt(), false)
        }

        private fun screens() = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { it.defaultConfiguration.bounds }
    }
}
