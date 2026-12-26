# View Custom Menu Swaps

A RuneLite plugin that shows every right-click menu modified by your plugins — including left-click swaps, shift-click swaps, hotkey swaps, hidden entries, deprioritized entries, and renamed options — in a searchable sidebar panel.

## Features

- **Two filterable views:**
  - **By Plugin:** Group and filter every menu modification by the plugin responsible (`Menu Entry Swapper`, `Custom Menu Swaps`, `Region Menu Swaps`, `Drop Lists`, `Ground Items`, and `Other plugins`).
  - **By Change:** Group and filter by what menus are being swapped to (e.g. `Swap -> Drop`, `Swap -> Walk here`, `Swap -> Bank`) or what options are being hidden/deprioritized (e.g. `All hidden`, `Hide: Talk-to`, `Deprioritize: Take`).
- **Up-front config inspection (no hovering needed):**
  - **Menu Entry Swapper:** Inventory left-click & shift-click swaps (including submenus), worn equipment swaps, object swaps, NPC swaps, UI widget swaps, and enabled built-in swaps/hides (such as `Remove dead NPC menus` and Shift-click `Walk here`).
  - **Custom Menu Swaps:** Custom left-click swaps, shift-click swaps, hotkey swaps, and custom hides.
  - **Region Menu Swaps:** Swaps, shift-click swaps, and hides from enabled global/region profiles.
  - **Drop Lists:** Active drop list items swapped to `Drop`.
  - **Ground Items:** Hidden/deprioritized ground item menus.
- **Live runtime detection for every other plugin:** Diffs menus as you hover or right-click across items, worn gear, objects, NPCs, ground items, UI widgets, and players to catch swaps, hidden entries, and renames from any other installed plugin without duplicating known config rules.
- **Instant search & live updates:** Search by target, action, or plugin; updates automatically when configs, plugins, profiles, or world types change.

## Building & Running Locally

```bash
./gradlew test
./gradlew run
```

To log into the development client with a Jagex Account, follow the [Using Jagex Accounts](https://github.com/runelite/runelite/wiki/Using-Jagex-Accounts) guide.

## License

BSD 2-Clause License — see [LICENSE](LICENSE).
