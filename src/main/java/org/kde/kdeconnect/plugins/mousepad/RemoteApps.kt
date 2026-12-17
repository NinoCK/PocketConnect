/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.mousepad

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import org.kde.kdeconnect.helpers.JsonHelper.json
import org.kde.kdeconnect.plugins.mpris.MprisPlugin

/**
 * PocketConnect: one of the PC's apps picked for the TV remote.
 *
 * [player] pins the media player whose info and controls the remote shows for this app; null
 * finds it by name. [back] and [forward] are the seek steps in seconds.
 */
@Serializable
data class RemoteApp(
    val id: String,
    val name: String,
    val player: String? = null,
    val back: Int = DEFAULT_SEEK,
    val forward: Int = DEFAULT_SEEK,
) {
    companion object {
        const val DEFAULT_SEEK = 10
        val SEEK_STEPS = listOf(5, 10, 15, 30, 60)
    }
}

/** The remote's apps and the current one, kept per paired computer */
class RemoteApps(context: Context, private val deviceId: String) {

    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val serializer = ListSerializer(RemoteApp.serializer())

    var apps: List<RemoteApp> = load()
        private set

    var currentId: String?
        get() = prefs.getString(KEY_CURRENT + deviceId, null)?.takeIf { id -> apps.any { it.id == id } }
            ?: apps.firstOrNull()?.id
        set(value) = prefs.edit { putString(KEY_CURRENT + deviceId, value) }

    val current: RemoteApp?
        get() = currentId?.let { id -> apps.firstOrNull { it.id == id } }

    /** The sound output picked for the volume buttons, when the PC doesn't say which is the default */
    var output: String?
        get() = prefs.getString(KEY_OUTPUT + deviceId, null)
        set(value) = prefs.edit { putString(KEY_OUTPUT + deviceId, value) }

    private fun load(): List<RemoteApp> {
        val stored = prefs.getString(KEY_APPS + deviceId, null) ?: return emptyList()
        return try {
            json.decodeFromString(serializer, stored)
        } catch (e: SerializationException) {
            emptyList()
        } catch (e: IllegalArgumentException) {
            emptyList()
        }
    }

    fun save(list: List<RemoteApp>) {
        apps = list
        prefs.edit { putString(KEY_APPS + deviceId, json.encodeToString(serializer, list)) }
    }

    fun update(app: RemoteApp) = save(apps.map { if (it.id == app.id) app else it })

    companion object {
        private const val KEY_APPS = "cerz_remote_apps_"
        private const val KEY_CURRENT = "cerz_remote_current_"
        private const val KEY_OUTPUT = "cerz_remote_output_"

        private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

        /**
         * Whether a media player probably belongs to an app, from their names:
         * "Jellyfin Media Player" has the player "Jellyfin Media Player" or "jellyfin",
         * "VacuumTube" (com.github.shy1132.VacuumTube.desktop) has "VacuumTube".
         */
        fun matches(app: RemoteApp, player: String): Boolean {
            val p = norm(player)
            if (p.length < 3) return false
            val names = listOfNotNull(
                norm(app.name),
                app.name.split(' ', '-', '_', '.').firstOrNull()?.let(::norm),
                norm(app.id.removeSuffix(".desktop").substringAfterLast('.')),
            ).filter { it.length >= 4 }
            return names.any { p.contains(it) || it.contains(p) }
        }

        /** The player the app is pinned to, or the one that looks like it. Null if it isn't running. */
        fun playerOf(app: RemoteApp, mpris: MprisPlugin): MprisPlugin.MprisPlayer? {
            app.player?.let { return mpris.getPlayerStatus(it) }
            return mpris.playerList.firstOrNull { matches(app, it) }?.let(mpris::getPlayerStatus)
        }
    }
}
