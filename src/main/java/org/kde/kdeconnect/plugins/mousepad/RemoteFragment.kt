/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.mousepad

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.widget.PopupMenu
import androidx.core.os.bundleOf
import androidx.core.text.inSpans
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.KdeConnect
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.base.BaseFragment
import org.kde.kdeconnect.extensions.getSafeDrawInsets
import org.kde.kdeconnect.extensions.setOnApplyWindowInsetsListenerCompat
import org.kde.kdeconnect.helpers.calculateNewVolume
import org.kde.kdeconnect.plugins.Plugin
import org.kde.kdeconnect.plugins.applauncher.AppLauncherPlugin
import org.kde.kdeconnect.plugins.mpris.MprisPlugin
import org.kde.kdeconnect.plugins.mpris.VolumeKeyListener
import org.kde.kdeconnect.plugins.runcommand.RunCommandPlugin
import org.kde.kdeconnect.plugins.systemvolume.Sink
import org.kde.kdeconnect.plugins.systemvolume.SystemVolumePlugin
import org.kde.kdeconnect.ui.MainActivity
import org.kde.kdeconnect.ui.compose.components.addDeviceDisconnectedOverlay
import org.kde.kdeconnect_tp.R
import org.kde.kdeconnect_tp.databinding.FragmentRemoteBinding
import kotlin.math.roundToInt
import com.google.android.material.R as MaterialR

/**
 * PocketConnect: the TV remote mode of the remote input page, for a PC used as a media center.
 *
 * Arrows, OK and Back are key presses (MousePadPlugin). The app button switches between the PC apps
 * picked for the remote (AppLauncherPlugin) and opens the one picked. Above the arrows is what that
 * app's media player is playing; play, seek, volume and mute go to that player (MprisPlugin) and to
 * the PC's speakers (SystemVolumePlugin), with the phone's volume keys too.
 */
class RemoteFragment : BaseFragment<FragmentRemoteBinding>(), VolumeKeyListener, RemoteInputPage {

    val deviceId: String by lazy { requireArguments().getString(ARG_DEVICE_ID)!! }
    private var device: Device? = null
    private lateinit var store: RemoteApps
    private lateinit var themed: Context

    private var mpris: MprisPlugin? = null
    private var launcher: AppLauncherPlugin? = null
    private var volume: SystemVolumePlugin? = null
    private var listenedSink: Sink? = null

    private var switcher: RemoteAppSwitcher? = null
    private var mutedVolume: Int? = null // MPRIS fallback: the volume to go back to on unmute
    private var fallbackPlayer: String? = null // Shown for an app without a player of its own

    private val ui = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            bindPlugins()
            updatePosition()
            updateConnection()
            ui.postDelayed(this, 1000)
        }
    }

    // Both arrive on the network thread
    private val sinkListener = object : SystemVolumePlugin.SinkListener, Sink.UpdateListener {
        override fun sinksChanged() {
            ui.post {
                listenToDefaultSink()
                updateVolume()
            }
        }

        override fun updateSink(sink: Sink) {
            ui.post(::updateVolume)
        }
    }

    private val pluginsChanged = Device.PluginsChangedListener { ui.post { bindPlugins(); updateAll() } }

    override fun getActionBarTitle(): String? = null

    override fun onInflateBinding(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?) =
        FragmentRemoteBinding.inflate(inflater, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val main = requireActivity() as MainActivity
        // The root carries the Material 3 Expressive overlay; popups and sheets use it too
        themed = binding.root.context
        store = RemoteApps(requireContext(), deviceId)

        val device = KdeConnect.getInstance().getDevice(deviceId)
        if (device?.getPlugin<MousePadPlugin>() == null) {
            main.onDeviceSelected(device?.deviceId)
            return
        }
        this.device = device
        binding.root.addDeviceDisconnectedOverlay(device)
        binding.root.setOnApplyWindowInsetsListenerCompat { v, insets ->
            val safe = insets.getSafeDrawInsets()
            v.updatePadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }

        binding.openMenu.setOnClickListener { main.openDrawer() }
        RemoteToggle.bind(binding.remoteToggle, tvRemote = true) { tv -> if (!tv) main.setRemoteMode(false) }
        binding.settings.setOnClickListener { openAppsSheet() }
        binding.power.setOnClickListener(::showPowerMenu)
        binding.appChip.setOnClickListener { openSwitcher() }

        binding.dpad.onKey = { key ->
            val keyCode = when (key) {
                DpadView.Key.UP -> KeyEvent.KEYCODE_DPAD_UP
                DpadView.Key.DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
                DpadView.Key.LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
                DpadView.Key.RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT
                DpadView.Key.OK -> KeyEvent.KEYCODE_ENTER
            }
            sendKey(keyCode)
        }
        binding.back.setOnClickListener { sendKey(KeyEvent.KEYCODE_ESCAPE) }
        binding.play.setOnClickListener { playPause() }
        binding.mute.setOnClickListener { toggleMute() }
        binding.seekBack.setOnClickListener { seek(-(store.current?.back ?: RemoteApp.DEFAULT_SEEK)) }
        binding.seekForward.setOnClickListener { seek(store.current?.forward ?: RemoteApp.DEFAULT_SEEK) }
        repeatWhileHeld(binding.volumeDown) { changeVolume(-VOLUME_STEP) }
        repeatWhileHeld(binding.volumeUp) { changeVolume(VOLUME_STEP) }

        binding.deviceName.text = device.name
        bindPlugins()
        updateAll()
    }

    override fun onResume() {
        super.onResume()
        (activity as? MainActivity)?.setFullscreen(on = true, immersive = false)
        val device = device ?: return
        device.addPluginsChangedListener(pluginsChanged)
        bindPlugins(force = true)
        launcher?.requestAppList()
        volume?.requestSinkList()
        ui.post(tick)
    }

    override fun onPause() {
        ui.removeCallbacks(tick)
        device?.removePluginsChangedListener(pluginsChanged)
        unbindPlugins()
        super.onPause()
    }

    override fun onDestroyView() {
        switcher?.dismiss()
        ui.removeCallbacksAndMessages(null)
        (activity as? MainActivity)?.let { if (it.currentFragment !is RemoteInputPage) it.setFullscreen(false) }
        super.onDestroyView()
    }

    // Plugins come and go with the connection, so they're looked up again instead of kept
    private fun bindPlugins(force: Boolean = false) {
        val device = device ?: return
        val newMpris = device.getPlugin<MprisPlugin>()
        if (force || newMpris !== mpris) {
            mpris?.removePlayerStatusUpdatedHandler(TAG)
            mpris?.removePlayerListUpdatedHandler(TAG)
            mpris = newMpris
            if (isResumed || force) {
                newMpris?.setPlayerStatusUpdatedHandler(TAG) { ui.post(::updateMedia) }
                newMpris?.setPlayerListUpdatedHandler(TAG) { ui.post(::updateAll) }
            }
        }
        val newLauncher = device.getPlugin<AppLauncherPlugin>()
        if (force || newLauncher !== launcher) {
            launcher?.removeAppsUpdatedHandler(TAG)
            launcher = newLauncher
            if (isResumed || force) newLauncher?.setAppsUpdatedHandler(TAG) { updateApp() }
        }
        val newVolume = device.getPlugin<SystemVolumePlugin>()
        if (force || newVolume !== volume) {
            volume?.removeSinkListener(sinkListener)
            listenedSink?.removeListener(sinkListener)
            listenedSink = null
            volume = newVolume
            if (isResumed || force) {
                newVolume?.addSinkListener(sinkListener)
                listenToDefaultSink()
            }
        }
    }

    private fun unbindPlugins() {
        mpris?.removePlayerStatusUpdatedHandler(TAG)
        mpris?.removePlayerListUpdatedHandler(TAG)
        launcher?.removeAppsUpdatedHandler(TAG)
        volume?.removeSinkListener(sinkListener)
        listenedSink?.removeListener(sinkListener)
        listenedSink = null
    }

    private fun listenToDefaultSink() {
        val sink = defaultSink()
        if (sink === listenedSink) return
        listenedSink?.removeListener(sinkListener)
        listenedSink = sink
        sink?.addListener(sinkListener)
    }

    private fun defaultSink(): Sink? = volume?.sinks?.let { sinks -> sinks.firstOrNull { it.isDefault } ?: sinks.firstOrNull() }

    /**
     * The current app's player; with no player of its own, whatever plays on the PC. That one is kept while
     * it exists, so pausing it doesn't empty the remote until something else plays.
     */
    private fun player(): MprisPlugin.MprisPlayer? {
        val mpris = mpris ?: return null
        val app = store.current
        if (app != null) RemoteApps.playerOf(app, mpris)?.let { return it }
        mpris.playingPlayer?.let {
            fallbackPlayer = it.playerName
            return it
        }
        fallbackPlayer?.let { name -> mpris.getPlayerStatus(name)?.let { return it } }
        return if (app == null) mpris.playerList.firstOrNull()?.let(mpris::getPlayerStatus) else null
    }

    private fun updateAll() {
        if (!hasBinding) return
        updateApp()
        updateMedia()
        updateVolume()
        updateConnection()
    }

    private fun updateApp() {
        if (!hasBinding) return
        val app = store.current
        val icons = RemoteAppIcons(themed)
        if (app != null) {
            binding.appName.text = app.name
            icons.set(binding.appIcon, launcher, app.id)
        } else {
            binding.appName.setText(if (store.apps.isEmpty()) R.string.cerz_remote_choose_apps else R.string.cerz_remote_pick_app)
            binding.appIcon.imageTintList = ColorStateList.valueOf(color(MaterialR.attr.colorOnSecondaryContainer))
            binding.appIcon.setImageResource(R.drawable.cerz_apps)
        }
        binding.appChip.contentDescription = getString(R.string.cerz_remote_pick_app) + ": " + binding.appName.text
        val seekBack = app?.back ?: RemoteApp.DEFAULT_SEEK
        val seekForward = app?.forward ?: RemoteApp.DEFAULT_SEEK
        binding.seekBack.text = seekBack.toString()
        binding.seekForward.text = seekForward.toString()
        binding.seekBack.contentDescription = getString(R.string.cerz_remote_seek_back, seekBack)
        binding.seekForward.contentDescription = getString(R.string.cerz_remote_seek_forward, seekForward)
    }

    private fun updateMedia() {
        if (!hasBinding) return
        val p = player()
        val app = store.current
        val playing = p?.isPlaying == true

        if (p == null || (p.title.isBlank() && p.artist.isBlank())) {
            binding.title.setText(R.string.cerz_remote_nothing_playing)
            binding.artist.text = app?.name ?: p?.playerName.orEmpty()
            binding.artist.isVisible = binding.artist.text.isNotEmpty()
        } else {
            binding.title.text = p.title.ifBlank { p.playerName }
            binding.artist.text = p.artist.ifBlank { p.album.ifBlank { p.playerName } }
            binding.artist.isVisible = true
        }

        // Expressive: the progress waves while something plays and lies flat when paused
        binding.progressBlock.isVisible = p != null && p.length > 0
        binding.progress.waveAmplitude = if (playing) (3 * resources.displayMetrics.density).roundToInt() else 0
        binding.progress.waveSpeed = if (playing) (20 * resources.displayMetrics.density).roundToInt() else 0
        updatePosition()

        binding.play.isChecked = playing
        binding.play.setIconResource(if (playing) R.drawable.cerz_pause else R.drawable.cerz_play)
        val playText = getString(if (playing) R.string.cerz_remote_pause else R.string.cerz_remote_play)
        binding.play.contentDescription = playText
        binding.playLabel.text = playText

        val canSeek = p?.isSeekAllowed == true
        binding.seekBack.isEnabled = canSeek
        binding.seekForward.isEnabled = canSeek

        updateVolume()
    }

    private fun updatePosition() {
        if (!hasBinding) return
        val p = player() ?: return
        if (p.length <= 0) return
        val position = p.position.coerceIn(0, p.length)
        binding.progress.setProgressCompat((position * 10000 / p.length).toInt(), true)
        binding.position.text = time(position)
        binding.length.text = time(p.length)
    }

    private fun updateVolume() {
        if (!hasBinding) return
        val sink = defaultSink()
        val level: Int?
        val muted: Boolean
        if (sink != null) {
            level = percent(sink.volume, sink.maxVolume)
            muted = sink.mute
        } else {
            val p = player()?.takeIf { it.isSetVolumeAllowed }
            level = p?.volume
            muted = p != null && p.volume == 0 && mutedVolume != null
        }
        val label = SpannableStringBuilder()
            .inSpans(AbsoluteSizeSpan(11, true), ForegroundColorSpan(color(MaterialR.attr.colorOnSurfaceVariant))) {
                append(getString(R.string.cerz_remote_volume))
            }
            .append("\n")
            .inSpans(AbsoluteSizeSpan(18, true), StyleSpan(Typeface.BOLD), ForegroundColorSpan(color(MaterialR.attr.colorOnSurface))) {
                append(level?.toString() ?: "–")
            }
        binding.volumeLevel.text = label
        binding.volumeLevel.contentDescription = getString(R.string.cerz_remote_volume) + " " + (level ?: "")

        binding.mute.isChecked = muted
        binding.mute.setIconResource(if (muted) R.drawable.cerz_volume_off else R.drawable.cerz_volume_up)
        val muteText = getString(if (muted) R.string.cerz_remote_unmute else R.string.cerz_remote_mute)
        binding.mute.contentDescription = muteText
        binding.muteLabel.text = muteText
    }

    private fun updateConnection() {
        if (!hasBinding) return
        val reachable = device?.isReachable == true
        // A harmonized green, like a TV's power light; red-ish when the PC is away
        val dot = if (reachable) MaterialColors.harmonizeWithPrimary(themed, ONLINE_GREEN) else color(androidx.appcompat.R.attr.colorError)
        binding.statusDot.backgroundTintList = ColorStateList.valueOf(dot)
        binding.statusDot.contentDescription = getString(if (reachable) R.string.cerz_remote_connected else R.string.cerz_remote_disconnected)
    }

    // ---- Actions ----

    private fun sendKey(keyCode: Int) {
        val device = device ?: return
        val np = NetworkPacket(MousePadPlugin.PACKET_TYPE_MOUSEPAD_REQUEST)
        np["specialKey"] = KeyListenerView.SpecialKeysMap.get(keyCode)
        device.sendPacket(np)
    }

    private fun sendAltF4() {
        val device = device ?: return
        val np = NetworkPacket(MousePadPlugin.PACKET_TYPE_MOUSEPAD_REQUEST)
        np["alt"] = true
        np["specialKey"] = KeyListenerView.SpecialKeysMap.get(KeyEvent.KEYCODE_F4)
        device.sendPacket(np)
    }

    private fun playPause() {
        val p = player()
        if (p != null) {
            p.sendPlayPause()
        } else {
            // No player to talk to: Space plays and pauses in most media apps
            val np = NetworkPacket(MousePadPlugin.PACKET_TYPE_MOUSEPAD_REQUEST)
            np["key"] = " "
            device?.sendPacket(np)
            binding.play.isChecked = false
        }
    }

    private fun seek(seconds: Int) {
        player()?.sendSeek(seconds * 1_000_000)
        ui.postDelayed(::updatePosition, 300)
    }

    private fun changeVolume(step: Int) {
        val sink = defaultSink()
        if (sink != null) {
            val plugin = volume ?: return
            val newVolume = calculateNewVolume(sink.volume, sink.maxVolume, step)
            if (newVolume != sink.volume) plugin.sendVolume(sink.name, newVolume)
            if (sink.mute && step > 0) plugin.sendMute(sink.name, false)
            return
        }
        val p = player()?.takeIf { it.isSetVolumeAllowed } ?: return
        val newVolume = (p.volume + step).coerceIn(0, 100)
        mutedVolume = null
        p.sendSetVolume(newVolume)
        p.volume = newVolume
        updateVolume()
    }

    private fun toggleMute() {
        val sink = defaultSink()
        if (sink != null) {
            // The button already shows the new state, the PC confirms it
            volume?.sendMute(sink.name, !sink.mute)
            return
        } else {
            val p = player()?.takeIf { it.isSetVolumeAllowed }
            if (p != null) {
                val restore = mutedVolume
                if (restore != null && p.volume == 0) {
                    p.sendSetVolume(restore)
                    p.volume = restore
                    mutedVolume = null
                } else {
                    mutedVolume = p.volume
                    p.sendSetVolume(0)
                    p.volume = 0
                }
            }
        }
        updateVolume()
    }

    private fun openSwitcher() {
        if (store.apps.isEmpty()) {
            openAppsSheet()
            return
        }
        switcher = RemoteAppSwitcher(themed, store, launcher, mpris, ::pickApp, ::openAppsSheet)
            .also { it.show(binding.appChip) }
    }

    private fun pickApp(app: RemoteApp) {
        store.currentId = app.id
        fallbackPlayer = null
        val launcher = launcher
        if (launcher != null) launcher.launch(app.id) else launcherMissing()
        updateAll()
    }

    private fun openAppsSheet() {
        val launcher = launcher ?: return launcherMissing()
        RemoteAppsSheet(themed, store, launcher, mpris) { updateAll() }.show()
    }

    private fun launcherMissing() {
        val device = device ?: return
        val message = if (Plugin.getPluginKey(AppLauncherPlugin::class.java) in device.supportedPlugins) {
            getString(R.string.cerz_plugin_off, getString(R.string.pref_plugin_applauncher))
        } else {
            getString(R.string.cerz_app_launcher_missing)
        }
        Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
    }

    /** Close the app in front, or run one of the commands set up on the PC (suspend, shut down…) */
    private fun showPowerMenu(anchor: View) {
        val commands = device?.getPlugin<RunCommandPlugin>()?.commandItems.orEmpty()
        PopupMenu(themed, anchor).apply {
            setForceShowIcon(true)
            menu.add(R.string.cerz_remote_close_app).setIcon(R.drawable.cerz_close).setOnMenuItemClickListener {
                sendAltF4()
                true
            }
            for (command in commands) {
                menu.add(command.name).setIcon(R.drawable.cerz_terminal).setOnMenuItemClickListener { _: MenuItem ->
                    device?.getPlugin<RunCommandPlugin>()?.runCommand(command.key)
                    true
                }
            }
        }.show()
    }

    /** Fires on press and keeps firing while held, like a remote's volume buttons */
    @SuppressLint("ClickableViewAccessibility")
    private fun repeatWhileHeld(button: MaterialButton, action: () -> Unit) {
        val repeat = object : Runnable {
            override fun run() {
                button.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                action()
                ui.postDelayed(this, 150)
            }
        }
        button.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    action()
                    ui.postDelayed(repeat, 400)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    ui.removeCallbacks(repeat)
                    if (e.actionMasked == MotionEvent.ACTION_UP) v.performClick()
                }
            }
            true
        }
        // TalkBack and keyboards click instead of touching
        button.setOnClickListener { if (!button.isPressed) action() }
    }

    // ---- Phone volume keys drive the PC's volume ----

    override fun onVolumeUp() = changeVolume(VOLUME_STEP)

    override fun onVolumeDown() = changeVolume(-VOLUME_STEP)

    // ---- Helpers ----

    private fun color(attr: Int) = MaterialColors.getColor(themed, attr, Color.GRAY)

    /** GSConnect and KDE Connect send 0–100 (or more, when boosting); anything else is scaled */
    private fun percent(value: Int, max: Int): Int = if (max in 1..200) value else (value * 100f / max.coerceAtLeast(1)).roundToInt()

    private fun time(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    companion object {
        private const val ARG_DEVICE_ID = "deviceId"
        private const val TAG = "tv_remote"
        private const val VOLUME_STEP = 5
        private const val ONLINE_GREEN = 0xFF3DDC84.toInt()

        fun newInstance(deviceId: String) = RemoteFragment().apply { arguments = bundleOf(ARG_DEVICE_ID to deviceId) }
    }
}

/** The remote input page in either mode: touchpad and keyboard, or TV remote */
interface RemoteInputPage
