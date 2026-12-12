/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.backends.lan

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.helpers.ThreadHelper
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap

/**
 * PocketConnect: a computer that goes to sleep closes nothing on its way down, so its connection
 * looked alive until Android's two-hour TCP keepalive, and the remote kept showing it as connected.
 *
 * Every LAN connection now has the kernel probe it after [IDLE_S] seconds of silence, and gives up
 * on it once the computer leaves anything unacknowledged for [USER_TIMEOUT_MS]: a sleeping PC shows
 * as offline within about half a minute, and [probeAfterCommand] makes that ~12 s after a command
 * that may have put it to sleep.
 */
object TcpLiveness {
    private const val TAG = "PocketConnect/Liveness"

    // From Linux's <netinet/tcp.h>; android.system.OsConstants doesn't have them on every version
    private const val TCP_KEEPIDLE = 4
    private const val TCP_KEEPINTVL = 5
    private const val TCP_KEEPCNT = 6
    private const val TCP_USER_TIMEOUT = 18

    const val IDLE_S = 15
    private const val INTERVAL_S = 5
    private const val COUNT = 3
    const val USER_TIMEOUT_MS = 10_000

    private const val PROBE_EVERY_MS = 2_000L
    private const val PROBE_FOR_MS = 40_000L

    /** Tunes a plain (not yet TLS) socket; the TLS socket wrapped around it shares its kernel socket */
    fun tune(socket: Socket) {
        try {
            // A dup of the socket's descriptor: options set on it apply to the socket itself
            ParcelFileDescriptor.fromSocket(socket).use { pfd ->
                val fd = pfd.fileDescriptor
                Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_KEEPIDLE, IDLE_S)
                Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_KEEPINTVL, INTERVAL_S)
                Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_KEEPCNT, COUNT)
                Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_USER_TIMEOUT, USER_TIMEOUT_MS)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't tune the connection's keepalive", e)
        }
    }

    private val probing = ConcurrentHashMap<String, Long>()

    /**
     * After a command that may put the computer to sleep (suspend, shut down…): for a while, ask it
     * for something small every two seconds. Once it sleeps those go unacknowledged and the
     * connection drops after [USER_TIMEOUT_MS], instead of waiting for the idle probes.
     */
    fun probeAfterCommand(device: Device) {
        val id = device.deviceId
        // Already probing: just make it last longer
        if (probing.put(id, SystemClock.elapsedRealtime() + PROBE_FOR_MS) != null) return
        ThreadHelper.runOnNewThread {
            try {
                while (device.isReachable && SystemClock.elapsedRealtime() < (probing[id] ?: 0L)) {
                    Thread.sleep(PROBE_EVERY_MS)
                    if (!device.isReachable) break
                    // Harmless on KDE Connect and GSConnect alike: it answers with its media players
                    device.sendPacket(NetworkPacket("kdeconnect.mpris.request").apply { this["requestPlayerList"] = true })
                }
            } catch (_: InterruptedException) {
            } finally {
                probing.remove(id)
            }
        }
    }
}
