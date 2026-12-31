package br.com.festamix

import java.io.File

/** [id] muda quando a rede muda e é nulo sem internet; [metered] é dados móveis ou rede marcada como limitada; [blocked]: o aparelho tem internet, mas o sistema a cortou deste app; [kind]: nome para o Log. */
data class Net(val id: String?, val metered: Boolean, val blocked: Boolean = false, val kind: String = "")

/** O que muda entre o PC e o Android. */
interface Platform {
    /** Versão instalada, como "1.1.7"; nula quando roda direto do código. */
    val version: String?
    /** Final do nome do instalador deste sistema: ".msi" ou ".apk". */
    val installer: String
    fun newOutput(listener: Output.Listener): Output
    fun setSound(sound: Sound)
    fun read(key: String): String?
    fun write(key: String, value: String)
    /** A rede em uso agora. Pode demorar: chame fora da thread principal. */
    fun network(): Net
    /** Android: mantém o app acordado enquanto baixa, com a tela apagada. */
    fun downloading(on: Boolean)
    /** Devolve false se o sistema não liberar o áudio agora. */
    fun beforePlay(): Boolean
    fun afterPause()
    fun downloads(): File
    /** Pasta das playlists salvas e das músicas offline. */
    fun data(): File
    /** Este sistema pausa um app quando outro usa o som (Android). */
    val othersPause: Boolean
    /** Abre o instalador já conferido. No PC, o app fecha e reabre sozinho. */
    fun install(file: File)
}

/** Saída de som de um deck. Chamadas e avisos acontecem na thread principal. */
interface Output {
    interface Listener {
        /** A duração já é conhecida; o áudio pode ainda estar sendo preparado (veja [canPlay]). */
        fun onReady()
        fun onError(network: Boolean, reason: String = "")
    }

    /** Há áudio suficiente pronto para tocar sem travar. */
    val canPlay: Boolean
    val ended: Boolean
    val position: Long
    val duration: Long
    fun load(source: Source, from: Long)
    fun setPlaying(on: Boolean)
    fun setVolume(v: Float)
    fun seek(ms: Long)
    fun stop()
}
