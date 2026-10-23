# External API (version 1)

ClusterTune exposes one standard Android `ContentProvider.call` interface for authorized apps and ADB. It lists profiles, applies a named profile, reads the live limits/governors, lists supported settings, and applies custom settings. It does not open ClusterTune, show a toast, or add a service, timer, or polling loop.

- Authority: `com.aure.clustertune.api`
- URI: `content://com.aure.clustertune.api`
- Permission: `com.aure.clustertune.permission.CONTROL_PROFILES`
- CPU frequencies: integer **kHz**. GPU frequencies: integer **Hz**.

CPU IDs identify Linux frequency policies: groups of cores sharing frequency controls and a governor. Obtain IDs, core membership, choices and profile IDs from this device; do not assume three policies or specific governor names.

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

## Methods and responses

Every reply is an Android `Bundle` with these fields:

| Key | Type | Meaning |
| --- | --- | --- |
| `api_version` | Int | `1` |
| `ok` | Boolean | Whether the operation succeeded |
| `code` | String | `ok`, or an error code below |
| `message` | String | Explanation on failure; not intended for parsing |
| `data` | String | A JSON object; `{}` on failure |

Only the optional integer `api_version: 1` is accepted in extras. Unknown extras or unsupported versions fail explicitly. Read methods take `arg = null`. Method names are case-sensitive. Clients should tolerate new response fields and use IDs rather than display names.

| Method | `arg` | JSON in `data` |
| --- | --- | --- |
| `get_api_info` | null | Version, methods, permission, frequency units; no hardware access |
| `list_profiles` | null | `available`, `profiles` in the UI's order, including Stock when CPU policies are known |
| `get_capabilities` | null | `available`, CPU policy IDs/cores, valid frequency lists, Stock reference frequencies, available governors, optional GPU |
| `get_current` | null | Live limits, effective governors, requested overrides, matching fixed profile if known, Auto Tune status |
| `apply_profile` | A profile ID from `list_profiles` | `applied: true`, requested profile identity and verified maximum-limit readback |
| `set_values` | A JSON settings object below | `applied: true`, `profile: null` and verified maximum-limit readback |

`available: false` means the privileged host could not be used or there are no tunable CPU policies. Discovery can still list stored profiles and any readable policy information. Reads of live current settings and all mutations fail with `unavailable` in this state.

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

`get_current` reports effective `min_khz`, `max_khz` and `governor` for each CPU, plus `requested_min_khz` and `requested_governor`. The requested fields are the app process's known explicit overrides; null means Stock/Default or no known override. GPU reports `max_hz`, `governor` and `requested_governor`. These are frequency limits, **not instantaneous clock speeds**. Firmware boosts can make the effective minimum higher than a requested minimum. A missing/unreadable field is null.

`profile` is `{ "id": "…", "name": "…" }` only when the live settings match a known fixed profile; it is null for custom/unrecognized settings or active Auto Tune. `auto_tune` contains `active` and `target_fps`. A matching profile can differ from the most recently selected normal profile while app/sleep automation is active.

## Custom settings

Pass a JSON object as `arg` to `set_values`. It is a partial update to the current applied settings:

```json
{
  "cpu": [
    {"id": 0, "min_khz": 600000, "max_khz": 1500000, "governor": "performance"}
  ],
  "gpu": {"max_hz": 550000000, "governor": null}
}
```

- Omitted policies, fields and domains keep their current maxima and known requested overrides.
- `min_khz: null` selects Stock minimum mode. An explicit lowest numeric minimum remains an explicit protected floor.
- `max_khz: null` selects that CPU's Stock maximum. `max_hz: null` selects the GPU's Stock maximum.
- `governor: null` selects Default, releasing ClusterTune's override and restoring the governor it originally replaced when it still owns that setting.
- Values must be positive integers and appear in the device's relevant capability list (or its Stock maximum alias). Minimum must not exceed maximum. Unknown IDs, unknown fields, duplicate CPU IDs, unsupported governors and GPU requests without GPU support are rejected before applying anything. Values are rejected rather than silently rounded or clamped.
- A request must contain at least one setting. There can be at most 64 CPU entries, and `arg` is limited to 32,768 characters. Discovery replies are limited to 262,144 characters.

Changes use the same serialized manual-apply path as the UI. A fixed apply preempts active Auto Tune, saves the normal settings for subsequent restores, and records the apply in existing History/logging. It does not create a saved preset or disable app/sleep automation; a later app switch, sleep/wake or other authorized control action can change the active settings normally. No toast is shown for API calls.

Mutation success contains the maxima read back and verified by the host. Use `get_current` to read effective minimums/governors afterward. A lost IPC reply can happen after a write: read current settings before retrying an ambiguous call.

Errors include `unknown_method`, `invalid_argument`, `unsupported_version`, `profile_not_found`, `unsupported`, `unavailable`, `apply_failed`, `superseded`, `persistence_failed`, `operation_failed`, and `response_too_large`. `persistence_failed` specifically means hardware was updated but the normal settings could not be saved. Validation errors make no tuning request; actual write failures use the host's existing rollback and verification behavior.

## ADB and a short on-device command

Android's built-in command reaches the same provider; no broadcast, extra service or root shell is needed:

```sh
adb shell content call --uri content://com.aure.clustertune.api --method get_api_info
adb shell content call --uri content://com.aure.clustertune.api --method list_profiles
adb shell content call --uri content://com.aure.clustertune.api --method get_capabilities
adb shell content call --uri content://com.aure.clustertune.api --method get_current
adb shell content call --uri content://com.aure.clustertune.api --method apply_profile --arg virtual_stock
```

Custom JSON needs quotes that reach the device shell intact. For example, clearing policy 0's minimum override:

```sh
adb shell 'content call --uri content://com.aure.clustertune.api --method set_values --arg '\''{"cpu":[{"id":0,"min_khz":null}]}'\'''
```

The optional repository helper makes commands shorter. Install it once on the device:

```sh
adb push tools/clustertune /data/local/tmp/clustertune
adb shell chmod 755 /data/local/tmp/clustertune
adb shell /data/local/tmp/clustertune profiles
adb shell /data/local/tmp/clustertune capabilities
adb shell /data/local/tmp/clustertune current
adb shell /data/local/tmp/clustertune profile virtual_stock
adb shell '/data/local/tmp/clustertune set '\''{"cpu":[{"id":0,"min_khz":null}]}'\'''
```

Use `adb -s SERIAL` when several devices are attached. ADB's `content` utility prints a `Result: Bundle[…]`; inspect `ok`/`code`, because an API-level failure does not make the shell command's process exit nonzero.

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
