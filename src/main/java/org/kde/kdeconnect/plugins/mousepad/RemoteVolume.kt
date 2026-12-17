/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.mousepad

import org.kde.kdeconnect.helpers.calculateNewVolume
import org.kde.kdeconnect.plugins.systemvolume.Sink
import kotlin.math.roundToInt

/**
 * PocketConnect: which of the PC's sound outputs the TV remote's volume and mute act on.
 *
 * KDE Connect marks the PC's default output ("enabled"). GSConnect marks none, so with several outputs
 * (HDMI, the analog jack, a dummy…) the remote can't tell which one you hear: it acts on the one picked
 * on the remote, or else on all of them, each moving by the same step from its own level.
 */
object RemoteVolume {

    /** What to send to one output: its new volume (null: unchanged) and whether to unmute it */
    data class Change(val name: String, val volume: Int?, val unmute: Boolean)

    /** The outputs to act on, by name; empty when the PC sent none */
    fun targets(sinks: Collection<Sink>, picked: String?): List<Sink> {
        sinks.firstOrNull { it.isDefault }?.let { return listOf(it) }
        if (picked != null) sinks.firstOrNull { it.name == picked }?.let { return listOf(it) }
        return sinks.sortedBy { it.name }
    }

    /** Several outputs and none marked as the default: the remote lets you pick one */
    fun canPick(sinks: Collection<Sink>) = sinks.size > 1 && sinks.none { it.isDefault }

    /** Turning up unmutes, like a TV */
    fun changes(targets: List<Sink>, step: Int): List<Change> = targets.map { sink ->
        val volume = calculateNewVolume(sink.volume, sink.maxVolume, step)
        Change(sink.name, volume.takeIf { it != sink.volume }, sink.mute && step > 0)
    }

    /** The loudest output that isn't muted, as a percent */
    fun level(targets: List<Sink>): Int? =
        targets.filterNot { it.mute }.ifEmpty { targets }.maxOfOrNull { percent(it.volume, it.maxVolume) }

    fun isMuted(targets: List<Sink>) = targets.isNotEmpty() && targets.all { it.mute }

    /** GSConnect sends PulseAudio's raw volume (0–65536); KDE Connect and Windows send 0–100, or more when boosting */
    fun percent(value: Int, max: Int): Int = if (max in 1..200) value else (value * 100f / max.coerceAtLeast(1)).roundToInt()
}
