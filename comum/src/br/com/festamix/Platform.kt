package br.com.festamix

/** O que muda entre o PC e o Android. */
interface Platform {
    fun newOutput(listener: Output.Listener): Output
    fun read(key: String): String?
    fun write(key: String, value: String)
    fun online(): Boolean
    /** Devolve false se o sistema não liberar o áudio agora. */
    fun beforePlay(): Boolean
    fun afterPause()
}

/** Saída de som de um deck. Chamadas e avisos acontecem na thread principal. */
interface Output {
    interface Listener {
        fun onReady()
        fun onError(network: Boolean)
    }

    /** Há áudio pronto na posição atual. */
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
