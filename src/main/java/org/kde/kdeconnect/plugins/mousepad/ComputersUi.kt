/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.mousepad

import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.widget.TextViewCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.KdeConnect
import org.kde.kdeconnect.helpers.ThreadHelper
import org.kde.kdeconnect.wakeonlan.WakeOnLan
import org.kde.kdeconnect.wakeonlan.WakeOnLanLogic
import org.kde.kdeconnect.wakeonlan.WakeOnLanStore
import org.kde.kdeconnect_tp.R
import org.kde.kdeconnect_tp.databinding.DialogWakeOnLanBinding
import org.kde.kdeconnect_tp.databinding.ItemRemoteAppBinding
import org.kde.kdeconnect_tp.databinding.PopupRemoteAppsBinding
import java.net.Inet4Address
import com.google.android.material.R as MaterialR

/** "2 hours ago", "Yesterday"… for when a computer was last connected */
internal fun Context.lastSeenText(time: Long): String {
    val now = System.currentTimeMillis()
    return if (now - time < DateUtils.MINUTE_IN_MILLIS) {
        getString(R.string.cerz_wol_just_now)
    } else {
        DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS).toString()
    }
}

/**
 * PocketConnect: the computers this phone is paired with, connected or not, dropped from the
 * offline page's computer chip. Picking one opens the remote on it.
 */
internal class ComputerPicker(
    private val context: Context,
    private val currentId: String,
    private val onPick: (Device) -> Unit,
    private val onPairNew: () -> Unit,
) {
    private val binding = PopupRemoteAppsBinding.inflate(LayoutInflater.from(context))
    private val dp = context.resources.displayMetrics.density
    private val popup = PopupWindow(binding.root, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true)
    private val store = WakeOnLanStore(context)

    init {
        popup.setBackgroundDrawable(context.rounded(MaterialR.attr.colorSurfaceContainerHigh, 28f))
        popup.elevation = 8 * dp
        binding.empty.isVisible = false
        binding.choose.setText(R.string.cerz_computers_pair_new)
        binding.choose.setOnClickListener {
            popup.dismiss()
            onPairNew()
        }
        val add = ContextCompat.getDrawable(context, R.drawable.cerz_add)
        binding.choose.setCompoundDrawablesRelativeWithIntrinsicBounds(add, null, null, null)
        TextViewCompat.setCompoundDrawableTintList(binding.choose, ColorStateList.valueOf(color(androidx.appcompat.R.attr.colorPrimary)))
    }

    fun show(anchor: View) {
        val inflater = LayoutInflater.from(context)
        val computers = KdeConnect.getInstance().devices.values
            .filter { it.isPaired }
            .sortedWith(compareByDescending<Device> { it.isReachable }.thenByDescending { store.lastSeen(it.deviceId) }.thenBy { it.name })
        binding.list.removeAllViews()
        val iconTint = ColorStateList.valueOf(color(MaterialR.attr.colorOnSurfaceVariant))
        for (device in computers) {
            val row = ItemRemoteAppBinding.inflate(inflater, binding.list, false)
            row.icon.imageTintList = iconTint
            row.icon.setImageDrawable(device.icon)
            row.name.text = device.name
            row.status.text = status(device)
            val selected = device.deviceId == currentId
            row.check.visibility = if (selected) View.VISIBLE else View.INVISIBLE
            row.root.background = if (selected) {
                context.rounded(MaterialR.attr.colorSecondaryContainer, 20f)
            } else {
                ContextCompat.getDrawable(context, context.selectableBackground())
            }
            row.root.isSelected = selected
            row.root.setOnClickListener {
                popup.dismiss()
                onPick(device)
            }
            binding.list.addView(row.root)
        }
        binding.scroll.updateLayoutParams<ViewGroup.LayoutParams> {
            height = if (computers.size > 5) (5 * 68 * dp).toInt() else ViewGroup.LayoutParams.WRAP_CONTENT
        }
        popup.width = anchor.width
        popup.showAsDropDown(anchor, 0, (6 * dp).toInt())
    }

    fun dismiss() = popup.dismiss()

    private fun status(device: Device): String {
        val id = device.deviceId
        val waking = WakeOnLan.wakingFor(id)
        val seen = store.lastSeen(id)
        return when {
            device.isReachable -> context.getString(R.string.cerz_remote_connected)
            waking != null && waking < WakeOnLan.WAKE_TIMEOUT_MS -> context.getString(R.string.cerz_wol_waking_short)
            seen > 0 -> context.getString(R.string.cerz_computer_offline_since, context.lastSeenText(seen))
            else -> context.getString(R.string.cerz_wol_offline)
        }
    }

    private fun color(attr: Int) = MaterialColors.getColor(context, attr, 0)
}

/**
 * PocketConnect: the MAC address the remote wakes a computer with. Shows the one found on the
 * network, asks the computer again while it's connected, or takes one typed in.
 * [onDone] gets whether a MAC was saved.
 */
internal fun showWakeOnLanDialog(context: Context, device: Device, onDone: (saved: Boolean) -> Unit) {
    val id = device.deviceId
    val store = WakeOnLanStore(context)
    val binding = DialogWakeOnLanBinding.inflate(LayoutInflater.from(context))
    val ui = Handler(Looper.getMainLooper())
    val hint = context.getString(R.string.cerz_wol_mac_hint)
    var found: String? = store.mac(id)?.takeIf { store.isMacFound(id) }?.let(WakeOnLanLogic::formatMac)

    binding.message.text = context.getString(R.string.cerz_wol_dialog_message, device.name)
    store.mac(id)?.let { binding.mac.setText(WakeOnLanLogic.formatMac(it)) }
    binding.macLayout.helperText = if (found != null) context.getString(R.string.cerz_wol_mac_found) else hint
    binding.mac.doAfterTextChanged { text ->
        binding.macLayout.error = null
        val typed = WakeOnLanLogic.parseMac(text.toString())?.let(WakeOnLanLogic::formatMac)
        binding.macLayout.helperText = if (typed != null && typed == found) context.getString(R.string.cerz_wol_mac_found) else hint
    }

    // Only a computer connected over the LAN can be asked
    val address = device.lanAddress as? Inet4Address
    binding.find.isVisible = device.isReachable && address != null
    var open = true
    binding.find.setOnClickListener {
        val asked = address ?: return@setOnClickListener
        binding.find.isEnabled = false
        binding.macLayout.helperText = context.getString(R.string.cerz_wol_finding)
        ThreadHelper.runOnNewThread {
            val mac = WakeOnLan.queryNetBiosMac(asked)
            ui.post {
                if (!open) return@post
                binding.find.isEnabled = true
                if (mac != null) {
                    found = WakeOnLanLogic.formatMac(mac)
                    binding.mac.setText(found)
                    binding.mac.setSelection(binding.mac.length())
                } else {
                    binding.macLayout.helperText = context.getString(R.string.cerz_wol_not_found)
                }
            }
        }
    }

    val builder = MaterialAlertDialogBuilder(context)
        .setTitle(R.string.cerz_wol_dialog_title)
        .setView(binding.root)
        .setPositiveButton(R.string.cerz_wol_save, null)
        .setNegativeButton(R.string.cerz_wol_cancel) { _, _ -> onDone(false) }
        .setOnCancelListener { onDone(false) }
    if (store.mac(id) != null) {
        builder.setNeutralButton(R.string.cerz_wol_remove) { _, _ ->
            store.setMac(id, null)
            onDone(false)
        }
    }
    val dialog = builder.create()
    dialog.setOnDismissListener { open = false }
    dialog.setOnShowListener {
        // Saving checks the address first and keeps the dialog open when it's not one
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val mac = WakeOnLanLogic.parseMac(binding.mac.text.toString())
            if (mac == null) {
                binding.macLayout.error = context.getString(R.string.cerz_wol_mac_invalid)
                return@setOnClickListener
            }
            store.setMac(id, mac, found = WakeOnLanLogic.formatMac(mac) == found)
            dialog.dismiss()
            onDone(true)
        }
    }
    dialog.show()
    if (binding.mac.length() == 0) binding.mac.requestFocus()
}
