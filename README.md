<h1>
  <img src="docs/app-icon.svg" alt="" width="48" align="left">
  ClusterTune
</h1>

![GitHub Downloads (all assets, all releases)](https://img.shields.io/github/downloads/AurelioB/ClusterTune/total)
![GitHub Release](https://img.shields.io/github/v/release/AurelioB/ClusterTune)

[![Support me on Ko-fi](https://img.shields.io/badge/Support_me_on_Ko--fi-FF5E5B?style=for-the-badge&logo=ko-fi&logoColor=white)](https://ko-fi.com/J3J518XVKR)

ClusterTune underclocks Android gaming handhelds so they run cooler, quieter, and longer on a charge. Apply a ready-made profile or tune the CPU and GPU yourself, and let ClusterTune switch profiles for each game automatically.

> [!WARNING]
> Changing CPU or GPU limits can affect stability, performance, temperature, and battery life. Start with tested values and use **Stock** to restore normal limits.

> [!NOTE]
> **AYN Thor performance overlay:** it can show **3.19 GHz** while the CPU is actually running below **1 GHz**. ClusterTune keeps low frequencies available under light load, so this firmware bug shows up often. Check CPU-Z's per-core readings before assuming underclocking has failed. See [issue #32](https://github.com/AurelioB/ClusterTune/issues/32).

## Why underclock?

Many games don't need the full speed of a handheld's processor. Lowering the limits can reduce heat, fan noise, and battery drain, and games limited by the GPU may also gain thermal headroom. Underclocking doesn't undervolt the processor, and **Stock** puts everything back.

## What you can do

* **Apply a profile:** start from the bundled Small, Medium, or Large Underclock profiles, or make your own.
* **Set CPU speed ranges:** a two-handle slider for each CPU cluster (a group of cores) sets its lowest and highest speed.
* **Cap the GPU** on supported devices.
* **Choose governors,** which decide how the processor picks a speed within its range, wherever your device offers a choice.
* **Switch automatically:** a profile for each game, a separate profile while the screen is off, and your last profile restored after a reboot.
* **Change profiles mid-game** from a Quick Settings tile or by swiping in from the left edge.
* **Try Auto Tune** (experimental): give a game a target frame rate, and ClusterTune keeps its clocks as low as that allows.
* **Check History** to see when profiles changed and why.
* **Automate it** with Tasker, MacroDroid, Automate, or ADB commands.
* **Back up and share** profiles with import and export.

## Does it work on my device?

You need Android 12 or later, and either:

* **An AYN or Retroid handheld.** ClusterTune uses the PServer service built into their firmware, so no root is needed. The exception is the Odin 2 Mini, which needs root.
* **A rooted device.** Any root manager that provides `su` works.

ClusterTune doesn't need Accessibility or Usage Access.

Ready-made Small, Medium, and Large Underclock profiles are included for:

| Device | Processor |
| --- | --- |
| AYN Thor | QCS8550 (Snapdragon 8 Gen 2) |
| AYN Odin 3 | CQ8725S |
| Retroid Pocket Duo | CQ7790S |

Other devices with the same processor usually get them too. On any other device, start from **Stock** and create your own profiles.

## Install

1. Download `ClusterTune-vX.Y.Z.apk` from the [latest release](https://github.com/AurelioB/ClusterTune/releases/latest).
2. Open it. Android may ask your browser or file manager for permission to install apps.

Updating keeps your profiles and settings. ClusterTune can check for new versions itself: see **Settings → Updates**. To install them from the app, turn on **Install downloaded updates** there.

## Getting started

1. **Open ClusterTune.** It looks for PServer, then root. Approve the `su` request if your root manager asks.
2. **Allow the access it asks for:**
   * **Overlay access** lets the Quick Settings controls and the edge picker appear over games.
   * **Notifications** show a status notification while automation runs in the background.
3. **Apply a profile** by tapping its circle, or tap **New profile** to make your own.

To edit a profile, tap its sliders icon:

* **Maximum handle:** caps the cluster's speed. All the way right is **Stock**.
* **Minimum handle:** sets a speed floor. All the way left is **Stock**, which keeps the system's automatic minimum. Most profiles leave it there.
* **Governor:** keep **Default** unless you know you want a different one.
* **GPU:** has its own maximum slider.

Not sure what to pick? If your device has the bundled profiles, start with **Medium Underclock**, play for a while, and adjust from there. **Stock** always undoes everything.

## Automatic switching

* **A profile for each game:** in **Apps**, choose a game and give it a profile or custom values. ClusterTune applies them while the game is on screen and switches back when you leave. On dual-screen devices, it follows the apps on both screens.
* **Sleep profile:** in **Settings → Automation**, turn on **Use sleep profile** to save battery while the screen is off.
* **After a reboot:** **Apply last profile after boot**, also in **Settings → Automation**.
* **Quick Settings tile:** add it from **Settings → Quick access**, and choose what a tap does: open the quick tuner, pick a profile, cycle through profiles, or open the app.
* **Left-edge picker:** turn on **Left-edge profile picker** in Settings, then swipe in from the left edge during a game. You can adjust the handle's size, position, and visibility.

### Auto Tune (experimental)

Turn on **Enable autotune settings (experimental)** in Settings, then set a target FPS for a game in its **Auto Tune** tab. ClusterTune lowers CPU and GPU limits while the game keeps that frame rate, and raises them as soon as it falls short. For the best results, also cap the game's frame rate at the same value. See [Auto Tune](https://github.com/AurelioB/ClusterTune/wiki/Auto-Tune) for details and limits.

## Automation apps and ADB

ClusterTune works with automation apps such as Tasker, MacroDroid, and Automate, and with ADB commands from a computer. For example, you can apply a lighter profile when the battery runs low, or cap the GPU while charging.

Nothing can control ClusterTune without your approval. The first time an app or ADB tries, ClusterTune asks *Allow … to control ClusterTune?*. You can change your answers any time in **Settings → App access**.

Guides: [Tasker plugin](https://github.com/AurelioB/ClusterTune/wiki/Tasker-Plugin) · [ADB command line](https://github.com/AurelioB/ClusterTune/wiki/Command-Line) · [all guides](https://github.com/AurelioB/ClusterTune/wiki)

## Screenshots

Taken on an AYN Odin 3.

| Profiles | Profile editor |
| --- | --- |
| <img src="docs/screenshots/main-app.png" alt="Profiles list with the live frequencies" width="420"> | <img src="docs/screenshots/profile-editor.png" alt="Profile editor with CPU range sliders and governor menus" width="420"> |

| Quick tuner over the home screen | Settings |
| --- | --- |
| <img src="docs/screenshots/quick-tuner-overlay.png" alt="Quick tuner overlay opened from Quick Settings over the home screen" width="420"> | <img src="docs/screenshots/settings.png" alt="Settings" width="420"> |

## Troubleshooting

* **"No execution method found":** check that your device has PServer, or that your root manager grants `su` to ClusterTune. Then tap **Auto detect** in **Settings → Execution**.
* **The controls don't appear over games:** allow **Overlay access** in **Settings → Permissions & access**.
* **A game doesn't switch profiles:** check its assignment in **Apps**, and make sure notifications for ClusterTune are allowed.
* **"App automation needs attention":** ClusterTune lost its connection for detecting apps. It retries on its own. If the message keeps coming back, check **Settings → Execution** and your device's battery or background restrictions for ClusterTune.
* **Auto Tune stops while a game is open:** check its status card. Some firmware doesn't provide the frame-rate or GPU readings Auto Tune needs.
* **Clocks look wrong in a performance overlay:** see the AYN Thor note above, and compare with CPU-Z.

Still stuck? Open a [GitHub issue](https://github.com/AurelioB/ClusterTune/issues) with your device model, Android version, and whether you use PServer or root. **History → Share** creates a text file of recent changes and errors that you can attach. Please leave out private data.

Curious about what happens behind the scenes? [How ClusterTune works](https://github.com/AurelioB/ClusterTune/wiki/How-It-Works).

## License and credits

ClusterTune is free and open source under the [MIT License](LICENSE). Version 1.4.0 and earlier were released under GPLv2 and keep that license. Third-party components and earlier contributions are credited in the [third-party notices](THIRD_PARTY_NOTICES).

Thanks to [Mau0x80](https://github.com/Mau0x80) for contributing and testing the QCS8550 Small Underclock frequency values.

The project was inspired by the [Odin 3 CPU Underclock](https://github.com/TheOldTaylor/Odin3-CPU-Underclock) scripts and the original idea shared by Reddit users [u/twoohfive205](https://www.reddit.com/user/twoohfive205/) and [u/JoaozaoS](https://www.reddit.com/user/JoaozaoS/).

Want to build ClusterTune or contribute? See [CONTRIBUTING.md](CONTRIBUTING.md).

## AI assistance disclosure

AI assistance was used while building this project. I reviewed the code throughout development and understand how the app works and what it does.
