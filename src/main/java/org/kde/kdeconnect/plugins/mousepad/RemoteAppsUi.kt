/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.mousepad

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.PopupWindow
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.widget.TextViewCompat
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipDrawable
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.kde.kdeconnect.plugins.applauncher.AppLauncherPlugin
import org.kde.kdeconnect.plugins.mpris.MprisPlugin
import org.kde.kdeconnect_tp.R
import org.kde.kdeconnect_tp.databinding.DialogRemoteAppBinding
import org.kde.kdeconnect_tp.databinding.ItemRemoteAppBinding
import org.kde.kdeconnect_tp.databinding.ItemRemoteAppChoiceBinding
import org.kde.kdeconnect_tp.databinding.PopupRemoteAppsBinding
import org.kde.kdeconnect_tp.databinding.SheetRemoteAppsBinding
import com.google.android.material.R as MaterialR

/** Icons of the PC's apps, with a placeholder until the PC sends them */
internal class RemoteAppIcons(private val context: Context) {
    private val placeholderTint = ColorStateList.valueOf(
        MaterialColors.getColor(context, MaterialR.attr.colorOnSurfaceVariant, 0)
    )

    fun set(view: ImageView, launcher: AppLauncherPlugin?, id: String) {
        val bitmap = launcher?.getIcon(id)
        if (bitmap != null) {
            view.imageTintList = null
            view.setImageBitmap(bitmap)
        } else {
            view.imageTintList = placeholderTint
            view.setImageResource(R.drawable.cerz_apps)
        }
    }

    fun drawable(launcher: AppLauncherPlugin?, id: String): Drawable? =
        launcher?.getIcon(id)?.let { BitmapDrawable(context.resources, it) }
}

/** What an app's player is doing, for the app switcher. Null when the app has no player running. */
internal fun Context.remoteAppStatus(app: RemoteApp, mpris: MprisPlugin?): String? {
    val player = mpris?.let { RemoteApps.playerOf(app, it) } ?: return null
    val title = player.title.takeIf { it.isNotBlank() }
    return when {
        player.isPlaying -> title?.let { getString(R.string.cerz_remote_playing, it) } ?: getString(R.string.cerz_remote_playing_short)
        title != null -> getString(R.string.cerz_remote_paused, title)
        else -> getString(R.string.cerz_remote_running)
    }
}

internal fun Context.rounded(colorAttr: Int, radiusDp: Float) = GradientDrawable().apply {
    cornerRadius = radiusDp * resources.displayMetrics.density
    setColor(MaterialColors.getColor(this@rounded, colorAttr, 0))
}

/**
 * PocketConnect: the TV remote's app switcher, dropped from the app button. Lists the remote's apps
 * with what each one is playing; picking one opens it on the PC.
 */
class RemoteAppSwitcher(
    private val context: Context,
    private val store: RemoteApps,
    private val launcher: AppLauncherPlugin?,
    private val mpris: MprisPlugin?,
    private val onPick: (RemoteApp) -> Unit,
    private val onChooseApps: () -> Unit,
) {
    private val binding = PopupRemoteAppsBinding.inflate(LayoutInflater.from(context))
    private val dp = context.resources.displayMetrics.density
    private val popup = PopupWindow(binding.root, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true)
    private val icons = RemoteAppIcons(context)

    init {
        popup.setBackgroundDrawable(context.rounded(MaterialR.attr.colorSurfaceContainerHigh, 28f))
        popup.elevation = 8 * dp
        binding.choose.setOnClickListener {
            popup.dismiss()
            onChooseApps()
        }
        val tune = ContextCompat.getDrawable(context, R.drawable.cerz_tune)
        binding.choose.setCompoundDrawablesRelativeWithIntrinsicBounds(tune, null, null, null)
        TextViewCompat.setCompoundDrawableTintList(
            binding.choose,
            ColorStateList.valueOf(MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, 0)),
        )
    }

    fun show(anchor: View) {
        val inflater = LayoutInflater.from(context)
        val current = store.currentId
        binding.list.removeAllViews()
        for (app in store.apps) {
            val row = ItemRemoteAppBinding.inflate(inflater, binding.list, false)
            icons.set(row.icon, launcher, app.id)
            row.name.text = app.name
            val status = context.remoteAppStatus(app, mpris)
            row.status.text = status
            row.status.isVisible = status != null
            val selected = app.id == current
            row.check.visibility = if (selected) View.VISIBLE else View.INVISIBLE
            row.root.background = if (selected) {
                context.rounded(MaterialR.attr.colorSecondaryContainer, 20f)
            } else {
                ContextCompat.getDrawable(context, context.selectableBackground())
            }
            row.root.isSelected = selected
            row.root.setOnClickListener {
                popup.dismiss()
                onPick(app)
            }
            binding.list.addView(row.root)
        }
        binding.empty.isVisible = store.apps.isEmpty()
        // Five rows at most, the rest scroll
        binding.scroll.updateLayoutParams<ViewGroup.LayoutParams> {
            height = if (store.apps.size > 5) (5 * 68 * dp).toInt() else ViewGroup.LayoutParams.WRAP_CONTENT
        }
        popup.width = anchor.width
        popup.showAsDropDown(anchor, 0, (6 * dp).toInt())
    }

    fun dismiss() = popup.dismiss()
}

internal fun Context.selectableBackground(): Int {
    val attrs = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
    val res = attrs.getResourceId(0, 0)
    attrs.recycle()
    return res
}

/**
 * PocketConnect: picks which of the PC's apps are on the TV remote, and opens each one's settings
 * (its media player and seek steps).
 */
class RemoteAppsSheet(
    private val context: Context,
    private val store: RemoteApps,
    private val launcher: AppLauncherPlugin,
    private val mpris: MprisPlugin?,
    private val onChanged: () -> Unit,
) {
    private val dialog = BottomSheetDialog(context)
    private val binding = SheetRemoteAppsBinding.inflate(LayoutInflater.from(context))
    private val icons = RemoteAppIcons(context)
    private val adapter = Adapter()

    /** Apps already on the remote first, so they don't jump around while being switched on and off */
    private var order: List<AppLauncherPlugin.App> = emptyList()
    private var shown: List<AppLauncherPlugin.App> = emptyList()

    init {
        dialog.setContentView(binding.root)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.setOnDismissListener {
            launcher.removeAppsUpdatedHandler(TAG)
            onChanged()
        }
        binding.list.layoutManager = LinearLayoutManager(context)
        binding.list.adapter = adapter
        binding.search.doAfterTextChanged { filter() }
        val height = context.resources.displayMetrics.heightPixels
        binding.listFrame.updateLayoutParams<ViewGroup.LayoutParams> { this.height = (height * 0.5f).toInt() }
    }

    fun show() {
        launcher.setAppsUpdatedHandler(TAG, ::reorder)
        launcher.requestAppList()
        reorder()
        dialog.show()
    }

    private fun reorder() {
        val pcApps = launcher.apps
        val chosen = store.apps.map { stored ->
            pcApps.firstOrNull { it.id == stored.id } ?: AppLauncherPlugin.App(stored.id, stored.name, null)
        }
        val chosenIds = chosen.map { it.id }.toSet()
        order = chosen + pcApps.filter { it.id !in chosenIds }
        filter()
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun filter() {
        val query = binding.search.text.toString().trim()
        shown = order.filter { query.isEmpty() || it.name.contains(query, ignoreCase = true) }
        adapter.notifyDataSetChanged()
        binding.empty.isVisible = shown.isEmpty()
        binding.empty.setText(if (launcher.appsReceived) R.string.cerz_apps_none else R.string.cerz_apps_loading)
    }

    private fun toggle(app: AppLauncherPlugin.App) {
        if (store.apps.any { it.id == app.id }) {
            store.save(store.apps.filterNot { it.id == app.id })
        } else {
            store.save(store.apps + RemoteApp(app.id, app.name))
        }
        adapter.notifyItemChanged(shown.indexOf(app))
        onChanged()
    }

    private inner class Holder(val item: ItemRemoteAppChoiceBinding) : RecyclerView.ViewHolder(item.root)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = shown.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemRemoteAppChoiceBinding.inflate(LayoutInflater.from(context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val app = shown[position]
            val chosen = store.apps.firstOrNull { it.id == app.id }
            icons.set(holder.item.icon, launcher, app.id)
            holder.item.name.text = app.name
            holder.item.toggle.isChecked = chosen != null
            holder.item.tune.isVisible = chosen != null
            holder.item.tune.setOnClickListener {
                store.apps.firstOrNull { it.id == app.id }?.let { showRemoteAppSettings(context, store, it, mpris, onChanged) }
            }
            holder.item.root.setOnClickListener { toggle(app) }
        }
    }

    companion object {
        private const val TAG = "remote_apps_sheet"
    }
}

/** An app's media player and seek steps */
fun showRemoteAppSettings(
    context: Context,
    store: RemoteApps,
    app: RemoteApp,
    mpris: MprisPlugin?,
    onSaved: () -> Unit,
) {
    val binding = DialogRemoteAppBinding.inflate(LayoutInflater.from(context))

    fun ChipGroup.add(label: String, tag: Any?, checked: Boolean) {
        val chip = Chip(context).apply {
            setChipDrawable(ChipDrawable.createFromAttributes(context, null, 0, MaterialR.style.Widget_Material3_Chip_Filter))
            id = View.generateViewId()
            text = label
            this.tag = tag
            isCheckable = true
        }
        addView(chip)
        if (checked) check(chip.id)
    }

    fun ChipGroup.selectedTag(): Any? = findViewById<Chip>(checkedChipId)?.tag

    // The players running now, and the one this app is pinned to even if it isn't running
    val players = (mpris?.playerList.orEmpty() + listOfNotNull(app.player)).distinct()
    binding.players.add(context.getString(R.string.cerz_remote_player_auto), null, app.player == null)
    players.forEach { binding.players.add(it, it, it == app.player) }

    for (step in RemoteApp.SEEK_STEPS) {
        binding.back.add(context.getString(R.string.cerz_remote_seconds, step), step, step == app.back)
        binding.forward.add(context.getString(R.string.cerz_remote_seconds, step), step, step == app.forward)
    }

    MaterialAlertDialogBuilder(context)
        .setTitle(context.getString(R.string.cerz_remote_app_settings, app.name))
        .setView(binding.root)
        .setPositiveButton(R.string.cerz_remote_done) { _, _ ->
            val current = store.apps.firstOrNull { it.id == app.id } ?: return@setPositiveButton
            store.update(
                current.copy(
                    player = binding.players.selectedTag() as String?,
                    back = binding.back.selectedTag() as Int? ?: current.back,
                    forward = binding.forward.selectedTag() as Int? ?: current.forward,
                )
            )
            onSaved()
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
}
