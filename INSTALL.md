# Installing vrfrida

> [!IMPORTANT]
> **Rooting your headset? Install vrfrida BEFORE you root.** If you root first, vrfrida may not show up in SukiSU Nova's list.
>
> Already rooted and it's missing? [Reboot your headset, then root again](#vrfrida-isnt-in-the-sukisu-list).

Only download vrfrida from the [official releases page](https://github.com/idiotthemodder/vrfrida-quest/releases/latest).
Reuploads can be old or changed.

**Don't want to root?** Do steps 1 and 2, then go to [Without root](#without-root).

## 1. Turn on developer mode

1. Make a free developer account at [developers.meta.com](https://developers.meta.com/horizon/).
2. In the Meta Horizon app on your phone, open your headset's settings and turn on **Developer mode**.
3. Connect the headset to your PC with a USB cable, put it on and allow **USB debugging**.

## 2. Install vrfrida

1. Download [vrfrida.apk](https://github.com/idiotthemodder/vrfrida-quest/releases/latest/download/vrfrida.apk) on your PC.
2. Install it one of these ways:
   - **SideQuest:** use its button for installing an APK file from your computer, then pick `vrfrida.apk`.
   - **adb:** run `adb install vrfrida.apk`
3. In the headset, check that vrfrida is in your app library. Look under **Unknown Sources** if you don't see it.

If you're going to root, don't open it yet.

## 3. Root the headset with tiramisu

[tiramisu](https://github.com/justbytee/tiramisu) works on the latest Horizon OS, on Quest 2, Quest Pro, Quest 3 and Quest 3S. It's made by
other people, not by vrfrida, and you use it at your own risk.

### Install the two apps

1. Check again that vrfrida is **already installed**.
2. Install these the same way you installed vrfrida:
   - `tiramisu.apk` from the [tiramisu releases page](https://github.com/justbytee/tiramisu/releases/latest)
   - `LightningLauncher.apk` from the [Lightning Launcher releases page](https://github.com/threethan/LightningLauncher/releases/latest)

### Turn on wireless debugging

tiramisu has its own button for opening the developer settings, but it's broken right now. Use Lightning Launcher instead.

1. Make sure the headset is connected to Wi-Fi.
2. Open **Lightning Launcher** and pick **Android Settings** from its app list. The app info page for Settings opens.
3. Press **Open settings** on that page (it may just say **Open**) to get into the real settings.
4. Go to **System**, then **Developer options**.
5. Turn on **Wireless debugging** and allow it for your network.
6. Press the words **Wireless debugging** to open its page, then press **Pair device with pairing code**.

Leave that popup open. It shows a 6-digit code, and an address like `192.168.1.20:37123`. The **pairing port** is the number after the
`:`, so `37123` in this example. The code and port change every time you open the popup.

### Pair and root

1. Open **tiramisu** next to the settings window, without closing the popup.
2. Put in the pairing port and the 6-digit code, then pair.
3. When it says it's connected, press **Root**.
4. Wait a few minutes. The headset does a soft reboot by itself, so the screen can go black for a bit. Don't hold the power button or
   restart it yourself.
5. When you're back in your home, **SukiSU Nova** should be in your app library.

> [!NOTE]
> A full restart or a dead battery removes root. Turn **Wireless debugging** back on, open tiramisu and press **Root** again. If it says
> it isn't paired anymore, do the pairing again too.

## 4. Give vrfrida root

1. Open **SukiSU Nova** and go to **Superuser**.
2. Find **vrfrida** and allow it.
3. Open **vrfrida** and press **Get started**.
4. On **Give it access**, Root should say **Found**. If it doesn't, press **Check again**.
5. If **Files** isn't allowed yet, press **Allow** next to it.
6. Pick your colors and a game, and you're done.

## 5. Open the menu in a game

1. Pick a game in vrfrida and press **Launch + inject**.
2. Wait about 15 seconds after the game starts.
3. Hold **Y** on your left controller until the menu opens.

Always start the game from vrfrida. If you open it from the Quest library, the menu won't load.

Plugins for each game are in the **Store** tab.

## Without root

vrfrida can put the menu into the game itself.

> [!WARNING]
> The first patch uninstalls the store version of the game. Anything saved only on the headset is deleted, like offline progress
> and settings. Things saved to your online account stay.

1. Open vrfrida and press **Get started**. Root will say **Not found**, which is fine.
2. Allow **Files** and **Installing apps**.
3. Pick a game, press **Patch + install** and accept the uninstall and install popups.
4. Open the game, wait about 15 seconds, then hold **Y** on your left controller.

After you change plugins, or when the store updates the game, patch it again.

## Problems

### vrfrida isn't in the SukiSU list

This usually means vrfrida was installed after rooting.

1. Leave vrfrida installed and **reboot the headset**.
2. The reboot removed root, so [turn on wireless debugging](#turn-on-wireless-debugging) and press **Root** in tiramisu again.
3. Open SukiSU Nova, go to **Superuser** and allow vrfrida.

### Root says "Not found"

Check that you rooted again since the last full restart and that vrfrida is allowed in SukiSU Nova under **Superuser**. Then fully close
vrfrida and open it again.

### tiramisu doesn't pair

- Keep the pairing popup open while you type. Closing it makes the code and port stop working.
- Use the port from the **popup**, not the one on the Wireless debugging page behind it. They're different.
- Open the popup again to get a new code and port, then retry.

### tiramisu says this boot already ran root

Restart the headset, turn **Wireless debugging** back on, then press **Root** again.

### The menu doesn't open in the game

- Start the game with **Launch + inject**, not from the Quest library.
- Give it more time. Games with long loading screens need a higher **Menu Delay**, which is on the game's page.
- Look at the **Logs** tab in vrfrida for errors.

### vrfrida closes right after opening

Install the newest release. If it still closes, [open an issue](https://github.com/idiotthemodder/vrfrida-quest/issues) with your
headset model, Horizon OS version, vrfrida version and how you rooted.
