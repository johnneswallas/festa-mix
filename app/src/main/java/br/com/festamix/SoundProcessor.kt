package br.com.festamix

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/** Equalizador e volume dentro do player do Android. */
@OptIn(UnstableApi::class)
class SoundProcessor(private val sound: () -> Sound) : BaseAudioProcessor() {
    /** Nivelamento de volume da música atual. */
    @Volatile var gain = 1f
    private var chain: SoundChain? = null
    private var channels = 0
    private var pcm = FloatArray(0)
    private var asked: Sound? = null
    private var used = Sound()

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        channels = inputAudioFormat.channelCount
        chain = SoundChain(inputAudioFormat.sampleRate, channels)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val n = inputBuffer.remaining() / 2
        if (n == 0) return
        if (pcm.size < n) pcm = FloatArray(n)
        val now = sound()
        val g = (if (now.level) gain else 1f) / 32768f
        for (i in 0 until n) pcm[i] = inputBuffer.short * g
        if (now !== asked) { asked = now; used = now.boosted() }
        chain?.process(pcm, n / channels, used)
        val out = replaceOutputBuffer(n * 2)
        for (i in 0 until n) out.putShort((pcm[i] * 32767f).toInt().toShort())
        out.flip()
    }
}
