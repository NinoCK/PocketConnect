/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.pocketcards

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.preference.PreferenceManager
import org.kde.kdeconnect_tp.BuildConfig
import org.kde.kdeconnect_tp.R

/**
 * Shared bits of the Pocket cards feature (contract version 1, `docs/contracts/pocket-cards.md`):
 * the authority, the "Show cards in PocketLauncher" setting and the change notification.
 */
object PocketCards {
    /** The version of the contract this provider speaks. */
    const val VERSION = 1

    /** The provider's authority: debug and release builds each have their own. */
    const val AUTHORITY = BuildConfig.APPLICATION_ID + ".pocketcards"

    /** The URI the launcher observes; we notify it whenever what a card shows changes. */
    val cardsUri: Uri = Uri.parse("content://$AUTHORITY/cards")

    private const val NOTIFY_DELAY_MS = 500L

    private val handler = Handler(Looper.getMainLooper())
    private var notifyPending = false

    /** Whether the user lets PocketLauncher show our cards (the setting defaults to on). */
    fun isEnabled(context: Context): Boolean =
        PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean(context.getString(R.string.pocket_cards_pref), true)

    /**
     * Tells the launcher that what the cards show has changed. Bursts (a battery update right after a connection, say)
     * are merged into one notification, half a second later.
     */
    fun notifyChanged(context: Context) {
        val appContext = context.applicationContext
        handler.post {
            if (notifyPending) return@post
            notifyPending = true
            handler.postDelayed({
                notifyPending = false
                appContext.contentResolver.notifyChange(cardsUri, null)
            }, NOTIFY_DELAY_MS)
        }
    }
}
