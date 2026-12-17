/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.mousepad

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.widget.PopupMenu
import androidx.core.os.bundleOf
import androidx.core.text.inSpans
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.color.MaterialColors
import kotlinx.coroutines.launch
import org.kde.kdeconnect.BackgroundService
import org.kde.kdeconnect.Device
import org.kde.kdeconnect.KdeConnect
import org.kde.kdeconnect.NetworkPacket
import org.kde.kdeconnect.base.BaseFragment
import org.kde.kdeconnect.extensions.getSafeDrawInsets
import org.kde.kdeconnect.extensions.setOnApplyWindowInsetsListenerCompat
import org.kde.kdeconnect.plugins.Plugin
import org.kde.kdeconnect.plugins.applauncher.AppLauncherPlugin
import org.kde.kdeconnect.plugins.mpris.MprisPlugin
import org.kde.kdeconnect.plugins.mpris.VolumeKeyListener
import org.kde.kdeconnect.plugins.runcommand.RunCommandPlugin
import org.kde.kdeconnect.plugins.systemvolume.Sink
import org.kde.kdeconnect.plugins.systemvolume.SystemVolumePlugin
import org.kde.kdeconnect.ui.MainActivity
import org.kde.kdeconnect.wakeonlan.WakeOnLan
import org.kde.kdeconnect.wakeonlan.WakeOnLanLogic
import org.kde.kdeconnect.wakeonlan.WakeOnLanStore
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
 * the PC's speakers (SystemVolumePlugin, outputs picked by RemoteVolume), with the phone's volume keys too.
 *
 * While the PC is offline the page says so, with a chip to pick another paired computer and a big
 * power button that wakes it with Wake-on-LAN (the header's power menu hides meanwhile); the remote
 * comes back once the PC connects.
 */
class RemoteFragment : BaseFragment<FragmentRemoteBinding>(), VolumeKeyListener, RemoteInputPage {

    val deviceId: String by lazy { requireArguments().getString(ARG_DEVICE_ID)!! }
    private var device: Device? = null
    private lateinit var store: RemoteApps
    private lateinit var themed: Context

    private var mpris: MprisPlugin? = null
    private var launcher: AppLauncherPlugin? = null
    private var volume: SystemVolumePlugin? = null
    private var listenedSinks: List<Sink> = emptyList()

    private var switcher: RemoteAppSwitcher? = null
    private var picker: ComputerPicker? = null
    private lateinit var wol: WakeOnLanStore
    private var shownOnline: Boolean? = null
    private var leaving = false // Handed over to another page, waiting for it to replace this one
    private var lastRefresh = 0L // While waking: when the phone last looked for the PC
    private var mutedVolume: Int? = null // MPRIS fallback: the volume to go back to on unmute
    private var fallbackPlayer: String? = null // Shown for an app without a player of its own

    private val ui = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            bindPlugins()
            updatePosition()
            updateConnection()
            updateState()
            ui.postDelayed(this, 1000)
        }
    }

    // Both arrive on the network thread
    private val sinkListener = object : SystemVolumePlugin.SinkListener, Sink.UpdateListener {
        override fun sinksChanged() {
            ui.post {
                listenToSinks()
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
        wol = WakeOnLanStore(requireContext())

        // Offline it's the wake-up page; connected without remote input, the device page says why
        val device = KdeConnect.getInstance().getDevice(deviceId)
        if (device == null || !device.isPaired || lacksRemoteInput(device)) {
            main.onDeviceSelected(device?.deviceId)
            return
        }
        this.device = device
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
        binding.computerChip.setOnClickListener { openComputerPicker() }
        binding.wake.setOnClickListener { wake() }
        binding.wolSettings.setOnClickListener { openWakeOnLanDialog() }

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
        binding.volumeDown.repeatWhileHeld(ui) { changeVolume(-VOLUME_STEP) }
        binding.volumeUp.repeatWhileHeld(ui) { changeVolume(VOLUME_STEP) }
        binding.volumeLevel.setOnClickListener(::showOutputMenu)

        binding.deviceName.text = device.name
        bindPlugins()
        updateAll()
        updateState()

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                device.isReachableFlow.collect { updateState() }
            }
        }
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
        picker?.dismiss()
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
            stopListeningToSinks()
            volume = newVolume
            if (isResumed || force) {
                newVolume?.addSinkListener(sinkListener)
                listenToSinks()
            }
        }
    }

    private fun unbindPlugins() {
        mpris?.removePlayerStatusUpdatedHandler(TAG)
        mpris?.removePlayerListUpdatedHandler(TAG)
        launcher?.removeAppsUpdatedHandler(TAG)
        volume?.removeSinkListener(sinkListener)
        stopListeningToSinks()
    }

    // Every output, since the remote may act on several (see RemoteVolume)
    private fun listenToSinks() {
        stopListeningToSinks()
        listenedSinks = volume?.sinks?.toList().orEmpty()
        listenedSinks.forEach { it.addListener(sinkListener) }
    }

    private fun stopListeningToSinks() {
        listenedSinks.forEach { it.removeListener(sinkListener) }
        listenedSinks = emptyList()
    }

    /** The PC's outputs the volume buttons and mute act on; empty without the System Volume plugin's list */
    private fun outputs(): List<Sink> = RemoteVolume.targets(volume?.sinks.orEmpty(), store.output)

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
        val outputs = outputs()
        val level: Int?
        val muted: Boolean
        if (outputs.isNotEmpty()) {
            level = RemoteVolume.level(outputs)
            muted = RemoteVolume.isMuted(outputs)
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
        // Several outputs and the PC doesn't say which one plays: the level picks one
        val canPick = RemoteVolume.canPick(volume?.sinks.orEmpty())
        binding.volumeLevel.isClickable = canPick
        binding.volumeLevel.isFocusable = canPick
        binding.volumeLevel.contentDescription = getString(R.string.cerz_remote_volume) + " " + (level ?: "") +
            if (canPick) ". " + getString(R.string.cerz_remote_pick_output) else ""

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

    // ---- Online and offline ----

    /** Connected with remote input loaded (reachability flips after the plugins load) */
    private fun isOnline(): Boolean {
        val device = device ?: return false
        return device.isReachableFlow.value && device.getPlugin<MousePadPlugin>() != null
    }

    /**
     * Connected, plugins loaded, but remote input is off. While a link is added or removed the plugins
     * change before the reachability flow does, so both have to say connected.
     */
    private fun lacksRemoteInput(device: Device) =
        device.isReachable && device.isReachableFlow.value && device.getPlugin<MousePadPlugin>() == null

    private fun updateState() {
        if (!hasBinding || leaving) return
        val device = device ?: return
        val main = activity as? MainActivity ?: return
        val online = isOnline()
        if (online) {
            WakeOnLan.stopWaiting(deviceId)
            // Opened offline from the touchpad: back to the touchpad now it's here
            if (!main.remoteMode) return leaveFor(main)
        } else if (lacksRemoteInput(device)) {
            return leaveFor(main)
        }
        if (shownOnline != online) {
            shownOnline = online
            binding.onlineView.isVisible = online
            binding.offlineView.isVisible = !online
            binding.remoteToggle.root.isVisible = online
            binding.settings.isVisible = online
            // Offline, the big button in the middle is the one that wakes it
            binding.power.isVisible = online
            if (online) {
                picker?.dismiss()
                // Learn its MAC now, to wake it once it sleeps (no-op when one was typed in)
                if (wol.mac(deviceId) == null) WakeOnLan.findMac(requireContext(), deviceId, device.lanAddress)
                bindPlugins(force = isResumed)
                if (isResumed) {
                    launcher?.requestAppList()
                    volume?.requestSinkList()
                }
                updateAll()
            } else {
                switcher?.dismiss()
                // Look for it once: a connection the phone dropped while dozing comes back at once
                if (WakeOnLan.wakingFor(deviceId) == null) BackgroundService.ForceRefreshConnections(requireContext())
            }
        }
        if (!online) updateOffline(device)
    }

    private fun leaveFor(main: MainActivity) {
        leaving = true
        main.onDeviceSelected(deviceId)
    }

    private fun updateOffline(device: Device) {
        val name = device.name
        val mac = wol.mac(deviceId)
        val waking = WakeOnLan.wakingFor(deviceId)
        val isWaking = waking != null && waking < WakeOnLan.WAKE_TIMEOUT_MS
        val noAnswer = waking != null && !isWaking

        binding.computerIcon.setImageDrawable(device.icon)
        binding.computerName.text = name
        val status = getString(if (isWaking) R.string.cerz_wol_waking_short else R.string.cerz_wol_offline)
        binding.computerStatus.text = status
        val dot = if (isWaking) color(androidx.appcompat.R.attr.colorPrimary) else color(androidx.appcompat.R.attr.colorError)
        binding.computerDot.backgroundTintList = ColorStateList.valueOf(dot)
        binding.computerChip.contentDescription = "${getString(R.string.cerz_computers_switch)}: $name, $status"

        binding.waking.visibility = if (isWaking) View.VISIBLE else View.INVISIBLE
        when {
            isWaking -> {
                binding.offlineTitle.text = getString(R.string.cerz_wol_waking_title, name)
                binding.offlineSubtitle.setText(R.string.cerz_wol_waking_subtitle)
            }
            noAnswer -> {
                binding.offlineTitle.text = getString(R.string.cerz_wol_no_answer_title, name)
                binding.offlineSubtitle.setText(R.string.cerz_wol_no_answer_subtitle)
            }
            else -> {
                binding.offlineTitle.text = getString(R.string.cerz_wol_offline_title, name)
                val seen = wol.lastSeen(deviceId)
                val seenText = if (seen > 0) {
                    getString(R.string.cerz_wol_last_seen, requireContext().lastSeenText(seen))
                } else {
                    getString(R.string.cerz_wol_never_seen)
                }
                binding.offlineSubtitle.text = if (mac == null) seenText + "\n" + getString(R.string.cerz_wol_needs_mac) else seenText
            }
        }

        // Without a MAC the power button is quieter, and sets Wake-on-LAN up when tapped
        val ready = mac != null
        binding.wake.backgroundTintList = ColorStateList.valueOf(
            color(if (ready) androidx.appcompat.R.attr.colorPrimary else MaterialR.attr.colorSurfaceContainerHighest)
        )
        binding.wake.iconTint = ColorStateList.valueOf(
            color(if (ready) MaterialR.attr.colorOnPrimary else MaterialR.attr.colorOnSurfaceVariant)
        )
        binding.wake.contentDescription = getString(if (ready) R.string.cerz_wol_wake else R.string.cerz_wol_set_up)
        binding.wolSettings.text = mac?.let { getString(R.string.cerz_wol_ready, WakeOnLanLogic.formatMac(it)) } ?: getString(R.string.cerz_wol_set_up)

        // While it wakes, keep looking for it so the remote is back the moment it's up
        val now = SystemClock.elapsedRealtime()
        if (isWaking && isResumed && now - lastRefresh > REFRESH_WHILE_WAKING_MS) {
            lastRefresh = now
            BackgroundService.ForceRefreshConnections(requireContext())
        }
    }

    private fun wake() {
        if (device == null) return
        val mac = wol.mac(deviceId) ?: return openWakeOnLanDialog(wakeAfter = true)
        binding.wake.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        WakeOnLan.wake(requireContext(), deviceId, mac) { result ->
            ui.post {
                val context = context ?: return@post
                val message = when (result) {
                    WakeOnLan.Result.SENT -> {
                        lastRefresh = 0
                        null
                    }
                    WakeOnLan.Result.NO_LOCAL_NETWORK -> R.string.cerz_wol_no_network
                    WakeOnLan.Result.NO_PERMISSION -> R.string.cerz_wol_no_permission
                    WakeOnLan.Result.FAILED -> R.string.cerz_wol_failed
                }
                if (message != null) {
                    // Not sent, so not waiting either (an earlier wake-up's wait ends too)
                    WakeOnLan.stopWaiting(deviceId)
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
                updateState()
            }
        }
    }

    private fun openWakeOnLanDialog(wakeAfter: Boolean = false) {
        val device = device ?: return
        showWakeOnLanDialog(themed, device) { saved ->
            if (!hasBinding) return@showWakeOnLanDialog
            updateState()
            if (saved && wakeAfter && !isOnline()) wake()
        }
    }

    private fun openComputerPicker() {
        val main = activity as? MainActivity ?: return
        picker = ComputerPicker(
            themed,
            deviceId,
            onPick = { picked -> if (picked.deviceId != deviceId) main.onDeviceSelected(picked.deviceId) },
            onPairNew = { main.onDeviceSelected(null) },
        ).also { it.show(binding.computerChip) }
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
        val outputs = outputs()
        if (outputs.isNotEmpty()) {
            val plugin = volume ?: return
            for (change in RemoteVolume.changes(outputs, step)) {
                change.volume?.let { plugin.sendVolume(change.name, it) }
                if (change.unmute) plugin.sendMute(change.name, false)
            }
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
        val outputs = outputs()
        if (outputs.isNotEmpty()) {
            // The button already shows the new state, the PC confirms it
            val mute = !RemoteVolume.isMuted(outputs)
            outputs.forEach { volume?.sendMute(it.name, mute) }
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
            // Set up waking it before it sleeps
            menu.add(R.string.cerz_wol_settings).setIcon(R.drawable.cerz_power).setOnMenuItemClickListener {
                openWakeOnLanDialog()
                true
            }
        }.show()
    }

    /** Which output the volume buttons drive, when the PC (GSConnect) doesn't say which is the default */
    private fun showOutputMenu(anchor: View) {
        val sinks = volume?.sinks?.sortedBy { it.description.ifBlank { it.name } }.orEmpty()
        if (!RemoteVolume.canPick(sinks)) return
        val picked = store.output?.takeIf { name -> sinks.any { it.name == name } }
        anchor.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        PopupMenu(themed, anchor).apply {
            menu.add(0, 0, 0, R.string.cerz_remote_all_outputs).isChecked = picked == null
            sinks.forEachIndexed { i, sink ->
                menu.add(0, i + 1, i + 1, sink.description.ifBlank { sink.name }).isChecked = sink.name == picked
            }
            menu.setGroupCheckable(0, true, true)
            setOnMenuItemClickListener { item ->
                store.output = if (item.itemId == 0) null else sinks[item.itemId - 1].name
                updateVolume()
                true
            }
        }.show()
    }

    // ---- Phone volume keys drive the PC's volume ----

    override fun onVolumeUp() = changeVolume(VOLUME_STEP)

    override fun onVolumeDown() = changeVolume(-VOLUME_STEP)

    // ---- Helpers ----

    private fun color(attr: Int) = MaterialColors.getColor(themed, attr, Color.GRAY)

    private fun time(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    companion object {
        private const val ARG_DEVICE_ID = "deviceId"
        private const val TAG = "tv_remote"
        private const val VOLUME_STEP = 5
        private const val ONLINE_GREEN = 0xFF3DDC84.toInt()
        private const val REFRESH_WHILE_WAKING_MS = 4000L

        fun newInstance(deviceId: String) = RemoteFragment().apply { arguments = bundleOf(ARG_DEVICE_ID to deviceId) }

        /** A paired computer that isn't connected: the page opens on its wake-up state */
        fun isOffline(device: Device?) = device != null && device.isPaired && !device.isReachable
    }
}

/** The remote input page in either mode: touchpad and keyboard, or TV remote */
interface RemoteInputPage
