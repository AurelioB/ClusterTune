# Auto Tune

Auto Tune is experimental. You give an app a target frame rate, and ClusterTune looks for the lowest CPU and GPU maximum frequencies that still hold it. If the app falls short, the clocks go back up.

## Turning it on

Auto Tune is off by default. Turn on **Enable autotune settings (experimental)** in Settings to show:

* the **Auto Tune** tab in app-profile dialogs and the overlay;
* the **Performance HUD** option for the Quick Settings tile.

Turning the setting off hides both, closes an open HUD, and stops any active tuning, restoring frequencies as usual. Saved Auto Tune assignments are kept but stay inactive until you turn the setting on again. If the tile was set to open the HUD, it opens the quick tuner meanwhile; turning the setting back on restores the HUD choice.

## Setting a target

Open the overlay's **Auto Tune** tab for an app and move the target slider. ClusterTune tunes while that app owns the focused window, and Quick Settings shows the active target.

* **The slider stops at the display's refresh rate.** It follows the current refresh mode of the display showing the app, so on a device switching between 60 and 120 Hz, Auto Tune never chases frames the panel can't show.
* **Saved targets are portable.** A saved target can be any positive FPS. At runtime ClusterTune uses the lower of the target and the display's current refresh rate, without rewriting what you saved.
* **The target is a floor, not a limiter.** For the best efficiency, also set the game's own frame-rate cap to the same value.

Assignments can also be set from the [API](API-Methods#appset) with `autotune=FPS`.

## What it changes

* **Before starting**, Auto Tune applies your saved normal profile's minimums and governors once, if needed.
* **While running**, it only lowers or raises maximum-frequency ceilings. It never touches minimums or governors, and never goes above the ceilings of your saved normal profile.
* **On three-cluster processors** it recognises with confidence, it leaves the efficiency cluster at its normal setting and tunes the performance cluster, the prime cluster, and the GPU. On one- or two-cluster devices, or when the layout is ambiguous, every CPU cluster can be tuned.
* **When the session ends**, it restores only the ceilings and permissions it still owns.

Decisions are based on frame performance and CPU/GPU load. Temperature readings are only observed, not acted on: the device's own thermal management stays in charge of protection and throttling.

## When it waits, pauses, or stops

* **Menus and loading screens** that produce no new frames make Auto Tune wait; it resumes when rendering does.
* **Reductions are checked** for regressions before they stick, while shortfalls raise the ceilings straight away.
* **Applying a profile manually** pauses Auto Tune for the current app. It can start again once the focused app or its assignment changes.
* **Firmware overrides:**
  * A ceiling restored to a recognised hardware Stock value doesn't stop Auto Tune; its next step applies its own ceilings again.
  * A lower or unknown override, or a permission change, stops the session.
* **An OEM performance mode** holding a minimum above Auto Tune's ceiling can keep that cluster pinned at the ceiling while it's busy.

## Several apps or screens

CPU and GPU ceilings apply to the whole device. In multi-window or dual-screen use, the focused Auto Tune app owns the session; fixed assignments for apps on other screens don't constrain it.

## Requirements and troubleshooting

* **Frame statistics:** Auto Tune needs SurfaceFlinger frame statistics. Some firmware doesn't expose usable frame statistics or GPU readings.
* **Background activity:** Auto Tune samples frame rates and applies changes in a single loop, and only while it's enabled and running.
* **If it stops while a game is open,** check its status card. When reporting an issue, include the frame backend and error it shows; [`state.get`](API-Methods#stateget) reports the same details in its `auto_tune` field.
