# External API (version 1)

ClusterTune exposes one standard Android `ContentProvider.call` interface for apps and ADB, plus a Locale/Tasker action plugin for automation apps such as Tasker, MacroDroid and Automate. It lists profiles, applies a named profile, reads the live limits/governors and the saved normal settings, lists supported settings, applies custom settings, and manages per-app assignments (saved profile, custom values or Auto Tune). It does not open ClusterTune, show a toast, or add a service, timer, or polling loop. Optional change notifications reuse Android's `ContentObserver` mechanism.

- Authority: `com.aure.clustertune.api`
- URI: `content://com.aure.clustertune.api`
- Access: the user allows each app once, like a root manager (see [App access](#app-access-and-android-clients))
- CPU frequencies: integer **kHz**. GPU frequencies: integer **Hz**.

CPU IDs identify Linux frequency policies: groups of cores sharing frequency controls and a governor. Obtain IDs, core membership, choices and profile IDs from this device; do not assume three policies or specific governor names.

## Client contract

Every public name and value (authority, method names, extras, reply keys, error codes and notification URIs) is defined once in [`ClusterTuneApi.java`](../api-contract/src/main/java/com/aure/clustertune/api/contract/ClusterTuneApi.java), in the dependency-free `api-contract` module. ClusterTune itself and the repository's API test client use the same file. A client app can:

- copy that single Java file into its sources (it has no dependencies and works from Java or Kotlin), or
- depend on the module: `./gradlew :api-contract:publishToMavenLocal` publishes `com.aure.clustertune:api-contract:1.0.0` to the local Maven repository. No public repository is configured.

```kotlin
val reply = contentResolver.call(
    Uri.parse(ClusterTuneApi.URI), ClusterTuneApi.Method.GET_CURRENT, null,
    Bundle().apply { putInt(ClusterTuneApi.Extra.API_VERSION, ClusterTuneApi.VERSION) },
)
if (reply?.getBoolean(ClusterTuneApi.Result.OK) == true) {
    val current = JSONObject(reply.getString(ClusterTuneApi.Result.DATA)!!)
}
```

Names and values never change within an API version.

## App access and Android clients

There is no Android permission to request. ClusterTune identifies every caller by its real Binder UID and asks the user the first time an app calls, the way Magisk or KernelSU ask about root:

- ClusterTune itself and root (UID 0) are always allowed; root could change the clocks directly anyway.
- ADB is asked about like an app, as "ADB shell", the first time a command arrives over USB or wireless debugging (see [ADB](#adb-and-a-short-on-device-command)). It can also be allowed in advance under **App access** in Settings.
- An app the user allowed is allowed; an app the user denied gets `access_denied` and nothing runs. ClusterTune does not ask again until the user removes the app under **App access** in Settings.
- An app ClusterTune has not seen before: its first call asks "Allow *App* to control ClusterTune?" with the app's icon and package name. Android does not let a background app open a dialog, so unless ClusterTune is on screen the question arrives as a high-importance notification; tapping it opens the dialog. That call **waits for the answer** (up to 60 seconds) and then runs, or returns `access_denied`. Other calls from the app while the question is open, and a call whose question was not answered in time, return `access_pending` without running; the notification stays until the question expires.

Several apps can share one UID; the caller is allowed if any of them is allowed. Package names, claimed UIDs, URI grants and extras cannot grant access.

Declare package visibility so Android lets the client reach the provider:

```xml
<queries>
    <provider android:authorities="com.aure.clustertune.api" />
</queries>
```

Run calls on a worker thread, for example with `withContext(Dispatchers.IO)`. Provider calls are synchronous: the first one can wait for the user, and starting or reconnecting the privileged host can take time. Treat `access_pending` as "ask the user to answer ClusterTune's question, then try again". ClusterTune's privileged setup must already work. The API uses its saved PServer/root choice and existing host connection path; it cannot grant root access or bypass Android/SELinux restrictions.

```kotlin
val reply = withContext(Dispatchers.IO) {
    contentResolver.call(
        Uri.parse("content://com.aure.clustertune.api"),
        "list_profiles",
        null,
        Bundle().apply { putInt("api_version", 1) }
    ) ?: error("ClusterTune returned no reply")
}
if (!reply.getBoolean("ok")) {
    error("${reply.getString("code")}: ${reply.getString("message")}")
}
val profiles = JSONObject(reply.getString("data")!!).getJSONArray("profiles")
val profileId = profiles.getJSONObject(0).getString("id")

// Later, on a worker thread:
val applied = contentResolver.call(
    Uri.parse("content://com.aure.clustertune.api"),
    "apply_profile",
    profileId,
    null
)
```

Access is checked afresh for every request, so a change under **App access** applies to the next call. Settings lists every app that asked, allowed or denied, with its last use; the switch changes the decision and **Remove** forgets the app, so it is asked again on its next call. History records every decision.

`call` is the sole data interface. Query/insert/update/delete, file access, batches, MIME types and other provider data methods expose no app data. They throw `SecurityException` for callers that are not allowed (without asking) and otherwise `UnsupportedOperationException`. Android may turn a failed MIME lookup into `null` at the client.

### Change notifications

Register a `ContentObserver` on `content://com.aure.clustertune.api` with `notifyForDescendants = true` instead of polling. Notifications carry no data: re-read with the matching method.

| URI | Signalled when |
| --- | --- |
| `…/state` | Any successful CPU/GPU apply (manual, API, app profile, sleep, boot), a change to the saved normal settings, or Auto Tune starting, stopping or changing target. Individual Auto Tune ceiling steps and firmware-initiated changes are not signalled. |
| `…/profiles` | A profile is created, edited, deleted or reordered. |
| `…/app_assignments` | An app assignment changes or the Auto Tune setting is toggled. |

Observing requires no approval; the signals reveal only that something changed. Observers are registered with Android, not ClusterTune, and add no ClusterTune work.

## Methods and responses

Every reply is an Android `Bundle` with these fields:

| Key | Type | Meaning |
| --- | --- | --- |
| `api_version` | Int | `1` |
| `ok` | Boolean | Whether the operation succeeded |
| `code` | String | `ok`, or an error code below |
| `message` | String | Explanation on failure; not intended for parsing |
| `data` | String | A JSON object; on failure `{}` or failure details such as `reason` or `revision` |

Accepted extras: the optional integer `api_version: 1`, and the optional string `expected_revision` for `apply_profile` and `set_values` only. Unknown extras, unsupported versions or misplaced revisions fail explicitly. Read methods take `arg = null`. Method names are case-sensitive. Clients should tolerate new response fields. Profiles can be named for convenience, but apps should store IDs, because users can rename profiles. Failures may include fields in `data` (for example `reason` for `unavailable`, `revision` for `conflict` and `matches` for `ambiguous_profile`).

| Method | `arg` | JSON in `data` |
| --- | --- | --- |
| `get_api_info` | null | Version, methods, frequency units, accepted extras, notification URIs; no hardware access |
| `list_profiles` | null | Availability fields, `profiles` in the UI's order, including Stock when CPU policies are known |
| `get_capabilities` | null | Availability fields, CPU policy IDs/cores, valid frequency lists, Stock reference frequencies, available governors, optional GPU |
| `get_current` | null | Live limits, effective governors, requested overrides, matching fixed profile, saved normal settings and `revision`, effective owner, Auto Tune and app-detection status |
| `apply_profile` | A profile ID or name (see [Profile names](#profile-names)) | `applied: true`, requested profile identity, verified maximum-limit readback, new `revision` |
| `set_values` | Settings in the [short form or JSON](#custom-settings) | `applied: true`, `profile: null`, verified maximum-limit readback, new `revision`, and `adjusted` when a short-form value was snapped |
| `list_app_assignments` | null | `auto_tune_enabled`, `app_detection`, `assignments` |
| `set_app_assignment` | An assignment in the [short form or JSON](#app-assignments) | The stored `assignment`, `app_detection` status, and `adjusted` when a short-form value was snapped |
| `clear_app_assignment` | A package name | `removed`: whether an assignment existed |

Availability fields are `available`, `unavailable_reason` and `execution_method` (`pserver`, `root` or null). `available: false` means the privileged host could not be used or there are no tunable CPU policies. Discovery can still list stored profiles and any readable policy information. Reads of live current settings and all CPU/GPU mutations fail with `unavailable` in this state; its `data` contains `reason`, `execution_method` and `host_error`. Reasons are `no_execution_method` (neither PServer nor root works), `host_unavailable` (a method was found, but the privileged host could not be started or queried; `host_error` explains why when known) and `no_cpu_policies`.

`list_profiles` returns each profile as:

```json
{
  "id": "example-profile-id",
  "name": "Example profile",
  "source": "user",
  "cpu": [{"id": 0, "min_khz": 600000, "max_khz": 1500000, "governor": "performance"}],
  "gpu": {"max_hz": 550000000, "governor": null}
}
```

Numbers/governors here are examples only. A profile's null minimum means **Stock**, a null governor means **Default**, and a null GPU maximum leaves that maximum unchanged. Applying a profile applies all its declared controls; omitted controls return to Stock/Default through the existing ownership/recovery logic. `source` is `user`, `bundled` or `virtual` (Stock).

CPU capabilities contain `id`, `cores`, `min_khz` and `max_khz` arrays, `stock_min_khz`, `stock_max_khz` and a `governors` array. The Stock minimum reference is the lowest advertised candidate; the legacy automatic Stock mode can choose a different accepted candidate if firmware rejects it. GPU capabilities contain `max_hz`, `stock_max_hz`, `governors`, or are null when unavailable. No GPU minimum setter is exposed in version 1. An empty governor list means that governor cannot be selected through this API. Stock maxima may be above the highest selectable frequency advertised by firmware; the API accepts that Stock alias.

`get_current` reports effective `min_khz`, `max_khz` and `governor` for each CPU, plus `requested_min_khz` and `requested_governor`. The requested fields are the overrides this ClusterTune process last applied; after ClusterTune's process restarts they are null until the next apply, so use `normal` for the saved request. GPU reports `max_hz`, `governor` and `requested_governor`. These are frequency limits, **not instantaneous clock speeds**. Firmware boosts can make the effective minimum higher than a requested minimum. A missing/unreadable field is null.

`profile` is `{ "id": "…", "name": "…" }` only when the live settings match a known fixed profile; it is null for custom/unrecognized settings or active Auto Tune. A matching profile can differ from the most recently selected normal profile while app/sleep automation is active.

`get_current` also contains:

- `execution_method`: `pserver`, `root` or null.
- `normal`: the saved normal settings that ClusterTune restores after app, sleep and Auto Tune overrides, resolved exactly as those restores resolve them: `revision`, `profile` (null for custom values), `cpu` entries with `min_khz`/`max_khz`/`governor`, and `gpu` with `max_hz`/`governor`.
- `effective`: who owns the applied settings, as ClusterTune last recorded it: `source` (`normal`, `app`, `combined`, `sleep`, `manual` or `stock`), `id`, `name` and contributing `packages`; null before ClusterTune records one.
- `auto_tune`: `enabled` (the experimental setting), `active`, `target_fps` and the tuned `package` while active, plus diagnostics from the latest session: `status` (for example `waiting_for_frames`, `optimizing`, `monitoring`, `stopped`), `reason` (for example `frame_data_stale`, `efficiency_trim`, `healthy_at_floor`), `measured_fps`, `frame_backend` and a human-readable `message`. Include these when reporting an Auto Tune problem.
- `app_detection`: `connected` and the last connection `error`. App assignments and Auto Tune only act while app detection is connected.

### Profile names

`apply_profile` and assignments accept a profile ID, its exact name ignoring case (`medium underclock`), or a unique start of the name or of one of its words (`medium`, `large u`, `stock`). If several profiles match, the call fails with `ambiguous_profile` and lists them in `data.matches`; nothing is guessed. No match fails with `profile_not_found`, listing the profile names.

## Custom settings

Pass settings as `arg` to `set_values`, in the short form or as a JSON object. It is a partial update to the **saved normal settings** reported by `get_current.normal`, not to whatever happens to be applied live. Live values can be temporary Auto Tune ceilings or an app/sleep override; building on them would save those temporary values as the normal settings.

### Short form

```text
cpu6.max=2.4GHz gpu.max=600 cpu.gov=schedutil cpu0.min=stock
```

- Settings are `TARGET.FIELD=VALUE`, separated by spaces or commas. Targets: `cpuN` (policy ID from `get_capabilities`), `cpu` (every policy; a `cpuN` setting overrides it) and `gpu`. Fields: `max`, `min` (CPU only) and `gov`.
- Frequencies are **MHz** unless they carry a unit: `2.4GHz`, `2400`, `2400MHz`, `2400000kHz` and `2400000000Hz` are the same. `stock` selects the Stock maximum or Stock minimum mode; a governor of `default` releases the override. Both are the JSON `null`.
- Frequencies snap to a supported step: **maximums down, minimums up**, so a requested ceiling is never exceeded and a requested floor never undercut. Values beyond the range use its last step. Each moved value is reported in `adjusted`, for example `{"setting":"gpu.max","requested":"600","applied_hz":525000000}` (`applied_khz` for CPU).
- Everything else is identical to JSON: the result is translated into the JSON request below and validated the same way.

### JSON

```json
{
  "cpu": [
    {"id": 0, "min_khz": 600000, "max_khz": 1500000, "governor": "performance"}
  ],
  "gpu": {"max_hz": 550000000, "governor": null}
}
```

- Omitted policies, fields and domains keep their saved normal values. Invalid or missing saved settings resolve to Stock, and an unset GPU value resolves to the Stock GPU ceiling, matching ClusterTune's own normal restores.
- `min_khz: null` selects Stock minimum mode. An explicit lowest numeric minimum remains an explicit protected floor.
- `max_khz: null` selects that CPU's Stock maximum. `max_hz: null` selects the GPU's Stock maximum.
- `governor: null` selects Default, releasing ClusterTune's override and restoring the governor it originally replaced when it still owns that setting.
- Supplied values must be positive integers and appear in the device's relevant capability list (or its Stock maximum alias). Minimum must not exceed maximum. Unknown IDs, unknown fields, duplicate CPU IDs, unsupported governors and GPU requests without GPU support are rejected with `invalid_argument` before applying anything. Values are rejected rather than silently rounded or clamped.
- A saved profile whose own values or controls are no longer supported by this device fails with `unsupported` from `apply_profile`, because the caller did not supply those values.
- A request must contain at least one setting. There can be at most 64 CPU entries, and `arg` is limited to 32,768 characters. Discovery replies are limited to 262,144 characters.

Changes use the same serialized manual-apply path as the UI. A fixed apply preempts active Auto Tune, saves the normal settings for subsequent restores, and records the apply in existing History/logging. It does not create a saved preset or disable app/sleep automation; a later app switch, sleep/wake or other authorized control action can change the active settings normally. No toast is shown for API calls.

Mutation success contains the maxima read back and verified by the host, and the new `revision`. Use `get_current` to read effective minimums/governors afterward.

### Conditional writes and retries

`get_current.normal.revision` identifies the saved normal settings. Pass it as the `expected_revision` string extra to `apply_profile` or `set_values`; ClusterTune compares it under the same lock that serializes every apply, and fails with `conflict` (with the current `revision` in `data`) instead of writing if anything changed the saved settings in between. This makes a retry after a lost IPC reply safe: if the first call succeeded, the retry fails with `conflict` rather than applying twice. `set_values` is always conditional on the saved settings it was built from, even without the extra, so concurrent changes are never silently overwritten.

Errors include `access_denied`, `access_pending`, `unknown_method`, `invalid_argument`, `unsupported_version`, `profile_not_found`, `ambiguous_profile`, `unsupported`, `unavailable`, `conflict`, `apply_failed`, `superseded`, `persistence_failed`, `operation_failed`, and `response_too_large`. The two access codes are described under [App access](#app-access-and-android-clients). `persistence_failed` means hardware was updated but the normal settings could not be saved; `superseded` can also follow a hardware write when a newer manual request (from the UI or API) replaced it. Read `get_current` after either. Validation errors make no tuning request; actual write failures use the host's existing rollback and verification behavior. Work after a successful write (History, Quick Settings refresh) never turns that success into a failure.

## App assignments

App assignments make ClusterTune apply settings while an app is visible, exactly like the app-profile dialog: a saved profile, custom values, or an Auto Tune FPS target. Each package has at most one assignment; `set_app_assignment` replaces it, so repeating a call is safe.

Short form: the package, then a profile, short-form settings, or `autotune=FPS`:

```text
com.example.game medium
com.example.game cpu6.max=2.4GHz gpu.max=607 cpu6.gov=schedutil
com.example.game autotune=60
```

Short-form assignment values snap like `set_values` (custom maximums only to real firmware steps). `stock` and `default` are rejected there, because leaving a setting out already keeps the normal one. JSON:

```json
{"package": "com.example.game", "profile_id": "example-profile-id"}
{"package": "com.example.game", "auto_tune": {"target_fps": 60}}
{"package": "com.example.game", "custom": {
  "cpu": [{"id": 4, "max_khz": 1800000, "min_khz": null, "governor": null}],
  "gpu": {"max_hz": 550000000, "governor": null}
}}
```

- Exactly one of `profile_id` (an ID or [name](#profile-names)), `custom` or `auto_tune` is required. The package must be installed and visible to ClusterTune (launcher apps); ClusterTune itself cannot be assigned. The label always comes from Android.
- `auto_tune.target_fps` is 1–1000 and requires **Enable autotune settings (experimental)** in ClusterTune Settings; otherwise the call fails with `unsupported`. As in the UI, the runtime target never exceeds the app display's refresh rate.
- While the app is visible, anything the assignment does not set keeps the saved normal settings: a CPU maximum that is `null` or omitted uses the normal maximum, and a policy or GPU without its own minimum or governor keeps the normal minimum and governor. The same applies to saved-profile assignments, whose Stock minimums and Default governors leave those controls to the normal settings. An inherited minimum above the app's maximum for that policy is dropped (Stock minimum). Custom maxima must be in the policy's `max_khz` capabilities and also be a real firmware bin (the Stock alias is not a custom value; omit the policy instead). Custom values require `available: true`.
- `list_app_assignments` returns each assignment as `package`, `label`, `type` (`profile`, `custom` or `auto_tune`), `profile`, `custom`, `auto_tune` and `active` (false for Auto Tune assignments while the setting is off).
- Assignments only act while app detection is connected. `set_app_assignment` asks Android to start it if needed, but Android 12+ can refuse that while ClusterTune is in the background; the assignment is saved either way and takes effect once ClusterTune is opened or the device boots. Check `app_detection.connected`.

## ADB and the command line

ADB is not trusted automatically. The first command asks "Allow ADB shell to control ClusterTune?" on the device and waits for the answer (up to 60 seconds through `content`, 45 seconds through the broadcast entry point the command line uses). The answer is remembered. To skip the question, open ClusterTune's Settings and switch on **ADB shell** under **App access** before the first command; switching it off or **Remove** works as for apps. While the question is open, or after it was not answered in time, commands return `access_pending`; after **Don't allow** they return `access_denied`.

### Command line

ClusterTune contains a `clustertune` command line. After ClusterTune has started once, it keeps a small launcher in its own app storage, which Android deletes together with the app, so nothing is left behind after uninstalling:

```sh
adb shell sh /sdcard/Android/data/com.aure.clustertune/files/clustertune help
adb shell sh /sdcard/Android/data/com.aure.clustertune/files/clustertune profiles
adb shell sh /sdcard/Android/data/com.aure.clustertune/files/clustertune profile medium
adb shell sh /sdcard/Android/data/com.aure.clustertune/files/clustertune set cpu6.max=2.4GHz gpu.max=600
adb shell sh /sdcard/Android/data/com.aure.clustertune/files/clustertune current
adb shell sh /sdcard/Android/data/com.aure.clustertune/files/clustertune caps
adb shell sh /sdcard/Android/data/com.aure.clustertune/files/clustertune assign com.example.game large
adb shell sh /sdcard/Android/data/com.aure.clustertune/files/clustertune unassign com.example.game
```

On a computer, an alias keeps it short: `alias ct='adb shell sh /sdcard/Android/data/com.aure.clustertune/files/clustertune'`, then `ct profile medium`.

| Command | Does |
| --- | --- |
| `profiles` | Lists profiles: name, ID, source |
| `profile NAME` | Applies a profile by [name](#profile-names) or ID |
| `current` | Live ranges and governors, saved settings and revision, owner, Auto Tune, app detection |
| `caps` | CPU policies with their frequency steps in MHz, governors, GPU steps |
| `set SETTING...` | Changes part of the saved normal settings ([short form](#short-form)) |
| `assignments` | Lists app assignments |
| `assign PACKAGE PROFILE`, `assign PACKAGE SETTING...`, `assign PACKAGE autotune=FPS` | Assigns an app |
| `unassign PACKAGE` | Removes an assignment |
| `api` | API version and methods |

`--json` prints the raw reply instead of the readable summary; `--if-revision REV` makes `profile` and `set` conditional on the saved revision from `current`. The exit status is 0 on success, 1 for an API error (code and message on stderr), 2 for a usage error, 3 when ADB access is denied or waiting for approval, and 4 when ClusterTune did not answer.

The launcher looks up ClusterTune's current APK with `pm path` on every run and starts the command line from it with `app_process` as the shell user, so it always matches the installed version and needs no root. Shared storage cannot hold executable files, hence `sh`. ADB's shell has no writable directory on its `PATH`, so a bare `clustertune` command is not possible without root.

### Raw commands

Android's built-in `content` command reaches the same provider; no extra service or root shell is needed:

```sh
adb shell content call --uri content://com.aure.clustertune.api --method list_profiles
adb shell content call --uri content://com.aure.clustertune.api --method get_current
adb shell content call --uri content://com.aure.clustertune.api --method apply_profile --arg medium
adb shell content call --uri content://com.aure.clustertune.api --method set_values --arg 'cpu6.max=2.4GHz,gpu.max=600'
adb shell content call --uri content://com.aure.clustertune.api --method clear_app_assignment --arg com.example.game
```

A conditional write passes the revision from `get_current` as a string extra:

```sh
adb shell content call --uri content://com.aure.clustertune.api --method apply_profile --arg medium --extra expected_revision:s:0123456789abcdef
```

Some firmware omits the `content` command (for example AYN Odin 3, Android 15: `content: inaccessible or not found`). ClusterTune also accepts the same calls through `am broadcast`, which every device has and which the command line uses:

```sh
adb shell am broadcast -n com.aure.clustertune/.api.ShellApiReceiver --es method get_current
adb shell am broadcast -n com.aure.clustertune/.api.ShellApiReceiver --es method apply_profile --es arg medium --es expected_revision 0123456789abcdef
adb shell am broadcast -n com.aure.clustertune/.api.ShellApiReceiver --es method set_values --es arg 'cpu6.max=2.4GHz,gpu.max=600'
```

Pass the method as `--es method`, its argument as `--es arg`, and API extras as their own extras (`--es expected_revision …`, `--ei api_version 1`). The reply is the same reply as JSON, with `data` nested, printed as `Broadcast completed: result=-1, data="{…}"` (`result=1` on an API failure). The receiver requires senders to hold `android.permission.DUMP`, which the ADB shell, root and the system hold; an ordinary app can only obtain it through an explicit `pm grant` over ADB. Android does not say which of them sent a broadcast, so every call here, including a root shell's, uses the ADB shell decision. Apps should use the provider. Calls through either entry point are serialized together.

Use `adb -s SERIAL` when several devices are attached. Commas avoid quoting short-form settings through `adb shell`; JSON needs quotes that reach the device shell intact. `content` prints a `Result: Bundle[…]` and `am broadcast` prints `Broadcast completed: …, data="…"`; inspect `ok`/`code`, because an API-level failure does not make either command exit nonzero (the command line's exit status does reflect it).

## Automation apps (Tasker plugin)

ClusterTune is a standard Locale/Tasker action plugin, so it works in Tasker, MacroDroid, Automate and other apps that support these plugins. Add an action, choose **Plugin** (in Tasker: *Plugin → ClusterTune*), and configure it in ClusterTune's screen:

| Action | Setting |
| --- | --- |
| Apply profile | A profile name or ID; the screen lists the saved profiles |
| Set CPU/GPU values | Settings in the [short form](#short-form) or JSON, as for `set_values` |
| Assign an app | The package, then a profile or settings, as for `set_app_assignment` |
| Remove an app assignment | A package name |
| Read current settings | Nothing |

The setting may contain the automation app's variables (for example `%profile`); Tasker replaces them before each run.

**Access.** Automation apps open the plugin screen for a result, so Android tells ClusterTune which app it is. The first time, ClusterTune asks "Allow *App* to control ClusterTune?" right there. Once allowed, ClusterTune stores a random plugin key for that app inside each saved action; you never see or copy it. When an action runs, ClusterTune checks the key against the app's current decision, so denying the app under **App access** stops its actions immediately and allowing it again resumes them. **Remove** forgets the app and its key: old actions then return `access_denied` until you open and save them again, which asks again. A denied app cannot configure actions.

**Results.** Each run behaves exactly like the provider call (same validation, errors and History, recorded as `External API · Plugin · App`) and returns local variables:

| Variable | Value |
| --- | --- |
| `%ct_ok` | `true` or `false` |
| `%ct_code` | `ok` or an error code, for example `unavailable` |
| `%ct_message` | The error message, empty on success |
| `%ct_data` | The JSON reply data |

On failure Tasker also sets `%errmsg` and treats the action as failed, so *Continue Task After Error* applies. Tasker waits up to 15 seconds for the result. Hosts that do not support plugin results still run the action.

## Implementation references

- [Android ContentProvider.call and its required method-level permission checks](https://developer.android.com/reference/android/content/ContentProvider#call(java.lang.String,%20java.lang.String,%20android.os.Bundle))
- [Locale plugin and Tasker plugin extensions (TaskerPlugin.java)](https://tasker.joaoapps.com/code/TaskerPlugin.java)
- [Android's content command implementation](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/cmds/content/src/com/android/commands/content/Content.java)

## Validation (2026-10-23)

- Debug app, Android test APK and separate API client APK build successfully. Full JVM suite: **606 passed**, including 13 API tests covering validation, partial updates, Stock/explicit-lowest minimums, a hidden Stock ceiling/boost minimum, readback fields and authorization. Android lint: **0 errors** (56 existing warnings).
- Full API 34 emulator run: **100 passed**, **30 device/opt-in tests skipped**, no failures. This includes four production-provider tests for Bundle/JSON responses, version/argument errors and unsupported data paths; the other tests cover existing app UI and backend behavior.
- A separate installed client (UID 10195) was denied before permission grant, allowed after both `pm grant` and Android's normal request-permission dialog, and denied again immediately after revocation. Tapping Don't allow also denied access. All 15 exposed provider probe operations returned denial or no data when ungranted. [Permission dialog screenshot](research/external-api-2026-10-23/permission-dialog-dark.png). (The permission has since been replaced by [app access approval](#app-access-and-android-clients).)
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
- By hand, with the API test client as a separate app (UID 10224): its first provider call posted the notification (Android blocked the dialog from the background, as described above); tapping it opened the dialog, and **Allow** completed the waiting call. A second call was answered without asking. Settings → **App access** listed the app; switching it to Denied made calls return `access_denied` and unsupported entry points throw `SecurityException`. In the plugin editor, the denied app saw the "not allowed" message; after **Remove**, the editor asked first, then saved "Apply profile: Stock" with a hidden key. Firing it returned `unavailable` (no PServer/root on the emulator) with `%errmsg` and the failure result code; a forged key returned `access_denied`; a saved "Remove an app assignment" action returned `ok`. Denying the host stopped its action and allowing it again restored it with the same key.
- ADB approval (same emulator, fresh install; JVM 661 passed with ADB's decision tests, lint unchanged): the first `adb shell content call` blocked and posted "ADB shell wants to control ClusterTune"; the dialog showed the ADB wording, and **Allow** completed the call. The broadcast fallback then worked without asking. Settings listed **ADB shell** first; switching it off made both `content call` and `am broadcast` return `access_denied`; **Remove** returned it to "Asks on first use"; switching it on before the next command let that command run without a question. After clearing ClusterTune's data, a first `am broadcast` asked through the notification and **Don't allow** returned `access_denied` to the waiting broadcast and to a later `content call`.

Not tested: real Tasker, MacroDroid and Automate setups, and the dialog opening directly while ClusterTune is on screen.
