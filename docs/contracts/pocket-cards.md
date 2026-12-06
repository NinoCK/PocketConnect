# Pocket cards contract, version 1

PocketLauncher's left panel can show **Pocket cards**: small cards that other Pocket apps (PocketNews, PocketConnect,
PocketRemote, PocketSearch) supply as data and the launcher draws in its own Material 3 Expressive style, like the News
tab draws PocketNews's headlines. This document is the whole contract. Every app keeps its own copy at
`docs/contracts/pocket-cards.md`; the names below are fixed for version 1.

## Discovery

A provider app declares one exported content provider with this intent filter:

```xml
<provider
    android:name=".pocketcards.PocketCardsProvider"
    android:authorities="${applicationId}.pocketcards"
    android:exported="true">
    <intent-filter>
        <action android:name="io.github.ninock.pocket.action.POCKET_CARDS" />
    </intent-filter>
</provider>
```

- Authority: `<applicationId>.pocketcards`, so debug and release builds each have their own.
- The launcher finds providers with `PackageManager.queryIntentContentProviders(Intent(ACTION), 0)` and declares
  `<queries><intent><action android:name="io.github.ninock.pocket.action.POCKET_CARDS" /></intent></queries>`.
- The provider declares `<queries>` for `ACTION_MAIN` + `CATEGORY_HOME`, so it can resolve the default home app.

## Who may read

The provider has no permission attribute. Instead, every call checks the caller: it answers only when
`getCallingPackage()` is the current default home app, resolved with
`packageManager.resolveActivity(Intent(ACTION_MAIN).addCategory(CATEGORY_HOME), MATCH_DEFAULT_ONLY)` (a result whose
package is `android`, the chooser, means no default: refuse). Any other caller gets a `SecurityException`. Nothing is
ever offered to apps that aren't the phone's home screen.

Each provider app has a switch in its own settings, "Show cards in PocketLauncher" (default on, except where its brief
says otherwise). When it is off, `cards` returns version 1 and an empty list.

## The one call: `cards`

The launcher calls `ContentResolver.call(authority, "cards", null, extras)` off the main thread, with
`extras.getInt("version") == 1` (the launcher's contract version). The provider returns a `Bundle`:

| Key | Type | Meaning |
|---|---|---|
| `version` | Int | The provider's contract version: 1. |
| `cards` | `ArrayList<Bundle>` | Every card the provider offers right now, in its preferred order (at most 4). |

### A card

| Key | Type | Meaning |
|---|---|---|
| `id` | String | Stable id within the provider (the launcher stores it). Required. |
| `title` | String | Short title, e.g. "Saved stories", "Desk PC". Required. |
| `subtitle` | String? | One short line under the title, e.g. "Connected · 82 %". |
| `icon` | `Icon`? | Small glyph for the header; the launcher tints it. Default: the provider app's icon. |
| `intent` | `PendingIntent`? | Opens the provider app at this card's subject when the header is tapped. |
| `lines` | `ArrayList<Bundle>`? | Up to 5 rows (below). |
| `actions` | `ArrayList<Bundle>`? | Up to 4 buttons (below). |
| `empty` | String? | Shown when there are no lines, e.g. "Nothing saved yet". |
| `available` | Boolean? | false: the card's subject is unavailable now (e.g. computer disconnected); the launcher dims the actions. Default true. |

### A line

| Key | Type | Meaning |
|---|---|---|
| `text` | String | The row's main text. Required. |
| `secondary` | String? | Smaller text, e.g. a source and a time. |
| `icon` | `Icon`? | A leading glyph (tinted). |
| `image` | `Icon`? | A trailing thumbnail (bitmap, at most 256 px on its long side). |
| `intent` | `PendingIntent`? | What a tap on the row does. |

### An action

| Key | Type | Meaning |
|---|---|---|
| `label` | String | Button label, short. Required. |
| `icon` | `Icon`? | A glyph (tinted). |
| `intent` | `PendingIntent` | What the button does. Required. |

## Rules for providers

- Strings are in the provider app's current language.
- Every `PendingIntent` is `FLAG_IMMUTABLE`, explicit (a component in the provider's own package), with a distinct
  request code per card, line and action. Actions that run without opening the app use a **non-exported** broadcast
  receiver or service in the provider app.
- Icons are `android.graphics.drawable.Icon`: resource icons of the provider's own package, or small bitmaps. Keep the
  whole reply well under 500 KB.
- Answer quickly (no network in `cards`; read what the app already has). Under 300 ms is the target.
- When what a card shows changes, call
  `context.contentResolver.notifyChange(Uri.parse("content://<authority>/cards"), null)`.

## Rules for the launcher

- Calls only while the panel is showing (as with the News tab), on a background dispatcher, with a 2-second limit;
  on failure it keeps showing the last good reply, else a quiet "Couldn't load" state.
- Observes `content://<authority>/cards` while the panel shows and calls again on a change.
- Sends `PendingIntent`s with `ActivityOptions` that allow activity starts on its behalf (the launcher is in the
  foreground), so a card's activity intents open their app.
- Draws text, glyphs and images in its own style; ignores keys it doesn't know; clamps to 5 lines and 4 actions.
- A panel card of kind `POCKET` stores the provider's authority and the card id in its extras
  (`pocket.authority`, `pocket.card`). A provider or card that has gone shows "No longer available" with Remove.

## Card ids in version 1

| App | Card id | What it shows |
|---|---|---|
| PocketNews | `saved` | The newest saved stories (opt-in: off by default, saved stories are private) |
| PocketConnect | `device:<device id>` | One card per paired computer: connection, battery, quick actions |
| PocketRemote | `remote:<remote id>` | One card per remote the user marks, with up to 4 of its buttons |
| PocketSearch | `reminders`, `parking`, `routines` | Whatever PocketSearch keeps for these (its brief decides) |
