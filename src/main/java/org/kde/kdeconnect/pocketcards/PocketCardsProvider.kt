/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect.pocketcards

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.core.net.toUri
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.KdeConnect
import org.kde.kdeconnect.plugins.battery.BatteryPlugin
import org.kde.kdeconnect.plugins.clipboard.ClipboardFloatingActivity
import org.kde.kdeconnect.plugins.mpris.MprisActivity
import org.kde.kdeconnect.plugins.mpris.MprisPlugin
import org.kde.kdeconnect.ui.MainActivity
import org.kde.kdeconnect_tp.R

/**
 * Offers one Pocket card per paired computer to PocketLauncher's panel (contract version 1,
 * `docs/contracts/pocket-cards.md`).
 *
 * Only the phone's current home app may ask; everyone else gets a [SecurityException]. The reply is built from what the
 * app already knows (no network), so it is quick. The card's actions either open the app (touchpad, clipboard, media
 * controls) or run through the non-exported [PocketCardsActionReceiver].
 */
class PocketCardsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val context = context ?: return null
        if (!PocketCardsLogic.isHomeCaller(callingPackage, homePackage(context))) {
            throw SecurityException("Pocket cards are only offered to the home app")
        }
        if (method != METHOD_CARDS) return null

        val cards = ArrayList<Bundle>()
        if (PocketCards.isEnabled(context)) {
            KdeConnect.getInstance().devices.values
                .filter { it.isPaired }
                .sortedBy { it.name.lowercase() }
                .take(PocketCardsLogic.MAX_CARDS)
                .mapTo(cards) { cardFor(context, it) }
        }
        return Bundle().apply {
            putInt("version", PocketCards.VERSION)
            putParcelableArrayList("cards", cards)
        }
    }

    /** The default home app's package, or null when none is chosen (the resolver then answers with `android`'s chooser). */
    private fun homePackage(context: Context): String? {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.resolveActivity(home, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
        }
        return info?.activityInfo?.packageName
    }

    private fun cardFor(context: Context, device: Device): Bundle {
        val id = device.deviceId
        val reachable = device.isReachable
        val battery = if (reachable) device.getPlugin<BatteryPlugin>()?.remoteBatteryInfo else null
        val state = context.getString(if (reachable) R.string.pocket_cards_connected else R.string.pocket_cards_not_connected)

        val enabledPlugins = (CardAction.entries.map { it.pluginKey }).filter { device.isPluginEnabled(it) }.toSet()
        val actions = PocketCardsLogic.actionsFor(enabledPlugins).map { actionBundle(context, device, it) }
        val lines = listOfNotNull(mediaLine(context, device))

        return Bundle().apply {
            putString("id", PocketCardsLogic.cardId(id))
            putString("title", device.name)
            putString(
                "subtitle",
                if (battery != null) context.getString(R.string.pocket_cards_state_battery, state, battery.currentCharge) else state,
            )
            putParcelable("icon", Icon.createWithResource(context, device.iconDrawable))
            putParcelable("intent", openApp(context, id, SLOT_HEADER))
            if (lines.isNotEmpty()) putParcelableArrayList("lines", ArrayList(lines))
            putParcelableArrayList("actions", ArrayList(actions))
            putBoolean("available", reachable)
        }
    }

    /** What is playing on the computer, if its media plugin is loaded and a player is playing; a tap opens the media controls. */
    private fun mediaLine(context: Context, device: Device): Bundle? {
        if (!device.isReachable) return null
        val player = device.getPlugin<MprisPlugin>()?.playingPlayer ?: return null
        val title = player.title.ifBlank { player.playerName }
        if (title.isBlank()) return null
        val intent = Intent(context, MprisActivity::class.java)
            .putExtra(MprisActivity.EXTRA_DEVICE_ID, device.deviceId)
            .setData(device.dataUri("media"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return Bundle().apply {
            putString("text", title)
            putString("secondary", player.artist.ifBlank { player.playerName }.takeIf { it.isNotBlank() && it != title })
            putParcelable("icon", Icon.createWithResource(context, R.drawable.ic_play_black))
            putParcelable(
                "intent",
                PendingIntent.getActivity(context, PocketCardsLogic.requestCode(device.deviceId, SLOT_LINE), intent, FLAGS),
            )
        }
    }

    private fun actionBundle(context: Context, device: Device, action: CardAction): Bundle {
        val id = device.deviceId
        val (label, icon, intent) = when (action) {
            CardAction.Touchpad -> Triple(R.string.pocket_cards_touchpad, R.drawable.ic_finger_24dp, openApp(context, id, SLOT_TOUCHPAD))
            // Android 10+ lets only a visible app read the clipboard, so this opens the app's invisible clipboard activity.
            CardAction.SendClipboard -> Triple(
                R.string.pocket_cards_send_clipboard,
                R.drawable.ic_baseline_content_paste_24,
                PendingIntent.getActivity(
                    context,
                    PocketCardsLogic.requestCode(id, SLOT_CLIPBOARD),
                    ClipboardFloatingActivity.getIntent(context, true, id).setData(device.dataUri("clipboard")),
                    FLAGS,
                ),
            )
            CardAction.Ring -> Triple(R.string.pocket_cards_ring, R.drawable.pocket_cards_ring, receiverIntent(context, id, PocketCardsActionReceiver.ACTION_RING, SLOT_RING))
            CardAction.PlayPause -> Triple(R.string.pocket_cards_play_pause, R.drawable.ic_play_black, receiverIntent(context, id, PocketCardsActionReceiver.ACTION_PLAY_PAUSE, SLOT_PLAY_PAUSE))
        }
        return Bundle().apply {
            putString("label", context.getString(label))
            putParcelable("icon", Icon.createWithResource(context, icon))
            putParcelable("intent", intent)
        }
    }

    /** Opens PocketConnect on this computer: its touchpad page when it is connected, its device page otherwise. */
    private fun openApp(context: Context, deviceId: String, slot: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_DEVICE_ID, deviceId)
            .setData("pocketcards://open/$deviceId/$slot".toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        return PendingIntent.getActivity(context, PocketCardsLogic.requestCode(deviceId, slot), intent, FLAGS)
    }

    private fun receiverIntent(context: Context, deviceId: String, action: String, slot: Int): PendingIntent {
        val intent = Intent(context, PocketCardsActionReceiver::class.java)
            .setAction(action)
            .putExtra(PocketCardsActionReceiver.EXTRA_DEVICE_ID, deviceId)
            .setData("pocketcards://$action/$deviceId".toUri())
        return PendingIntent.getBroadcast(context, PocketCardsLogic.requestCode(deviceId, slot), intent, FLAGS)
    }

    /** A data URI that makes the intent differ per computer and purpose: PendingIntent matching ignores extras. */
    private fun Device.dataUri(purpose: String): Uri = "pocketcards://$purpose/$deviceId".toUri()

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?, sortOrder: String?): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<String>?): Int = 0

    private companion object {
        const val METHOD_CARDS = "cards"

        const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        // Request-code slots within one computer's card.
        const val SLOT_HEADER = 0
        const val SLOT_LINE = 1
        const val SLOT_TOUCHPAD = 2
        const val SLOT_CLIPBOARD = 3
        const val SLOT_RING = 4
        const val SLOT_PLAY_PAUSE = 5
    }
}
