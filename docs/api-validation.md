# External API validation history

How the external API was verified, change by change. User and developer documentation lives in the [project wiki](https://github.com/AurelioB/ClusterTune/wiki/API); its source is in [`docs/wiki/`](wiki/).

Entries are kept as written at the time, so older ones use older names. With the `resource.verb` naming, `get_api_info`, `list_profiles`, `get_capabilities`, `get_current`, `apply_profile`, `set_values`, `list_app_assignments`, `set_app_assignment` and `clear_app_assignment` became `api.info`, `profile.list`, `device.get`, `state.get` plus `tuning.get` (the former `normal` section), `profile.apply`, `tuning.set`, `app.list`, `app.set` and `app.clear`; the `expected_revision` extra became `if_revision`, and the notification paths `profiles` and `app_assignments` became `profile` and `app` (saved-settings changes moved from `state` to `tuning`).

## Implementation references

- [Android ContentProvider.call and its required method-level permission checks](https://developer.android.com/reference/android/content/ContentProvider#call(java.lang.String,%20java.lang.String,%20android.os.Bundle))
- [Locale plugin and Tasker plugin extensions (TaskerPlugin.java)](https://tasker.joaoapps.com/code/TaskerPlugin.java)
- [Android's content command implementation](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/cmds/content/src/com/android/commands/content/Content.java)

## Validation (2026-10-23)

- Debug app, Android test APK and separate API client APK build successfully. Full JVM suite: **606 passed**, including 13 API tests covering validation, partial updates, Stock/explicit-lowest minimums, a hidden Stock ceiling/boost minimum, readback fields and authorization. Android lint: **0 errors** (56 existing warnings).
- Full API 34 emulator run: **100 passed**, **30 device/opt-in tests skipped**, no failures. This includes four production-provider tests for Bundle/JSON responses, version/argument errors and unsupported data paths; the other tests cover existing app UI and backend behavior.
- A separate installed client (UID 10195) was denied before permission grant, allowed after both `pm grant` and Android's normal request-permission dialog, and denied again immediately after revocation. Tapping Don't allow also denied access. All 15 exposed provider probe operations returned denial or no data when ungranted. [Permission dialog screenshot](research/external-api-2026-10-23/permission-dialog-dark.png). (The permission has since been replaced by [app access approval](https://github.com/AurelioB/ClusterTune/wiki/API#access).)
- Real ADB shell calls (UID 2000) and the optional helper reached discovery, returned structured errors for malformed settings, and correctly reported unavailable privileged tuning for current settings/profile applies. [Captured results](research/external-api-2026-10-23/emulator-api-results.txt).

No physical device was used. The emulator cannot verify actual privileged CPU/GPU changes: mutation validation uses a fake backend, while the existing host transaction tests verify frequency/governor application and rollback against an in-memory filesystem. Successful API-driven hardware changes through PServer/root, real governor availability, OEM boost interactions and automation handoffs still need testing on a supported device when it is available.

## Validation (2026-11-28)

Covers the saved-normal partial updates, explicit persistence result, conditional writes, unavailable reasons, status fields, change notifications and app assignments.

- Full JVM suite: **639 passed**, including 34 `ExternalApiServiceTest` cases (saved-normal base after a cold process and during Auto Tune, Stock repair of invalid saved state, revisions/conflicts, extras, inherited-value `unsupported` errors, readback/revision responses, unavailable reasons, status fields, every assignment type and its validation), 6 `ExternalApiManualApplyTest` cases (`persistence_failed`, `superseded` before and after the write, lock-held revision precondition, `apply_failed`, best-effort History/tile work), 4 `ExternalApiShellTest` cases for the broadcast entry point, and real-shell governor-name write tests. Host governor tests now use a fake filesystem that enforces the real numeric-only `Write` rule. Android lint: **0 errors** (56 existing warnings).
- API 36 emulator, `ClusterTuneApiProviderTest`: **6 passed**, none skipped. This includes the Bundle path for extras, unavailable reasons, all unsupported provider data paths, and a real `set_app_assignment`/`clear_app_assignment` round trip that delivered an `app_assignments` change notification.
- Real ADB shell calls (UID 2000) and the updated helper returned `unavailable` with `reason: no_execution_method`, rejected `expected_revision` on a read method, accepted `--extra expected_revision:s:…` on `apply_profile`, and stored, listed and cleared an assignment.

The emulator results above cannot verify hardware writes; see the Odin 3 results below.

## Hardware validation (2026-11-28, AYN Odin 3)

Android 15, PServer, two CPU policies (0 and 6), Adreno GPU. A release build signed with the production key was installed over ClusterTune 1.4.0 (data kept). Every call went through ADB (UID 2000) using the broadcast entry point, because this firmware has no `content` command. The full call/sysfs log is kept outside the repository.

- Discovery, capabilities, profiles, `get_current` and assignments returned `available: true` and `execution_method: pserver`.
- A stale `expected_revision` returned `conflict` with the current revision and left sysfs unchanged. The current revision applied Small Underclock (sysfs maxima 2745600/3072000 kHz). Retrying with the old revision returned `conflict`.
- A partial `set_values` for policy 6 kept policy 0 at the saved 2745600 kHz. During an app override (live policy 0 at 1785600 kHz), a partial update for policy 6 still saved policy 0 as 2745600 kHz.
- An explicit 960000 kHz minimum applied and was reported as `requested_min_khz`; `null` restored the lowest floor.
- CPU governor `schedutil` applied, was reported live and in `normal`, and `null` restored `walt`. Before the `HostMutation.WriteName` fix, every governor change failed in the privileged host with `invalid numeric value`, in the UI as well as the API.
- A GPU governor not advertised by the device was rejected with `invalid_argument` before any write. An Auto Tune assignment returned `unsupported` while the experimental setting was off.
- A Settings → Large Underclock assignment applied 1785600/1958400 kHz when Settings took focus (`effective.source: app`) and restored the saved settings on Home without changing `normal.revision`. The assignment was then cleared.
- Medium Underclock was restored with a conditional write; the saved revision returned to its original value (`7e5f24cdc5c80ef4`) and sysfs maxima/governors matched the starting state.

### Follow-up run (same day): governors and Auto Tune

- Governors: different governors on both policies in one call (`schedutil`/`conservative`), and governor + minimum + maximum together on policy 6, all applied and were reported in `requested_governor` and `normal`. After `am force-stop` of ClusterTune, the privileged host restored the owned governors and minimum, and a partial update that did not mention governors kept both governors and the minimum.
- The first call after that restart returned `unavailable` with `reason: host_unavailable` and the host's startup error while the previous host was being replaced; the next call, about three seconds later, succeeded.
- A custom assignment with a governor (`powersave`, 1785600 kHz on policy 0) applied while its app was focused and restored the saved governors and maxima after Home. At that time, policies without their own minimum or governor ran at Stock minimum and the Default governor during the app; they now keep the normal settings (see the inheritance run below).
- Auto Tune: with the experimental setting enabled through ClusterTune's Settings screen, an Auto Tune assignment (target 30 FPS) for the letter test app rendering every frame stepped policy 0 from 2400000 to 556800 kHz (its floor), policy 6 from 2438400 to 1689600 kHz and the GPU from 1100 to 734 MHz while holding about 60 FPS, with each step reported through `status`/`reason`. While the app first rendered no fresh frames, Auto Tune held the ceilings and reported `waiting_for_frames`/`frame_data_stale`.
- A partial `set_values` during that session stopped Auto Tune and saved policy 0 as 2400000 kHz and the GPU as 1100 MHz, not Auto Tune's temporary 556800 kHz and 734 MHz; the governors and minimum were kept. Auto Tune stayed paused for that app.
- Afterwards the assignment was removed, the Auto Tune setting turned back off, the test app uninstalled, and Medium Underclock restored to the original revision.

## Hardware validation (2026-11-29, Retroid Pocket Duo)

Android 16, Moorechip CQ7790S (three CPU policies 0/3/7, Adreno 722), PServer, dual display. ClusterTune was not installed before; a release build was installed fresh, tested through the ADB broadcast entry point (this firmware also has no `content` command), then uninstalled.

- The new CQ7790S Small, Medium and Large bundled profiles were listed as `bundled` and each applied exactly (sysfs maxima matched the profile on all three policies).
- Assignment inheritance, with normal settings of Medium plus `schedutil`/1017600 kHz on policy 0 and `conservative`/1459200 kHz on policy 7: a custom assignment that only set policy 3 (`powersave`, 1497600 kHz) kept the normal governors and requested minimums on policies 0 and 7 while the app was focused.
- A Large profile assignment inherited the normal governors, kept the policy 0 floor and dropped a 1766400 kHz normal floor on policy 7 because Large caps that policy at 1651200 kHz. Home restored the normal settings each time.
- This firmware holds the effective minimum at the maximum, so requested minimums were checked through `requested_min_khz` rather than sysfs.
- Stock then released every requested minimum and governor and restored Stock maxima and `walt`; after uninstalling, no ClusterTune process remained and the minimum nodes were writable again.

Not covered: root execution.

## App access and plugin validation (2026-11-29, API 36 emulator)

- JVM (660 passed in total): access decisions for ClusterTune/root/shell, allowed, denied, unknown, unidentified and shared-UID callers; decision changes keeping last use and the plugin key; plugin key checks; request deduplication, expiry and cap; the waiting first call (allow, deny, unanswered, concurrent `access_pending`) (`AppAccessTest`); plugin settings round trip and validation, result variables, and completion-intent targets (`PluginProtocolTest`). Android lint: 0 errors (56 existing warnings).
- Instrumentation (10 passed: 6 provider, 4 `PluginFireReceiverTest`): an allowed host's action runs and returns Tasker variables through the completion intent and records last use; a forged key, a denied host and a removed host get `access_denied`; incomplete settings get `invalid_argument`; a completion intent addressed to ClusterTune is not delivered.
- By hand, with the API test client as a separate app (UID 10224): its first provider call posted the notification (Android blocked the dialog from the background); tapping it opened the dialog, and **Allow** completed the waiting call. A second call was answered without asking. Settings → **App access** listed the app; switching it to Denied made calls return `access_denied` and unsupported entry points throw `SecurityException`. In the plugin editor, the denied app saw the "not allowed" message; after **Remove**, the editor asked first, then saved "Apply profile: Stock" with a hidden key. Firing it returned `unavailable` (no PServer/root on the emulator) with `%errmsg` and the failure result code; a forged key returned `access_denied`; a saved "Remove an app assignment" action returned `ok`. Denying the host stopped its action and allowing it again restored it with the same key.
- ADB approval (same emulator, fresh install; JVM 661 passed with ADB's decision tests, lint unchanged): the first `adb shell content call` blocked and posted "ADB shell wants to control ClusterTune"; the dialog showed the ADB wording, and **Allow** completed the call. The broadcast fallback then worked without asking. Settings listed **ADB shell** first; switching it off made both `content call` and `am broadcast` return `access_denied`; **Remove** returned it to "Asks on first use"; switching it on before the next command let that command run without a question. After clearing ClusterTune's data, a first `am broadcast` asked through the notification and **Don't allow** returned `access_denied` to the waiting broadcast and to a later `content call`.

Not tested: real Tasker, MacroDroid and Automate setups, and the dialog opening directly while ClusterTune is on screen.

## Command line and short arguments (2026-11-29, AYN Odin 3)

- JVM (685 passed): short settings parsing, units with MHz default, snapping (maximums down, minimums up, clamped), per-policy overrides of `cpu.*`, assignment restrictions and profile name matching (`ShortArgumentsTest`); service integration of names, snapped writes and short assignments; command-line parsing, exit codes, output formatting, `am broadcast` reply parsing and the launcher script (`ClusterTuneCliTest`). Lint unchanged.
- On the Odin 3 (release build over the previous one): the update published the launcher in ClusterTune's app storage without opening the app; read commands answered in about 0.3–0.4 s; applying the active profile by name and a CPU ceiling that snapped to its saved step worked; an ambiguous name, an unknown policy, a malformed frequency, a missing package, an unknown command and a stale revision each gave the expected error and exit status. The saved settings were restored to their starting revision afterwards.

## Resource-based method names (2026-11-29)

- JVM (687 passed): every service test on the new names; `state.get` without saved settings and `tuning.get` with them; each bare resource returns the same data as its read method; unknown names list the valid ones; `if_revision` is rejected on reads; command-line `resource verb`, dotted and bare forms, with usage errors for an unknown verb. Lint unchanged (0 errors, 56 warnings).
- API 36 emulator: `ClusterTuneApiProviderTest` and `PluginFireReceiverTest`, 10 passed, including the assignment round trip that delivers an `app` change notification.
- Odin 3 (release build): `state`, `tuning`, `profile`, `api` and `profile.list --json` answered; `profile apply medium` and `tuning set cpu6.max=2.3GHz gpu.max=600` applied (both values snapped and reported); an ambiguous name, a resource with an unknown verb (exit 2) and a stale `--if-revision` failed as expected. Raw `am broadcast` calls with `method tuning` and `method profile.apply` plus `if_revision` gave the same results as the command line. Medium Underclock was re-applied afterwards; the saved revision returned to `7e5f24cdc5c80ef4`.

## Request objects and JSON errors (2026-11-30)

- JVM (692 passed): a request object applies exactly like the same method, argument and extras (including snapping and `if_revision`), accepts a JSON object `arg` for `tuning.set`, and rejects malformed objects, unknown fields, nested requests, object arguments for other methods and an outer `if_revision` before the host is touched; `api.info` names the request method. Command line: `--request` inline and from stdin, its reply formatted by the requested method, conflicts with commands and `--if-revision`, and `--json` printing usage and unreachable failures as JSON on stdout. Lint unchanged.
- Odin 3 (release build): a request object from stdin through `adb shell` (`tuning`), `profile.apply` with the current `if_revision` (applied, revision unchanged), a stale `if_revision` (`conflict` as JSON, exit 1), an unknown request field (`invalid_argument`), `frobnicate --json` (`usage_error` as JSON, exit 2), and a raw `am broadcast` with `method request`. The saved revision stayed `7e5f24cdc5c80ef4`.
