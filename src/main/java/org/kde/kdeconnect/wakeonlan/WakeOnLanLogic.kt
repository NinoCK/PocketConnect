/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.wakeonlan

/**
 * PocketConnect: the parts of Wake-on-LAN that don't touch the network: MAC addresses, the magic
 * packet, broadcast addresses, and the NetBIOS status query that asks a Windows PC for its MAC.
 */
object WakeOnLanLogic {
    const val MAC_LENGTH = 6
    private val SEPARATORS = Regex("[\\s:.\\-]")
    private val HEX12 = Regex("[0-9a-fA-F]{12}")

    /**
     * Reads a MAC address typed as AA:BB:CC:DD:EE:FF, AA-BB-CC-DD-EE-FF (Windows' getmac),
     * aabb.ccdd.eeff or aabbccddeeff. Null for anything else, and for the all-zero and broadcast
     * addresses, which can't be a network card.
     */
    fun parseMac(text: String): ByteArray? {
        val trimmed = text.trim()
        // Separators must split the address into whole bytes (or Cisco's groups of four)
        val groups = trimmed.split(SEPARATORS).filter { it.isNotEmpty() }
        if (groups.size > 1 && groups.any { it.length != 2 && it.length != 4 }) return null
        val hex = trimmed.replace(SEPARATORS, "")
        if (!HEX12.matches(hex)) return null
        val bytes = ByteArray(MAC_LENGTH) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
        return bytes.takeIf { isUsable(it) }
    }

    fun isUsable(mac: ByteArray): Boolean =
        mac.size == MAC_LENGTH && !mac.all { it == 0.toByte() } && !mac.all { it == 0xFF.toByte() }

    fun formatMac(mac: ByteArray): String = mac.joinToString(":") { "%02X".format(it.toInt() and 0xFF) }

    /** The magic packet: six 0xFF bytes, then the MAC sixteen times */
    fun magicPacket(mac: ByteArray): ByteArray {
        require(mac.size == MAC_LENGTH) { "A MAC address has six bytes" }
        val packet = ByteArray(6 + 16 * MAC_LENGTH) { 0xFF.toByte() }
        for (i in 0 until 16) mac.copyInto(packet, 6 + i * MAC_LENGTH)
        return packet
    }

    /** The directed broadcast address of an IPv4 subnet, like 192.168.40.255 for 192.168.40.35/24 */
    fun broadcastOf(address: ByteArray, prefixLength: Int): ByteArray? {
        if (address.size != 4 || prefixLength !in 1..30) return null
        val ip = address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
        val hostMask = (1L shl (32 - prefixLength)) - 1
        val broadcast = ip or hostMask
        return ByteArray(4) { i -> (broadcast shr (24 - i * 8) and 0xFF).toByte() }
    }

    /**
     * A NetBIOS node status request for the wildcard name "*". A Windows PC (or Samba) answers it on
     * UDP 137 with its names and the MAC of the network card the question arrived on.
     */
    fun netBiosStatusRequest(transactionId: Int): ByteArray {
        val packet = ByteArray(50)
        packet[0] = (transactionId shr 8).toByte()
        packet[1] = transactionId.toByte()
        // Flags 0, one question, no answers or other records
        packet[5] = 1
        // The name: 32 bytes, each half of each byte of "*" padded with zeros to 16 bytes, plus 'A'
        packet[12] = 0x20
        val name = ByteArray(16).also { it[0] = '*'.code.toByte() }
        for (i in 0 until 16) {
            val b = name[i].toInt() and 0xFF
            packet[13 + i * 2] = ('A'.code + (b shr 4)).toByte()
            packet[14 + i * 2] = ('A'.code + (b and 0x0F)).toByte()
        }
        packet[45] = 0 // End of the name
        packet[47] = 0x21 // NBSTAT
        packet[49] = 0x01 // IN
        return packet
    }

    /**
     * The MAC address in a NetBIOS node status answer, or null when the answer isn't one, or holds
     * no usable MAC (Samba answers with zeros).
     */
    fun parseNetBiosStatus(response: ByteArray, transactionId: Int): ByteArray? {
        fun u8(i: Int) = response[i].toInt() and 0xFF
        fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
        try {
            if (response.size < 12 + 1) return null
            if (u16(0) != (transactionId and 0xFFFF)) return null
            if (u8(2) and 0x80 == 0) return null // Not a response
            if (u16(6) < 1) return null // No answer
            var i = 12
            // The answer's name, written out or as a pointer
            if (u8(i) and 0xC0 == 0xC0) {
                i += 2
            } else {
                while (u8(i) != 0) i += u8(i) + 1
                i += 1
            }
            if (u16(i) != 0x21) return null
            i += 2 + 2 + 4 // Type, class, TTL
            val dataLength = u16(i)
            i += 2
            val dataEnd = i + dataLength
            if (dataEnd > response.size) return null
            val names = u8(i)
            val macStart = i + 1 + names * 18
            if (macStart + MAC_LENGTH > dataEnd) return null
            return response.copyOfRange(macStart, macStart + MAC_LENGTH).takeIf { isUsable(it) }
        } catch (_: IndexOutOfBoundsException) {
            return null
        }
    }
}
