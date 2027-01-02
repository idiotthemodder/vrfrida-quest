<p align="center">
  <img src="art/banner.png" alt="vrfrida: frida mod loader for Quest, right on the headset" width="100%">
</p>

<p align="center">
  <a href="https://github.com/idiotthemodder/vrfrida-quest/releases/latest"><img alt="latest release" src="https://img.shields.io/github/v/release/idiotthemodder/vrfrida-quest?style=for-the-badge&logo=github&label=release&color=f43f86"></a>
  <a href="https://github.com/idiotthemodder/vrfrida-quest/releases"><img alt="downloads" src="https://img.shields.io/github/downloads/idiotthemodder/vrfrida-quest/total?style=for-the-badge&logo=android&color=8b5cf6"></a>
  <a href="https://github.com/idiotthemodder/vrfrida-quest/releases/latest"><img alt="release date" src="https://img.shields.io/github/release-date/idiotthemodder/vrfrida-quest?style=for-the-badge&label=released&color=06b6d4"></a>
  <a href="https://github.com/idiotthemodder/vrfrida-quest/commits/main"><img alt="last commit" src="https://img.shields.io/github/last-commit/idiotthemodder/vrfrida-quest/main?style=for-the-badge&color=10b981"></a>
  <br>
  <img alt="Meta Quest" src="art/badges/quest.svg">
  <img alt="Android arm64" src="art/badges/android.svg">
  <img alt="frida 17.x" src="art/badges/frida.svg">
  <img alt="root optional" src="art/badges/root.svg">
  <a href="https://github.com/idiotthemodder/vrfrida-quest"><img alt="repo size" src="https://img.shields.io/github/repo-size/idiotthemodder/vrfrida-quest?style=for-the-badge&color=ff7a1a"></a>
</p>

<p align="center">
  <b><a href="https://github.com/idiotthemodder/vrfrida-quest/releases/latest/download/vrfrida.apk">Download vrfrida.apk</a></b>
  &nbsp;·&nbsp; <b><a href="INSTALL.md">How to install</a></b>
  &nbsp;·&nbsp; <a href="#what-you-can-do-with-it">Examples</a>
  &nbsp;·&nbsp; <a href="#the-in-game-menu">Menu</a>
  &nbsp;·&nbsp; <a href="#plugins">Plugins</a>
  &nbsp;·&nbsp; <a href="#features">Features</a>
  &nbsp;·&nbsp; <a href="#customize">Customize</a>
  &nbsp;·&nbsp; <a href="#no-root-mode-frida-gadget">No-root mode</a>
  &nbsp;·&nbsp; <a href="#build--install">Build</a>
</p>

# vrfrida Quest app

A 2D Quest app that does what `vrfrida.py` does, but on the headset with no PC:
pick a game → it builds the bridge, pushes plugins / sounds / patterns into the game,
launches it, waits N seconds after the game process appears, then injects bridge + menu with `frida-inject` (as root).

**With root** (allow vrfrida in SukiSU Nova under Superuser, or accept the Magisk prompt on first open; SELinux can stay enforcing: vrfrida adds the rules frida-inject needs each time it opens) you get everything.
**Without root** the app switches to no-root mode: games are still found automatically, and **Patch + install** puts
Frida Gadget into the game itself (see [below](#no-root-mode-frida-gadget)).

> [!NOTE]
> **Who can root?** Quest 2, Quest Pro, Quest 3 and Quest 3S, on the latest Horizon OS too, with [tiramisu](https://github.com/justbytee/tiramisu).
> The [install guide](INSTALL.md) has every step. **Install vrfrida before you root**, or it may not show up in SukiSU Nova.

<table>
  <tr>
    <td width="50%"><img src="art/shots/games.png" alt="Games tab"><p align="center"><sub><b>Games</b>: launch + inject, per-game delay, auth spoof</sub></p></td>
    <td width="50%"><img src="art/shots/customize.png" alt="Customize tab"><p align="center"><sub><b>Customize</b>: themes, layout, sounds, cursors, boot screen</sub></p></td>
  </tr>
  <tr>
    <td width="50%"><img src="art/shots/menulook.png" alt="Menu Look tab"><p align="center"><sub><b>Menu Look</b>: the in-game menu's theme, background, laser, sounds</sub></p></td>
    <td width="50%"><img src="art/shots/tools.png" alt="Tools tab"><p align="center"><sub><b>Tools</b>: refresh rate, CPU / GPU level, Wi-Fi ADB, root shell</sub></p></td>
  </tr>
  <tr>
    <td colspan="2"><img src="art/shots/store.png" alt="Plugin store"><p align="center"><sub><b>Store</b>: official + community plugins, installed and kept up to date on the headset</sub></p></td>
  </tr>
</table>

## What you can do with it

A few things people actually use it for:

- **Mod a game without a PC.** Open vrfrida, tap a game, hit **Launch + inject**. The game starts, and the menu shows up
  in front of you once it's loaded (the delay is per game, e.g. 25 s for games with long loading screens).
- **Make a heavy game run better.** The **Performance** plugin works in any Unity game: half-res textures, no shadows,
  a lower render scale, an FPS cap, fixed foveation and CPU / GPU level, and it frees memory on every scene change.
  Turning it off puts everything back.
- **Movement mods.** Fly, speed boost, super jump, teleport gun, noclip, long arms and hand platforms, all from the
  **Mods** tab, each with its own button mapping.
- **Soundboard in voice chat.** Drop audio files into `/sdcard/vrfrida/sounds/` and play them into the mic from the
  **Mic** tab, in party chat and in every game's voice chat. **Bind** puts a sound on a controller button.
- **Open files with vrfrida.** Pick vrfrida for a downloaded `.js` plugin, sound, `.apk` or module `.zip`. It asks first, and plugins get the same scan and code view as community ones.
- **Get plugins without touching files.** Install from the **Store** tab. Official plugins update by themselves.
- **Tune the headset.** 120 Hz, a CPU / GPU boost, higher render resolution or Wi-Fi ADB from the **Tools** tab.
- **Share your look.** **Copy style code** gives you a `vrstyle:` string, and anyone can paste it to get the same theme,
  layout, cursor and sounds.
- **Debug a crash.** After a crash the **Logcat** tab says what most likely happened and shows the button that helps
  (rebuild the bridge, a longer Menu Delay, your plugins). The **Info** tab collects tombstones and the crash buffer. The menu keeps the last run's console in
  `imgui_plugins/run.log` (and the one before as `run.prev.log`), so a crashed run's log is still there after a relaunch.

## The in-game menu

The menu (`UniversalMenu.ts`) is what you get inside the game. It's drawn with the game's own Unity UI, so it works in
any IL2CPP Unity game, and it's the same menu whether you inject from the app, the PC tool or a no-root patched apk.

<p align="center"><img src="art/menu/mods.png" alt="Mods tab" width="90%"></p>
<p align="center"><sub><b>Mods</b>: built-in mods in collapsible sections. Every row has a short description, and the search button jumps straight to any setting.</sub></p>

<p align="center"><img src="art/menu/themes.png" alt="Four menu themes" width="100%"></p>
<p align="center"><sub>Synthwave, CRT Terminal, M3 Violet and Sakura. There are 40+ themes, including Material You ones that pick their colors from the game or a picture.</sub></p>

<table>
  <tr>
    <td width="33%"><img src="art/menu/look.png" alt="Look settings"><p align="center"><sub><b>Look</b>: theme, background, pattern, font, size</sub></p></td>
    <td width="33%"><img src="art/menu/hud.png" alt="HUD settings"><p align="center"><sub><b>HUD</b>: an on-screen list of active mods, plus notifications</sub></p></td>
    <td width="33%"><img src="art/menu/controls.png" alt="Controls settings"><p align="center"><sub><b>Controls</b>: open button or wrist gesture, laser pointer, close button</sub></p></td>
  </tr>
</table>

Other things the menu does:

- **Wrist menu** or a menu docked in front of your face, with a laser pointer and an on-screen keyboard
- **Edit mode** (pencil button): move, hide and reorder rows
- **Saves**: settings are saved per game automatically. **Copy Look Code** / **Paste Look Code** share a menu look as text
- **Saved Spots** (Mods tab): save where you stand, teleport back later. Kept per game and scene
- **Values** (Scene tab): pick an object, press **Values** on one of its components, change what's in it while the game runs.
  **Hold** keeps writing the value every frame
- **Save As Plugin** (Patcher and Scene tab): turns the patches that are on and the held values into a normal plugin file.
  The app copies it to `/sdcard/vrfrida/plugins` on the next launch
- **System page**: questfetch, neofetch for the headset
- **Chat tab**: end-to-end encrypted chat between menu users
- **Crash guard**: if a mod crashes the game, the next launch starts with it turned off and tells you which one it was

These screenshots come from `preview/menu_preview.py`, which runs the real menu code on a desktop with a fake Unity, so
they match what you see in the headset (minus the game behind it).

## Plugins

Plugins are plain `.js` files in `/sdcard/vrfrida/plugins/`. The `// game:` line at the top says which games get them
(`*` = every game). Each one shows up as its own section in the menu's **Plugins** tab, with an on / off switch.

Official plugins in the store right now:

| Plugin | Game | What it adds |
|---|---|---|
| Performance | any Unity game | low-memory mode, FPS cap, refresh rate, foveation, CPU / GPU level, RAM / FPS readout |
| Gorilla Tag, Gorilla Tag Copies, GT Horror | Gorilla Tag and its fan copies | movement, cosmetics, room tools, per-copy fixes |
| Animal Rails (+ Identity, Nametags) | Animal Rails | game mods, name and identity tools, nametags over players |
| Murder Mystery | Murder Mystery | round info and game mods |
| Buddy Beatdown, Big Scary, Gandalf's Nextbots, Scary Baboon, Stuff, Monkeys Place, Animal Rivals | each game | game-specific mod sets |

Community plugins are uploads from other people. They're checked by hand before they're listed, but that isn't a
security review, so the app shows a scan and the code before every install. See the
[store repo](https://github.com/idiotthemodder/universalmenu-store) for details.

### Writing one

A plugin lists its settings with `props()`, and the menu builds the rows for it (toggles, sliders, dropdowns,
buttons). It saves them per game, and they show up in search. A small working example:

```js
// game: *
// slow motion for any Unity game

var p = props([
    { type: "bool",  key: "on",    label: "Slow Motion", default: false },
    { type: "float", key: "speed", label: "Game Speed", min: 0.1, max: 1, default: 0.5, decimals: 2 },
    { type: "button", label: "Normal Speed", onClick: function () { p.on = false; notify("back to normal"); } },
]);

var Time = Il2Cpp.domain.assembly("UnityEngine.CoreModule").image.class("UnityEngine.Time");
var original = Time.method("get_timeScale").invoke();

onFrame(function () {
    // runs every frame on Unity's main thread
    Time.method("set_timeScale").invoke(p.on ? p.speed : original);
});

onDisable(function () {
    Time.method("set_timeScale").invoke(original);   // put the game back when the plugin is switched off
});
```

What a plugin gets:

- `props(defs)`: settings rows. Types are `bool`, `int`, `float`, `select`, `button` and `label`. Read the values as `p.<key>`.
- `onFrame(fn)`: runs every frame on the main thread.
- `onDisable(fn)`: runs when the plugin is switched off. Timers stop and hooks are removed automatically.
- `tab(fn)`: draw your own rows with `ui.*` under the generated ones.
- `log(msg)` and `notify(msg)`: write to the plugin's log, or show a toast in the headset.
- `Il2Cpp`: [frida-il2cpp-bridge](https://github.com/vfsfitvnm/frida-il2cpp-bridge), patched for the game. `Interceptor` and timers are there too.
- `plugin.gun`: the shared aim gun (looks are set in Settings > Gun).

**Plugins > Hot Reload (dev)** reloads a plugin as soon as you save it. If the plugins folder is empty, the menu writes
`example_plugin.js` there, a fuller template that uses every row type.

## Features

| Tab | What it does |
|---|---|
| **Games** | Every installed game, found automatically. Pick one, set the delay, **Launch + inject** / **Inject now** / **Unload**. No-root: **Patch + install**. |
| **Plugins** | Turn plugins on / off per game. The `// game:` line decides which ones each game gets, same rules as `vrfrida.py`. |
| **Store** | Plugin store from the public store repo. Official plugins update themselves. **Go back** returns to the version before the last update. Cards say when your game is newer than the version a plugin was tested on. Community plugins show a warning before every install and update. You can also upload plugins for review. |
| **Menu Look** | Edits the selected game's `imgui_plugins/settings.json`: theme, size, background, pattern, laser, pointer, sounds, saving. Live preview using the menu's own colors and textures. |
| **Log** | Injector + menu console for the game. **Updates** lives here (self-update from GitHub Releases). |
| **Info** | *questfetch* (neofetch for the headset), a copyable debug report, and crash reports (tombstones, crash buffer, the patched game's own log). |
| **Logcat** | Every line the game writes (Unity, Normcore, its own Java code), saved to `logs/<pkg>-logcat.txt`. While it records, the game page also gets the FPS, heat and GPU load of every run. |
| **Sound packs** | Packs of soundboard clips made by users: listen, get, or upload your own (reviewed before they show up). |
| **Mic** | System-wide soundboard (root): plays sounds into the mic for party chat and every game's voice chat. |
| **Tools** | Root toolbox, [details below](#tools-root). |
| **Customize** | How the app itself looks, sounds and feels, [details below](#customize). |

### Auth spoof
Spoofs root in `com.oculus.appsafety` (same hooks as `~/thing.sh`) so games that check device integrity at startup
still authenticate on a rooted headset. On by default per game. `Launch + inject` / `Inject now` arm it automatically.
A detached root watcher injects the eternalized spoof (`assets/appsafety_spoof.js`) whenever appsafety (re)spawns, so
it survives game restarts. Buttons: `Spoof appsafety now` / `Stop auth spoof`. Log: `logs/appsafety.log`.

### Customize
Everything is saved in the `applook` pref and has a default, so old installs just pick up the new extras.

- **Themes**: Auto, Meta blue, UXpatcher, Violet, Rose, Emerald, Sunset, Ocean, Crimson, Gold, Mono, or any custom hue.
  Each one comes in **Dark**, **AMOLED black** or **Light**.
- **Layout**: navigation rail on the left or right, or tabs on the top or bottom; labels on or off; UI size; corner roundness; font.
  **Scale with window** makes everything bigger or smaller with the window (off by default).
- **Animated background**: aurora, particles (they lean toward your pointer), waves, synthwave grid, your own picture
  (App background > Wallpaper, the colors can follow it), or the synced menu background. Strength and speed sliders.
- **Motion**: press / enter animations, on or off, with a speed slider.
- **Sounds**: 20 UI sounds (click, tab, toggle on/off, open/close, copy, delete, success, error, notify, whoosh...) in
  **7 packs**: Soft (marimba), Glass (bells), Wood (plucked), Minimal, Sci-fi, Bubble, Retro 8-bit. They are made at
  runtime by `UiSfx.java` (no audio files). Tabs play notes on a pentatonic scale and each sound varies a little in pitch,
  so repeats don't get annoying. Volume slider, hover sounds optional.
- **Cursors**: dot, ring, crosshair, arrow, reticle or diamond, with size, color (accent / white / tertiary / rainbow) and
  an optional trail. The cursor grows over buttons and ripples when you click.
- **Hide Quest pointer** (root): hides the system's own cursor over vrfrida's panel, so you only see the custom one.
  `shellagent/vrshell_cursor.js` is injected into `vrshell` and sets the cursor scale to 0 on vrfrida's panel only. A
  root watcher re-injects it after a shell restart. It is tied to vrshell internals, so a new Horizon OS build may break it.
- **Setup**: the first launch setup (root, file access, look, first game) again.
- **Boot screen**: orbit, glitch, pulse or off. Tap to skip.
- **Style codes**: **Copy style code** / **Paste style code** shares a whole look as a `vrstyle:` string.

### Tools (root)
- **VR runtime**: refresh rate, CPU / GPU level, render resolution, fixed foveation. These apply to apps started
  afterwards and reset on reboot.
- **Device**: Wi-Fi ADB on `:5555`, proximity sensor off, SELinux toggle, screenshot to `/sdcard/vrfrida/captures/`.
- **Quest tweaks**: from [FreeXR's safe-root-things](https://github.com/FreeXR/safe-root-things): Dock / Navigator switch, navigator fog,
  panel resizing, unlimited panels, bar under apps, report button, LED and more. Only the ones your Horizon OS version has show up.
- **Headset info**: software, screen, memory, storage wear, controller batteries, Wi-Fi, heat, starts.
- **Live stats** (temperatures, charging watts, clocks, GPU load, fan), **battery health** (capacity left, charge cycles), **charge limit** (70 / 80 / 90%), restart only the Quest menus, soft reboot.
- **Controllers**: pair, unpair, reconnect. **Network and privacy**: internet kill switch (home network keeps working), block Meta servers, stop telemetry, always allow USB file transfer.
- **System**: minimum fan speed, lock the boot partitions against writes, dogfood hub.
- **Root modules**: turn on / off, remove, install a `.zip`. **Apps**: install an APK, open, disable, uninstall.
- **Shell+**: installs Shell+ (bundled, from `../shellplus`) and [UX Patcher](https://github.com/Lumince/Quest-UX-Patcher) (downloaded), opens Shell+, or removes it again. Also installs [Dock Editor](https://github.com/Lumince/DockEditor) (downloaded): pick the dock's pinned apps, root only, works without Shell+. **Use vrfrida's colors** copies the app's colors into Shell+, and it tells you when Shell+ stopped loading into an app that kept crashing.
- **Selected game**: force stop, clear cache, process info.
- **Storage**: usage per folder + cleanup.
- **Root shell** with output.

### App Look
App theme = the selected game's menu (theme + background follow whatever game you pick), UXpatcher (its bg / accent /
text colors through the menu's colorsFromRGB), or any menu theme with the app's own background.
The app is drawn like UniversalMenu: same themes, widgets and animated backgrounds (spiral, sky, blossoms, night sky,
aurora, ..., character pattern). `gen_menu_assets.py` runs the menu's own theme + background code in frida at
build time and saves the colors / generated textures into the apk, so it stays in step with UniversalMenu.ts.

`NOLIB=1 ./build.sh` makes `vrfrida-emu.apk` without frida-inject, for checking the ui on an x86_64 emulator.

## No-root mode (Frida Gadget)
Same patch as `../nonroot/patch_apk.py`, done on the headset (`NoRoot.java`, `ApkPatch.java`, `ElfPatch.java`):
- every apk of the game (base + splits) is copied raw (no recompressing, ~seconds per GB) and re-signed with
  `patchkey/` (apksig from build-tools, dexed into the app). **Keep `patchkey/`**: repatching with the same key installs
  as an update and keeps the game's data; a new key means uninstalling again.
- added to `lib/arm64-v8a/`: `libfrida-gadget.so` (`dl/frida-gadget.so`, official 17.27.0), its config, `libvrfrida-loader.js.so`
  and `libvrfrida-agent.js.so` (bridge + this game's plugins embedded + menu, built at patch time).
- `libmain.so` gets `libfrida-gadget.so` as a DT_NEEDED (new segment for the grown .dynamic/.dynstr, made from PT_NOTE).
- mod libs (`/sdcard/vrfrida/libs/<pkg>/*.so`, game page > Native libs) can go in too, with the menu or alone ("Libs only", no Frida):
  `libmain.so` then needs `libvrfrida-libs.so` (`native/libs_loader.c`) instead, which loads them and calls their `JNI_OnLoad`,
  then loads Gadget if the menu is in. Log: `Android/obb/<pkg>/vrfrida-libs.log`.
- the loader waits for libil2cpp.so + Menu Delay, then loads the first readable of: `Android/data/<pkg>/files/frida/menu.js`
  (PC kit `--push-only`), `/sdcard/vrfrida/agents/<pkg>.gadget.js` (**Update mods** writes it; only if the game can read /sdcard),
  the copy in the apk.
- first install: confirm dialog → OBB moved aside → system uninstall dialog → system install dialog → OBB back.
  Needs "Install unknown apps" allowed for vrfrida (the app opens that page).
- games with `extractNativeLibs=false` (uncompressed libs) get a warning: Gadget may not find its config there.

## App updates (GitHub Releases)
Log tab -> Updates: set `owner/repo` (default from `update_repo.txt` at build time), Check for updates / Update. After an update a popup shows its release notes once; without root a new version also gets a popup (Update / Later). The switch for the anonymous stats is there too.
The app also checks by itself every 6 h. A release tag `v<N>` newer than the installed versionCode with a `vrfrida.apk`
asset gets offered; the apk must be signed with `vrfrida.keystore` (checked before installing). A `menu.js` asset
replaces `/sdcard/vrfrida/menu.js` only if it's newer than the local one. The repo must be public.
    ./release.sh "what changed"     # bumps version.txt, builds, gh release create v<N> vrfrida.apk menu.js

## Build / install
    ./build.sh              # -> vrfrida.apk  (no gradle: aapt2 + javac + d8 from ~/Android/Sdk)
    ./build.sh install      # build + adb install -r
    python ../vrfrida.py --sync   # push the latest menu, plugins, sounds, patterns, bridges to /sdcard/vrfrida

The apk also carries a copy of the menu, plugins, patterns and sounds from build time, unpacked on first run
(only into empty folders), so it works even if you never run --sync.

`build.sh` also compiles `shellagent/vrshell_cursor.js` with frida-compile (it bundles `frida-java-bridge`; `npm install`
runs there the first time) into `assets/vrshell_cursor.js`.

## What lives where on the headset
| Path | What |
|---|---|
| `/sdcard/vrfrida/menu.js` | compiled UniversalMenu.ts (from --sync; else the copy bundled in the apk) |
| `/sdcard/vrfrida/plugins/` | all plugins; the `// game:` line picks which get copied into each game (same rules as vrfrida.py) |
| `/sdcard/vrfrida/store/sounds/<id>/` | downloaded sound packs |
| `/sdcard/vrfrida/sounds/`, `sounds/<pkg>/` | any audio. converted on the headset (MediaCodec) to 24 kHz mono wav in `.sound_cache/` |
| `/sdcard/vrfrida/patterns/` | menu background patterns |
| `/sdcard/vrfrida/wallpapers/` | your own pictures for the app background and the menu's Wallpaper background |
| `/sdcard/vrfrida/bridges/<pkg>/` | patched bridge + meta.json. same format as Mods/bridges, rebuilt on the headset when the game updates |
| `/sdcard/vrfrida/agents/<pkg>.js` | bridge + menu in one file (what frida-inject loads) |
| `/sdcard/vrfrida/logs/<pkg>.log` | injector + menu console output (shown in the app) |
| `/sdcard/vrfrida/store/` | store plugins + `installed.json` (`--sync` never touches it) |
| `/sdcard/vrfrida/captures/` | screenshots from the Tools tab |
| `/sdcard/vrfrida/logs/vrshell_cursor.log` | Hide Quest pointer agent log |

## How it works
- bridge: Java port of il2cpp-scan + il2cpp-patch (`Bridge.java`), byte-identical output to the toolkit.
  Games that export real `il2cpp_*` names get the plain bridge.
- inject: a detached root shell (`run/<pkg>.sh`) waits for the game pid, sleeps the delay, runs
  `frida-inject -p PID -s agents/<pkg>.js -R v8`. It outlives the app (Quest pauses 2D apps when a game opens).
  **Unload menu** kills it, which unloads the script.
- `dl/frida-inject` is the official frida 17.24.3 android-arm64 release, packed as `lib/arm64-v8a/libfrida-inject.so`.
- `test/run.sh` checks the parts that need no headset (crash causes, FPS report, plugin rollback). Run `./build.sh` once first
- signing key: `vrfrida.keystore` (keep it, or updates need an uninstall first).
