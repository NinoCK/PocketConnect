/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.kde.kdeconnect.wakeonlan.WakeOnLanLogic

class WakeOnLanLogicTest {
    private val mac = byteArrayOf(0x1C, 0x69, 0x7A, 0x0A, 0xBC.toByte(), 0xEF.toByte())

    @Test
    fun parsesTheUsualWaysOfWritingAMac() {
        for (text in listOf("1C:69:7A:0A:BC:EF", "1c-69-7a-0a-bc-ef", "1c69.7a0a.bcef", "1C697A0ABCEF", "  1c:69:7a:0a:bc:ef ")) {
            assertArrayEquals(text, mac, WakeOnLanLogic.parseMac(text))
        }
    }

    @Test
    fun rejectsWhatIsNotACardsMac() {
        for (text in listOf("", "1C:69:7A:0A:BC", "1C:69:7A:0A:BC:EF:00", "1C:69:7A:0A:BC:EG", "1:C69:7A:0A:BC:EF",
            "00:00:00:00:00:00", "FF:FF:FF:FF:FF:FF", "192.168.40.237")) {
            assertNull(text, WakeOnLanLogic.parseMac(text))
        }
    }

    @Test
    fun formatsInCapitalsWithColons() {
        assertEquals("1C:69:7A:0A:BC:EF", WakeOnLanLogic.formatMac(mac))
    }

    @Test
    fun magicPacketIsSixFFsThenTheMacSixteenTimes() {
        val packet = WakeOnLanLogic.magicPacket(mac)
        assertEquals(102, packet.size)
        for (i in 0 until 6) assertEquals(0xFF.toByte(), packet[i])
        for (n in 0 until 16) assertArrayEquals(mac, packet.copyOfRange(6 + n * 6, 12 + n * 6))
    }

    @Test
    fun broadcastAddressOfTheSubnet() {
        val ip = byteArrayOf(192.toByte(), 168.toByte(), 40, 35)
        assertArrayEquals(byteArrayOf(192.toByte(), 168.toByte(), 40, 255.toByte()), WakeOnLanLogic.broadcastOf(ip, 24))
        assertArrayEquals(byteArrayOf(192.toByte(), 168.toByte(), 47, 255.toByte()), WakeOnLanLogic.broadcastOf(ip, 21))
        assertArrayEquals(byteArrayOf(10, 255.toByte(), 255.toByte(), 255.toByte()), WakeOnLanLogic.broadcastOf(byteArrayOf(10, 1, 2, 3), 8))
        assertNull(WakeOnLanLogic.broadcastOf(ip, 32))
        assertNull(WakeOnLanLogic.broadcastOf(ByteArray(16), 64))
    }

    @Test
    fun netBiosRequestAsksForTheWildcardNodeStatus() {
        val request = WakeOnLanLogic.netBiosStatusRequest(0xBEEF)
        assertEquals(50, request.size)
        assertEquals(0xBE.toByte(), request[0])
        assertEquals(0xEF.toByte(), request[1])
        assertEquals(1.toByte(), request[5])
        assertEquals(0x20.toByte(), request[12])
        // "*" is 0x2A: 'A'+2, 'A'+10; the padding zeros are "AA"
        assertEquals("CK" + "A".repeat(30), String(request.copyOfRange(13, 45), Charsets.US_ASCII))
        assertEquals(0x21.toByte(), request[47])
        assertEquals(0x01.toByte(), request[49])
    }

    @Test
    fun readsTheMacFromAWindowsAnswer() {
        assertArrayEquals(mac, WakeOnLanLogic.parseNetBiosStatus(answer(0x1234, mac), 0x1234))
    }

    @Test
    fun readsTheMacWhenTheNameIsAPointer() {
        assertArrayEquals(mac, WakeOnLanLogic.parseNetBiosStatus(answer(0x1234, mac, pointerName = true), 0x1234))
    }

    @Test
    fun ignoresOtherAnswersAndSambasZeros() {
        assertNull(WakeOnLanLogic.parseNetBiosStatus(answer(0x1234, mac), 0x4321))
        assertNull(WakeOnLanLogic.parseNetBiosStatus(answer(0x1234, ByteArray(6)), 0x1234))
        assertNull(WakeOnLanLogic.parseNetBiosStatus(answer(0x1234, mac).copyOf(70), 0x1234))
        assertNull(WakeOnLanLogic.parseNetBiosStatus(ByteArray(5), 0x1234))
        // A question, not an answer
        assertNull(WakeOnLanLogic.parseNetBiosStatus(WakeOnLanLogic.netBiosStatusRequest(0x1234), 0x1234))
    }

    /** A node status answer like Windows sends: two names, then the MAC and the statistics */
    private fun answer(id: Int, mac: ByteArray, pointerName: Boolean = false): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf((id shr 8).toByte(), id.toByte(), 0x84.toByte(), 0, 0, 0, 0, 1, 0, 0, 0, 0))
        if (pointerName) {
            out.write(byteArrayOf(0xC0.toByte(), 0x0C))
        } else {
            out.write(0x20)
            out.write(("CK" + "A".repeat(30)).toByteArray(Charsets.US_ASCII))
            out.write(0)
        }
        out.write(byteArrayOf(0, 0x21, 0, 1, 0, 0, 0, 0))
        val names = listOf("HTPC", "WORKGROUP")
        val data = java.io.ByteArrayOutputStream()
        data.write(names.size)
        for (name in names) {
            data.write(name.padEnd(15).toByteArray(Charsets.US_ASCII))
            data.write(0)
            data.write(byteArrayOf(0x04, 0x00))
        }
        data.write(mac)
        data.write(ByteArray(40)) // Statistics
        val bytes = data.toByteArray()
        out.write(byteArrayOf((bytes.size shr 8).toByte(), bytes.size.toByte()))
        out.write(bytes)
        return out.toByteArray()
    }
}
