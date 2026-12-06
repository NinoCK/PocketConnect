/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.pocketcards

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.kde.kdeconnect.KdeConnect
import org.kde.kdeconnect.plugins.findremotedevice.FindRemoteDevicePlugin
import org.kde.kdeconnect.plugins.mpris.MprisPlugin

/**
 * Runs the Pocket cards' actions that don't need the app on screen (ring the computer, play or pause its media).
 * Not exported: the launcher reaches it only through the PendingIntents the provider hands out.
 */
class PocketCardsActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val device = KdeConnect.getInstance().getDevice(intent.getStringExtra(EXTRA_DEVICE_ID)) ?: return
        if (!device.isPaired || !device.isReachable) return
        when (intent.action) {
            ACTION_RING -> device.getPlugin<FindRemoteDevicePlugin>()?.ring()
            ACTION_PLAY_PAUSE -> device.getPlugin<MprisPlugin>()?.let { mpris ->
                (mpris.playingPlayer ?: mpris.playerList.firstNotNullOfOrNull(mpris::getPlayerStatus))?.sendPlayPause()
            }
        }
    }

    companion object {
        const val ACTION_RING = "org.kde.kdeconnect.pocketcards.RING"
        const val ACTION_PLAY_PAUSE = "org.kde.kdeconnect.pocketcards.PLAY_PAUSE"
        const val EXTRA_DEVICE_ID = "deviceId"
    }
}
