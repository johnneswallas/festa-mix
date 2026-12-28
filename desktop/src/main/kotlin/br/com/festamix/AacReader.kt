package br.com.festamix

import net.sourceforge.jaad.aac.Decoder

/** Decodifica os pedaços de áudio do HLS (AAC em quadros ADTS, às vezes com etiqueta ID3 no começo). */
class AacReader {
    var rate = 44_100
        private set
    /** Último quadro, estéreo intercalado, de -1 a 1. */
    var pcm = FloatArray(0)
        private set
    /** Amostras por canal no último quadro. */
    var frames = 0
        private set

    private var decoder: Decoder? = null
    private var data = ByteArray(0)
    private var at = 0

    fun open(part: ByteArray) { data = part; at = skipId3(part) }

    fun reset() { decoder = null }

    /** Decodifica o próximo quadro; false quando o pedaço acabou. */
    fun next(): Boolean {
        while (at + 7 <= data.size) {
            val b = { i: Int -> data[at + i].toInt() and 0xFF }
            if (b(0) != 0xFF || (b(1) and 0xF6) != 0xF0) { at++; continue }
            val length = ((b(3) and 3) shl 11) or (b(4) shl 3) or (b(5) shr 5)
            val header = if (b(1) and 1 == 1) 7 else 9
            if (length <= header || at + length > data.size) { at++; continue }
            val dec = decoder ?: run {
                val type = (b(2) shr 6) + 1
                val freq = (b(2) shr 2) and 15
                val channels = ((b(2) and 1) shl 2) or (b(3) shr 6)
                Decoder.create(byteArrayOf(((type shl 3) or (freq shr 1)).toByte(), (((freq and 1) shl 7) or (channels shl 3)).toByte())).also { decoder = it }
            }
            val frame = data.copyOfRange(at + header, at + length)
            at += length
            frames = 0
            dec.decodeFrame(frame) { channels, count, sampleRate ->
                rate = sampleRate
                frames = count
                if (pcm.size < count * 2) pcm = FloatArray(count * 2)
                val left = channels[0]
                val right = channels[if (channels.size > 1) 1 else 0]
                for (i in 0 until count) { pcm[i * 2] = left[i] / 32768f; pcm[i * 2 + 1] = right[i] / 32768f }
            }
            if (frames > 0) return true
        }
        return false
    }

    private fun skipId3(d: ByteArray): Int {
        if (d.size < 10 || d[0] != 'I'.code.toByte() || d[1] != 'D'.code.toByte() || d[2] != '3'.code.toByte()) return 0
        return 10 + ((d[6].toInt() and 127) shl 21 or ((d[7].toInt() and 127) shl 14) or ((d[8].toInt() and 127) shl 7) or (d[9].toInt() and 127))
    }
}
