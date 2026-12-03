<h1>
  <img src="docs/app-icon.svg" alt="" width="48" align="left">
  ClusterTune
</h1>

![GitHub Downloads (all assets, all releases)](https://img.shields.io/github/downloads/AurelioB/ClusterTune/total)
![GitHub Release](https://img.shields.io/github/v/release/AurelioB/ClusterTune)

[![Support me on Ko-fi](https://img.shields.io/badge/Support_me_on_Ko--fi-FF5E5B?style=for-the-badge&logo=ko-fi&logoColor=white)](https://ko-fi.com/J3J518XVKR)

ClusterTune underclocks Android handhelds. Set a frequency range for each CPU cluster, cap the GPU, choose governors, and let profiles switch automatically for each game, while the screen is off, or from Quick Settings.

> [!WARNING]
> Changing CPU or GPU limits can affect stability, performance, temperature, and battery life. Start with tested values and use **Stock** to restore normal limits.

> [!NOTE]
> **AYN Thor performance overlay:** it can show **3.19 GHz** while the CPU is actually running below **1 GHz**. ClusterTune keeps low frequencies available under light load, so this firmware bug shows up often. Check CPU-Z's per-core readings before assuming underclocking has failed. See [issue #32](https://github.com/AurelioB/ClusterTune/issues/32).

## Why underclock?

Lower CPU limits can reduce power use, heat, fan noise, and battery drain. Games limited by the GPU may also gain thermal or power headroom. Frequency limits don't undervolt the CPU.

## Features

* **CPU frequency ranges:** a two-handle slider for each CPU cluster sets its minimum and maximum.
* **GPU limit:** a maximum frequency for supported GPUs.
* **Governors** for each CPU cluster and the GPU, wherever the device offers a choice.
* **Profiles** you can create, reorder, import, and export. Supported processors come with bundled presets, and **Stock** undoes everything.
* **App profiles:** a profile or custom values that apply while an app is on screen, on either screen of dual-screen devices.
* **Sleep and boot:** a separate profile while the screen is off, and your last profile restored after a reboot.
* **Quick access:** a Quick Settings tile, and an optional left-edge swipe that opens profiles over the current game.
* **Auto Tune** (experimental): lowers clocks for as long as a game keeps a target frame rate.
* **History** of profile changes and why they happened, shareable as a text file.
* **External API:** control ClusterTune over ADB, from Tasker-style automation apps, or from other apps. Each one needs your approval.
* **Update checks** against GitHub releases, if you want them.

## Compatibility

ClusterTune needs Android 12 or later and one of these ways to change frequencies:

| Method | Devices |
| --- | --- |
| **PServer** | AYN and Retroid devices with the built-in PServer service, except the Odin 2 Mini |
| **Root** | Any device whose root manager provides `su` |

ClusterTune tries PServer first, then root; you can change this in **Settings → Execution**. Without either, nothing can be tuned. Accessibility and Usage Access are not needed: app detection also runs through PServer or root.

Bundled presets (Small, Medium, and Large Underclock) exist for these processors:

| Processor | Found in, for example |
| --- | --- |
| QCS8550 (Snapdragon 8 Gen 2) | AYN Thor |
| CQ8725S | AYN Odin 3 |
| CQ7790S | Retroid Pocket Duo |

On other devices, start from **Stock** and create your own profiles.

## Install

Download the APK from the [latest release](https://github.com/AurelioB/ClusterTune/releases/latest) and open it. Android may ask your browser or file manager for permission to install apps.

To update from inside the app, use **Settings → Updates**. Turning on **Install downloaded updates** lets ClusterTune hand downloaded APKs to Android's installer.

## Getting started

1. **Open ClusterTune.** It looks for PServer, then root; approve the `su` request if your root manager asks.
2. **Grant the access it lists:**
   * **Overlay access** for the Quick Settings controls and the edge picker over games.
   * **Notifications** for the status shown while overlays and automation run in the background. They share one notification, *ClusterTune is tuning your clusters*.
3. **Apply a profile**, or tap **New profile** to make your own.

In the profile editor:

* **Maximum handle:** caps the cluster. All the way right is **Stock**.
* **Minimum handle:** sets a floor. All the way left is **Stock**, which keeps the system's automatic minimum.
* **Governor** menus appear where the device offers a choice. **Default** keeps the system's governor.
* **GPU:** has its own maximum slider.

The **Stock** profile restores normal maximums, minimums, and governors.

## Automation

* **App profiles:** in **Apps**, give an app a profile or custom values. ClusterTune applies them while the app is on screen and switches back when you leave. Anything an assignment leaves at Stock or Default follows your normal profile.
* **Sleep and boot:** **Use sleep profile** and **Apply last profile after boot**, in **Settings → Automation**.
* **Quick Settings tile:** choose what a tap does: quick tuner, profile picker, cycle profiles, or open the app. With Auto Tune enabled, it can also toggle the Performance HUD.
* **Left-edge profile picker:** swipe in from the left edge to pick a profile for the current app. The handle's size, position, and opacity are adjustable.
* **Auto Tune** (experimental): turn on **Enable autotune settings (experimental)** in Settings, then set a target FPS for an app in the overlay's **Auto Tune** tab. ClusterTune lowers CPU and GPU ceilings while the app holds that frame rate, and raises them as soon as it falls short. See [Auto Tune](https://github.com/AurelioB/ClusterTune/wiki/Auto-Tune) for how it works and its limits.

## Scripts, automation apps, and other apps

ClusterTune has an external API. Use it from a computer over ADB, from automation apps such as Tasker, MacroDroid, or Automate, or from your own app:

```sh
adb shell sh /sdcard/Android/data/com.aure.clustertune/files/clustertune profile apply medium
adb shell sh /sdcard/Android/data/com.aure.clustertune/files/clustertune tuning set cpu.max=2GHz gpu.max=600
```

Like a root manager, ClusterTune asks *Allow … to control ClusterTune?* the first time something uses it, and keeps your answers under **Settings → App access**. The [wiki](https://github.com/AurelioB/ClusterTune/wiki) has guides for the [command line](https://github.com/AurelioB/ClusterTune/wiki/Command-Line), the [Tasker plugin](https://github.com/AurelioB/ClusterTune/wiki/Tasker-Plugin), and [app developers](https://github.com/AurelioB/ClusterTune/wiki/Java-Library).

## Screenshots

Taken on an AYN Odin 3.

| Main app | Profile editor |
| --- | --- |
| <img src="docs/screenshots/main-app.png" alt="Profiles list with the live frequencies" width="420"> | <img src="docs/screenshots/profile-editor.png" alt="Profile editor with CPU range sliders and governor menus" width="420"> |

| Quick tuner overlay | Settings |
| --- | --- |
| <img src="docs/screenshots/quick-tuner-overlay.png" alt="Quick tuner overlay opened from Quick Settings over the home screen" width="420"> | <img src="docs/screenshots/settings.png" alt="Settings" width="420"> |

## Troubleshooting

* **No execution method found:** make sure PServer is available or that your root manager provides `su`, then run detection again from **Settings → Execution**.
* **No profile controls over games:** allow **Overlay access**.
* **An app doesn't switch profiles:** check its assignment in **Apps**, the execution method, and **Notifications**.
* **App automation needs attention:** app detection lost its connection to PServer or root. ClusterTune retries on its own; if this keeps happening, check the execution method and Android's background restrictions for ClusterTune.
* **Auto Tune stops while a game is open:** check its status card. Some firmware doesn't expose the frame statistics or GPU readings Auto Tune needs.

For help, open a [GitHub issue](https://github.com/AurelioB/ClusterTune/issues) with your device model, Android version, and execution method. **History → Share** exports recent profile changes, connection events, and errors as a text file you can attach. Please leave out private data.

[How ClusterTune works](https://github.com/AurelioB/ClusterTune/wiki/How-It-Works) explains app detection, minimum-frequency protection, and what runs in the background.

## Build and test

Gradle provisions JDK 21 for its daemon; you need Android SDK 34. The app compiles to Java 17 bytecode.

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./gradlew :app:connectedDebugAndroidTest   # device tests; CI runs them on an API 31 emulator
```

The debug APK is written to `app/build/outputs/apk/debug/`.

| Module | Contents |
| --- | --- |
| `app` | ClusterTune |
| `api-contract` | The external API's dependency-free Java contract |
| `test-apps` | [Letter apps and an API test client](test-apps/README.md) for repeatable app-switching, dual-screen, and API tests; not part of ClusterTune |

## License and attribution

ClusterTune is distributed under the [MIT License](LICENSE). Third-party libraries,
the bundled Material Symbols font, and the Gradle wrapper retain their own licenses;
see [third-party notices](THIRD_PARTY_NOTICES). License texts and notices are also
included in the APK under `assets/licenses/`. Dependency notice resources, when
supplied, are retained in `META-INF/`.

Earlier revisions were distributed under GPLv2 and used RootExec code from
[O2P Tweaks](https://github.com/FeralAI/o2ptweaks.app) by FeralAI, originally from
[jdsp4rp5](https://github.com/kokoko3k/jdsp4rp5.app) by kokoko3k. That implementation
has been replaced with a launch-only PServer client using the documented
[firmware protocol](docs/execution-methods-plan.md#pserver-protocol-and-implementation-provenance).
The license change applies to this revision onward; earlier releases and historical
source revisions retain their original licensing.

Thanks to [Mau0x80](https://github.com/Mau0x80) for contributing and testing the
QCS8550 Small Underclock frequency values.

The project was inspired by the [Odin 3 CPU Underclock](https://github.com/TheOldTaylor/Odin3-CPU-Underclock) scripts and the original idea shared by Reddit users [u/twoohfive205](https://www.reddit.com/user/twoohfive205/) and [u/JoaozaoS](https://www.reddit.com/user/JoaozaoS/).

Unless explicitly stated otherwise, contributions submitted for inclusion in
ClusterTune are offered under the project's MIT License. Preserve the license and
attribution of any third-party material included in a contribution.

## AI assistance disclosure

AI assistance was used while building this project. I reviewed the code throughout development and understand how the app works and what it does.
