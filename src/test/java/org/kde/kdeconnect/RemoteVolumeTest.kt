/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kde.kdeconnect.plugins.mousepad.RemoteVolume
import org.kde.kdeconnect.plugins.systemvolume.Sink

class RemoteVolumeTest {

    /** GSConnect sends Gvc's raw volume (0–65536) and no "enabled"; KDE Connect sends "enabled" on the default */
    private fun sink(name: String, volume: Int, muted: Boolean = false, max: Int = 65536, enabled: Boolean? = null) =
        Sink(buildJsonObject {
            put("name", name)
            put("description", "$name output")
            put("volume", volume)
            put("muted", muted)
            put("maxVolume", max)
            if (enabled != null) put("enabled", enabled)
        })

    private val hdmi = sink("alsa_output.pci-0000_01_00.1.hdmi-stereo", 52428)
    private val analog = sink("alsa_output.pci-0000_00_1f.3.analog-stereo", 26214)
    private val dummy = sink("auto_null", 65536)

    @Test
    fun gsConnectWithSeveralOutputsActsOnAllOfThem() {
        // Nothing says which one plays, so picking any one of them can miss the one you hear
        val targets = RemoteVolume.targets(listOf(dummy, hdmi, analog), picked = null)
        assertEquals(setOf(dummy.name, hdmi.name, analog.name), targets.map { it.name }.toSet())
    }

    @Test
    fun theDefaultOutputWinsWhenThePcMarksOne() {
        val default = sink("speakers", 40, max = 100, enabled = true)
        val other = sink("headphones", 80, max = 100, enabled = false)
        assertEquals(listOf(default), RemoteVolume.targets(listOf(other, default), picked = "headphones"))
        assertFalse(RemoteVolume.canPick(listOf(other, default)))
    }

    @Test
    fun aPickedOutputIsTheOnlyOne() {
        assertEquals(listOf(hdmi), RemoteVolume.targets(listOf(dummy, hdmi, analog), picked = hdmi.name))
        assertTrue(RemoteVolume.canPick(listOf(dummy, hdmi, analog)))
    }

    @Test
    fun aPickedOutputThatIsGoneMeansAllAgain() {
        assertEquals(2, RemoteVolume.targets(listOf(hdmi, analog), picked = "bluez_output.gone").size)
    }

    @Test
    fun aSingleOutputNeedsNoPicking() {
        assertEquals(listOf(hdmi), RemoteVolume.targets(listOf(hdmi), picked = null))
        assertFalse(RemoteVolume.canPick(listOf(hdmi)))
        assertTrue(RemoteVolume.targets(emptyList(), picked = null).isEmpty())
    }

    @Test
    fun everyOutputStepsFromItsOwnLevel() {
        val changes = RemoteVolume.changes(listOf(hdmi, analog), step = -5)
        assertEquals(listOf(52428 - 3276, 26214 - 3276), changes.map { it.volume })
        assertTrue(changes.none { it.unmute })
    }

    @Test
    fun turningUpUnmutesAndStopsAtTheTop() {
        val muted = sink("hdmi", 65536, muted = true)
        val change = RemoteVolume.changes(listOf(muted), step = 5).single()
        assertNull("already at the top", change.volume)
        assertTrue(change.unmute)
        assertFalse(RemoteVolume.changes(listOf(muted), step = -5).single().unmute)
    }

    @Test
    fun showsTheLoudestUnmutedOutputAsAPercent() {
        assertEquals(80, RemoteVolume.level(listOf(hdmi, analog)))
        assertEquals(40, RemoteVolume.level(listOf(sink("a", 52428, muted = true), analog)))
        // KDE Connect and Windows already send 0–100
        assertEquals(35, RemoteVolume.level(listOf(sink("speakers", 35, max = 100))))
        assertNull(RemoteVolume.level(emptyList()))
    }

    @Test
    fun mutedOnlyWhenEveryOutputIs() {
        assertFalse(RemoteVolume.isMuted(listOf(sink("a", 1, muted = true), sink("b", 1))))
        assertTrue(RemoteVolume.isMuted(listOf(sink("a", 1, muted = true), sink("b", 1, muted = true))))
        assertFalse(RemoteVolume.isMuted(emptyList()))
    }
}
