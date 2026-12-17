<div align="center">

  <img src="icon.svg" alt="PocketConnect logo" width="112" height="112" />

  # PocketConnect

  ### *Your computer's mouse and keyboard, in your pocket.*

</div>

PocketConnect is one of the Pocket apps (PocketLauncher, PocketSearch, PocketNews, PocketCode,
PocketRemote). It is a fork of the [KDE Connect Android app](https://invent.kde.org/network/kdeconnect-android/)
that opens straight on a remote-input page for your paired computer.

App ID: `io.github.ninock.pocketconnect`. It pairs with [KDE Connect](https://kdeconnect.kde.org/)
or [GSConnect](https://github.com/GSConnect/gnome-shell-extension-gsconnect) on the computer.

## What's different from KDE Connect

- **Remote input as the home page:** a paired, connected computer opens directly on its touchpad
  and keyboard. Plugin buttons, plugin settings and permission requests live in the drawer.
- **Landscape touchpad + keyboard** side by side (touchpad 30%, keyboard 70%), with a
  collapsible touchpad that can sit on either side, and a Greek layout on the keyboard. Material 3
  Expressive like the TV remote: a header with the menu, the remote toggle, the computer and a
  toolbar for clipboard, media and the PC's apps; the mouse buttons as one connected group; keys that
  round into pills while pressed or latched.
- **Media popup:** compact media controls from the touchpad's music button.
- **TV remote mode:** a portrait remote for a PC used as a media center. Both remotes have the same
  toggle next to their menu button, the current one filled and named (the app opens in whichever
  mode was used last). Arrows and OK, Back (Esc), play,
  seek, volume and mute, in Material 3 Expressive. An app switcher opens the PC apps picked for the
  remote (Jellyfin, VacuumTube…) and shows what each one plays; above the arrows is the current app's
  title and progress. Volume and mute drive the PC's speakers (falling back to the player),
  the phone's volume keys too. GSConnect doesn't say which output is the default, so with several
  outputs they all move together (each from its own level), or the one picked by tapping the level. Power closes the app in front or runs one of the PC's commands.
- **Wake-on-LAN:** a paired computer that's offline opens on the TV remote's offline page: a chip
  naming it (tap to pick any paired computer, connected or not), when it was last connected, and a
  big power button that wakes it with a magic packet (broadcast on Wi-Fi to ports 9 and 7, to the
  subnet and to its last address). The remote comes back by itself once the PC connects, or says it
  didn't answer after two minutes. The MAC is found by asking the PC over NetBIOS while it's
  connected (Windows answers; Samba usually doesn't), or typed in from the power menu's
  "Wake-on-LAN…" or the offline page. The header's power menu hides while the PC is offline.
- **Sleeping PCs show as offline:** a PC that suspends closes nothing, so LAN connections now use
  TCP keepalive after 15 s of silence and drop once anything goes unacknowledged for 10 s (about
  half a minute when idle). After a run command (suspend, shut down…) the app asks the PC for its
  media players every 2 s for 40 s, so the offline page shows ~12 s after it sleeps.
- **App drawer:** a searchable grid of the computer's installed apps; tap one to open it there
  (GSConnect's App Launcher, `kdeconnect.applauncher` packets). Icons are cached on disk.
- **Pocket cards for PocketLauncher:** one card per paired computer in PocketLauncher's panel, with
  its connection, battery, what's playing, and up to four quick actions (touchpad, send clipboard,
  ring, play/pause) for the plugins enabled on that computer. Turn it off with "Show cards in
  PocketLauncher" in the app's settings (on by default). Only the phone's home app can read the
  cards; the contract is in [`docs/contracts/pocket-cards.md`](docs/contracts/pocket-cards.md).
  "Send clipboard" briefly opens an invisible screen, because Android 10+ only lets a visible app
  read the clipboard.

Everything else from KDE Connect still works: shared clipboard, notification sync, file and URL
sharing, media remote control, run commands. All traffic stays on your local network, TLS-encrypted.

## Building

```sh
./gradlew assembleRelease
```

Release signing reads `keystore.properties` in the repo root (`storeFile`, `storePassword`,
`keyAlias`, `keyPassword`). It and the keystore are git-ignored; never commit them.

## License

[GNU GPL v2](https://www.gnu.org/licenses/gpl-2.0.html) and [GNU GPL v3](https://www.gnu.org/licenses/gpl-3.0.html),
like KDE Connect. See `COPYING` and `LICENSES/`. KDE Connect is © the KDE Connect developers;
PocketConnect is not affiliated with or endorsed by KDE.
