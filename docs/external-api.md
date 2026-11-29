# External API (version 1)

ClusterTune exposes one standard Android `ContentProvider.call` interface for authorized apps and ADB, plus a token-authorized broadcast interface for automation apps such as Tasker and MacroDroid. It lists profiles, applies a named profile, reads the live limits/governors and the saved normal settings, lists supported settings, applies custom settings, and manages per-app assignments (saved profile, custom values or Auto Tune). It does not open ClusterTune, show a toast, or add a service, timer, or polling loop. Optional change notifications reuse Android's `ContentObserver` mechanism.

- Authority: `com.aure.clustertune.api`
- URI: `content://com.aure.clustertune.api`
- Permission: `com.aure.clustertune.permission.CONTROL_PROFILES`
- CPU frequencies: integer **kHz**. GPU frequencies: integer **Hz**.

CPU IDs identify Linux frequency policies: groups of cores sharing frequency controls and a governor. Obtain IDs, core membership, choices and profile IDs from this device; do not assume three policies or specific governor names.

## Client contract

Every public name and value (authority, permission, method names, extras, reply keys, error codes, notification URIs and the automation actions) is defined once in [`ClusterTuneApi.java`](../api-contract/src/main/java/com/aure/clustertune/api/contract/ClusterTuneApi.java), in the dependency-free `api-contract` module. ClusterTune itself and the repository's API test client use the same file. A client app can:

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

## Permission and Android clients

An external app must declare the permission and obtain the user's approval through Android's runtime permission dialog. ClusterTune must be installed before requesting its permission. Do not declare the `<permission>` itself in the client.

```xml
<uses-permission android:name="com.aure.clustertune.permission.CONTROL_PROFILES" />
<queries>
    <provider android:authorities="com.aure.clustertune.api" />
</queries>
```

For example, in an AndroidX activity:

```kotlin
private val askForClusterTuneAccess = registerForActivityResult(
    ActivityResultContracts.RequestPermission()
) { granted ->
    // Enable the integration only when granted is true.
}

fun connectToClusterTune() {
    askForClusterTuneAccess.launch(
        "com.aure.clustertune.permission.CONTROL_PROFILES"
    )
}
```

After approval, run calls on a worker thread, for example with `withContext(Dispatchers.IO)`. Provider calls are synchronous; starting or reconnecting the privileged host can take time. ClusterTune's privileged setup must already work. The API uses its saved PServer/root choice and existing host connection path; it cannot grant root access or bypass Android/SELinux restrictions.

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

The user can revoke the permission through Android. Authorization is checked afresh for every request using the real Binder caller UID. Only ClusterTune itself, root (UID 0), ADB shell (UID 2000), or callers currently granted the permission may use it. Package names, claimed UIDs, URI grants and extras cannot grant access. An unauthorized call throws `SecurityException`; it does not show a permission dialog in ClusterTune.

`call` is the sole data interface. Query/insert/update/delete, file access, batches, MIME types and other provider data methods expose no app data. They enforce the same caller check and otherwise throw `UnsupportedOperationException`. Android may turn a failed MIME lookup into `null` at the client.

### Change notifications

Register a `ContentObserver` on `content://com.aure.clustertune.api` with `notifyForDescendants = true` instead of polling. Notifications carry no data: re-read with the matching method.

| URI | Signalled when |
| --- | --- |
| `…/state` | Any successful CPU/GPU apply (manual, API, app profile, sleep, boot), a change to the saved normal settings, or Auto Tune starting, stopping or changing target. Individual Auto Tune ceiling steps and firmware-initiated changes are not signalled. |
| `…/profiles` | A profile is created, edited, deleted or reordered. |
| `…/app_assignments` | An app assignment changes or the Auto Tune setting is toggled. |

Observing does not require the permission because the provider cannot declare a static permission without blocking ADB; the signals reveal only that something changed. Observers are registered with Android, not ClusterTune, and add no ClusterTune work.

## Methods and responses

Every reply is an Android `Bundle` with these fields:

| Key | Type | Meaning |
| --- | --- | --- |
| `api_version` | Int | `1` |
| `ok` | Boolean | Whether the operation succeeded |
| `code` | String | `ok`, or an error code below |
| `message` | String | Explanation on failure; not intended for parsing |
| `data` | String | A JSON object; on failure `{}` or failure details such as `reason` or `revision` |

Accepted extras: the optional integer `api_version: 1`, and the optional string `expected_revision` for `apply_profile` and `set_values` only. Unknown extras, unsupported versions or misplaced revisions fail explicitly. Read methods take `arg = null`. Method names are case-sensitive. Clients should tolerate new response fields and use IDs rather than display names. Failures may include fields in `data` (for example `reason` for `unavailable` and `revision` for `conflict`).

| Method | `arg` | JSON in `data` |
| --- | --- | --- |
| `get_api_info` | null | Version, methods, permission, frequency units, accepted extras, notification URIs; no hardware access |
| `list_profiles` | null | Availability fields, `profiles` in the UI's order, including Stock when CPU policies are known |
| `get_capabilities` | null | Availability fields, CPU policy IDs/cores, valid frequency lists, Stock reference frequencies, available governors, optional GPU |
| `get_current` | null | Live limits, effective governors, requested overrides, matching fixed profile, saved normal settings and `revision`, effective owner, Auto Tune and app-detection status |
| `apply_profile` | A profile ID from `list_profiles` | `applied: true`, requested profile identity, verified maximum-limit readback, new `revision` |
| `set_values` | A JSON settings object below | `applied: true`, `profile: null`, verified maximum-limit readback, new `revision` |
| `list_app_assignments` | null | `auto_tune_enabled`, `app_detection`, `assignments` |
| `set_app_assignment` | A JSON assignment object below | The stored `assignment` and `app_detection` status |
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

## Custom settings

Pass a JSON object as `arg` to `set_values`. It is a partial update to the **saved normal settings** reported by `get_current.normal`, not to whatever happens to be applied live. Live values can be temporary Auto Tune ceilings or an app/sleep override; building on them would save those temporary values as the normal settings.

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

Errors include `unknown_method`, `invalid_argument`, `unsupported_version`, `profile_not_found`, `unsupported`, `unavailable`, `conflict`, `apply_failed`, `superseded`, `persistence_failed`, `operation_failed`, and `response_too_large`; automation calls can also return `unauthorized`. `persistence_failed` means hardware was updated but the normal settings could not be saved; `superseded` can also follow a hardware write when a newer manual request (from the UI or API) replaced it. Read `get_current` after either. Validation errors make no tuning request; actual write failures use the host's existing rollback and verification behavior. Work after a successful write (History, Quick Settings refresh) never turns that success into a failure.

## App assignments

App assignments make ClusterTune apply settings while an app is visible, exactly like the app-profile dialog: a saved profile, custom values, or an Auto Tune FPS target. Each package has at most one assignment; `set_app_assignment` replaces it, so repeating a call is safe.

```json
{"package": "com.example.game", "profile_id": "example-profile-id"}
{"package": "com.example.game", "auto_tune": {"target_fps": 60}}
{"package": "com.example.game", "custom": {
  "cpu": [{"id": 4, "max_khz": 1800000, "min_khz": null, "governor": null}],
  "gpu": {"max_hz": 550000000, "governor": null}
}}
```

- Exactly one of `profile_id`, `custom` or `auto_tune` is required. The package must be installed and visible to ClusterTune (launcher apps); ClusterTune itself cannot be assigned. The label always comes from Android.
- `auto_tune.target_fps` is 1–1000 and requires **Enable autotune settings (experimental)** in ClusterTune Settings; otherwise the call fails with `unsupported`. As in the UI, the runtime target never exceeds the app display's refresh rate.
- While the app is visible, anything the assignment does not set keeps the saved normal settings: a CPU maximum that is `null` or omitted uses the normal maximum, and a policy or GPU without its own minimum or governor keeps the normal minimum and governor. The same applies to saved-profile assignments, whose Stock minimums and Default governors leave those controls to the normal settings. An inherited minimum above the app's maximum for that policy is dropped (Stock minimum). Custom maxima must be in the policy's `max_khz` capabilities and also be a real firmware bin (the Stock alias is not a custom value; omit the policy instead). Custom values require `available: true`.
- `list_app_assignments` returns each assignment as `package`, `label`, `type` (`profile`, `custom` or `auto_tune`), `profile`, `custom`, `auto_tune` and `active` (false for Auto Tune assignments while the setting is off).
- Assignments only act while app detection is connected. `set_app_assignment` asks Android to start it if needed, but Android 12+ can refuse that while ClusterTune is in the background; the assignment is saved either way and takes effect once ClusterTune is opened or the device boots. Check `app_detection.connected`.

## ADB and a short on-device command

Android's built-in `content` command reaches the same provider; no extra service or root shell is needed:

```sh
adb shell content call --uri content://com.aure.clustertune.api --method get_api_info
adb shell content call --uri content://com.aure.clustertune.api --method list_profiles
adb shell content call --uri content://com.aure.clustertune.api --method get_capabilities
adb shell content call --uri content://com.aure.clustertune.api --method get_current
adb shell content call --uri content://com.aure.clustertune.api --method apply_profile --arg virtual_stock
adb shell content call --uri content://com.aure.clustertune.api --method list_app_assignments
adb shell content call --uri content://com.aure.clustertune.api --method clear_app_assignment --arg com.example.game
```

Custom JSON needs quotes that reach the device shell intact. For example, clearing policy 0's minimum override:

```sh
adb shell 'content call --uri content://com.aure.clustertune.api --method set_values --arg '\''{"cpu":[{"id":0,"min_khz":null}]}'\'''
```

A conditional write passes the revision from `get_current` as a string extra:

```sh
adb shell 'content call --uri content://com.aure.clustertune.api --method apply_profile --arg virtual_stock --extra expected_revision:s:0123456789abcdef'
```

### Firmware without `content`

Some firmware omits the `content` command (for example AYN Odin 3, Android 15: `content: inaccessible or not found`). ClusterTune also accepts the same calls from ADB through `am broadcast`, which every device has:

```sh
adb shell am broadcast -n com.aure.clustertune/.api.ShellApiReceiver --es method get_current
adb shell am broadcast -n com.aure.clustertune/.api.ShellApiReceiver --es method apply_profile --es arg virtual_stock --es expected_revision 0123456789abcdef
adb shell 'am broadcast -n com.aure.clustertune/.api.ShellApiReceiver --es method set_values --es arg '\''{"cpu":[{"id":0,"min_khz":null}]}'\'''
```

Pass the method as `--es method`, its argument as `--es arg`, and API extras as their own extras (`--es expected_revision …`, `--ei api_version 1`). The reply is the same reply as JSON, with `data` nested, printed as `Broadcast completed: result=-1, data="{…}"` (`result=1` on an API failure). The receiver requires senders to hold `android.permission.DUMP`, which the ADB shell, root and the system hold; an ordinary app can only obtain it through an explicit `pm grant` over ADB. Apps should use the provider and its runtime permission. Calls through either entry point are serialized together.

The optional repository helper makes commands shorter and uses `content` when present, otherwise the broadcast entry point. Install it once on the device:

```sh
adb push tools/clustertune /data/local/tmp/clustertune
adb shell chmod 755 /data/local/tmp/clustertune
adb shell /data/local/tmp/clustertune profiles
adb shell /data/local/tmp/clustertune capabilities
adb shell /data/local/tmp/clustertune current
adb shell /data/local/tmp/clustertune profile virtual_stock
adb shell '/data/local/tmp/clustertune set '\''{"cpu":[{"id":0,"min_khz":null}]}'\'''
adb shell /data/local/tmp/clustertune assignments
adb shell '/data/local/tmp/clustertune assign '\''{"package":"com.example.game","auto_tune":{"target_fps":60}}'\'''
adb shell /data/local/tmp/clustertune unassign com.example.game
```

Use `adb -s SERIAL` when several devices are attached. ADB's `content` utility prints a `Result: Bundle[…]`, and `am broadcast` prints `Broadcast completed: …, data="…"`; inspect `ok`/`code`, because an API-level failure does not make either shell command's process exit nonzero.

## Automation apps (Tasker, MacroDroid)

Automation apps cannot hold ClusterTune's permission, and Android does not tell ClusterTune which app sent a broadcast. They therefore use an explicit handshake: register once, the user approves in a dialog, and later calls carry the resulting token. Send every broadcast **explicitly** to package `com.aure.clustertune`, class `com.aure.clustertune.api.AutomationReceiver` (Android does not deliver implicit broadcasts to it).

**1. Register.** Send action `com.aure.clustertune.action.REGISTER` with the string extra `com.aure.clustertune.extra.PACKAGE` set to the automation app's own package name (for example `net.dinglisch.android.taskerm` for Tasker or `com.arlosoft.macrodroid` for MacroDroid).

ClusterTune shows "Allow *App* to control ClusterTune?" over the current app, with the app's icon and package name, plus a notification in case Android blocks the dialog while ClusterTune is in the background. Requests expire after two minutes; repeating the broadcast while one is pending shows the same request.

- **Allow** creates a random token and sends `com.aure.clustertune.action.REGISTERED` with the extra `com.aure.clustertune.extra.TOKEN` only to the package named in the request. The dialog also shows the token once with **Copy token**, so you can paste it into the automation app (for example into a global variable). Registering the same package again replaces its token.
- **Don't allow** sends `com.aure.clustertune.action.REGISTRATION_DENIED` to that package.

Because the token goes only to the named package, an app that registers while claiming to be Tasker never receives a token, even if the user approves. Only approve requests you just triggered yourself. ClusterTune stores a SHA-256 hash of each token, not the token.

**2. Call.** Send action `com.aure.clustertune.action.CALL` with these string extras:

| Extra | Value |
| --- | --- |
| `com.aure.clustertune.extra.TOKEN` | The token from registration (required) |
| `com.aure.clustertune.extra.METHOD` | Any method above, for example `apply_profile` (required) |
| `com.aure.clustertune.extra.ARG` | The method's argument: a profile ID, JSON object or package name |
| `com.aure.clustertune.extra.EXPECTED_REVISION` | Optional conditional-write revision |
| `com.aure.clustertune.extra.REQUEST_ID` | Optional; echoed in the result |

Methods, arguments, validation and errors are exactly those of the provider; History records the change as `External API · Automation · App`. ClusterTune then sends `com.aure.clustertune.action.RESULT` only to the registered package, with extras `com.aure.clustertune.extra.OK` (boolean), `.CODE`, `.MESSAGE` (failures), `.DATA` (the JSON reply data), `.METHOD` and `.REQUEST_ID`. Apps that read ordered-broadcast results also get the full JSON reply there. A missing, unknown or revoked token returns `unauthorized` and runs nothing; no result broadcast is sent, because the caller is unknown.

Tasker's **Send Intent** action allows three extras, which fits a token, method and argument. Set its target to *Broadcast Receiver* and fill in the package and class above. To react to results, use an *Intent Received* event for `com.aure.clustertune.action.RESULT`. MacroDroid's **Send Intent** action works the same way.

**Manage access.** ClusterTune's Settings has an **Automation apps** section listing every approved app with its last use, and **Revoke**, which immediately invalidates the token. History records grants and revocations.

From ADB (for testing):

```sh
adb shell am broadcast -n com.aure.clustertune/.api.AutomationReceiver -a com.aure.clustertune.action.REGISTER --es com.aure.clustertune.extra.PACKAGE net.dinglisch.android.taskerm
adb shell am broadcast -n com.aure.clustertune/.api.AutomationReceiver -a com.aure.clustertune.action.CALL --es com.aure.clustertune.extra.TOKEN TOKEN --es com.aure.clustertune.extra.METHOD apply_profile --es com.aure.clustertune.extra.ARG virtual_stock
```

## Implementation references

- [Android ContentProvider.call and its required method-level permission checks](https://developer.android.com/reference/android/content/ContentProvider#call(java.lang.String,%20java.lang.String,%20android.os.Bundle))
- [Defining custom permissions](https://developer.android.com/guide/topics/permissions/defining)
- [Requesting runtime permissions](https://developer.android.com/training/permissions/requesting)
- [Android's content command implementation](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/cmds/content/src/com/android/commands/content/Content.java)

## Validation (2026-10-23)

- Debug app, Android test APK and separate API client APK build successfully. Full JVM suite: **606 passed**, including 13 API tests covering validation, partial updates, Stock/explicit-lowest minimums, a hidden Stock ceiling/boost minimum, readback fields and authorization. Android lint: **0 errors** (56 existing warnings).
- Full API 34 emulator run: **100 passed**, **30 device/opt-in tests skipped**, no failures. This includes four production-provider tests for Bundle/JSON responses, version/argument errors and unsupported data paths; the other tests cover existing app UI and backend behavior.
- A separate installed client (UID 10195) was denied before permission grant, allowed after both `pm grant` and Android's normal request-permission dialog, and denied again immediately after revocation. Tapping Don't allow also denied access. All 15 exposed provider probe operations returned denial or no data when ungranted. [Permission dialog screenshot](research/external-api-2026-10-23/permission-dialog-dark.png).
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

## Automation and contract validation (2026-11-29, API 36 emulator)

- JVM: token format/hash/constant-time match, re-registration replacing tokens, revocation, last use, pending-request deduplication, expiry and cap, and `CALL`/`REGISTER` extra parsing (`AutomationAccessTest`). The API test client builds against `api-contract`, and `publishToMavenLocal` produces `com.aure.clustertune:api-contract:1.0.0`.
- Instrumentation (`AutomationReceiverTest`, with the provider tests: 9 passed): an unknown token returns `unauthorized`; a registered token runs the call, the ordered result is `ok`, and the `RESULT` broadcast reaches only the registered package with the request ID, method and data; a revoked token stops working; registration rejects missing, uninstalled and ClusterTune's own package.
- By hand over ADB, using Settings as the registering app: `REGISTER` opened the dialog over the home screen and posted the high-importance notification; **Allow** showed the token once and cleared the notification; calls with the token succeeded (`get_api_info`, `list_profiles`) or explained themselves (`unavailable`, as the emulator has no PServer/root); a wrong token returned `unauthorized`; Settings listed the app with its last use; **Revoke** made the token return `unauthorized`; **Don't allow** registered nothing. History recorded the grant and the revocation, and the automation store held only the token's SHA-256.

Not tested: real Tasker and MacroDroid setups, and delivery of `REGISTERED` to a listening app (Android records no broadcast history for packages without a receiver).
