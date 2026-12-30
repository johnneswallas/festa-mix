package br.com.festamix

import com.sun.jna.NativeLibrary
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.net.Inet4Address
import java.net.NetworkInterface

/** A rede em uso no PC. O Windows só diz que é limitada se a pessoa marcou assim ou se for um modem de celular. */
class PcNetwork {
    private var last: String? = null
    private var metered = false
    private var checked = 0L

    @Synchronized fun now(): Net {
        val all = NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback }.toList()
        // Só IPv4 entra no nome: os endereços IPv6 temporários mudam sozinhos na mesma rede.
        val id = all.flatMap { n -> n.inetAddresses.asSequence().filter { it is Inet4Address && !it.isLinkLocalAddress }.map { "${n.name} ${it.hostAddress}" } }.sorted().joinToString()
            .ifEmpty { if (all.any { n -> n.inetAddresses.asSequence().any { !it.isLinkLocalAddress } }) "ipv6" else null }
        val at = System.nanoTime() / 1_000_000
        if (id != last || at - checked > 15_000) { last = id; checked = at; metered = id != null && runCatching { limited() }.getOrDefault(false) }
        return Net(id, metered)
    }

    /** INetworkCostManager do Windows. */
    internal fun limited(): Boolean {
        val ole = NativeLibrary.getInstance("ole32")
        ole.getFunction("CoInitializeEx").invokeInt(arrayOf(null, 0))
        val out = PointerByReference()
        val result = ole.getFunction("CoCreateInstance").invokeInt(
            arrayOf(guid("DCB00C01-570F-4A9B-8D69-199FDBA5723B"), null, 23, guid("DCB00008-570F-4A9B-8D69-199FDBA5723B"), out),
        )
        check(result == 0) { "NetworkListManager: $result" }
        try {
            val cost = IntByReference()
            check(call(out.value, 3, cost, null) == 0) // GetCost
            // Plano fixo, cobrança por uso ou roaming.
            return cost.value and (0x2 or 0x4 or 0x40000) != 0
        } finally {
            call(out.value, 2) // Release
        }
    }
}
