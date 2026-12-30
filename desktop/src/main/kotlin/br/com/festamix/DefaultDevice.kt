package br.com.festamix

import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import java.util.UUID

/** Pergunta ao Windows qual é a saída de som padrão agora. Use sempre na mesma thread. */
class DefaultDevice {
    private val ole = NativeLibrary.getInstance("ole32")
    private val enumerator: Pointer

    init {
        ole.getFunction("CoInitializeEx").invokeInt(arrayOf(null, 0))
        val out = PointerByReference()
        val result = ole.getFunction("CoCreateInstance").invokeInt(
            arrayOf(guid("BCDE0395-E52F-467C-8E3D-C4579291692E"), null, 1, guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), out),
        )
        check(result == 0) { "MMDeviceEnumerator: $result" }
        enumerator = out.value
    }

    /** Identificador da saída atual; null se não há nenhuma. */
    fun id(): String? {
        val device = PointerByReference()
        if (call(enumerator, 4, 0, 0, device) != 0) return null // GetDefaultAudioEndpoint(eRender, eConsole)
        try {
            val text = PointerByReference()
            if (call(device.value, 5, text) != 0) return null // GetId
            return text.value.getWideString(0).also { ole.getFunction("CoTaskMemFree").invokeVoid(arrayOf(text.value)) }
        } finally {
            call(device.value, 2) // Release
        }
    }
}

/** Chama o método de número [method] de um objeto COM. */
internal fun call(self: Pointer, method: Int, vararg args: Any?): Int {
    val address = self.getPointer(0).getPointer(method * com.sun.jna.Native.POINTER_SIZE.toLong())
    return Function.getFunction(address).invokeInt(arrayOf<Any?>(self, *args))
}

internal fun guid(s: String): com.sun.jna.Memory {
    val u = UUID.fromString(s)
    return com.sun.jna.Memory(16).apply {
        setInt(0, (u.mostSignificantBits ushr 32).toInt())
        setShort(4, (u.mostSignificantBits ushr 16).toShort())
        setShort(6, u.mostSignificantBits.toShort())
        for (i in 0 until 8) setByte(8L + i, (u.leastSignificantBits ushr (56 - i * 8)).toByte())
    }
}
