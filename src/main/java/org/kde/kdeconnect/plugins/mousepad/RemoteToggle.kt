/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.mousepad

import android.content.res.ColorStateList
import androidx.core.view.ViewCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import org.kde.kdeconnect_tp.R
import org.kde.kdeconnect_tp.databinding.RemoteToggleBinding
import com.google.android.material.R as MaterialR

/**
 * PocketConnect: the switch between the remotes, in the same place on both of them (next to the menu).
 * The current remote is filled and named, the other is an icon that switches to it.
 */
internal object RemoteToggle {

    fun bind(toggle: RemoteToggleBinding, tvRemote: Boolean, switchTo: (tvRemote: Boolean) -> Unit) {
        show(toggle.modeTouchpad, current = !tvRemote) { switchTo(false) }
        show(toggle.modeTv, current = tvRemote) { switchTo(true) }
    }

    private fun show(button: MaterialButton, current: Boolean, onClick: () -> Unit) {
        val label = button.text
        val dp = button.resources.displayMetrics.density
        if (current) {
            val onPrimary = MaterialColors.getColor(button, MaterialR.attr.colorOnPrimary)
            button.backgroundTintList = ColorStateList.valueOf(MaterialColors.getColor(button, androidx.appcompat.R.attr.colorPrimary))
            button.iconTint = ColorStateList.valueOf(onPrimary)
            button.setTextColor(onPrimary)
            button.iconPadding = (8 * dp).toInt()
            button.setPaddingRelative(button.paddingStart, 0, (18 * dp).toInt(), 0)
            // Says which remote this is; tapping it again has nothing to do
            button.isClickable = false
            ViewCompat.setStateDescription(button, button.context.getString(R.string.cerz_remote_current))
        } else {
            // Icon only: the name goes to TalkBack
            button.contentDescription = label
            button.text = null
            button.iconPadding = 0
            button.setOnClickListener { onClick() }
        }
    }
}
