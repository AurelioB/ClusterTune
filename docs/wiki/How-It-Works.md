# How ClusterTune works

What happens behind the app's screens, for the curious and for anyone debugging a device. Each section links to the research notes and device test results behind it.

## Privileged access

Android apps can't change CPU or GPU frequencies themselves. ClusterTune starts a small privileged host through one of two execution methods:

| Method | How |
| --- | --- |
| **PServer** | The firmware's PServer service on AYN and Retroid devices (except the Odin 2 Mini). ClusterTune uses it only to launch its host. |
| **Root** | `su` from any root manager |

Detection tries PServer first, then root. The host discovers the CPU policies, frequency steps, governors and GPU, and applies every change as one validated, verified operation. Notes: [execution methods and the PServer protocol](https://github.com/AurelioB/ClusterTune/blob/main/docs/execution-methods-plan.md).

## App detection

App profiles, Auto Tune, the HUD and app pickers need to know which app is on screen. The privileged host listens for Android's task-change notifications, so ClusterTune needs neither Accessibility nor Usage Access.

* **When it checks:** visible apps are checked after those events, and on startup, reconnects, and screen or display changes. Apps are never polled in a loop.
* **Dual-screen devices:** each screen's visible app is detected.
* **Recent-app sorting:** the past week's usage history is read through the host when the app list is loaded or refreshed.

Details: [privileged app detection](https://github.com/AurelioB/ClusterTune/blob/main/docs/privileged-app-detection-2026-10-15.md).

## Frequency ranges and governors

* **Stock minimum.** A minimum at **Stock** keeps the system's automatic floor. An explicit minimum replaces it.
* **Default governor.** **Default** releases ClusterTune's governor override and restores the governor it found before, unless another privileged tool changed it since.
* **Where settings are kept.** Ranges and governors are saved in profiles, custom app assignments, and exports, and are reapplied after sleep and on boot. Profiles from older versions keep Stock minimums and default governors.
* **App assignments inherit.** While an assigned app is on screen, any minimum left at **Stock** or governor left at **Default** follows the normal profile. An inherited minimum above the app's maximum is dropped.
* **The Stock profile** restores normal maximums, releases explicit minimums, and restores the governors ClusterTune changed.

Details: [frequency ranges and governors](https://github.com/AurelioB/ClusterTune/blob/main/docs/frequency-ranges-governors-2026-10-23.md).

## Minimum-frequency protection

Some system services overwrite CPU minimums. On compatible devices, ClusterTune protects the minimum it sets for an underclock, or the lowest supported floor when the minimum is automatic, by making the frequency control read-only for everything else.

* **Requirements:** a root-owned privileged host, supported CPU frequency controls, and permission to manage them. It isn't tied to particular device models or firmware.
* **Release:**
  * Returning a cluster to a Stock maximum with an automatic minimum releases the protection, and the system can choose its minimum again.
  * An explicit minimum stays protected, even with a Stock maximum.
* **No replays.** ClusterTune never replays a minimum it observed, since that could be a temporary boost.
* **Independent boosts still work:** input boosts and similar system features can still raise the effective minimum.
* **Lifetime:**
  * Protection stays active while ClusterTune runs in the background, including after you close its window.
  * It is released when ClusterTune's process ends or the host is stopped.
  * If the host is killed, its replacement restores the original permissions when ClusterTune reconnects. A reboot also resets them.

Details and device results: [minimum-frequency research](https://github.com/AurelioB/ClusterTune/blob/main/docs/minimum-frequency-research-2026-10-02.md#production-integration).

## Background activity

ClusterTune does nothing on a timer while a fixed profile is applied: there is no recovery poll and no watchdog.

* **Firmware resets:** if firmware restores a protected control's original permissions, the next intentional profile change takes it back.
* **Auto Tune:** samples frame rates only while it's enabled and running.
* **Host cleanup:** the host keeps a session timeout so it can clean up after a client that stalls. No timer runs while the host is idle.
* **One notification:** background features share the notification *ClusterTune is tuning your clusters*. It stays while app detection, an overlay, the HUD, sleep monitoring, or boot restoration is active.

Details: [permission repair and session timeouts](https://github.com/AurelioB/ClusterTune/blob/main/docs/profile-reset-recovery-2026-10-15.md).

## History

History records profile changes and the events that explain them: relevant app switches, sleep and wake, boot, Auto Tune starting and stopping, service connections, and failures. It keeps up to the number of entries set in Settings, and a repeated identical failure is recorded once until things recover.

Recording adds no timers and no extra hardware reads. **Share** exports the kept entries as a text file, created only when you ask. Details: [event history](https://github.com/AurelioB/ClusterTune/blob/main/docs/event-history-2026-10-16.md).

## External API

Other apps, ADB and automation apps reach ClusterTune through a content provider, a broadcast receiver and a Tasker plugin. All three lead to the same request handling. See the [API overview](API).
