# Test apps

`./gradlew :test-apps:assembleDebug` builds the four letter apps and the separate API probe.
The letter apps are independent and permission-free:
`com.aure.clustertune.fixture.a`, `.b`, `.c`, and `.d`. Each shows its white letter on black.
They are separate APKs, not part of the ClusterTune APK.

A and B receive different profiles. C and D start unassigned, so each physical screen can be
switched independently between assigned and unassigned apps without opening personal apps.

By default the apps draw only when needed. The optional test intent extra `renderFrames=true`
redraws the same letter each frame, for real SurfaceFlinger/Auto Tune telemetry checks. There
is no extra visible content, background rendering, or simulated FPS data. This checks frame
plumbing; it does not represent a game's performance or a demanding GPU workload.

## External API probe

`./gradlew :test-apps:assembleApiDebug` builds `com.aure.clustertune.fixture.api` at
`test-apps/build/outputs/apk/api/debug/test-apps-api-debug.apk`; it is never included in
ClusterTune's APK. It is an ordinary app with its own UID, so ClusterTune asks about it like any
other app. It probes API discovery and the unsupported provider entry points, and acts as a minimal
Locale/Tasker plugin host. It changes clocks only through a plugin action you configure.

With ClusterTune installed first:

```sh
adb install -r test-apps/build/outputs/apk/api/debug/test-apps-api-debug.apk
adb shell am start -W -S -n com.aure.clustertune.fixture.api/com.aure.clustertune.testapps.ApiProbeActivity
adb shell run-as com.aure.clustertune.fixture.api cat files/api-probe.json
```

The first run shows ClusterTune's "Allow API Probe to control ClusterTune?" dialog; the call waits
on a worker thread until you answer. The result contains the actual UID and `status`: `allowed`,
`access_denied`, or `access_pending` (unanswered within 60 seconds, or another call still waiting).
Change or remove the decision under **App access** in ClusterTune's Settings and run it again.

For provider-surface checks, pass `--es operation NAME`. Supported probe operations are `call`
(default, `api.info` only), `query`, `getType`, `getStreamTypes`, `insert`, `bulkInsert`,
`update`, `delete`, `applyBatch`, `openFile`, `openAssetFile`, `openTypedAssetFile`, `canonicalize`,
`uncanonicalize`, and `refresh`. A caller that is not allowed is denied without a dialog; Android may
return null for the failed MIME lookup (`no_data`). An allowed caller can use discovery; all
ordinary data/file operations remain unsupported.

Plugin host operations:

- `plugin_edit` opens ClusterTune's plugin screen for a result, as Tasker does, and saves the
  returned action (`status: saved` with its blurb, or `canceled`).
- `plugin_fire` runs the saved action and records the completion result code and variables
  (`%ct_ok`, `%ct_code`, `%ct_message`, `%ct_data`, `%errmsg`). Add `--es arg VALUE` to simulate
  variable replacement in the action's setting, or `--ez forge_key true` to send a wrong key.

```sh
adb shell am start -W -n com.aure.clustertune.fixture.api/com.aure.clustertune.testapps.ApiProbeActivity --es operation plugin_edit
adb shell am start -W -S -n com.aure.clustertune.fixture.api/com.aure.clustertune.testapps.ApiProbeActivity --es operation plugin_fire
```

Use `adb -s SERIAL` when multiple devices are attached. See the [API documentation](https://github.com/AurelioB/ClusterTune/wiki/API)
for client code, methods and the command line.
