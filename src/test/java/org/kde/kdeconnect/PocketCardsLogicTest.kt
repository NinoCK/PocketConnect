/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kde.kdeconnect.pocketcards.CardAction
import org.kde.kdeconnect.pocketcards.PocketCardsLogic

class PocketCardsLogicTest {
    @Test
    fun cardIdRoundTrips() {
        assertEquals("device:abc_123", PocketCardsLogic.cardId("abc_123"))
        assertEquals("abc_123", PocketCardsLogic.deviceIdOf("device:abc_123"))
        assertNull(PocketCardsLogic.deviceIdOf("saved"))
        assertNull(PocketCardsLogic.deviceIdOf("device:"))
    }

    @Test
    fun actionsFollowTheFixedOrderAndOnlyEnabledPlugins() {
        val all = setOf("MprisPlugin", "FindRemoteDevicePlugin", "ClipboardPlugin", "MousePadPlugin", "PingPlugin")
        assertEquals(
            listOf(CardAction.Touchpad, CardAction.SendClipboard, CardAction.Ring, CardAction.PlayPause),
            PocketCardsLogic.actionsFor(all),
        )
        assertEquals(
            listOf(CardAction.Touchpad, CardAction.PlayPause),
            PocketCardsLogic.actionsFor(setOf("MprisPlugin", "MousePadPlugin")),
        )
        assertTrue(PocketCardsLogic.actionsFor(emptySet()).isEmpty())
    }

    @Test
    fun onlyTheDefaultHomeAppIsACaller() {
        assertTrue(PocketCardsLogic.isHomeCaller("io.github.ninock.pocketlauncher", "io.github.ninock.pocketlauncher"))
        assertFalse(PocketCardsLogic.isHomeCaller("com.example.other", "io.github.ninock.pocketlauncher"))
        assertFalse(PocketCardsLogic.isHomeCaller(null, "io.github.ninock.pocketlauncher"))
        assertFalse(PocketCardsLogic.isHomeCaller("android", "android"))
        assertFalse(PocketCardsLogic.isHomeCaller("com.example.other", null))
    }

    @Test
    fun requestCodesDifferPerSlotAndDevice() {
        assertNotEquals(PocketCardsLogic.requestCode("a", 0), PocketCardsLogic.requestCode("a", 1))
        assertNotEquals(PocketCardsLogic.requestCode("a", 0), PocketCardsLogic.requestCode("b", 0))
    }
}
