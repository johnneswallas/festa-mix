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

    /** Roda em qualquer Windows: confere o que o instalador receberia, sem instalar. */
    @Test fun comandoPreservaCaminhosComEspaco() {
        val cmd = updateCommand(1, "C:\\Users\\Maria d'Ávila Sá\\nova.msi", "C:\\Meu App\\a.exe")
        val script = String(java.util.Base64.getDecoder().decode(cmd.last()), Charsets.UTF_16LE)
        val args = Regex("-ArgumentList (\\(.*?\\)) -Wait").find(script)!!.groupValues[1]
        val show = java.util.Base64.getEncoder().encodeToString("[Console]::OutputEncoding=[Text.Encoding]::UTF8; [Console]::Write($args)".toByteArray(Charsets.UTF_16LE))
        val out = ProcessBuilder(cmd.dropLast(1) + show).start().inputStream.readBytes().decodeToString().removePrefix("\uFEFF")
        assertEquals("/i \"C:\\Users\\Maria d'Ávila Sá\\nova.msi\" /passive /norestart", out)
    }

    @Test fun atualizaPorCimaDaVersaoAntiga() {
        val old = System.getenv("FESTA_MSI_ANTIGO"); val new = System.getenv("FESTA_MSI_NOVO")
        assumeTrue(System.getenv("GITHUB_ACTIONS") == "true" && old != null && new != null)
        run("msiexec", "/i", File(old).absolutePath, "/qn", "/norestart")
        assertEquals("1.0.1", version())
        val exe = File(cfg.parentFile.parentFile, "Festa Mix.exe")
        // O mesmo comando que o botão Atualizar usa.
        // Pasta com espaço, acento e apóstrofo, como em nomes de usuário de verdade.
        val msi = File(File(System.getenv("TEMP"), "Usuário d'Água Teste").apply { mkdirs() }, "festa-mix nova.msi")
        File(new).copyTo(msi, overwrite = true)
        run(*updateCommand(999_999, msi.absolutePath, exe.path).toTypedArray())
        println("ATUALIZOU para ${version()}")
        assertEquals("1.1.${System.getenv("GITHUB_RUN_NUMBER")}", version())
        Thread.sleep(15_000)
        assertTrue("o app não reabriu", ProcessHandle.allProcesses().anyMatch { it.info().command().orElse("").endsWith("Festa Mix.exe") })
    }
}
