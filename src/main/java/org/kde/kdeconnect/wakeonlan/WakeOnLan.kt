/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.wakeonlan

import android.Manifest
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.annotation.WorkerThread
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.backends.BaseLink
import org.kde.kdeconnect.backends.lan.LanLink
import org.kde.kdeconnect.helpers.ThreadHelper
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * PocketConnect: what the app remembers about each paired computer to wake it: its MAC address
 * (found by asking the PC over NetBIOS, or typed in), its last address and when it was last seen.
 */
class WakeOnLanStore(context: Context) {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun mac(deviceId: String): ByteArray? = prefs.getString(KEY_MAC + deviceId, null)?.let(WakeOnLanLogic::parseMac)

    /** True when the MAC was found on the network, so it may be found again; typed ones are kept */
    fun isMacFound(deviceId: String): Boolean = prefs.getBoolean(KEY_MAC_FOUND + deviceId, false)

    fun setMac(deviceId: String, mac: ByteArray?, found: Boolean = false) = prefs.edit {
        if (mac == null) {
            remove(KEY_MAC + deviceId)
            remove(KEY_MAC_FOUND + deviceId)
        } else {
            putString(KEY_MAC + deviceId, WakeOnLanLogic.formatMac(mac))
            putBoolean(KEY_MAC_FOUND + deviceId, found)
        }
    }

    fun lastAddress(deviceId: String): String? = prefs.getString(KEY_ADDRESS + deviceId, null)

    /** When the computer was last connected, 0 if never since the app remembers it */
    fun lastSeen(deviceId: String): Long = prefs.getLong(KEY_SEEN + deviceId, 0)

    fun connected(deviceId: String, address: String?) = prefs.edit {
        if (address != null) putString(KEY_ADDRESS + deviceId, address)
        putLong(KEY_SEEN + deviceId, System.currentTimeMillis())
    }

    fun disconnected(deviceId: String) = prefs.edit { putLong(KEY_SEEN + deviceId, System.currentTimeMillis()) }

    fun forget(deviceId: String) = prefs.edit {
        listOf(KEY_MAC, KEY_MAC_FOUND, KEY_ADDRESS, KEY_SEEN).forEach { remove(it + deviceId) }
    }

    private companion object {
        const val PREFS = "pocket_wake_on_lan"
        const val KEY_MAC = "mac_"
        const val KEY_MAC_FOUND = "mac_found_"
        const val KEY_ADDRESS = "address_"
        const val KEY_SEEN = "seen_"
    }
}

object WakeOnLan {
    private const val TAG = "PocketConnect/WoL"
    private val PORTS = intArrayOf(9, 7)
    private const val NETBIOS_PORT = 137

    /** How long after a wake-up the remote waits for the computer before saying it didn't answer */
    const val WAKE_TIMEOUT_MS = 120_000L
    private const val FORGET_AFTER_TIMEOUT_MS = 10 * 60_000L

    enum class Result { SENT, NO_LOCAL_NETWORK, NO_PERMISSION, FAILED }

    // When each computer was asked to wake up (elapsed realtime), while the remote waits for it
    private val wakingSince = ConcurrentHashMap<String, Long>()
    private val finding = ConcurrentHashMap.newKeySet<String>()

    /** Milliseconds since this computer was asked to wake up, or null when it isn't waking */
    fun wakingFor(deviceId: String): Long? {
        val since = wakingSince[deviceId] ?: return null
        val elapsed = SystemClock.elapsedRealtime() - since
        // "Didn't answer" shows for a while after the timeout, then it's just offline again
        if (elapsed > WAKE_TIMEOUT_MS + FORGET_AFTER_TIMEOUT_MS) {
            wakingSince.remove(deviceId, since)
            return null
        }
        return elapsed
    }

    fun stopWaiting(deviceId: String) {
        wakingSince.remove(deviceId)
    }

    /** Sends the magic packet on a background thread; [done] gets the result there too */
    fun wake(context: Context, deviceId: String, mac: ByteArray, done: (Result) -> Unit) {
        val app = context.applicationContext
        val lastAddress = WakeOnLanStore(app).lastAddress(deviceId)
        ThreadHelper.runOnNewThread {
            val result = send(app, mac, lastAddress)
            if (result == Result.SENT) wakingSince[deviceId] = SystemClock.elapsedRealtime()
            done(result)
        }
    }

    /**
     * Broadcasts the magic packet on Wi-Fi or Ethernet, three times on ports 9 and 7: to everyone,
     * to the subnet's broadcast address, and to the computer's last address.
     */
    @WorkerThread
    fun send(context: Context, mac: ByteArray, lastAddress: String?): Result {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED) {
            return Result.NO_PERMISSION
        }
        val network = localNetwork(context)
        val broadcasts = broadcastAddresses()
        // On mobile data alone there's no LAN to wake anything on
        if (network == null && broadcasts.isEmpty()) return Result.NO_LOCAL_NETWORK
        val targets = LinkedHashSet<InetAddress>()
        targets += InetAddress.getByName("255.255.255.255")
        targets += broadcasts
        lastAddress?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }?.let { targets += it }

        val packet = WakeOnLanLogic.magicPacket(mac)
        var sent = 0
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                network?.let { runCatching { it.bindSocket(socket) }.onFailure { e -> Log.w(TAG, "Couldn't bind to the network", e) } }
                repeat(3) { round ->
                    for (target in targets) for (port in PORTS) {
                        try {
                            socket.send(DatagramPacket(packet, packet.size, target, port))
                            sent++
                        } catch (e: IOException) {
                            if (round == 0) Log.w(TAG, "Couldn't send to $target:$port", e)
                        }
                    }
                    if (round < 2) Thread.sleep(100)
                }
            }
        } catch (e: IOException) {
            Log.e(TAG, "Couldn't open a socket", e)
            return Result.FAILED
        }
        Log.i(TAG, "Magic packet for ${WakeOnLanLogic.formatMac(mac)} sent $sent times to $targets")
        return if (sent > 0) Result.SENT else Result.FAILED
    }

    /** The Wi-Fi or Ethernet network, where the computers are */
    @Suppress("DEPRECATION")
    private fun localNetwork(context: Context): Network? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val networks = cm.allNetworks.filter { network ->
            val caps = cm.getNetworkCapabilities(network) ?: return@filter false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }
        return networks.firstOrNull { it == cm.activeNetwork } ?: networks.firstOrNull()
    }

    /**
     * The broadcast address of every IPv4 interface that's up, Wi-Fi's among them.
     * Not through LinkProperties: android-smsmms bundles its own copy of it (and of RouteInfo), and
     * once the app calls into it R8 keeps those copies and merges app classes into them, which the
     * platform's own classes then shadow at runtime (IllegalAccessError on the next state save).
     */
    private fun broadcastAddresses(): List<InetAddress> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
            .flatMap { it.interfaceAddresses }
            .filter { it.address is Inet4Address }
            .mapNotNull { address ->
                address.broadcast
                    ?: WakeOnLanLogic.broadcastOf(address.address.address, address.networkPrefixLength.toInt())?.let(InetAddress::getByAddress)
            }
    }.getOrDefault(emptyList())

    // ---- Learning a computer's address while it's connected ----

    /** Called when a computer connects: remembers its address, and finds its MAC if needed */
    fun onConnected(context: Context, device: Device, link: BaseLink) {
        // It's up, whether or not the remote was there to see it
        stopWaiting(device.deviceId)
        if (!device.isPaired) return
        val address = (link as? LanLink)?.remoteAddress
        val store = WakeOnLanStore(context)
        store.connected(device.deviceId, (address as? Inet4Address)?.hostAddress)
        findMac(context, device.deviceId, address)
    }

    fun onDisconnected(context: Context, device: Device) {
        if (device.isPaired && !device.isReachable) WakeOnLanStore(context).disconnected(device.deviceId)
    }

    /** Asks the computer for its MAC over NetBIOS, unless one was typed in. Windows answers, Samba may. */
    fun findMac(context: Context, deviceId: String, address: InetAddress?, done: ((ByteArray?) -> Unit)? = null) {
        val store = WakeOnLanStore(context)
        if (address !is Inet4Address || (store.mac(deviceId) != null && !store.isMacFound(deviceId))) {
            done?.invoke(null)
            return
        }
        if (!finding.add(deviceId)) {
            done?.invoke(null)
            return
        }
        ThreadHelper.runOnNewThread {
            try {
                val mac = queryNetBiosMac(address)
                // Typed in meanwhile? Then that one stays
                if (mac != null && (store.mac(deviceId) == null || store.isMacFound(deviceId))) {
                    store.setMac(deviceId, mac, found = true)
                    Log.i(TAG, "Found the MAC of $deviceId: ${WakeOnLanLogic.formatMac(mac)}")
                }
                done?.invoke(mac)
            } finally {
                finding.remove(deviceId)
            }
        }
    }

    @WorkerThread
    fun queryNetBiosMac(address: InetAddress, attempts: Int = 2, timeoutMs: Int = 1200): ByteArray? {
        try {
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                repeat(attempts) {
                    val id = Random.nextInt(0x10000)
                    val request = WakeOnLanLogic.netBiosStatusRequest(id)
                    socket.send(DatagramPacket(request, request.size, address, NETBIOS_PORT))
                    val buffer = ByteArray(1024)
                    val deadline = SystemClock.elapsedRealtime() + timeoutMs
                    while (SystemClock.elapsedRealtime() < deadline) {
                        val answer = DatagramPacket(buffer, buffer.size)
                        try {
                            socket.receive(answer)
                        } catch (_: SocketTimeoutException) {
                            break
                        }
                        if (answer.address != address) continue
                        WakeOnLanLogic.parseNetBiosStatus(buffer.copyOf(answer.length), id)?.let { return it }
                    }
                }
            }
        } catch (e: IOException) {
            Log.w(TAG, "NetBIOS status query to $address failed", e)
        }
        return null
    }
}
