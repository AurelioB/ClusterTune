# ClusterTune

ClusterTune controls CPU frequency ranges, GPU frequency limits and supported frequency governors on Android handhelds. See the [README](https://github.com/AurelioB/ClusterTune#readme) for installation, setup and the app itself.

> [!WARNING]
> Changing CPU or GPU limits can affect stability, performance, temperature and battery life. Start with tested values and use **Stock** to restore normal limits.

## Controlling ClusterTune from other apps, scripts and automations

ClusterTune has an external API. Every way of using it reaches the same methods with the same arguments and results:

| You want to… | Use | Page |
| --- | --- | --- |
| Control it from a computer over ADB | The built-in `clustertune` command line | [[Command line|Command-Line]] |
| Automate it in Tasker, MacroDroid or Automate | ClusterTune's action plugin | [[Tasker plugin|Tasker-Plugin]] |
| Call it from your own Android app | `ContentResolver.call` with the contract library | [[Java library|Java-Library]] |
| Understand access, naming, errors and the settings syntax | The API overview | [[API overview|API]] |
| Look up one method's arguments and reply | The method reference | [[API methods|API-Methods]] |

A quick taste, over ADB:

```sh
adb shell sh /sdcard/Android/data/com.aure.clustertune/files/clustertune profile apply medium
adb shell sh /sdcard/Android/data/com.aure.clustertune/files/clustertune tuning set cpu6.max=2.4GHz gpu.max=600
```

The same two requests from an app:

```kotlin
contentResolver.call(uri, "profile.apply", "medium", null)
contentResolver.call(uri, "tuning.set", "cpu6.max=2.4GHz gpu.max=600", null)
```

Nothing changes clocks without your approval: ClusterTune asks "Allow *App* to control ClusterTune?" the first time an app, an automation app or ADB uses it, and remembers the answer under **Settings → App access**.

ClusterTune's privileged setup (PServer or root) must already work; the API uses it, and cannot grant root access or bypass Android's restrictions.
