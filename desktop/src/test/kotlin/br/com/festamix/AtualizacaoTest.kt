package br.com.festamix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** Instala uma versão antiga e atualiza para a nova. Só roda no GitHub: mexe nos programas instalados. */
class AtualizacaoTest {
    private val cfg = File(System.getenv("LOCALAPPDATA") ?: ".", "Festa Mix/app/Festa Mix.cfg")
    private fun version() = cfg.readLines().first { "jpackage.app-version=" in it }.substringAfterLast('=').trim()

    private fun run(vararg cmd: String) {
        val p = ProcessBuilder(*cmd).inheritIO().start()
        assertTrue("demorou demais", p.waitFor(4, TimeUnit.MINUTES))
    }

    @Test fun atualizaPorCimaDaVersaoAntiga() {
        val old = System.getenv("FESTA_MSI_ANTIGO"); val new = System.getenv("FESTA_MSI_NOVO")
        assumeTrue(System.getenv("GITHUB_ACTIONS") == "true" && old != null && new != null)
        run("msiexec", "/i", File(old).absolutePath, "/qn", "/norestart")
        assertEquals("1.0.1", version())
        val exe = File(cfg.parentFile.parentFile, "Festa Mix.exe")
        // O mesmo comando que o botão Atualizar usa.
        run("powershell", "-NoProfile", "-Command", updateScript(999_999, File(new).absolutePath, exe.path))
        println("ATUALIZOU para ${version()}")
        assertEquals("1.1.${System.getenv("GITHUB_RUN_NUMBER")}", version())
        Thread.sleep(15_000)
        assertTrue("o app não reabriu", ProcessHandle.allProcesses().anyMatch { it.info().command().orElse("").endsWith("Festa Mix.exe") })
    }
}
