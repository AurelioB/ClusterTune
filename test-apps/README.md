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
`test-apps/build/outputs/apk/api/debug/test-apps-api-debug.apk`. This separate APK requests
`com.aure.clustertune.permission.CONTROL_PROFILES`; it is never included in ClusterTune's APK.
It probes API discovery and unsupported provider entry points and never requests a CPU/GPU change.

With ClusterTune installed first, use the probe to check a genuinely different caller UID:

```sh
adb install -r test-apps/build/outputs/apk/api/debug/test-apps-api-debug.apk
adb shell am start -W -S -n com.aure.clustertune.fixture.api/com.aure.clustertune.testapps.ApiProbeActivity
adb shell run-as com.aure.clustertune.fixture.api cat files/api-probe.json
```

Request Android's normal runtime permission dialog with:

```sh
adb shell am start -W -S -n com.aure.clustertune.fixture.api/com.aure.clustertune.testapps.ApiProbeActivity --ez request_permission true
```

Tap Allow or Don't allow, then read the result file after the dialog closes. The result includes
the actual UID and `allowed` or `denied`. Revoke the grant and run the probe again to check that
access is removed immediately:

```sh
adb shell pm revoke com.aure.clustertune.fixture.api com.aure.clustertune.permission.CONTROL_PROFILES
```

For provider-surface checks, pass `--es operation NAME`. Supported probe operations are `call`
(default, `get_api_info` only), `query`, `getType`, `getStreamTypes`, `insert`, `bulkInsert`,
`update`, `delete`, `applyBatch`, `openFile`, `openAssetFile`, `openTypedAssetFile`, `canonicalize`,
`uncanonicalize`, and `refresh`. An ungranted caller is denied; Android may return null for the
failed MIME lookup (`no_data`). An authorized caller can use discovery; all ordinary data/file
operations remain unsupported.

Use `adb -s SERIAL` when multiple devices are attached. See [the API guide](../docs/external-api.md)
for client code, supported operations and ADB shortcuts.
