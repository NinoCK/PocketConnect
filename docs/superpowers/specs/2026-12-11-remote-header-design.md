# Remote switching and the touchpad in Material 3 Expressive (variant B)

Lo-fi canvas: https://claude.ai/artifact/B7NXDeicyRMkQ9UKFv27Ei

## Why

The switch to the TV remote was the fourth of six look-alike 40dp buttons above the touchpad, in a
strip that scrolled and cut it off; on the TV remote the way back was a keyboard icon joined to the
menu. The touchpad page was still baseline Material 3 next to the Expressive TV remote.

## Approaches (owner picked B)

- A: a navigation rail (landscape) and bar (portrait) only for the remotes. Costs ~70dp of keyboard width.
- **B: one header for both remotes**, with a remote toggle in the same spot. Costs ~56dp of key height
  in landscape; reuses the TV remote's connected button groups.
- C: a chip naming the current remote that opens a menu. Two taps, hidden choices.

## Design

- `remote_toggle.xml`, included by both pages next to the menu: a connected button group, the current
  remote filled with primary and named, the other an icon that switches (`RemoteToggle`).
- Touchpad page: a full-width header (menu, toggle, computer chip with its connection dot that opens
  the drawer, a toolbar with clipboard, media and apps, the collapse chevron), then the touchpad card
  (28dp) and the keyboard. Collapsing hides only the touchpad card; the header stays.
- Mouse buttons: one connected button group inside the card.
- Keys: 14dp corners, Esc to F12 as one connected group, Enter primary, pressed and latched keys
  fill with primary and round into a pill.
- The page carries `ThemeOverlay.Pocket.Remote` like the TV remote.

Calls made while building: the menu button is tonal on both pages (as the TV remote had it); the
computer chip opens the drawer, where the other computers are.
