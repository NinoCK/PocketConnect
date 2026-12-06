/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.pocketcards

/**
 * The quick actions a Pocket card can offer for a computer, in the order they are shown.
 *
 * Each one needs a plugin to be enabled for that computer; [pluginKey] is that plugin's key
 * (the simple class name, as `Plugin.getPluginKey` makes it).
 */
enum class CardAction(val pluginKey: String) {
    Touchpad("MousePadPlugin"),
    SendClipboard("ClipboardPlugin"),
    Ring("FindRemoteDevicePlugin"),
    PlayPause("MprisPlugin"),
}

/** Pure decisions behind the Pocket cards (contract version 1), kept free of Android so they can be unit tested. */
object PocketCardsLogic {
    /** The contract allows at most four actions per card. */
    const val MAX_ACTIONS = 4

    /** The contract allows at most four cards per provider. */
    const val MAX_CARDS = 4

    /** The id of the card for the paired computer [deviceId]. */
    fun cardId(deviceId: String): String = "device:$deviceId"

    /** The device id a card id stands for, or null when [cardId] isn't a device card. */
    fun deviceIdOf(cardId: String): String? = cardId.removePrefix("device:").takeIf { cardId.startsWith("device:") && it.isNotEmpty() }

    /** The actions to offer, in display order, for a computer whose enabled plugins are [enabledPluginKeys]. */
    fun actionsFor(enabledPluginKeys: Set<String>): List<CardAction> =
        CardAction.entries.filter { it.pluginKey in enabledPluginKeys }.take(MAX_ACTIONS)

    /**
     * Whether [caller] is allowed to read the cards: only the phone's current home app, [homePackage].
     * A null or `android` home package (the activity chooser) means there is no default home app, so nobody may read.
     */
    fun isHomeCaller(caller: String?, homePackage: String?): Boolean =
        caller != null && homePackage != null && homePackage != "android" && caller == homePackage

    /** A request code that differs per card and slot, so that each PendingIntent of a card stays distinct. */
    fun requestCode(deviceId: String, slot: Int): Int = deviceId.hashCode() * 16 + slot
}
